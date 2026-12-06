package com.example.backend.service;

import com.example.backend.dto.ReporteDTO;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.model.DetallePedido;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.HistorialEstado;
import com.example.backend.model.Incidencia;
import com.example.backend.model.Pedido;
import com.example.backend.repository.DetallePedidoRepository;
import com.example.backend.repository.IncidenciaRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.ProductoRepository;
import com.example.backend.repository.VentaLibreRepository;
import com.example.backend.model.VentaLibre;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.ModalidadReparto;
import com.example.backend.repository.EntregaParcialRepository;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Reportes e indicadores (HU-044 a HU-047). Trabaja sobre datos existentes de
 * Firestore, en memoria (adecuado para el volumen de un proyecto de tesis).
 * El umbral de "demora" sale de la configuración de la empresa.
 */
@Service
public class ReporteService {

    private static final TimeZone LIMA = TimeZone.getTimeZone("America/Lima");

    private final PedidoRepository pedidoRepository;
    private final DetallePedidoRepository detallePedidoRepository;
    private final ProductoRepository productoRepository;
    private final IncidenciaRepository incidenciaRepository;
    private final ConfiguracionService configuracionService;
    private final VentaLibreRepository ventaLibreRepository;

    @Autowired(required = false)
    private EntregaParcialRepository entregaParcialRepository;

    public ReporteService(PedidoRepository pedidoRepository, DetallePedidoRepository detallePedidoRepository,
                           ProductoRepository productoRepository, IncidenciaRepository incidenciaRepository,
                           ConfiguracionService configuracionService, VentaLibreRepository ventaLibreRepository) {
        this.pedidoRepository = pedidoRepository;
        this.detallePedidoRepository = detallePedidoRepository;
        this.productoRepository = productoRepository;
        this.incidenciaRepository = incidenciaRepository;
        this.configuracionService = configuracionService;
        this.ventaLibreRepository = ventaLibreRepository;
    }

    /** Ingresos brutos por fecha de entrega/venta, separados por repartidor. */
    public Mono<List<ReporteDTO.IngresoDiarioRepartidorDTO>> ingresosDiariosPorRepartidor() {
        Flux<EntregaParcial> entregasFlux = entregaParcialRepository == null
                ? Flux.empty() : entregaParcialRepository.findAll();
        if (entregasFlux == null) entregasFlux = Flux.empty();
        Flux<DetallePedido> detalleFlux = detallePedidoRepository.findAll();
        if (detalleFlux == null) detalleFlux = Flux.empty();
        return Mono.zip(pedidoRepository.findAll().collectList(), ventaLibreRepository.findAll().collectList(),
                entregasFlux.collectList(), detalleFlux.collectList())
                .map(datos -> {
                    SimpleDateFormat formato = new SimpleDateFormat("yyyy-MM-dd");
                    formato.setTimeZone(LIMA);
                    Map<String, AcumuladoIngreso> acumulados = new TreeMap<>();
                    for (Pedido pedido : datos.getT1()) {
                        if (pedido.getEstado() != EstadoPedido.ENTREGADO || pedido.getEntregadoEn() == null
                                || pedido.getModalidadReparto() == ModalidadReparto.MULTIPLE) continue;
                        String fecha = formato.format(pedido.getEntregadoEn());
                        String responsable = pedido.getRepartidorId() == null || pedido.getRepartidorId().isBlank()
                                ? "SIN_DESGLOSE" : pedido.getRepartidorId();
                        AcumuladoIngreso fila = acumulados.computeIfAbsent(fecha + "|" + responsable,
                                clave -> new AcumuladoIngreso(fecha, responsable));
                        fila.pedidosEntregados++;
                        BigDecimal monto = pedido.getTotal() == null ? BigDecimal.ZERO : pedido.getTotal();
                        fila.ingresosPedidos = fila.ingresosPedidos.add(monto);
                        fila.registrarCobro(pedido.getMetodoPago(), monto);
                    }
                    Map<String, List<DetallePedido>> detalles = datos.getT4().stream()
                            .collect(Collectors.groupingBy(DetallePedido::getPedidoId));
                    Map<String, List<EntregaParcial>> entregasPorPedido = datos.getT3().stream()
                            .filter(entrega -> entrega.getEstado() == EstadoEntregaParcial.ENTREGADA && entrega.getEntregadoEn() != null)
                            .collect(Collectors.groupingBy(EntregaParcial::getPedidoId));
                    for (Pedido pedido : datos.getT1()) {
                        if (pedido.getModalidadReparto() != ModalidadReparto.MULTIPLE) continue;
                        List<EntregaParcial> partes = entregasPorPedido.getOrDefault(pedido.getId(), List.of());
                        Map<String, DetallePedido> detallesProducto = new java.util.HashMap<>();
                        java.util.Set<String> productosAmbiguos = new java.util.HashSet<>();
                        for (DetallePedido detalle : detalles.getOrDefault(pedido.getId(), List.of())) {
                            if (detalle.getProductoId() != null && detalle.getCantidad() > 0 && detalle.getSubtotal() != null) {
                                // Duplicate product lines are ambiguous unless the historical detail is unique.
                                if (!productosAmbiguos.contains(detalle.getProductoId())
                                        && detallesProducto.putIfAbsent(detalle.getProductoId(), detalle) != null) {
                                    detallesProducto.remove(detalle.getProductoId());
                                    productosAmbiguos.add(detalle.getProductoId());
                                }
                            }
                        }
                        Map<String, Integer> cantidadesAcumuladas = new java.util.HashMap<>();
                        Map<String, BigDecimal> montosAcumulados = new java.util.HashMap<>();
                        List<IngresoParcial> ingresosPartes = new ArrayList<>();
                        for (EntregaParcial entrega : partes.stream()
                                .sorted(Comparator.comparing(EntregaParcial::getEntregadoEn)).toList()) {
                            String responsable = entrega.getRepartidorId() == null || entrega.getRepartidorId().isBlank()
                                    ? "SIN_DESGLOSE" : entrega.getRepartidorId();
                            AcumuladoIngreso ingresoEntrega = agregarEntregaParcial(
                                    acumulados, formato.format(entrega.getEntregadoEn()), responsable);
                            ingresoEntrega.registrarCobro(pedido.getMetodoPago(), BigDecimal.ZERO);
                            if (entrega.getProductos() == null || entrega.getProductos().isEmpty()) {
                                continue;
                            }
                            BigDecimal monto = BigDecimal.ZERO;
                            boolean lineaVerificable = false;
                            for (var linea : entrega.getProductos()) {
                                DetallePedido detalle = detallesProducto.get(linea.getProductoId());
                                if (detalle == null || linea.getCantidadEntregada() <= 0
                                        || linea.getCantidadEntregada() > linea.getCantidadAsignada()) {
                                    continue;
                                }
                                int acumulada = cantidadesAcumuladas.getOrDefault(linea.getProductoId(), 0)
                                        + linea.getCantidadEntregada();
                                if (acumulada > detalle.getCantidad()) {
                                    continue;
                                }
                                cantidadesAcumuladas.put(linea.getProductoId(), acumulada);
                                BigDecimal hastaAhora = detalle.getSubtotal().multiply(BigDecimal.valueOf(acumulada))
                                        .divide(BigDecimal.valueOf(detalle.getCantidad()), 2, java.math.RoundingMode.HALF_UP);
                                BigDecimal antes = montosAcumulados.getOrDefault(linea.getProductoId(), BigDecimal.ZERO);
                                monto = monto.add(hastaAhora.subtract(antes));
                                montosAcumulados.put(linea.getProductoId(), hastaAhora);
                                lineaVerificable = true;
                            }
                            if (lineaVerificable && entrega.getEntregadoEn() != null) {
                                ingresosPartes.add(new IngresoParcial(formato.format(entrega.getEntregadoEn()), responsable,
                                        monto, pedido.getMetodoPago()));
                            }
                        }

                        boolean pedidoCerrado = pedido.getEstado() == EstadoPedido.ENTREGADO;
                        BigDecimal atribuible = ingresosPartes.stream().map(IngresoParcial::monto)
                                .reduce(BigDecimal.ZERO, BigDecimal::add);
                        // A closed order has an authoritative total. If attribution exceeds that total,
                        // keep the historic amount intact under Sin desglose rather than double count.
                        boolean conflictoTotal = pedidoCerrado && pedido.getTotal() != null
                                && atribuible.compareTo(pedido.getTotal()) > 0;
                        if (conflictoTotal) ingresosPartes.clear();
                        for (IngresoParcial ingreso : ingresosPartes) {
                            AcumuladoIngreso fila = agregarMontoParcial(acumulados, ingreso.fecha(), ingreso.repartidorId(), ingreso.monto());
                            fila.agregarImporteMetodo(ingreso.metodoPago(), ingreso.monto());
                        }
                        if (pedidoCerrado) {
                            String fechaCierre = fechaCierre(pedido, partes, formato);
                            if (fechaCierre != null) agregarIngreso(acumulados, fechaCierre, "SIN_DESGLOSE", BigDecimal.ZERO, 1);
                            if (ingresosPartes.isEmpty()) {
                                if (pedido.getTotal() != null) {
                                    if (fechaCierre != null) {
                                        AcumuladoIngreso fila = agregarIngreso(acumulados, fechaCierre, "SIN_DESGLOSE", pedido.getTotal(), 0);
                                        if (partes.isEmpty()) fila.registrarCobro(pedido.getMetodoPago(), pedido.getTotal());
                                        else fila.agregarImporteMetodo(pedido.getMetodoPago(), pedido.getTotal());
                                    }
                                }
                            } else {
                                BigDecimal restante = pedido.getTotal() == null ? BigDecimal.ZERO
                                        : pedido.getTotal().subtract(atribuible).max(BigDecimal.ZERO);
                                if (restante.signum() > 0) {
                                    if (fechaCierre != null) {
                                        AcumuladoIngreso fila = agregarIngreso(acumulados, fechaCierre, "SIN_DESGLOSE", restante, 0);
                                        fila.agregarImporteMetodo(pedido.getMetodoPago(), restante);
                                    }
                                }
                            }
                        }
                    }
                    for (VentaLibre venta : datos.getT2()) {
                        if (!"CONFIRMADA".equalsIgnoreCase(venta.getEstado()) || venta.getCreadoEn() == null) continue;
                        String fecha = formato.format(venta.getCreadoEn());
                        String responsable = venta.getRepartidorId() == null || venta.getRepartidorId().isBlank()
                                ? "SIN_DESGLOSE" : venta.getRepartidorId();
                        AcumuladoIngreso fila = acumulados.computeIfAbsent(fecha + "|" + responsable,
                                clave -> new AcumuladoIngreso(fecha, responsable));
                        fila.ventasLibres++;
                        BigDecimal monto = venta.getTotal() == null ? BigDecimal.ZERO : venta.getTotal();
                        fila.ingresosVentasLibres = fila.ingresosVentasLibres.add(monto);
                        fila.registrarCobro(venta.getMetodoPago(), monto);
                    }
                    return acumulados.values().stream().map(AcumuladoIngreso::toDto)
                            .sorted(Comparator.comparing(ReporteDTO.IngresoDiarioRepartidorDTO::getFecha).reversed()
                                    .thenComparing(ReporteDTO.IngresoDiarioRepartidorDTO::getRepartidorId))
                            .toList();
                });
    }

    private static AcumuladoIngreso agregarIngreso(Map<String, AcumuladoIngreso> acumulados, String fecha, String responsable,
                                       BigDecimal monto, long cantidad) {
        AcumuladoIngreso fila = acumulados.computeIfAbsent(fecha + "|" + responsable,
                clave -> new AcumuladoIngreso(fecha, responsable));
        fila.pedidosEntregados += cantidad;
        if (monto != null) fila.ingresosPedidos = fila.ingresosPedidos.add(monto);
        return fila;
    }

    private static AcumuladoIngreso agregarMontoParcial(Map<String, AcumuladoIngreso> acumulados, String fecha,
                                            String responsable, BigDecimal monto) {
        AcumuladoIngreso fila = acumulados.computeIfAbsent(fecha + "|" + responsable,
                clave -> new AcumuladoIngreso(fecha, responsable));
        fila.ingresosPedidos = fila.ingresosPedidos.add(monto);
        return fila;
    }

    private static AcumuladoIngreso agregarEntregaParcial(Map<String, AcumuladoIngreso> acumulados, String fecha, String responsable) {
        AcumuladoIngreso fila = acumulados.computeIfAbsent(fecha + "|" + responsable,
                clave -> new AcumuladoIngreso(fecha, responsable));
        fila.entregasParciales++;
        return fila;
    }

    private static String fechaCierre(Pedido pedido, List<EntregaParcial> partes, SimpleDateFormat formato) {
        if (pedido.getEntregadoEn() != null) return formato.format(pedido.getEntregadoEn());
        Date ultimaEntrega = partes.stream().map(EntregaParcial::getEntregadoEn).filter(java.util.Objects::nonNull)
                .max(Date::compareTo).orElse(pedido.getCreadoEn());
        return ultimaEntrega == null ? null : formato.format(ultimaEntrega);
    }

    private record IngresoParcial(String fecha, String repartidorId, BigDecimal monto, com.example.backend.model.MetodoPago metodoPago) { }

    private static final class AcumuladoIngreso {
        private final String fecha;
        private final String repartidorId;
        private long pedidosEntregados;
        private BigDecimal ingresosPedidos = BigDecimal.ZERO;
        private long ventasLibres;
        private BigDecimal ingresosVentasLibres = BigDecimal.ZERO;
        private long entregasParciales;
        private long cobrosEfectivo, cobrosYape, cobrosPlin, cobrosOtros;
        private BigDecimal ingresosEfectivo = BigDecimal.ZERO, ingresosYape = BigDecimal.ZERO,
                ingresosPlin = BigDecimal.ZERO, ingresosOtros = BigDecimal.ZERO;
        private AcumuladoIngreso(String fecha, String repartidorId) { this.fecha = fecha; this.repartidorId = repartidorId; }
        private void registrarCobro(com.example.backend.model.MetodoPago metodo, BigDecimal monto) {
            switch (metodo == null ? "OTROS" : metodo.name()) {
                case "EFECTIVO" -> cobrosEfectivo++;
                case "YAPE" -> cobrosYape++;
                case "PLIN" -> cobrosPlin++;
                default -> cobrosOtros++;
            }
            agregarImporteMetodo(metodo, monto);
        }
        private void agregarImporteMetodo(com.example.backend.model.MetodoPago metodo, BigDecimal monto) {
            BigDecimal valor = monto == null ? BigDecimal.ZERO : monto;
            switch (metodo == null ? "OTROS" : metodo.name()) {
                case "EFECTIVO" -> ingresosEfectivo = ingresosEfectivo.add(valor);
                case "YAPE" -> ingresosYape = ingresosYape.add(valor);
                case "PLIN" -> ingresosPlin = ingresosPlin.add(valor);
                default -> ingresosOtros = ingresosOtros.add(valor);
            }
        }
        private ReporteDTO.IngresoDiarioRepartidorDTO toDto() {
            return new ReporteDTO.IngresoDiarioRepartidorDTO(fecha, repartidorId, pedidosEntregados,
                    ingresosPedidos, ventasLibres, ingresosVentasLibres, ingresosPedidos.add(ingresosVentasLibres), entregasParciales,
                    cobrosEfectivo, ingresosEfectivo, cobrosYape, ingresosYape, cobrosPlin, ingresosPlin,
                    cobrosOtros, ingresosOtros);
        }
    }

    private Mono<Long> umbralDemora() {
        return configuracionService.obtener().map(c -> c.getUmbralRetrasoMinutos().longValue());
    }

    public Mono<ReporteDTO.DashboardResponse> generarDashboard() {
        return Mono.zip(pedidoRepository.findAll().collectList(), umbralDemora()).map(t -> {
            List<Pedido> pedidos = t.getT1();
            long umbral = t.getT2();

            List<Pedido> entregados = pedidos.stream()
                    .filter(p -> p.getEstado() == EstadoPedido.ENTREGADO && p.getEntregadoEn() != null)
                    .toList();

            long conDemora = entregados.stream()
                    .filter(p -> minutosTotalesPedido(p).stream().anyMatch(minutos -> minutos > umbral))
                    .count();
            double tiempoPromedio = promedioRuta(entregados);
            BigDecimal ingresos = entregados.stream()
                    .map(Pedido::getTotal)
                    .filter(x -> x != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            return new ReporteDTO.DashboardResponse(
                    pedidos.size(), entregados.size(), tiempoPromedio, conDemora, ingresos, agruparPorDia(pedidos, umbral));
        });
    }

    public Mono<List<ReporteDTO.VentaPorDiaDTO>> ventasPorDia() {
        return Mono.zip(pedidoRepository.findAll().collectList(), umbralDemora())
                .map(t -> agruparPorDia(t.getT1(), t.getT2()));
    }

    private List<ReporteDTO.VentaPorDiaDTO> agruparPorDia(List<Pedido> pedidos, long umbral) {
        SimpleDateFormat formato = new SimpleDateFormat("yyyy-MM-dd");
        formato.setTimeZone(LIMA);
        Map<String, List<Pedido>> porDia = new TreeMap<>();
        for (Pedido pedido : pedidos) {
            if (pedido.getCreadoEn() == null) {
                continue;
            }
            porDia.computeIfAbsent(formato.format(pedido.getCreadoEn()), k -> new ArrayList<>()).add(pedido);
        }

        return porDia.entrySet().stream().map(entry -> {
            List<Pedido> delDia = entry.getValue();
            List<Pedido> entregadosDia = delDia.stream().filter(p -> p.getEstado() == EstadoPedido.ENTREGADO).toList();
            long conDemora = entregadosDia.stream()
                    .filter(p -> minutosTotalesPedido(p).stream().anyMatch(minutos -> minutos > umbral))
                    .count();
            BigDecimal ingresos = entregadosDia.stream()
                    .map(Pedido::getTotal)
                    .filter(x -> x != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return new ReporteDTO.VentaPorDiaDTO(entry.getKey(), delDia.size(), entregadosDia.size(), conDemora, ingresos);
        }).toList();
    }

    private OptionalLong minutosTotalesPedido(Pedido pedido) {
        if (pedido.getCreadoEn() == null || pedido.getEntregadoEn() == null) {
            return OptionalLong.empty();
        }
        long minutos = Duration.between(
                pedido.getCreadoEn().toInstant(),
                pedido.getEntregadoEn().toInstant()).toMinutes();
        return minutos >= 0 ? OptionalLong.of(minutos) : OptionalLong.empty();
    }

    private double promedioRuta(List<Pedido> entregados) {
        return entregados.stream()
                .map(this::minutosDeRuta)
                .filter(OptionalLong::isPresent)
                .mapToLong(OptionalLong::getAsLong)
                .average()
                .orElse(0);
    }

    private OptionalLong minutosDeRuta(Pedido pedido) {
        Date destino = pedido.getLlegadaEn() != null
                ? pedido.getLlegadaEn()
                : pedido.getEntregadoEn();
        if (destino == null || pedido.getHistorialEstados() == null) {
            return OptionalLong.empty();
        }

        Date salida = pedido.getHistorialEstados().stream()
                .filter(historial -> historial.getEstado() == EstadoPedido.EN_CAMINO)
                .map(HistorialEstado::getFecha)
                .filter(fecha -> fecha != null && !fecha.after(destino))
                .max(Comparator.naturalOrder())
                .orElse(null);
        if (salida == null) {
            return OptionalLong.empty();
        }

        long minutos = Duration.between(salida.toInstant(), destino.toInstant()).toMinutes();
        return minutos >= 0 ? OptionalLong.of(minutos) : OptionalLong.empty();
    }

    /** HU-046: productividad por repartidor. */
    public Mono<List<ReporteDTO.ProductividadDTO>> productividad() {
        return Mono.zip(pedidoRepository.findAll().collectList(), incidenciaRepository.findAll().collectList())
                .map(t -> {
                    Map<String, Long> incidenciasPorRepartidor = t.getT2().stream()
                            .filter(i -> i.getRepartidorId() != null)
                            .collect(Collectors.groupingBy(Incidencia::getRepartidorId, Collectors.counting()));

                    Map<String, List<Pedido>> porRepartidor = t.getT1().stream()
                            .filter(p -> p.getRepartidorId() != null && !p.getRepartidorId().isBlank())
                            .collect(Collectors.groupingBy(Pedido::getRepartidorId));

                    return porRepartidor.entrySet().stream().map(e -> {
                        List<Pedido> lista = e.getValue();
                        List<Pedido> entregados = lista.stream()
                                .filter(p -> p.getEstado() == EstadoPedido.ENTREGADO && p.getEntregadoEn() != null)
                                .toList();
                        long fallidas = lista.stream().filter(p -> p.getEstado() == EstadoPedido.ENTREGA_FALLIDA).count();
                        double promedio = promedioRuta(entregados);
                        return new ReporteDTO.ProductividadDTO(e.getKey(), lista.size(), entregados.size(), fallidas,
                                promedio, incidenciasPorRepartidor.getOrDefault(e.getKey(), 0L));
                    }).sorted(Comparator.comparingLong(ReporteDTO.ProductividadDTO::getPedidosEntregados).reversed()).toList();
                });
    }

    /** Top N productos más vendidos, por cantidad total en líneas de pedido. */
    public Mono<List<ReporteDTO.ProductoMasVendidoDTO>> productosMasVendidos(int top) {
        if (top < 1 || top > 100) {
            return Mono.error(new OperacionInvalidaException("El parámetro top debe estar entre 1 y 100"));
        }
        return pedidoRepository.findAll()
                .filter(pedido -> pedido.getEstado() == EstadoPedido.ENTREGADO)
                .map(Pedido::getId)
                .collect(Collectors.toSet())
                .flatMapMany(pedidosEntregados -> detallePedidoRepository.findAll()
                        .filter(detalle -> pedidosEntregados.contains(detalle.getPedidoId())))
                .collectList()
                .flatMap(detalles -> {
                    Map<String, List<DetallePedido>> porProducto = detalles.stream()
                            .collect(Collectors.groupingBy(DetallePedido::getProductoId));

                    return Flux.fromIterable(porProducto.entrySet())
                            .flatMap(entry -> productoRepository.findById(entry.getKey())
                                    .map(producto -> {
                                        int cantidad = entry.getValue().stream().mapToInt(DetallePedido::getCantidad).sum();
                                        BigDecimal ingreso = entry.getValue().stream()
                                                .map(DetallePedido::getSubtotal)
                                                .filter(s -> s != null)
                                                .reduce(BigDecimal.ZERO, BigDecimal::add);
                                        return new ReporteDTO.ProductoMasVendidoDTO(
                                                producto.getId(), producto.getNombre(), cantidad, ingreso);
                                    }))
                            .collectList()
                            .map(lista -> lista.stream()
                                    .sorted(Comparator.comparingInt(ReporteDTO.ProductoMasVendidoDTO::getCantidadVendida).reversed())
                                    .limit(top)
                                    .toList());
                });
    }

    /** HU-044 / HU-047: listado de pedidos en CSV. */
    public Mono<String> pedidosCsv() {
        SimpleDateFormat formato = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        formato.setTimeZone(LIMA);
        return pedidoRepository.findAll().collectList().map(pedidos -> {
            StringBuilder csv = new StringBuilder("Id,Fecha,Estado,ClienteId,RepartidorId,MetodoPago,Total,TiempoRutaMin\n");
            pedidos.stream()
                    .sorted(Comparator.comparing(Pedido::getCreadoEn, Comparator.nullsLast(Comparator.reverseOrder())))
                    .forEach(p -> {
                        OptionalLong tiempoRuta = p.getEstado() == EstadoPedido.ENTREGADO
                                ? minutosDeRuta(p)
                                : OptionalLong.empty();
                        csv.append(p.getId()).append(',')
                            .append(p.getCreadoEn() != null ? formato.format(p.getCreadoEn()) : "").append(',')
                            .append(p.getEstado()).append(',')
                            .append(p.getClienteId() != null ? p.getClienteId() : "").append(',')
                            .append(p.getRepartidorId() != null ? p.getRepartidorId() : "").append(',')
                            .append(p.getMetodoPago() != null ? p.getMetodoPago() : "").append(',')
                            .append(p.getTotal() != null ? p.getTotal() : "").append(',')
                            .append(tiempoRuta.isPresent() ? tiempoRuta.getAsLong() : "")
                            .append('\n');
                    });
            return csv.toString();
        });
    }
}
