package com.example.backend.service;

import com.example.backend.dto.PedidoDTO;
import com.example.backend.exception.ApiException;
import com.example.backend.exception.RecursoNoEncontradoException;
import com.example.backend.model.*;
import com.example.backend.repository.*;
import com.example.backend.util.ReactiveFirebase;
import com.google.cloud.firestore.Firestore;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class OperacionesService {
    public static final ZoneId LIMA = ZoneId.of("America/Lima");
    private final PedidoService pedidosService;
    private final PedidoRepository pedidos;
    private final EntregaParcialRepository entregas;
    private final KardexRepository kardex;
    private final IncidenciaRepository incidencias;
    private final VentaLibreRepository ventas;
    private final VehiculoRepository vehiculos;
    private final RepartidorRepository repartidores;
    private final ZonaRepository zonas;
    private final Firestore firestore;

    public record Parada(String pedidoId, String numero, String entregaId, boolean activa, int orden) {}
    public record Cola(String repartidorId, String vehiculoId, List<Parada> paradas) {}
    public record Espera(String pedidoId, String numero, String estado, String codigo, String detalle) {}
    public record Seguimiento(List<Cola> colas, List<Espera> pendientes) {}

    public Mono<Seguimiento> seguimiento() {
        var colas = repartidores.findAll().flatMap(r -> pedidosService.colaOperativa(r.getId()).map(paradas -> {
            List<Parada> resultado = new ArrayList<>();
            int orden = 0;
            for (var p : paradas) {
                resultado.add(new Parada(p.pedido().getId(), p.pedido().getNumeroComercial(),
                        p.entrega() == null ? null : p.entrega().getId(), p.activa(), p.activa() ? 0 : ++orden));
            }
            return new Cola(r.getId(), r.getVehiculoId(), resultado);
        }), 8).collectList();
        var pendientes = pedidos.findAll().filter(ColaOperativa::vigente)
                .filter(p -> p.getRepartidorId() == null && p.getModalidadReparto() != ModalidadReparto.MULTIPLE
                        || Set.of("EN_ESPERA", "ESPERANDO_RUTA", "REQUIERE_REVISION").contains(
                                Objects.toString(p.getEstadoAsignacion(), "")))
                .map(p -> new Espera(p.getId(), p.getNumeroComercial(), p.getEstadoAsignacion(),
                        p.getCodigoMotivoAsignacion(), p.getDetalleMotivoAsignacion())).collectList();
        return Mono.zip(colas, pendientes).map(t -> new Seguimiento(t.getT1(), t.getT2()));
    }

    public record Evento(Date fecha, String tipo, String responsable, String motivo, String referencia) {}

    public Mono<List<Evento>> historial(String id, String uid, Rol rol) {
        return pedidosService.obtenerPorId(id, uid, rol).flatMap(pedido -> Mono.zip(
                incidencias.findByPedidoId(id).collectList(), kardex.findByField("pedidoId", id).collectList())
                .map(datos -> construirHistorial(pedido, datos.getT1(), datos.getT2())));
    }

    private List<Evento> construirHistorial(PedidoDTO.Response p, List<Incidencia> casos, List<Kardex> movimientos) {
        List<Evento> eventos = new ArrayList<>();
        lista(p.getHistorialEstados()).forEach(h -> eventos.add(new Evento(h.getFecha(), "Pedido · " + h.getEstado(),
                h.getUsuarioId(), h.getComentario(), p.getId())));
        lista(p.getEntregasParciales()).forEach(e -> {
            var historial = lista(e.getHistorialEstados());
            if (historial.isEmpty()) eventos.add(new Evento(e.getAsignadoEn(), "Asignación parcial", null, null, e.getId()));
            historial.forEach(h -> eventos.add(new Evento(h.getFecha(), "Entrega · " + h.getEstado(),
                    h.getUsuarioId(), h.getComentario(), e.getId())));
            lista(e.getResoluciones()).forEach(r -> eventos.add(new Evento(r.getFecha(), "Resolución · " + r.getAccion(),
                    r.getResponsableId(), r.getMotivo(), r.getId() == null ? e.getId() : r.getId())));
        });
        casos.forEach(i -> {
            if (lista(i.getHistorialCambios()).isEmpty()) eventos.add(new Evento(i.getCreadoEn(),
                    "Incidencia · " + i.getTipo(), i.getRepartidorId(), i.getDescripcion(), i.getId()));
            lista(i.getHistorialCambios()).forEach(h -> eventos.add(new Evento(h.getFecha(),
                    "Incidencia · " + i.getTipo() + " · " + h.getEstado(), h.getResponsableId(), h.getMotivo(), i.getId())));
        });
        movimientos.forEach(m -> eventos.add(new Evento(m.getCreadoEn(), "Stock · " + m.getTipoMovimiento(),
                m.getResponsableId(), m.getCantidad() + " unidades · " + Objects.toString(m.getMotivo(), "Sin motivo registrado"), m.getId())));
        cobros(p).forEach(c -> eventos.add(new Evento(c.fecha(), "Efectivo esperado",
                c.repartidorId(), c.monto() == null ? "Importe por verificar" : "S/ " + c.monto(), c.referencia())));
        if (p.getMetodoPago() != MetodoPago.EFECTIVO && p.getEvidenciaSubidaEn() != null)
            eventos.add(new Evento(p.getEvidenciaSubidaEn(), "Evidencia de pago", p.getClienteId(),
                    p.getEvidenciaNombreArchivo(), p.getId()));
        return eventos.stream().sorted(Comparator.comparing(Evento::fecha,
                Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(Evento::tipo)).toList();
    }

    record Cobro(Date fecha, String repartidorId, String vehiculoId, BigDecimal monto, String referencia) {}

    // El cobro se infiere de entregas confirmadas: no existe una colección de pagos de pedido.
    static List<Cobro> cobros(PedidoDTO.Response p) {
        if (p.getMetodoPago() != MetodoPago.EFECTIVO) return List.of();
        if (p.getModalidadReparto() != ModalidadReparto.MULTIPLE)
            return p.getEstado() == EstadoPedido.ENTREGADO
                    ? List.of(new Cobro(p.getEntregadoEn(), p.getRepartidorId(), null, p.getTotal(), p.getId())) : List.of();

        var detalles = lista(p.getProductos()).stream().filter(d -> d.getProductoId() != null)
                .collect(Collectors.groupingBy(d -> d.getProductoId()));
        Map<String, Integer> acumulados = new HashMap<>();
        List<Cobro> resultado = new ArrayList<>();
        var confirmadas = lista(p.getEntregasParciales()).stream()
                .filter(e -> e.getEstado() == EstadoEntregaParcial.ENTREGADA)
                .sorted(Comparator.comparing(PedidoDTO.EntregaParcialResponse::getEntregadoEn,
                        Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(PedidoDTO.EntregaParcialResponse::getId)).toList();
        for (var e : confirmadas) {
            BigDecimal importe = BigDecimal.ZERO;
            boolean verificable = !lista(e.getProductos()).isEmpty();
            for (var linea : lista(e.getProductos())) {
                var opciones = detalles.getOrDefault(linea.getProductoId(), List.of());
                if (opciones.size() != 1 || linea.getCantidadEntregada() == null) { verificable = false; continue; }
                var d = opciones.getFirst();
                int anterior = acumulados.getOrDefault(linea.getProductoId(), 0);
                int cantidad = linea.getCantidadEntregada();
                if (d.getSubtotal() == null || d.getCantidad() == null || d.getCantidad() <= 0
                        || cantidad <= 0 || cantidad > d.getCantidad() - anterior
                        || linea.getCantidadAsignada() == null || cantidad > linea.getCantidadAsignada()) {
                    verificable = false;
                    continue;
                }
                var divisor = BigDecimal.valueOf(d.getCantidad());
                var hasta = d.getSubtotal().multiply(BigDecimal.valueOf(anterior + cantidad)).divide(divisor, 2, RoundingMode.HALF_UP);
                var antes = d.getSubtotal().multiply(BigDecimal.valueOf(anterior)).divide(divisor, 2, RoundingMode.HALF_UP);
                importe = importe.add(hasta.subtract(antes));
                acumulados.put(linea.getProductoId(), anterior + cantidad);
            }
            resultado.add(new Cobro(e.getEntregadoEn(), e.getRepartidorId(), e.getVehiculoId(),
                    verificable ? importe : null, e.getId()));
        }
        if (p.getEstado() == EstadoPedido.ENTREGADO && p.getTotal() != null && !resultado.isEmpty()
                && resultado.stream().allMatch(c -> c.monto() != null)) {
            BigDecimal diferencia = p.getTotal().subtract(resultado.stream().map(Cobro::monto).reduce(BigDecimal.ZERO, BigDecimal::add));
            // Replica el reporte: el importe no atribuible no se cobra a un repartidor arbitrario.
            if (diferencia.signum() < 0) return resultado.stream()
                    .map(c -> new Cobro(c.fecha(), c.repartidorId(), c.vehiculoId(), null, c.referencia())).toList();
        }
        return resultado;
    }

    public record LineaStock(String productoId, int inicial, int cargado, int entregado, int devuelto,
                             int otrosCambios, int esperado, Integer declarado, Integer diferencia) {}
    public record Turno(LocalDate fecha, String repartidorId, String vehiculoId, List<LineaStock> stock,
                        BigDecimal efectivoEsperado, int cobrosPorVerificar, BigDecimal efectivoDeclarado,
                        BigDecimal diferencia, String observacion, String revisadoPor, Date revisadoEn) {}
    public record Declaracion(BigDecimal efectivo, Map<String, Integer> stock, String observacion) {}

    public Mono<List<String>> vehiculosTurno(LocalDate fecha, String repartidorId) {
        var intervalo = (Predicate<Date>) date -> date != null && fecha.equals(date.toInstant().atZone(LIMA).toLocalDate());
        Mono<List<String>> movimientos = kardex.findByField("repartidorId", repartidorId)
                .filter(m -> intervalo.test(m.getCreadoEn()) && m.getVehiculoId() != null && !m.getVehiculoId().isBlank())
                .map(Kardex::getVehiculoId).distinct().collectList();
        Mono<List<String>> cierres = ReactiveFirebase.defer(() -> firestore.collection("cierresTurno")
                        .whereEqualTo("fecha", fecha.toString()).whereEqualTo("repartidorId", repartidorId).get())
                .flatMapMany(snapshot -> Flux.fromIterable(snapshot.getDocuments()))
                .map(doc -> doc.getString("vehiculoId")).filter(Objects::nonNull).distinct().collectList();
        Mono<List<String>> asignacionActual = fecha.equals(LocalDate.now(LIMA))
                ? repartidores.findById(repartidorId).map(r -> r.getVehiculoId() == null ? List.<String>of() : List.of(r.getVehiculoId()))
                    .defaultIfEmpty(List.of())
                : Mono.just(List.of());
        return Mono.zip(movimientos, cierres, asignacionActual).map(datos -> Stream.of(datos.getT1(), datos.getT2(), datos.getT3())
                .flatMap(Collection::stream).distinct().sorted().toList());
    }

    public Mono<Turno> turno(LocalDate fecha, String repartidorId, String vehiculoId, Declaracion declaracion) {
        var intervalo = (Predicate<Date>) date -> date != null && fecha.equals(date.toInstant().atZone(LIMA).toLocalDate());
        return Mono.zip(vehiculos.findById(vehiculoId).switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Vehículo", vehiculoId))),
                repartidores.findById(repartidorId).switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Repartidor", repartidorId))),
                kardex.findByField("ubicacionId", vehiculoId).filter(m -> "MOTO".equals(m.getUbicacionTipo())).collectList(),
                ventas.findByField("vehiculoId", vehiculoId).filter(v -> repartidorId.equals(v.getRepartidorId())
                        && "CONFIRMADA".equals(v.getEstado()) && v.getMetodoPago() == MetodoPago.EFECTIVO
                        && intervalo.test(v.getCreadoEn())).collectList())
                .flatMap(datos -> {
                    var movimientos = datos.getT3().stream().filter(m -> m.getCreadoEn() != null).toList();
                    var entregasTurno = movimientos.stream().filter(m -> intervalo.test(m.getCreadoEn())
                            && repartidorId.equals(m.getRepartidorId()) && m.getTipoMovimiento() == TipoMovimiento.SALIDA
                            && ("PEDIDO".equals(m.getReferenciaTipo()) || "ENTREGA_PARCIAL".equals(m.getReferenciaTipo())))
                            .filter(m -> m.getPedidoId() != null).toList();
                    if (!repartidorId.equals(datos.getT1().getRepartidorId()) && movimientos.stream()
                            .noneMatch(m -> intervalo.test(m.getCreadoEn()) && repartidorId.equals(m.getRepartidorId())))
                        return Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "No se encontró vínculo del repartidor con este vehículo en la fecha."));
                    var pedidosTurno = entregasTurno.stream().map(Kardex::getPedidoId).distinct().toList();
                    var refs = entregasTurno.stream().map(m -> m.getEntregaId() == null ? m.getPedidoId() : m.getEntregaId()).collect(Collectors.toSet());
                    return Flux.fromIterable(pedidosTurno)
                            .flatMap(id -> pedidosService.obtenerPorId(id, "", Rol.SUPERVISOR), 8)
                            .flatMapIterable(OperacionesService::cobros)
                            .filter(c -> repartidorId.equals(c.repartidorId()) && refs.contains(c.referencia()) && intervalo.test(c.fecha()))
                            .collectList().map(cobros -> {
                                BigDecimal efectivo = BigDecimal.ZERO;
                                int noVerificados = 0;
                                for (var c : cobros) {
                                    if (c.monto() == null) noVerificados++;
                                    else efectivo = efectivo.add(c.monto());
                                }
                                for (var v : datos.getT4()) {
                                    if (v.getTotal() == null) noVerificados++;
                                    else efectivo = efectivo.add(v.getTotal());
                                }
                                return new Turno(fecha, repartidorId, vehiculoId, stockTurno(fecha, movimientos, repartidorId, declaracion),
                                        efectivo, noVerificados, declaracion.efectivo(),
                                        declaracion.efectivo() == null ? null : declaracion.efectivo().subtract(efectivo),
                                        declaracion.observacion(), null, null);
                            });
                });
    }

    static List<LineaStock> stockTurno(LocalDate fecha, List<Kardex> movimientos, String repartidor, Declaracion d) {
        Map<String, List<Kardex>> porProducto = movimientos.stream().filter(m -> m.getProductoId() != null
                        && m.getCreadoEn() != null && !m.getCreadoEn().toInstant().atZone(LIMA).toLocalDate().isAfter(fecha))
                .collect(Collectors.groupingBy(Kardex::getProductoId, TreeMap::new, Collectors.toList()));
        return porProducto.entrySet().stream().map(entry -> {
            var antes = entry.getValue().stream().filter(m -> m.getCreadoEn().toInstant().atZone(LIMA).toLocalDate().isBefore(fecha))
                    .max(Comparator.comparing(Kardex::getCreadoEn).thenComparing(Kardex::getId));
            var hechos = entry.getValue().stream().filter(m -> fecha.equals(m.getCreadoEn().toInstant().atZone(LIMA).toLocalDate()))
                    .sorted(Comparator.comparing(Kardex::getCreadoEn).thenComparing(Kardex::getId)).toList();
            int inicial = antes.map(Kardex::getStockFisicoNuevo)
                    .orElseGet(() -> hechos.isEmpty() ? 0 : hechos.getFirst().getStockFisicoAnterior());
            int cargado = 0, entregado = 0, devuelto = 0, delta = 0;
            for (var m : hechos) {
                if (m.getTipoMovimiento() == TipoMovimiento.SALDO_INICIAL) continue;
                delta += m.getStockFisicoNuevo() - m.getStockFisicoAnterior();
                if (!repartidor.equals(m.getRepartidorId())) continue;
                if ("ALMACEN_PRINCIPAL".equals(m.getOrigenTipo()) && m.getTipoMovimiento() == TipoMovimiento.TRANSFERENCIA_ENTRADA) cargado += m.getCantidad();
                if ("ALMACEN_PRINCIPAL".equals(m.getDestinoTipo()) && m.getTipoMovimiento() == TipoMovimiento.TRANSFERENCIA_SALIDA) devuelto += m.getCantidad();
                if (m.getTipoMovimiento() == TipoMovimiento.SALIDA
                        && ("PEDIDO".equals(m.getReferenciaTipo()) || "ENTREGA_PARCIAL".equals(m.getReferenciaTipo()))) entregado += m.getCantidad();
            }
            int esperado = inicial + delta;
            Integer declarado = d.stock() == null ? null : d.stock().get(entry.getKey());
            return new LineaStock(entry.getKey(), inicial, cargado, entregado, devuelto, delta - cargado + entregado + devuelto,
                    esperado, declarado, declarado == null ? null : declarado - esperado);
        }).toList();
    }

    private com.google.cloud.firestore.DocumentReference cierreRef(LocalDate fecha, String repartidor, String vehiculo) {
        String clave = fecha + "|" + repartidor + "|" + vehiculo;
        return firestore.collection("cierresTurno").document(UUID.nameUUIDFromBytes(clave.getBytes(StandardCharsets.UTF_8)).toString());
    }

    public Mono<Turno> leerTurno(LocalDate fecha, String repartidor, String vehiculo) {
        return ReactiveFirebase.defer(() -> cierreRef(fecha, repartidor, vehiculo).get())
                .flatMap(doc -> doc.exists() ? Mono.just(desdeDocumento(doc))
                        : turno(fecha, repartidor, vehiculo, new Declaracion(null, null, null)));
    }

    public Mono<Turno> cerrar(LocalDate fecha, String repartidor, String vehiculo, Declaracion datos, String uid) {
        if (fecha.isAfter(LocalDate.now(LIMA)) || datos.efectivo() == null || datos.efectivo().signum() < 0
                || datos.efectivo().scale() > 2 || datos.observacion() == null || datos.observacion().isBlank()
                || datos.stock() == null || datos.stock().values().stream().anyMatch(n -> n == null || n < 0))
            return Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Indica efectivo con dos decimales, stock no negativo y una observación."));
        var ref = cierreRef(fecha, repartidor, vehiculo);
        return ReactiveFirebase.defer(ref::get).flatMap(existente -> {
            if (existente.exists()) return Mono.just(validarRepeticion(desdeDocumento(existente), datos));
            return turno(fecha, repartidor, vehiculo, datos).flatMap(t -> {
                var productos = t.stock().stream().map(LineaStock::productoId).collect(Collectors.toSet());
                if (!productos.containsAll(datos.stock().keySet())) return Mono.error(new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY, "El stock declarado incluye productos sin movimientos verificables en este vehículo."));
                return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
                var actual = tx.get(ref).get();
                if (actual.exists()) return validarRepeticion(desdeDocumento(actual), datos);
                Date ahora = new Date();
                List<Map<String, Object>> stock = t.stock().stream().map(l -> {
                    Map<String, Object> campos = new HashMap<>();
                    campos.put("productoId", l.productoId()); campos.put("inicial", l.inicial());
                    campos.put("cargado", l.cargado()); campos.put("entregado", l.entregado());
                    campos.put("devuelto", l.devuelto()); campos.put("otrosCambios", l.otrosCambios());
                    campos.put("esperado", l.esperado()); campos.put("declarado", l.declarado());
                    return campos;
                }).toList();
                tx.create(ref, Map.of("fecha", fecha.toString(), "repartidorId", repartidor, "vehiculoId", vehiculo,
                        "stock", stock, "efectivoEsperado", t.efectivoEsperado().toPlainString(),
                        "cobrosPorVerificar", t.cobrosPorVerificar(), "efectivoDeclarado", datos.efectivo().toPlainString(),
                        "observacion", datos.observacion().trim(), "revisadoPor", uid, "revisadoEn", ahora));
                return new Turno(fecha, repartidor, vehiculo, t.stock(), t.efectivoEsperado(), t.cobrosPorVerificar(),
                        datos.efectivo(), t.diferencia(), datos.observacion().trim(), uid, ahora);
                }));
            });
        });
    }

    static Turno validarRepeticion(Turno guardado, Declaracion datos) {
        var stock = guardado.stock().stream().filter(l -> l.declarado() != null)
                .collect(Collectors.toMap(LineaStock::productoId, LineaStock::declarado));
        if (guardado.efectivoDeclarado().compareTo(datos.efectivo()) != 0
                || !guardado.observacion().equals(datos.observacion().trim()) || !stock.equals(datos.stock()))
            throw new ApiException(HttpStatus.CONFLICT, "El turno ya fue conciliado con otra declaración.");
        return guardado;
    }

    @SuppressWarnings("unchecked")
    private Turno desdeDocumento(com.google.cloud.firestore.DocumentSnapshot doc) {
        var lineas = ((List<Map<String, Object>>) doc.get("stock")).stream().map(m -> {
            int esperado = entero(m, "esperado");
            Integer declarado = m.get("declarado") == null ? null : entero(m, "declarado");
            return new LineaStock((String) m.get("productoId"), entero(m, "inicial"), entero(m, "cargado"),
                    entero(m, "entregado"), entero(m, "devuelto"), entero(m, "otrosCambios"), esperado,
                    declarado, declarado == null ? null : declarado - esperado);
        }).toList();
        var esperado = new BigDecimal(doc.getString("efectivoEsperado"));
        var declarado = new BigDecimal(doc.getString("efectivoDeclarado"));
        return new Turno(LocalDate.parse(doc.getString("fecha")), doc.getString("repartidorId"), doc.getString("vehiculoId"),
                lineas, esperado, doc.getLong("cobrosPorVerificar").intValue(), declarado, declarado.subtract(esperado),
                doc.getString("observacion"), doc.getString("revisadoPor"), doc.getDate("revisadoEn"));
    }

    private static int entero(Map<String, Object> m, String campo) { return ((Number) m.get(campo)).intValue(); }
    static <T> List<T> lista(List<T> lista) { return lista == null ? List.of() : lista; }

    public record ComparacionEta(String zona, String horaPedido, long entregas, double estimado, double real, double diferencia) {}
    private record Muestra(String zona, String horaPedido, double estimado, double real) {}

    public Mono<List<ComparacionEta>> calidad(LocalDate desde, LocalDate hasta) {
        return Mono.zip(pedidos.findAll().collectMap(Pedido::getId), entregas.findAll().collectList(),
                zonas.findByField("activa", true).collectList()).map(datos -> {
            List<Muestra> muestras = new ArrayList<>();
            datos.getT1().values().stream().filter(p -> p.getModalidadReparto() != ModalidadReparto.MULTIPLE && p.getEstado() == EstadoPedido.ENTREGADO)
                    .forEach(p -> muestrear(muestras, p, p.getCreadoEn(), p.getAsignadoEn(), p.getEntregadoEn(), p.getEtaRutaMinutos(), desde, hasta, datos.getT3()));
            datos.getT2().stream().filter(e -> e.getEstado() == EstadoEntregaParcial.ENTREGADA)
                    .forEach(e -> muestrear(muestras, datos.getT1().get(e.getPedidoId()),
                            datos.getT1().get(e.getPedidoId()) == null ? null : datos.getT1().get(e.getPedidoId()).getCreadoEn(), e.getAsignadoEn(),
                            e.getEntregadoEn(), e.getTiempoEstimadoMinutos(), desde, hasta, datos.getT3()));
            return muestras.stream().map(m -> new ComparacionEta(m.zona(), m.horaPedido(), 1,
                            m.estimado(), m.real(), m.real() - m.estimado()))
                    .toList();
        });
    }

    private static void muestrear(List<Muestra> out, Pedido p, Date creadoEn, Date inicio, Date fin,
                                  Number eta, LocalDate desde, LocalDate hasta, List<Zona> zonas) {
        if (p == null || inicio == null || fin == null || eta == null || eta.doubleValue() <= 0 || fin.before(inicio)) return;
        // Keep the report's date range tied to the delivery attempt (as before); only
        // the displayed clock is the order creation time.
        var fechaFiltro = inicio.toInstant().atZone(LIMA);
        if (fechaFiltro.toLocalDate().isBefore(desde) || fechaFiltro.toLocalDate().isAfter(hasta)) return;
        String horaPedido = creadoEn == null ? "No disponible"
                : java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").format(creadoEn.toInstant().atZone(LIMA));
        String zona = zonaVerificada(p, zonas);
        out.add(new Muestra(zona, horaPedido, eta.doubleValue(), (fin.getTime() - inicio.getTime()) / 60000.0));
    }

    static String zonaVerificada(Pedido pedido, List<Zona> zonas) {
        String distritoPedido = pedido.getDistritoEntrega();
        Set<String> partes = distritoPedido != null && !distritoPedido.isBlank()
                ? Set.of(distritoPedido.trim().toLowerCase(Locale.ROOT))
                : Arrays.stream(Objects.toString(pedido.getDireccionEntrega(), "").split("[,;]"))
                .map(String::trim).map(s -> s.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        var coincidencias = zonas.stream().filter(z -> z.getDistrito() != null
                && partes.contains(z.getDistrito().trim().toLowerCase(Locale.ROOT))).toList();
        return coincidencias.size() == 1 ? coincidencias.getFirst().getNombre() : "Zona no identificada";
    }
}
