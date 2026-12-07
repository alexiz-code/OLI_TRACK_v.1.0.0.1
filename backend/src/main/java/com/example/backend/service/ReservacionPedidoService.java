package com.example.backend.service;

import com.example.backend.dto.ReservacionPedidoDTO;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.exception.AsignacionPendienteException;
import com.example.backend.model.ConfiguracionEmpresa;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.MetodoPago;
import com.example.backend.model.Producto;
import com.example.backend.model.ReservacionPedido;
import com.example.backend.repository.ClienteRepository;
import com.example.backend.repository.InventarioRepository;
import com.example.backend.repository.ProductoRepository;
import com.example.backend.repository.ReservacionPedidoRepository;
import com.example.backend.util.Colecciones;
import com.example.backend.util.ReactiveFirebase;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.QuerySnapshot;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.Instant;
import java.util.Date;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ReservacionPedidoService {
    private static final ZoneId ZONA = ZoneId.of("America/Lima");
    private final Firestore firestore;
    private final ReservacionPedidoRepository repository;
    private final ClienteRepository clientes;
    private final ProductoRepository productos;
    private final InventarioRepository inventarios;
    private final ConfiguracionService configuracion;
    private final PedidoService pedidos;
    private final java.time.Clock clock;
    @org.springframework.beans.factory.annotation.Value("${app.reservaciones.margen-preparacion-minutos:60}")
    private long margenPreparacionMinutos;
    @org.springframework.beans.factory.annotation.Value("${app.reservaciones.lease-ms:120000}")
    private long leaseActivacionMs;

    public ReservacionPedidoService(Firestore firestore, ReservacionPedidoRepository repository,
            ClienteRepository clientes, ProductoRepository productos, InventarioRepository inventarios,
            ConfiguracionService configuracion, PedidoService pedidos, java.time.Clock clock) {
        this.firestore = firestore; this.repository = repository; this.clientes = clientes;
        this.productos = productos; this.inventarios = inventarios; this.configuracion = configuracion;
        this.pedidos = pedidos; this.clock = clock;
    }

    public Mono<ReservacionPedidoDTO.Response> crear(String clienteId, String uid, ReservacionPedidoDTO.Request request) {
        String id = idempotencyId(clienteId, request.getIdempotencyKey());
        return repository.findById(id).map(this::aDto).switchIfEmpty(Mono.defer(() -> {
            Map<String, Integer> demanda = new LinkedHashMap<>();
            for (var linea : request.getProductos()) {
                if (linea.getCantidad() == null || linea.getCantidad() <= 0)
                    return Mono.error(new OperacionInvalidaException("La cantidad debe ser un entero mayor que cero."));
                demanda.merge(linea.getProductoId(), linea.getCantidad(), Math::addExact);
            }
            List<ReservacionPedidoDTO.LineaRequest> lineasUnicas = demanda.entrySet().stream().map(e -> {
                var linea = new ReservacionPedidoDTO.LineaRequest(); linea.setProductoId(e.getKey()); linea.setCantidad(e.getValue()); return linea;
            }).toList();
            return clientes.findById(clienteId).switchIfEmpty(Mono.error(new OperacionInvalidaException("No se encontró el cliente.")))
                    .flatMap(cliente -> configuracion.obtener().flatMap(cfg -> validarFechaHora(request, cfg)
                            .then(validarMetodoPago(request, cfg))
                            .then(Flux.fromIterable(lineasUnicas).concatMap(this::resolverLinea)
                                    .collectList().flatMap(items -> guardar(cliente, uid, request, items)))));
        }));
    }

    public Flux<ReservacionPedidoDTO.Response> listarCliente(String clienteId) {
        return repository.listarPorCliente(clienteId).sort(Comparator.comparing(ReservacionPedido::getFechaEntrega)
                .thenComparing(ReservacionPedido::getHoraEntrega)).map(this::aDto);
    }
    public Flux<ReservacionPedidoDTO.Response> listarTodas() {
        return repository.findAll().sort(Comparator.comparing(ReservacionPedido::getFechaEntrega)
                .thenComparing(ReservacionPedido::getHoraEntrega)).map(this::aDto);
    }

    private Mono<Void> validarFechaHora(ReservacionPedidoDTO.Request r, ConfiguracionEmpresa cfg) {
        ZonedDateTime ahora = ZonedDateTime.ofInstant(clock.instant(), ZONA);
        LocalDateTime programada = LocalDateTime.of(r.getFechaEntrega(), r.getHoraEntrega());
        if (!programada.isAfter(ahora.toLocalDateTime()))
            return Mono.error(new OperacionInvalidaException("La fecha y hora de reservación deben ser futuras en Ayacucho."));
        if (cfg.isValidarHorarioAtencion()) {
            try {
                if (!atendido(cfg.getDiasAtencion(), r.getFechaEntrega().getDayOfWeek()))
                    return Mono.error(new OperacionInvalidaException("La fecha elegida está fuera de los días de atención."));
                LocalTime apertura = LocalTime.parse(cfg.getHorarioApertura()), cierre = LocalTime.parse(cfg.getHorarioCierre());
                boolean dentro = apertura.isBefore(cierre)
                        ? !r.getHoraEntrega().isBefore(apertura) && !r.getHoraEntrega().isAfter(cierre)
                        : !r.getHoraEntrega().isBefore(apertura) || !r.getHoraEntrega().isAfter(cierre);
                if (!dentro) return Mono.error(new OperacionInvalidaException("La hora elegida está fuera del horario de atención."));
            } catch (RuntimeException ex) {
                if (ex instanceof OperacionInvalidaException) return Mono.error(ex);
                return Mono.error(new OperacionInvalidaException("No se pudo validar el horario de atención configurado."));
            }
        }
        return Mono.empty();
    }
    private Mono<Void> validarMetodoPago(ReservacionPedidoDTO.Request request, ConfiguracionEmpresa cfg) {
        MetodoPago metodo;
        try { metodo = request.getMetodoPago() == null ? MetodoPago.EFECTIVO : MetodoPago.valueOf(request.getMetodoPago()); }
        catch (RuntimeException ex) { return Mono.error(new OperacionInvalidaException("Método de pago no válido.")); }
        if (cfg.getMetodosPagoHabilitados() != null && !cfg.getMetodosPagoHabilitados().isEmpty()
                && !cfg.getMetodosPagoHabilitados().contains(metodo))
            return Mono.error(new OperacionInvalidaException("El método de pago no está habilitado."));
        request.setMetodoPago(metodo.name());
        return Mono.empty();
    }

    private boolean atendido(String dias, DayOfWeek dia) {
        if (dias == null || dias.isBlank()) return false;
        String text = Normalizer.normalize(dias, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        Matcher m = Pattern.compile("lunes|martes|miercoles|jueves|viernes|sabado|domingo").matcher(text);
        List<DayOfWeek> values = new ArrayList<>();
        while (m.find()) values.add(switch (m.group()) { case "lunes" -> DayOfWeek.MONDAY; case "martes" -> DayOfWeek.TUESDAY; case "miercoles" -> DayOfWeek.WEDNESDAY; case "jueves" -> DayOfWeek.THURSDAY; case "viernes" -> DayOfWeek.FRIDAY; case "sabado" -> DayOfWeek.SATURDAY; default -> DayOfWeek.SUNDAY; });
        if (values.isEmpty()) return false;
        if (text.matches(".*\\b(a|hasta)\\b.*") && values.size() == 2) {
            DayOfWeek current = values.get(0);
            for (int i = 0; i < 7; i++) {
                if (current == dia) return true;
                if (current == values.get(1)) break;
                current = current.plus(1);
            }
            return dia == values.get(1);
        }
        return values.contains(dia);
    }

    private Mono<ReservacionPedido.Linea> resolverLinea(ReservacionPedidoDTO.LineaRequest request) {
        if (request.getCantidad() == null || request.getCantidad() <= 0)
            return Mono.error(new OperacionInvalidaException("La cantidad debe ser un entero mayor que cero."));
        return productos.findById(request.getProductoId()).filter(Producto::isActivo)
                .switchIfEmpty(Mono.error(new OperacionInvalidaException("Uno de los productos ya no est? disponible.")))
                .map(producto -> linea(producto, request.getCantidad()));
    }
    private ReservacionPedido.Linea linea(Producto producto, int cantidad) {
        ReservacionPedido.Linea line = new ReservacionPedido.Linea(); line.setProductoId(producto.getId());
        line.setNombreProducto(producto.getNombre()); line.setCantidad(cantidad); line.setPrecioUnitario(producto.getPrecioUnitario());
        line.setSubtotal(producto.getPrecioUnitario().multiply(BigDecimal.valueOf(cantidad))); return line;
    }
    private Mono<ReservacionPedidoDTO.Response> guardar(com.example.backend.model.Cliente cliente, String uid, ReservacionPedidoDTO.Request request,
            List<ReservacionPedido.Linea> lineas) {
        String clienteId = cliente.getId();
        String id = idempotencyId(clienteId, request.getIdempotencyKey());
        DocumentReference ref = firestore.collection(Colecciones.RESERVACIONES_PEDIDO).document(id);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot existing = tx.get(ref).get();
            if (existing.exists()) return existing.toObject(ReservacionPedido.class);
            ReservacionPedido model = new ReservacionPedido(); model.setId(id); model.setClienteId(clienteId);
            model.setCreadoPorUid(uid); model.setIdempotencyKey(request.getIdempotencyKey()); model.setProductos(lineas);
            model.setFechaEntrega(request.getFechaEntrega().toString()); model.setHoraEntrega(request.getHoraEntrega().toString());
            model.setZonaHoraria("America/Lima"); model.setEstado("PROGRAMADA");
            model.setDireccionEntrega(request.getDireccionEntrega() == null || request.getDireccionEntrega().isBlank()
                    ? cliente.getDireccion() : request.getDireccionEntrega().trim());
            model.setDistritoEntrega(request.getDistritoEntrega());
            model.setMetodoPago(request.getMetodoPago() == null ? MetodoPago.EFECTIVO.name() : request.getMetodoPago());
            model.setTotalReferencial(lineas.stream().map(ReservacionPedido.Linea::getSubtotal).reduce(BigDecimal.ZERO, BigDecimal::add));
            tx.set(ref, model); return model;
        })).map(this::aDto);
    }

    public Mono<ReservacionPedidoDTO.Response> cancelar(String id, String uid, boolean gestion) {
        return repository.findById(id).switchIfEmpty(Mono.error(new OperacionInvalidaException("La reservación no existe.")))
                .flatMap(r -> {
                    Mono<Boolean> permiso = gestion ? Mono.just(true) : clientes.findByUsuarioId(uid)
                            .map(c -> c.getId().equals(r.getClienteId())).defaultIfEmpty(false);
                    return permiso.flatMap(ok -> {
                        if (!ok) return Mono.error(new com.example.backend.exception.ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                                "No tienes permiso para cancelar esta reservaci?n."));
                        if ("ACTIVANDO".equals(r.getEstado())) return Mono.error(new com.example.backend.exception.ApiException(
                                org.springframework.http.HttpStatus.CONFLICT, "La reservación se está activando; vuelve a consultar."));
                        if ("CANCELADA".equals(r.getEstado())) return Mono.just(aDto(r));
                        if (r.getPedidoId() == null || r.getPedidoId().isBlank()) return marcarCancelada(r.getId(), null);
                        Mono<?> cancelarPedido = pedidos.cancelarDesdeReservacion(r.getPedidoId(), r.getId());
                        return cancelarPedido.then(marcarCancelada(r.getId(), r.getPedidoId()));
                    });
                });
    }

    private Mono<ReservacionPedidoDTO.Response> marcarCancelada(String id, String pedidoId) {
        DocumentReference ref = firestore.collection(Colecciones.RESERVACIONES_PEDIDO).document(id);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot snapshot = tx.get(ref).get();
            if (!snapshot.exists()) return null;
            if ("ACTIVANDO".equals(snapshot.getString("estado"))) throw new com.example.backend.exception.ApiException(
                    org.springframework.http.HttpStatus.CONFLICT, "La reservación se está activando; vuelve a consultar.");
            tx.update(ref, "estado", "CANCELADA", "pedidoId", pedidoId);
            return true;
        })).then(repository.findById(id).map(this::aDto));
    }

    /** Scan due reservations; the supplied instant makes clock-controlled tests deterministic. */
    public Mono<Void> activarPendientes(Instant ahora) {
        return repository.findAll()
                .filter(r -> Set.of("PROGRAMADA", "PENDIENTE_STOCK", "PENDIENTE_PREPARACION").contains(r.getEstado()))
                .concatMap(r -> activar(r.getId(), ahora).onErrorResume(error -> Mono.empty()))
                .then();
    }

    public Mono<ReservacionPedidoDTO.Response> activar(String id, Instant ahora) {
        String token = UUID.randomUUID().toString();
        DocumentReference ref = firestore.collection(Colecciones.RESERVACIONES_PEDIDO).document(id);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot snap = tx.get(ref).get();
            if (!snap.exists()) return null;
            ReservacionPedido r = snap.toObject(ReservacionPedido.class);
            if (r == null || !Set.of("PROGRAMADA", "PENDIENTE_STOCK", "PENDIENTE_PREPARACION").contains(r.getEstado())) return null;
            Instant inicio = LocalDateTime.of(java.time.LocalDate.parse(r.getFechaEntrega()), LocalTime.parse(r.getHoraEntrega()))
                    .atZone(ZONA).toInstant().minusSeconds(Math.max(0, margenPreparacionMinutos) * 60);
            if (ahora.isBefore(inicio)) return null;
            Date lease = r.getLeaseActivacionHasta();
            if (lease != null && lease.toInstant().isAfter(ahora)) return null;
            tx.update(ref, "estado", "ACTIVANDO", "tokenActivacion", token,
                    "leaseActivacionHasta", Date.from(ahora.plusMillis(Math.max(1000, leaseActivacionMs))),
                    "ultimoIntentoActivacion", Date.from(ahora));
            return r;
        })).flatMap(r -> {
            if (r == null) return repository.findById(id).map(this::aDto)
                    .switchIfEmpty(Mono.error(new OperacionInvalidaException("La reservación no existe.")));
            List<com.example.backend.dto.DetallePedidoDTO> lineas = r.getProductos().stream()
                    .map(l -> new com.example.backend.dto.DetallePedidoDTO(null, l.getProductoId(), l.getCantidad(), null, null)).toList();
            MetodoPago metodo = MetodoPago.valueOf(r.getMetodoPago() == null ? "EFECTIVO" : r.getMetodoPago());
            return pedidos.crearDesdeReservacion(r.getId(), r.getClienteId(), r.getCreadoPorUid(),
                            r.getDireccionEntrega(), r.getDistritoEntrega(), metodo,
                            LocalDateTime.of(java.time.LocalDate.parse(r.getFechaEntrega()), LocalTime.parse(r.getHoraEntrega())), lineas)
                    .flatMap(p -> finalizarActivacion(id, token, p.getId(), p.getNumeroComercial(), null, null, true))
                    .onErrorResume(error -> {
                        String code = error instanceof AsignacionPendienteException a ? a.getCodigo() : "ACTIVACION_NO_DISPONIBLE";
                        String reason = error.getMessage() == null ? "No se pudo preparar el pedido." : error.getMessage();
                        return finalizarActivacion(id, token, null, null, code, reason, false);
                    });
        });
    }

    private Mono<ReservacionPedidoDTO.Response> finalizarActivacion(String id, String token, String pedidoId,
            String numero, String codigo, String motivo, boolean activada) {
        DocumentReference ref = firestore.collection(Colecciones.RESERVACIONES_PEDIDO).document(id);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot snap = tx.get(ref).get();
            if (!snap.exists() || !token.equals(snap.getString("tokenActivacion"))) return null;
            Map<String, Object> updates = new HashMap<>();
            updates.put("estado", activada ? "ACTIVADA" : ("STOCK_COMBINADO_INSUFICIENTE".equals(codigo) ? "PENDIENTE_STOCK" : "PENDIENTE_PREPARACION"));
            updates.put("tokenActivacion", null); updates.put("leaseActivacionHasta", null);
            updates.put("pedidoId", pedidoId); updates.put("numeroPedido", numero);
            updates.put("codigoMotivoPendiente", codigo); updates.put("motivoPendiente", motivo);
            if (activada) updates.put("activadoEn", Date.from(clock.instant()));
            tx.update(ref, updates); return true;
        })).then(repository.findById(id).map(this::aDto));
    }

    private String idempotencyId(String clienteId, String key) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((clienteId + "|" + key).getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private ReservacionPedidoDTO.Response aDto(ReservacionPedido p) {
        ReservacionPedidoDTO.Response r = new ReservacionPedidoDTO.Response(); r.setId(p.getId()); r.setClienteId(p.getClienteId());
        r.setFechaEntrega(p.getFechaEntrega()); r.setHoraEntrega(p.getHoraEntrega()); r.setZonaHoraria(p.getZonaHoraria());
        r.setDireccionEntrega(p.getDireccionEntrega()); r.setDistritoEntrega(p.getDistritoEntrega());
        r.setMetodoPago(p.getMetodoPago()); r.setPedidoId(p.getPedidoId()); r.setNumeroPedido(p.getNumeroPedido());
        r.setCodigoMotivoPendiente(p.getCodigoMotivoPendiente()); r.setMotivoPendiente(p.getMotivoPendiente());
        r.setTotalReferencial(p.getTotalReferencial()); r.setEstado(p.getEstado()); r.setCreadoEn(p.getCreadoEn());
        r.setProductos(p.getProductos().stream().map(l -> { var d = new ReservacionPedidoDTO.LineaResponse(); d.setProductoId(l.getProductoId());
            d.setNombreProducto(l.getNombreProducto()); d.setCantidad(l.getCantidad()); d.setPrecioUnitario(l.getPrecioUnitario()); d.setSubtotal(l.getSubtotal()); return d; }).toList());
        return r;
    }
}
