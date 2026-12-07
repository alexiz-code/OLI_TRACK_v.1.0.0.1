package com.example.backend.service;

import com.example.backend.dto.DetallePedidoDTO;
import com.example.backend.dto.CompararRepartidoresDTO;
import com.example.backend.dto.IncidenciaDTO;
import com.example.backend.dto.PedidoDTO;
import com.example.backend.dto.UbicacionDTO;
import com.example.backend.exception.ApiException;
import com.example.backend.exception.AsignacionPendienteException;
import com.example.backend.exception.OsrmOperationalException;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.exception.RecursoNoEncontradoException;
import com.example.backend.config.FirebaseProperties;
import com.example.backend.mapper.EntityMapper;
import com.example.backend.model.Calificacion;
import com.example.backend.model.ConfiguracionEmpresa;
import com.example.backend.model.DetallePedido;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.HistorialEstado;
import com.example.backend.model.MetodoPago;
import com.example.backend.model.Pedido;
import com.example.backend.model.Producto;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Rol;
import com.example.backend.model.TipoIncidencia;
import com.example.backend.model.Ubicacion;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.util.GpsElegibilidad;
import com.example.backend.repository.ClienteRepository;
import com.example.backend.repository.DetallePedidoRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.ProductoRepository;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.VehiculoRepository;
import com.example.backend.repository.InventarioVehiculoRepository;
import com.example.backend.repository.EntregaParcialRepository;
import com.example.backend.security.SecurityContextUtils;
import com.example.backend.security.UsuarioAutenticado;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

@Service
public class PedidoService {
    private static final Logger log = LoggerFactory.getLogger(PedidoService.class);
    private static final ZoneId ZONA_LIMA = ZoneId.of("America/Lima");
    private static final int EVIDENCIA_MAX_BYTES = 2 * 1024 * 1024;
    private static final List<String> TIPOS_EVIDENCIA_PERMITIDOS =
            List.of("image/jpeg", "image/png", "image/webp", "application/pdf");

    private final PedidoRepository pedidoRepository;
    private final DetallePedidoRepository detallePedidoRepository;
    private final ProductoRepository productoRepository;
    private final RepartidorRepository repartidorRepository;
    private final RepartidorService repartidorService;
    private final ClienteRepository clienteRepository;
    private final InventarioService inventarioService;
    private final NotificacionService notificacionService;
    private final ConfiguracionService configuracionService;
    private final IncidenciaService incidenciaService;
    private final VehiculoRepository vehiculoRepository;
    private final InventarioVehiculoRepository inventarioVehiculoRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private EntregaParcialRepository entregaParcialRepository;

    private final Storage storage;
    private final String storageBucketName;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OsrmService osrmService;

    private final EntityMapper mapper;
    @org.springframework.beans.factory.annotation.Value("${app.pedidos.gps-max-age-minutes:10}")
    private long gpsMaxAgeMinutes = 10;
    @org.springframework.beans.factory.annotation.Value("${app.pedidos.asignacion-reintento-timeout-ms:70000}")
    private long timeoutReintentoPorPedidoMs = 70000;

    public PedidoService(PedidoRepository pedidoRepository,
                         DetallePedidoRepository detallePedidoRepository,
                         ProductoRepository productoRepository,
                         RepartidorRepository repartidorRepository,
                         RepartidorService repartidorService,
                         ClienteRepository clienteRepository,
                         InventarioService inventarioService,
                         NotificacionService notificacionService,
                         ConfiguracionService configuracionService,
                         IncidenciaService incidenciaService,
                         VehiculoRepository vehiculoRepository,
                         InventarioVehiculoRepository inventarioVehiculoRepository,
                         Storage storage,
                         FirebaseProperties firebaseProperties,
                         EntityMapper mapper) {
        this.pedidoRepository = pedidoRepository;
        this.detallePedidoRepository = detallePedidoRepository;
        this.productoRepository = productoRepository;
        this.repartidorRepository = repartidorRepository;
        this.repartidorService = repartidorService;
        this.clienteRepository = clienteRepository;
        this.inventarioService = inventarioService;
        this.notificacionService = notificacionService;
        this.configuracionService = configuracionService;
        this.incidenciaService = incidenciaService;
        this.vehiculoRepository = vehiculoRepository;
        this.inventarioVehiculoRepository = inventarioVehiculoRepository;
        this.storage = storage;
        this.storageBucketName = firebaseProperties.getStorageBucket();
        this.mapper = mapper;
    }

    // =====================================================================
    // Utilidades
    // =====================================================================

    private Mono<String> uidActual() {
        return SecurityContextUtils.usuarioActual()
                .map(UsuarioAutenticado::getUid)
                .defaultIfEmpty("sistema");
    }

    private void agregarHistorial(Pedido pedido, EstadoPedido estado, String uid, String comentario) {
        if (pedido.getHistorialEstados() == null) {
            pedido.setHistorialEstados(new ArrayList<>());
        }
        pedido.getHistorialEstados().add(new HistorialEstado(estado, new Date(), uid, comentario));
    }

    private String corto(String id) {
        return id != null && id.length() > 6
                ? id.substring(id.length() - 6)
                : String.valueOf(id);
    }

    private Mono<Pedido> buscar(String pedidoId) {
        return pedidoRepository.findById(pedidoId)
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Pedido", pedidoId)));
    }

    private Mono<Repartidor> repartidorDe(String uid) {
        return repartidorRepository.findByUsuarioId(uid)
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Perfil de repartidor para el usuario", uid)));
    }

    public Mono<PedidoDTO.Response> crear(String clienteId, PedidoDTO.CrearRequest request) {
        return crearPendiente(clienteId, request);
    }

    public Mono<PedidoDTO.Response> crearPendiente(String clienteId, PedidoDTO.CrearRequest request) {
        return configuracionService.obtener()
                .flatMap(cfg -> validarStockTotal(request)
                        .then(validarPedidoPermitido(cfg, request))
                        .then(resolverUbicacionEntrega(clienteId, request.getUbicacionEntrega()))
                        .flatMap(ubicacionEntrega -> Flux.fromIterable(request.getProductos())
                                .flatMap(linea -> resolverLinea(linea)
                                        .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Producto", linea.getProductoId()))))
                                .collectList()
                                .flatMap(lineas -> construirYGuardar(
                                        clienteId, request, cfg, lineas, ubicacionEntrega.orElse(null), null, null, false, null))));
    }

    /** Creates and dispatches a scheduled reservation using the normal automatic planner.
     * The reservation ID determines the order ID, making retries converge on one order. */
    public Mono<PedidoDTO.Response> crearDesdeReservacion(String reservaId, String clienteId, String uid,
            String direccionEntrega, MetodoPago metodoPago, java.time.LocalDateTime fechaHoraEntrega,
            List<DetallePedidoDTO> productos) {
        return crearDesdeReservacion(reservaId, clienteId, uid, direccionEntrega, null, metodoPago, fechaHoraEntrega, productos);
    }

    public Mono<PedidoDTO.Response> crearDesdeReservacion(String reservaId, String clienteId, String uid,
            String direccionEntrega, String distritoEntrega, MetodoPago metodoPago, java.time.LocalDateTime fechaHoraEntrega,
            List<DetallePedidoDTO> productos) {
        PedidoDTO.CrearRequest request = new PedidoDTO.CrearRequest(direccionEntrega, null,
                "Reserva programada ID: " + reservaId, metodoPago, productos);
        request.setDistritoEntrega(distritoEntrega);
        String orderId = UUID.nameUUIDFromBytes(("reservacion:" + reservaId).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        Mono<PedidoDTO.Response> crearNuevo = configuracionService.obtener()
                .flatMap(cfg -> resolverUbicacionEntrega(clienteId, null)
                        .flatMap(ubicacion -> Flux.fromIterable(productos).concatMap(this::resolverLinea).collectList()
                                .flatMap(lineas -> {
                                    Date entregaProgramada = Date.from(fechaHoraEntrega.atZone(ZONA_LIMA).toInstant());
                                    return construirYGuardar(clienteId, request, cfg, lineas, ubicacion.orElse(null),
                                            orderId, uid, true, entregaProgramada);
                                })));
        return pedidoRepository.findById(orderId).flatMap(existing -> {
            if (StringUtils.hasText(existing.getRepartidorId())) return enriquecer(existing);
            if (existing.getModalidadReparto() == com.example.backend.model.ModalidadReparto.MULTIPLE
                    && entregaParcialRepository != null)
                return entregaParcialRepository.findByPedidoId(orderId).hasElements()
                        .flatMap(hasParts -> hasParts ? enriquecer(existing) : asignarRepartidorAutomatico(orderId));
            return asignarRepartidorAutomatico(orderId);
        }).switchIfEmpty(Mono.defer(() -> crearNuevo));
    }

    /** Rejects impossible normal orders before persisting them, without disclosing inventory quantities. */
    private Mono<Void> validarStockTotal(PedidoDTO.CrearRequest request) {
        Map<String, Integer> demanda = new HashMap<>();
        for (DetallePedidoDTO linea : request.getProductos()) {
            if (linea.getCantidad() == null || linea.getCantidad() <= 0) {
                return Mono.error(new OperacionInvalidaException("La cantidad debe ser un entero mayor que cero."));
            }
            demanda.merge(linea.getProductoId(), linea.getCantidad(), Math::addExact);
        }
        return Flux.fromIterable(demanda.entrySet()).concatMap(entry -> {
            Mono<com.example.backend.dto.InventarioDTO.Response> inventario = inventarioService.obtenerPorProductoId(entry.getKey());
            if (inventario == null) return Mono.just(false);
            return inventario.onErrorResume(RecursoNoEncontradoException.class, error -> Mono.empty())
                    .map(stock -> stock.getStockActual() >= entry.getValue()).defaultIfEmpty(false);
        }).all(Boolean::booleanValue).flatMap(suficiente -> suficiente ? Mono.empty()
                : Mono.error(new OperacionInvalidaException("No hay disponibilidad para la cantidad solicitada")));
    }

    private Mono<Optional<UbicacionDTO>> resolverUbicacionEntrega(
            String clienteId,
            UbicacionDTO ubicacionIndicada
    ) {
        if (coordenadasValidas(mapper.toModel(ubicacionIndicada))) {
            return Mono.just(Optional.of(ubicacionIndicada));
        }
        return clienteRepository.findById(clienteId)
                .flatMap(cliente -> Mono.justOrEmpty(cliente.getUbicacion()))
                .filter(this::coordenadasValidas)
                .map(ubicacion -> Optional.of(mapper.toDTO(ubicacion)))
                .defaultIfEmpty(Optional.empty());
    }

    private Mono<Void> validarPedidoPermitido(ConfiguracionEmpresa cfg, PedidoDTO.CrearRequest request) {
        List<MetodoPago> habilitados = cfg.getMetodosPagoHabilitados();
        if (habilitados != null && !habilitados.isEmpty() && !habilitados.contains(request.getMetodoPago())) {
            return Mono.error(new OperacionInvalidaException("El método de pago " + request.getMetodoPago() + " no está habilitado"));
        }
        if (cfg.isValidarHorarioAtencion() && !dentroDeHorario(cfg)) {
            return Mono.error(new OperacionInvalidaException(
                    "Fuera del horario de atención (" + cfg.getHorarioApertura() + " - " + cfg.getHorarioCierre() + ")"
            ));
        }
        return Mono.empty();
    }

    private boolean dentroDeHorario(ConfiguracionEmpresa cfg) {
        try {
            java.time.ZonedDateTime ahoraLocal = java.time.ZonedDateTime.now(ZONA_LIMA);
            if (!diaAtendido(cfg.getDiasAtencion(), ahoraLocal.getDayOfWeek())) {
                return false;
            }
            LocalTime ahora = ahoraLocal.toLocalTime();
            LocalTime apertura = LocalTime.parse(cfg.getHorarioApertura());
            LocalTime cierre = LocalTime.parse(cfg.getHorarioCierre());
            if (apertura.isBefore(cierre)) {
                return !ahora.isBefore(apertura) && !ahora.isAfter(cierre);
            }
            return !ahora.isBefore(apertura) || !ahora.isAfter(cierre);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean diaAtendido(String diasAtencion, DayOfWeek hoy) {
        if (!StringUtils.hasText(diasAtencion)) {
            return false;
        }
        String normalizado = Normalizer.normalize(diasAtencion, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT);
        Pattern patron = Pattern.compile("lunes|martes|miercoles|jueves|viernes|sabado|domingo");
        Matcher matcher = patron.matcher(normalizado);
        List<DayOfWeek> dias = new ArrayList<>();
        while (matcher.find()) {
            DayOfWeek dia = switch (matcher.group()) {
                case "lunes" -> DayOfWeek.MONDAY;
                case "martes" -> DayOfWeek.TUESDAY;
                case "miercoles" -> DayOfWeek.WEDNESDAY;
                case "jueves" -> DayOfWeek.THURSDAY;
                case "viernes" -> DayOfWeek.FRIDAY;
                case "sabado" -> DayOfWeek.SATURDAY;
                default -> DayOfWeek.SUNDAY;
            };
            if (!dias.contains(dia)) {
                dias.add(dia);
            }
        }
        if (dias.isEmpty()) {
            return false;
        }
        if (normalizado.matches(".*\\b(a|hasta)\\b.*") && dias.size() == 2) {
            DayOfWeek actual = dias.get(0);
            for (int i = 0; i < 7; i++) {
                if (actual == hoy) {
                    return true;
                }
                if (actual == dias.get(1)) {
                    break;
                }
                actual = actual.plus(1);
            }
            return hoy == dias.get(1);
        }
        return dias.contains(hoy);
    }

    private Mono<PedidoDTO.Response> construirYGuardar(String clienteId,
                                                       PedidoDTO.CrearRequest request,
                                                       ConfiguracionEmpresa cfg,
                                                       List<DetallePedidoDTO> lineas,
                                                       UbicacionDTO ubicacionEntrega,
                                                       String idFijo, String uidFijo, boolean asignacionObligatoria,
                                                       Date entregaProgramadaEn) {
        BigDecimal total = lineas.stream()
                .map(DetallePedidoDTO::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Pedido pedido = new Pedido();
        pedido.setClienteId(clienteId);
        pedido.setEstado(EstadoPedido.PENDIENTE);
        pedido.setTotal(total);
        pedido.setDireccionEntrega(request.getDireccionEntrega());
        pedido.setDistritoEntrega(request.getDistritoEntrega());
        pedido.setUbicacionEntrega(mapper.toModel(ubicacionEntrega));
        pedido.setObservaciones(request.getObservaciones());
        pedido.setMetodoPago(request.getMetodoPago());
        pedido.setCostoEnvio(BigDecimal.ZERO);
        pedido.setTiempoEstimadoMinutos(cfg.getTiempoEstimadoEntregaMinutos());
        pedido.setEntregaProgramadaEn(entregaProgramadaEn);

        // Se fija el ID antes de reservar para que la reserva y su compensación sean idempotentes.
        pedido.setId(idFijo == null ? UUID.randomUUID().toString() : idFijo);
        return Mono.defer(() -> (uidFijo == null ? uidActual() : Mono.just(uidFijo))
                        .flatMap(uid -> {
                            agregarHistorial(pedido, EstadoPedido.PENDIENTE, uid, "Pedido registrado");
                            return pedidoRepository.crearConNumeroComercial(pedido);
                        })
                        .flatMap(guardado -> guardarDetalle(guardado, lineas)
                                .then(notificarCliente(
                                        guardado,
                                        "Pedido registrado",
                                        "Recibimos tu pedido " + guardado.getNumeroComercial() + ". Te avisaremos cuando cambie de estado."
                                ).onErrorResume(error -> asignacionObligatoria ? Mono.empty() : Mono.error(error)))
                                .thenReturn(mapper.toDTO(guardado, lineas))
                                .flatMap(response -> asignarRepartidorAutomatico(guardado.getId())
                                        .onErrorResume(error -> {
                                            if (asignacionObligatoria) {
                                                return detallePedidoRepository.deleteByPedidoId(guardado.getId())
                                                        .then(pedidoRepository.deleteById(guardado.getId()))
                                                        .onErrorResume(cleanup -> Mono.empty()).then(Mono.error(error));
                                            }
                                            log.debug("La asignación automática quedó pendiente codigo={}", codigoFalloAsignacion(error));
                                            return registrarFalloAsignacion(guardado.getId(), error)
                                                    .onErrorResume(registroError -> {
                                                        log.error("No se pudo persistir el reintento del pedido {}; el pedido permanece guardado",
                                                                guardado.getId(), registroError);
                                                        return Mono.empty();
                                                    })
                                                    .then(pedidoRepository.findById(guardado.getId()).flatMap(this::enriquecer))
                                                    .switchIfEmpty(Mono.just(response));
                                        })))
                        .onErrorResume(error -> asignacionObligatoria
                                ? detallePedidoRepository.deleteByPedidoId(pedido.getId())
                                    .then(pedidoRepository.deleteById(pedido.getId()).onErrorResume(e -> Mono.empty()))
                                    .then(Mono.error(error))
                                : limpiarPedidoFallido(pedido.getId(), error)));
    }

    private Mono<Void> registrarFalloAsignacion(String pedidoId, Throwable error) {
        return pedidoRepository.findById(pedidoId)
                .flatMap(pedido -> {
                    if (StringUtils.hasText(pedido.getRepartidorId())
                            || pedido.getEstado() == EstadoPedido.ENTREGADO
                            || pedido.getEstado() == EstadoPedido.CANCELADO) {
                        return Mono.empty();
                    }
                    int intentos = pedido.getIntentosAsignacion() == null ? 1 : pedido.getIntentosAsignacion() + 1;
                    long demoraSegundos = Math.min(300L, 30L * (1L << Math.min(intentos - 1, 4)));
                    String codigo = error instanceof AsignacionPendienteException pendiente
                            ? pendiente.getCodigo()
                            : error instanceof OsrmOperationalException osrm ? osrm.getCode()
                            : "ERROR_DE_ASIGNACION";
                    boolean requiereIntervencion = "OSRM_AUTH_ERROR".equals(codigo);
                    pedido.setEstadoAsignacion(requiereIntervencion ? "REQUIERE_REVISION" : "OSRM_TIMEOUT".equals(codigo)
                            || "OSRM_CONNECT_TIMEOUT".equals(codigo)
                            || "OSRM_RESPONSE_TIMEOUT".equals(codigo)
                            || "OSRM_TOTAL_TIMEOUT".equals(codigo)
                            || "OSRM_NO_DISPONIBLE".equals(codigo)
                            || "ROUTING_NO_DISPONIBLE".equals(codigo)
                            ? "ESPERANDO_RUTA" : "EN_ESPERA");
                    pedido.setCodigoMotivoAsignacion(codigo);
                    pedido.setDetalleMotivoAsignacion(error.getMessage());
                    pedido.setIntentosAsignacion(intentos);
                    pedido.setUltimoIntentoAsignacion(new Date());
                    pedido.setProximoIntentoAsignacion(requiereIntervencion ? null
                            : new Date(System.currentTimeMillis() + demoraSegundos * 1000));
                    return pedidoRepository.save(pedido).then();
                });
    }

    private String codigoFalloAsignacion(Throwable error) {
        if (error instanceof AsignacionPendienteException pendiente) return pendiente.getCodigo();
        if (error instanceof OsrmOperationalException osrm) return osrm.getCode();
        return "ERROR_DE_ASIGNACION";
    }

    private Mono<DetallePedidoDTO> resolverLinea(DetallePedidoDTO linea) {
        return productoRepository.findById(linea.getProductoId())
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Producto", linea.getProductoId())))
                .flatMap(producto -> {
                    if (!producto.isActivo()) {
                        return Mono.error(new OperacionInvalidaException(
                                "El producto " + producto.getNombre() + " no está disponible"));
                    }
                    if (linea.getCantidad() == null || linea.getCantidad() <= 0) {
                        return Mono.error(new OperacionInvalidaException(
                                "La cantidad debe ser mayor que cero para " + producto.getNombre()));
                    }
                    BigDecimal subtotal = producto.getPrecioUnitario()
                            .multiply(BigDecimal.valueOf(linea.getCantidad()));
                    return Mono.just(new DetallePedidoDTO(
                            null,
                            producto.getId(),
                            linea.getCantidad(),
                            producto.getPrecioUnitario(),
                            subtotal
                    ));
                });
    }

    private Mono<Void> guardarDetalle(Pedido pedido, List<DetallePedidoDTO> lineas) {
        return Flux.fromIterable(lineas)
                .concatMap(linea -> {
                    DetallePedido detalle = new DetallePedido();
                    detalle.setId(UUID.nameUUIDFromBytes((pedido.getId() + ":" + linea.getProductoId())
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
                    detalle.setPedidoId(pedido.getId());
                    detalle.setProductoId(linea.getProductoId());
                    detalle.setCantidad(linea.getCantidad());
                    detalle.setPrecioUnitario(linea.getPrecioUnitario());
                    detalle.setSubtotal(linea.getSubtotal());
                    return detallePedidoRepository.save(detalle);
                })
                .then();
    }

    private Mono<PedidoDTO.Response> limpiarPedidoFallido(String pedidoId, Throwable error) {
        // Preserve any order that reached Firestore so the persistent retry scheduler can recover it.
        return pedidoRepository.findById(pedidoId)
                .flatMap(guardado -> Mono.<PedidoDTO.Response>error(error))
                .switchIfEmpty(Mono.defer(() -> detallePedidoRepository.deleteByPedidoId(pedidoId)
                        .onErrorResume(limpiezaError -> Mono.empty())
                        .then(pedidoRepository.deleteById(pedidoId).onErrorResume(limpiezaError -> Mono.empty()))
                        .then(Mono.error(error))));
    }

    // =====================================================================
    // Lecturas
    // =====================================================================

    public Mono<PedidoDTO.AsignacionDiagnosticoResponse> diagnosticoAsignacion(String id) {
        return buscar(id).map(pedido -> new PedidoDTO.AsignacionDiagnosticoResponse(
                pedido.getId(), pedido.getRepartidorId(), pedido.getEstadoAsignacion(),
                pedido.getCodigoMotivoAsignacion(), pedido.getDetalleMotivoAsignacion(),
                pedido.getIntentosAsignacion(), pedido.getUltimoIntentoAsignacion(),
                pedido.getProximoIntentoAsignacion()));
    }

    public Mono<PedidoDTO.Response> obtenerPorId(String id, String uid, Rol rol) {
        return buscar(id)
                .flatMap(p -> autorizarLectura(p, uid, rol).thenReturn(p))
                .flatMap(this::enriquecer);
    }

    public record IntentoSincronizable(String id, EstadoPedido estado, String repartidorId, Date asignadoEn,
                                       List<ParteSincronizable> entregasParciales) {}
    public record ParteSincronizable(String id, String repartidorId, Date asignadoEn, EstadoEntregaParcial estado,
                                     List<String> incidencias) {}

    public Mono<IntentoSincronizable> consultarMiIntento(String id, String uid) {
        return repartidorDe(uid).flatMap(r -> buscar(id).flatMap(p -> {
            if (p.getModalidadReparto() != com.example.backend.model.ModalidadReparto.MULTIPLE) {
                return verificarRepartidorAsignado(p, uid).thenReturn(new IntentoSincronizable(
                        id, p.getEstado(), p.getRepartidorId(), p.getAsignadoEn(), List.of()));
            }
            return entregaParcialRepository.findByPedidoId(id).filter(e -> r.getId().equals(e.getRepartidorId()))
                    .map(e -> new ParteSincronizable(e.getId(), e.getRepartidorId(), e.getAsignadoEn(), e.getEstado(), e.getIncidencias()))
                    .collectList().flatMap(partes -> partes.isEmpty()
                            ? Mono.error(new ApiException(HttpStatus.FORBIDDEN, "No tienes una entrega asociada a este pedido."))
                            : Mono.just(new IntentoSincronizable(id, p.getEstado(), null, null, partes)));
        }));
    }

    private Mono<Void> autorizarLectura(Pedido pedido, String uid, Rol rol) {
        if (rol == Rol.CLIENTE) {
            return verificarPropietario(pedido, uid);
        }
        if (rol == Rol.REPARTIDOR) {
            return verificarRepartidorAsignado(pedido, uid);
        }
        return Mono.empty();
    }

    public Flux<PedidoDTO.Response> listarFiltrado(EstadoPedido estado, LocalDate desde, LocalDate hasta) {
        Instant inicio = desde != null ? desde.atStartOfDay(ZONA_LIMA).toInstant() : null;
        Instant fin = hasta != null ? hasta.plusDays(1).atStartOfDay(ZONA_LIMA).toInstant() : null;

        Flux<Pedido> base = estado != null
                ? pedidoRepository.findByEstado(estado)
                : pedidoRepository.findAll();

        return ordenados(base.filter(p -> {
            if (inicio == null && fin == null) {
                return true;
            }
            if (p.getCreadoEn() == null) {
                return false;
            }
            Instant t = p.getCreadoEn().toInstant();
            return (inicio == null || !t.isBefore(inicio))
                    && (fin == null || t.isBefore(fin));
        }).flatMap(this::enriquecer));
    }

    public Flux<PedidoDTO.Response> listarPorCliente(String clienteId) {
        return ordenados(pedidoRepository.findByClienteId(clienteId).flatMap(this::enriquecer));
    }

    public Flux<PedidoDTO.Response> listarPorRepartidor(String repartidorId) {
        Flux<Pedido> individuales = pedidoRepository.findByRepartidorId(repartidorId)
                .filter(pedido -> pedido.getEstado() != EstadoPedido.ENTREGADO
                        && pedido.getEstado() != EstadoPedido.CANCELADO);
        if (entregaParcialRepository == null) return individuales
                .sort(Comparator.comparing(Pedido::getOrdenEntrega, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Pedido::getCreadoEn, Comparator.nullsLast(Comparator.naturalOrder())))
                .flatMap(this::enriquecer);
        return Mono.zip(individuales.collectList(), entregaParcialRepository.findByRepartidorId(repartidorId)
                        .filter(entrega -> entrega.getEstado() != com.example.backend.model.EstadoEntregaParcial.ENTREGADA
                                && entrega.getEstado() != com.example.backend.model.EstadoEntregaParcial.CANCELADA
                                && entrega.getEstado() != com.example.backend.model.EstadoEntregaParcial.FALLIDA
                                && entrega.getEstado() != com.example.backend.model.EstadoEntregaParcial.RESUELTA)
                        .collectList())
                .flatMapMany(tupla -> {
                    List<EntregaParcial> entregas = tupla.getT2();
                    return Flux.concat(Flux.fromIterable(tupla.getT1()),
                                    Flux.fromIterable(entregas).flatMap(entrega -> pedidoRepository.findById(entrega.getPedidoId())))
                            .distinct(Pedido::getId)
                            .flatMap(pedido -> enriquecer(pedido).map(response -> {
                                List<PedidoDTO.EntregaParcialResponse> propias = response.getEntregasParciales() == null
                                        ? List.of() : response.getEntregasParciales().stream()
                                        .filter(entrega -> repartidorId.equals(entrega.getRepartidorId())).toList();
                                if (!propias.isEmpty()) {
                                    response.setEntregasParciales(propias);
                                    response.setRepartidorId(repartidorId);
                                    Map<String, Integer> cantidadesPropias = new LinkedHashMap<>();
                                    propias.forEach(entrega -> entrega.getProductos().forEach(linea ->
                                            cantidadesPropias.merge(linea.getProductoId(), linea.getCantidadAsignada(), Integer::sum)));
                                    response.setProductos(response.getProductos().stream()
                                            .filter(linea -> cantidadesPropias.containsKey(linea.getProductoId()))
                                            .map(linea -> new DetallePedidoDTO(linea.getId(), linea.getProductoId(),
                                                    cantidadesPropias.get(linea.getProductoId()), null, null)).toList());
                                    response.setProgresoProductos(response.getProgresoProductos().stream()
                                            .filter(item -> cantidadesPropias.containsKey(item.getProductoId()))
                                            .map(item -> new com.example.backend.model.ProgresoProductoPedido(
                                                    item.getProductoId(), cantidadesPropias.get(item.getProductoId()),
                                                    cantidadesPropias.get(item.getProductoId()), 0,
                                                    cantidadesPropias.get(item.getProductoId()))).toList());
                                }
                                return response;
                            }));
                })
                .sort(Comparator.comparing(PedidoDTO.Response::getAsignadoEn,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(PedidoDTO.Response::getCreadoEn,
                                Comparator.nullsLast(Comparator.naturalOrder())));
    }

    private Flux<PedidoDTO.Response> ordenados(Flux<PedidoDTO.Response> flux) {
        return flux.collectList()
                .flatMapMany(lista -> Flux.fromIterable(
                        lista.stream()
                                .sorted(Comparator.comparing(
                                        PedidoDTO.Response::getCreadoEn,
                                        Comparator.nullsLast(Comparator.reverseOrder())
                                ))
                                .toList()
                ));
    }

    private Mono<PedidoDTO.Response> enriquecer(Pedido pedido) {
        return detallePedidoRepository.findByPedidoId(pedido.getId())
                .map(mapper::toDTO)
                .collectList()
                .flatMap(detalle -> {
                    PedidoDTO.Response response = mapper.toDTO(pedido, detalle);
                    if (entregaParcialRepository == null) return Mono.just(response);
                    return entregaParcialRepository.findByPedidoId(pedido.getId())
                            .map(mapper::toDTO).collectList()
                            .flatMap(entregas -> Flux.fromIterable(entregas)
                                    .flatMap(entrega -> entregaParcialRepository.estadoReserva(entrega.getReservaId())
                                            .doOnNext(entrega::setReservaEstado)
                                            .then(repartidorRepository.findById(entrega.getRepartidorId()))
                                            .filter(repartidor -> GpsElegibilidad.ubicacionReciente(
                                                    repartidor.getUbicacionActual(), gpsMaxAgeMinutes))
                                            .map(repartidor -> {
                                                entrega.setUbicacionRepartidor(mapper.toDTO(repartidor.getUbicacionActual()));
                                                return entrega;
                                            }).defaultIfEmpty(entrega))
                                    .collectList())
                            .map(entregasConGps -> {
                                aplicarCobrosEntregas(pedido, detalle, entregasConGps);
                                response.setEntregasParciales(entregasConGps);
                                return response;
                            });
                });
    }

    private void aplicarCobrosEntregas(Pedido pedido, List<DetallePedidoDTO> detalle,
                                       List<PedidoDTO.EntregaParcialResponse> entregas) {
        boolean pagado = pedido.getMetodoPago() != MetodoPago.EFECTIVO
                && (StringUtils.hasText(pedido.getEvidenciaUrl()) || StringUtils.hasText(pedido.getEvidenciaStoragePath()));
        if (pagado) {
            entregas.forEach(entrega -> entrega.setEstadoCobro("PAGADO"));
            return;
        }
        if (pedido.getMetodoPago() != MetodoPago.EFECTIVO || pedido.getTotal() == null || pedido.getTotal().signum() < 0) {
            marcarCobrosPorVerificar(entregas);
            return;
        }

        Map<String, DetallePedidoDTO> porProducto = new HashMap<>();
        for (DetallePedidoDTO linea : detalle) {
            if (linea.getProductoId() == null || porProducto.putIfAbsent(linea.getProductoId(), linea) != null) {
                marcarCobrosPorVerificar(entregas);
                return;
            }
        }
        Map<String, BigDecimal> basePorEntrega = new LinkedHashMap<>();
        Map<String, Integer> cantidadAsignadaPorProducto = new HashMap<>();
        BigDecimal baseAsignadaTotal = BigDecimal.ZERO;
        for (PedidoDTO.EntregaParcialResponse entrega : entregas) {
            if (entrega.getEstado() == com.example.backend.model.EstadoEntregaParcial.CANCELADA
                    || entrega.getEstado() == com.example.backend.model.EstadoEntregaParcial.RESUELTA) continue;
            BigDecimal baseEntrega = BigDecimal.ZERO;
            for (PedidoDTO.LineaEntregaParcialResponse linea : entrega.getProductos()) {
                DetallePedidoDTO guardado = porProducto.get(linea.getProductoId());
                if (guardado == null || guardado.getCantidad() == null || guardado.getCantidad() <= 0
                        || linea.getCantidadAsignada() == null || linea.getCantidadAsignada() <= 0
                        || linea.getCantidadAsignada() > guardado.getCantidad()) {
                    marcarCobrosPorVerificar(entregas);
                    return;
                }
                int acumulada = cantidadAsignadaPorProducto.getOrDefault(linea.getProductoId(), 0)
                        + linea.getCantidadAsignada();
                if (acumulada > guardado.getCantidad()) {
                    marcarCobrosPorVerificar(entregas);
                    return;
                }
                cantidadAsignadaPorProducto.put(linea.getProductoId(), acumulada);
                BigDecimal subtotal = guardado.getSubtotal();
                if (subtotal == null && guardado.getPrecioUnitario() != null) {
                    subtotal = guardado.getPrecioUnitario().multiply(BigDecimal.valueOf(guardado.getCantidad()));
                }
                if (subtotal == null || subtotal.signum() < 0) {
                    marcarCobrosPorVerificar(entregas);
                    return;
                }
                BigDecimal parte = subtotal.multiply(BigDecimal.valueOf(linea.getCantidadAsignada()))
                        .divide(BigDecimal.valueOf(guardado.getCantidad()), 8, java.math.RoundingMode.HALF_UP);
                baseEntrega = baseEntrega.add(parte);
            }
            basePorEntrega.put(entrega.getId(), baseEntrega);
            baseAsignadaTotal = baseAsignadaTotal.add(baseEntrega);
        }
        if (baseAsignadaTotal.signum() <= 0 || basePorEntrega.isEmpty()) {
            marcarCobrosPorVerificar(entregas);
            return;
        }

        BigDecimal acumulado = BigDecimal.ZERO;
        List<String> ids = new ArrayList<>(basePorEntrega.keySet());
        for (int i = 0; i < ids.size(); i++) {
            String entregaId = ids.get(i);
            BigDecimal importe = i == ids.size() - 1
                    ? pedido.getTotal().subtract(acumulado)
                    : pedido.getTotal().multiply(basePorEntrega.get(entregaId))
                            .divide(baseAsignadaTotal, 2, java.math.RoundingMode.DOWN);
            acumulado = acumulado.add(importe);
            for (PedidoDTO.EntregaParcialResponse entrega : entregas) {
                if (entregaId.equals(entrega.getId())) {
                    entrega.setMontoACobrar(importe);
                    entrega.setEstadoCobro(entrega.getEstado() == com.example.backend.model.EstadoEntregaParcial.ENTREGADA
                            ? "PAGADO" : "POR_COBRAR");
                    break;
                }
            }
        }
        entregas.stream().filter(entrega -> !basePorEntrega.containsKey(entrega.getId()))
                .forEach(entrega -> entrega.setEstadoCobro(entrega.getEstado() == com.example.backend.model.EstadoEntregaParcial.ENTREGADA
                        ? "PAGADO" : "POR_VERIFICAR"));
    }

    private void marcarCobrosPorVerificar(List<PedidoDTO.EntregaParcialResponse> entregas) {
        entregas.forEach(entrega -> entrega.setEstadoCobro(entrega.getEstado() == com.example.backend.model.EstadoEntregaParcial.ENTREGADA
                ? "PAGADO" : "POR_VERIFICAR"));
    }

    public Mono<PedidoDTO.AlertasResponse> alertas() {
        return configuracionService.obtener()
                .flatMap(cfg -> pedidoRepository.findAll()
                        .collectList()
                        .flatMap(pedidos -> {
                            Instant ahora = Instant.now();
                            Instant limiteRetraso = ahora.minus(Duration.ofMinutes(cfg.getUmbralRetrasoMinutos()));
                            Instant limiteSinAsignar = ahora.minus(Duration.ofMinutes(cfg.getUmbralSinAsignarMinutos()));

                            List<Pedido> activos = pedidos.stream()
                                    .filter(p -> p.getEstado() != EstadoPedido.ENTREGADO
                                            && p.getEstado() != EstadoPedido.CANCELADO)
                                    .filter(p -> p.getCreadoEn() != null)
                                    .toList();

                            List<Pedido> retrasados = activos.stream()
                                    .filter(p -> p.getCreadoEn().toInstant().isBefore(limiteRetraso))
                                    .toList();

                            List<Pedido> sinAsignar = activos.stream()
                                    .filter(p -> !StringUtils.hasText(p.getRepartidorId()))
                                    .filter(p -> p.getCreadoEn().toInstant().isBefore(limiteSinAsignar))
                                    .toList();

                            return Mono.zip(
                                    enriquecerLista(retrasados),
                                    enriquecerLista(sinAsignar)
                            ).map(t -> new PedidoDTO.AlertasResponse(t.getT1(), t.getT2()));
                        }));
    }

    private Mono<List<PedidoDTO.Response>> enriquecerLista(List<Pedido> pedidos) {
        return Flux.fromIterable(pedidos)
                .concatMap(this::enriquecer)
                .collectList();
    }


    public Mono<PedidoDTO.Response> editar(String pedidoId, String uid, PedidoDTO.EditarRequest request) {
        return buscar(pedidoId)
                .flatMap(pedido -> verificarPropietario(pedido, uid)
                        .then(Mono.defer(() -> {
                            if (pedido.getEstado() != EstadoPedido.PENDIENTE) {
                                return Mono.error(new OperacionInvalidaException(
                                        "Solo se puede editar un pedido mientras está PENDIENTE"
                                ));
                            }

                            pedido.setDireccionEntrega(request.getDireccionEntrega());
                            if (request.getUbicacionEntrega() != null) {
                                pedido.setUbicacionEntrega(mapper.toModel(request.getUbicacionEntrega()));
                            }
                            pedido.setObservaciones(request.getObservaciones());
                            return pedidoRepository.save(pedido);
                        })))
                .flatMap(this::enriquecer);
    }

    public Mono<PedidoDTO.Response> cancelarPorCliente(String pedidoId, String uid) {
        return buscar(pedidoId)
                .flatMap(pedido -> verificarPropietario(pedido, uid)
                        .then(Mono.defer(() -> {
                            if (pedido.getEstado() != EstadoPedido.PENDIENTE
                                    && pedido.getEstado() != EstadoPedido.CONFIRMADO) {
                                return Mono.error(new OperacionInvalidaException(
                                        "Solo puedes cancelar pedidos PENDIENTE o CONFIRMADO"
                                ));
                            }
                            return cambiarEstado(pedidoId, EstadoPedido.CANCELADO, "Cancelado por el cliente");
                        })));
    }

    // =====================================================================
    // Asignación de repartidores
    // =====================================================================

    private Mono<PedidoDTO.Response> asignarCandidatoAutomatico(
            String pedidoId,
            String repartidorId,
            double etaMinutos
    ) {
        return pedidoRepository.findById(pedidoId)
                .flatMap(actual -> repartidorId.equals(actual.getRepartidorId())
                        ? enriquecer(actual)
                        : adquirirLeaseYAsignar(pedidoId, repartidorId, etaMinutos))
                .switchIfEmpty(Mono.defer(() -> adquirirLeaseYAsignar(pedidoId, repartidorId, etaMinutos)));
    }

    private Mono<PedidoDTO.Response> adquirirLeaseYAsignar(
            String pedidoId,
            String repartidorId,
            double etaMinutos
    ) {
        String token = UUID.randomUUID().toString();
        return pedidoRepository.iniciarAsignacion(pedidoId, token)
                .flatMap(iniciado -> {
                    if (!iniciado) {
                        return Mono.error(new OperacionInvalidaException(
                                "El pedido ya está asignado o está siendo procesado para asignación."));
                    }
                    return asignarBajoLease(pedidoId, repartidorId, etaMinutos)
                            .flatMap(response -> pedidoRepository.finalizarAsignacion(pedidoId, token)
                                    .thenReturn(response))
                            .onErrorResume(error -> pedidoRepository.finalizarAsignacion(pedidoId, token)
                                    .onErrorResume(liberacion -> Mono.empty())
                                    .then(Mono.error(error)));
                });
    }

    private Mono<PedidoDTO.Response> asignarBajoLease(
            String pedidoId,
            String repartidorId,
            double etaMinutos
    ) {
        return uidActual()
                .flatMap(uid -> buscar(pedidoId)
                        .flatMap(pedido -> {
                            EstadoPedido e = pedido.getEstado();
                            if (e != EstadoPedido.PENDIENTE
                                    && e != EstadoPedido.CONFIRMADO
                                    && e != EstadoPedido.EN_PREPARACION) {
                                return Mono.error(new OperacionInvalidaException(
                                    "Solo se puede asignar repartidor a pedidos PENDIENTE, CONFIRMADO o EN_PREPARACION"
                                ));
                            }
                            if (repartidorId.equals(pedido.getRepartidorId())) {
                                return Mono.just(pedido);
                            }
                            if (StringUtils.hasText(pedido.getRepartidorId())) {
                                return Mono.error(new OperacionInvalidaException(
                                        "El pedido ya está asignado; usa la operación de reasignación."));
                            }
                            return repartidorService.sincronizarEstados()
                                    .then(repartidorRepository.reclamarDisponible(repartidorId))
                                    .onErrorMap(IllegalStateException.class,
                                            error -> new OperacionInvalidaException(error.getMessage()))
                                    .flatMap(repartidor -> {
                                        String anterior = pedido.getRepartidorId();
                                        pedido.setRepartidorId(repartidor.getId());
                                        pedido.setEntregaAceptada(true);
                                        pedido.setOrdenEntrega(repartidor.getUltimaOrdenEntrega());
                                        pedido.setAsignadoEn(new Date());
                                        pedido.setEtaRutaMinutos(etaMinutos);
                                        pedido.setEstadoAsignacion("ASIGNADO");
                                        pedido.setCodigoMotivoAsignacion(null);
                                        pedido.setDetalleMotivoAsignacion(null);
                                        pedido.setProximoIntentoAsignacion(null);

                                        if (pedido.getEstado() == EstadoPedido.PENDIENTE) {
                                            pedido.setEstado(EstadoPedido.CONFIRMADO);
                                            agregarHistorial(
                                                    pedido,
                                                    EstadoPedido.CONFIRMADO,
                                                    uid,
                                                    "Confirmado al asignar repartidor"
                                            );
                                        }

                                        agregarHistorial(
                                                pedido,
                                                pedido.getEstado(),
                                                uid,
                                                "Repartidor asignado: " + corto(repartidor.getId())
                                        );

                                        return reservarStockVehiculo(pedido)
                                                .then(inicializarProgresoIndividual(pedido))
                                                .then(pedidoRepository.save(pedido))
                                                .flatMap(guardado -> notificarRepartidorAsignado(guardado)
                                                        .then(repartidorRepository.iniciarSiguienteEntrega(guardado.getRepartidorId()))
                                                        .thenReturn(guardado))
                                                .onErrorResume(error -> inventarioVehiculoRepository.liberarReserva(pedido.getId())
                                                        .onErrorResume(compensacion -> Mono.empty())
                                                        .then(pedidoRepository.findById(pedido.getId())
                                                                .filter(guardado -> repartidorId.equals(guardado.getRepartidorId()))
                                                                .flatMap(guardado -> {
                                                                    guardado.setRepartidorId(null);
                                                                    guardado.setEntregaAceptada(false);
                                                                    guardado.setOrdenEntrega(null);
                                                                    guardado.setAsignadoEn(null);
                                                                    return pedidoRepository.save(guardado);
                                                                }).then())
                                                        .then(liberarRepartidorSiLibre(repartidorId))
                                                        .then(Mono.error(error)));
                                    });
                        })
                        .flatMap(this::enriquecer));
    }

    public Mono<PedidoDTO.Response> asignarRepartidorAutomatico(String pedidoId) {
        return buscar(pedidoId)
                .flatMap(pedido -> {
                    if (StringUtils.hasText(pedido.getRepartidorId())) {
                        return Mono.error(new OperacionInvalidaException(
                                "El pedido ya tiene un repartidor asignado"));
                    }
                    if (pedido.getEstado() != EstadoPedido.PENDIENTE
                            && pedido.getEstado() != EstadoPedido.CONFIRMADO
                            && pedido.getEstado() != EstadoPedido.EN_PREPARACION
                            && !(pedido.getModalidadReparto() == com.example.backend.model.ModalidadReparto.MULTIPLE
                            && (pedido.getEstado() == EstadoPedido.ENTREGA_FALLIDA || pedido.getEstado() == EstadoPedido.EN_CAMINO))) {
                        return Mono.error(new OperacionInvalidaException(
                                "El pedido ya no está disponible para asignación"));
                    }
                    Ubicacion destino = pedido.getUbicacionEntrega();
                    if (!coordenadasValidas(destino)) {
                        return Mono.error(new AsignacionPendienteException(
                                "GPS_NO_DISPONIBLE", "El pedido no tiene coordenadas válidas para calcular la ruta"));
                    }
                    java.util.concurrent.atomic.AtomicReference<AsignacionPendienteException> ultimoRechazo =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    return repartidorService.sincronizarEstados()
                            .thenMany(repartidorRepository.findAll()
                                    .filter(repartidor -> repartidor.getEstado() == EstadoRepartidor.DISPONIBLE
                                            || repartidor.getEstado() == EstadoRepartidor.EN_RUTA))
                            .filter(Repartidor::isActivo)
                            .filter(repartidor -> !repartidor.getId().equals(pedido.getUltimoRepartidorIncidenciaId()))
                            .collectList()
                            .flatMap(this::candidatosConGpsYVehiculo)
                            .flatMap(disponibles -> ordenarCandidatosPorEta(disponibles, destino).collectList()
                            .flatMap(ordenados -> {
                                if (pedido.getModalidadReparto() == com.example.backend.model.ModalidadReparto.MULTIPLE) {
                                    return entregaParcialRepository.findByPedidoId(pedidoId).collectList().flatMap(entregas -> {
                                        java.util.Set<String> motosConIncidente = entregas.stream()
                                                .filter(e -> e.getEstado() == com.example.backend.model.EstadoEntregaParcial.RESUELTA)
                                                .map(EntregaParcial::getRepartidorId).collect(java.util.stream.Collectors.toSet());
                                        var elegibles = ordenados.stream()
                                                .filter(r -> !motosConIncidente.contains(r.getKey().getId())).toList();
                                        return intentarAsignacionMultiple(pedido, elegibles, ultimoRechazo.get());
                                    });
                                }
                                return Flux.fromIterable(ordenados)
                                            .concatMap(candidato -> {
                                                Repartidor repartidor = candidato.getKey();
                                                return asignarCandidatoAutomatico(pedidoId, repartidor.getId(), candidato.getValue())
                                                    .doOnError(error -> log.debug(
                                                            "Candidato individual rechazado pedidoId={} repartidorId={} vehiculoId={} motivo={}",
                                                            pedidoId, repartidor.getId(), repartidor.getVehiculoId(), error.getMessage()))
                                                    .onErrorResume(OperacionInvalidaException.class, error ->
                                                            esCandidatoNoElegible(error)
                                                                    ? guardarRechazoYContinuar(ultimoRechazo, error)
                                                                    : Mono.error(error));
                                            })
                                            .next()
                                            .switchIfEmpty(Mono.defer(() -> intentarAsignacionMultiple(pedido, ordenados, ultimoRechazo.get())));
                            }));
                });
    }

    private Mono<PedidoDTO.Response> intentarAsignacionMultiple(
            Pedido pedido, List<Map.Entry<Repartidor, Double>> candidatosOrdenados, AsignacionPendienteException ultimoRechazo) {
        if (entregaParcialRepository == null || candidatosOrdenados.isEmpty()) {
            return Mono.error(ultimoRechazo != null ? ultimoRechazo
                    : new AsignacionPendienteException("SIN_REPARTIDORES", "No hay repartidores elegibles con GPS, vehículo, stock y ruta."));
        }
        return detallePedidoRepository.findByPedidoId(pedido.getId()).collectList().flatMap(detalles -> {
            Map<String, Integer> demanda = new LinkedHashMap<>();
            if (pedido.getModalidadReparto() == com.example.backend.model.ModalidadReparto.MULTIPLE
                    && pedido.getProgresoProductos() != null && !pedido.getProgresoProductos().isEmpty()) {
                return entregaParcialRepository.findByPedidoId(pedido.getId()).collectList().flatMap(entregas -> {
                    Map<String, Integer> asignadasActivas = new HashMap<>();
                    entregas.stream().filter(e -> List.of("ASIGNADA", "PREPARADA", "EN_CAMINO").contains(e.getEstado().name()))
                            .forEach(e -> e.getProductos().forEach(linea -> asignadasActivas.merge(linea.getProductoId(),
                                    Math.max(0, linea.getCantidadAsignada() - linea.getCantidadEntregada()), Math::addExact)));
                    pedido.getProgresoProductos().forEach(item -> {
                        int sinEntregar = Math.max(0, item.getCantidadSolicitada() - item.getCantidadEntregada());
                        int noAsignado = Math.max(0, sinEntregar - asignadasActivas.getOrDefault(item.getProductoId(), 0));
                        if (noAsignado > 0) demanda.put(item.getProductoId(), noAsignado);
                    });
                    return planificarYReservarSaldo(pedido, candidatosOrdenados, ultimoRechazo, demanda);
                });
            }
            detalles.forEach(detalle -> demanda.merge(detalle.getProductoId(), detalle.getCantidad(), Math::addExact));
            return planificarYReservarSaldo(pedido, candidatosOrdenados, ultimoRechazo, demanda);
        });
    }

    private Mono<PedidoDTO.Response> planificarYReservarSaldo(Pedido pedido, List<Map.Entry<Repartidor, Double>> candidatosOrdenados,
            AsignacionPendienteException ultimoRechazo, Map<String, Integer> demanda) {
            if (demanda.isEmpty()) return Mono.error(new AsignacionPendienteException(
                    "PEDIDO_SIN_PRODUCTOS", "El pedido no contiene productos asignables."));
            return Flux.fromIterable(candidatosOrdenados)
                    .filter(candidato -> StringUtils.hasText(candidato.getKey().getVehiculoId()))
                    .concatMap(candidato -> {
                        Repartidor repartidor = candidato.getKey();
                        return inventarioVehiculoRepository.listarPorVehiculo(repartidor.getVehiculoId())
                            .collectList().map(stocks -> {
                                Map<String, Integer> disponible = new LinkedHashMap<>();
                                for (var stock : stocks) {
                                    if (demanda.containsKey(stock.getProductoId())) {
                                        if (disponible.put(stock.getProductoId(), Math.max(0, stock.getDisponible())) != null) {
                                            return null;
                                        }
                                    }
                                }
                                return new PlanificadorRepartoMultiple.Candidato(repartidor.getId(),
                                        repartidor.getVehiculoId(), candidato.getValue(), disponible);
                            }).onErrorResume(error -> Mono.empty());
                    })
                    .filter(java.util.Objects::nonNull)
                    .collectList()
                    .flatMap(candidatos -> {
                        List<PlanificadorRepartoMultiple.Asignacion> plan =
                                PlanificadorRepartoMultiple.planificar(demanda, candidatos);
                        if (plan.isEmpty()) return Mono.error(new AsignacionPendienteException(
                                "STOCK_COMBINADO_INSUFICIENTE", "Ninguna moto cubre el pedido completo y el stock combinado libre no alcanza."));
                        String token = UUID.randomUUID().toString();
                        return pedidoRepository.iniciarAsignacion(pedido.getId(), token)
                                .flatMap(iniciado -> {
                                    if (!iniciado) return Mono.error(new AsignacionPendienteException(
                                            "ASIGNACION_EN_CURSO", "El pedido ya se está asignando en otra instancia."));
                                    return inventarioVehiculoRepository.reservarPlanMultiple(pedido.getId(), token, demanda, plan)
                                            .flatMap(entregas -> pedidoRepository.finalizarAsignacion(pedido.getId(), token)
                                                    .then(Flux.fromIterable(entregas)
                                                            .flatMap(entrega -> repartidorRepository.findById(entrega.getRepartidorId())
                                                                    .flatMap(repartidor -> notificacionService.crearAsignacionPedido(
                                                                            repartidor.getUsuarioId(), pedido.getId(),
                                                                            pedido.getNumeroComercial() == null ? pedido.getId() : pedido.getNumeroComercial(),
                                                                            "parcial:" + entrega.getId()))
                                                                    .onErrorResume(error -> {
                                                                        log.warn("No se pudo notificar la entrega parcial {}", entrega.getId(), error);
                                                                        return Mono.empty();
                                                                    }))
                                                            .then(buscar(pedido.getId()))))
                                            .onErrorResume(error -> pedidoRepository.finalizarAsignacion(pedido.getId(), token)
                                                    .onErrorResume(ignorado -> Mono.empty()).then(Mono.error(error)));
                                })
                                .flatMap(this::enriquecer);
                    });
    }

    private Mono<PedidoDTO.Response> guardarRechazoYContinuar(
            java.util.concurrent.atomic.AtomicReference<AsignacionPendienteException> ultimoRechazo,
            OperacionInvalidaException error) {
        if (error instanceof AsignacionPendienteException pendiente) ultimoRechazo.set(pendiente);
        return Mono.empty();
    }

    /**
     * Reintenta asignar pedidos vigentes cuando un repartidor reporta GPS
     * o se pone disponible después de que se creó el pedido.
     */
    private boolean esCandidatoNoElegible(OperacionInvalidaException error) {
        if (error instanceof AsignacionPendienteException pendiente) {
            // Los rechazos estructurados corresponden al candidato actual; conservar
            // el código en el pedido en espera y continuar probando otros candidatos.
            return pendiente.getCodigo() != null && !pendiente.getCodigo().isBlank();
        }
        if (error.getMessage() == null) return false;
        String normalizado = Normalizer.normalize(error.getMessage().toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        return normalizado.contains("no esta activo")
                || normalizado.contains("repartidor no elegible para recibir pedidos")
                || normalizado.contains("maximo de entregas activas")
                || normalizado.contains("stock insuficiente")
                || normalizado.contains("no tiene stock")
                || normalizado.contains("vehiculo asignado no esta disponible")
                || normalizado.contains("ubicacion gps del repartidor");
    }
    private Mono<List<Repartidor>> candidatosConGpsYVehiculo(List<Repartidor> disponibles) {
        if (disponibles.isEmpty()) return Mono.error(new AsignacionPendienteException(
                "SIN_REPARTIDORES", "No hay repartidores habilitados para recibir este pedido."));
        var recientes = disponibles.stream().filter(r ->
                GpsElegibilidad.ubicacionReciente(r.getUbicacionActual(), gpsMaxAgeMinutes)).toList();
        if (recientes.isEmpty()) return Mono.error(new AsignacionPendienteException(
                "GPS_DESACTUALIZADO", "Ningún repartidor elegible tiene GPS reciente."));
        if (vehiculoRepository == null) return Mono.just(recientes);
        return Flux.fromIterable(recientes).filterWhen(r -> vehiculoRepository.findById(r.getVehiculoId())
                        .map(v -> v.isActivo() && r.getId().equals(v.getRepartidorId())
                                && com.example.backend.model.EstadoOperativoVehiculo.permiteAsignacion(v.getEstadoOperativo()))
                        .defaultIfEmpty(false))
                .collectList().flatMap(operativos -> operativos.isEmpty()
                        ? Mono.error(new AsignacionPendienteException(
                                "VEHICULO_NO_DISPONIBLE", "Los repartidores con GPS reciente no tienen vehículo operativo asignado."))
                        : Mono.just(operativos));
    }

    private Flux<Map.Entry<Repartidor, Double>> ordenarCandidatosPorEta(List<Repartidor> disponibles, Ubicacion destino) {
        if (osrmService == null) {
            return Flux.error(new AsignacionPendienteException(
                    "OSRM_NO_DISPONIBLE", "No se puede asignar sin una ruta OSRM válida"));
        }
        UbicacionDTO destinoDto = new UbicacionDTO(destino.getLatitud(), destino.getLongitud());
        return osrmService.compararRepartidores(destinoDto)
                .flatMapMany(comparacion -> {
            List<CompararRepartidoresDTO.ResultadoRepartidorDTO> conRutaDirecta = comparacion.repartidores().stream()
                            .filter(fila -> fila.duracionMinutos() != null)
                            .sorted(Comparator.comparing(CompararRepartidoresDTO.ResultadoRepartidorDTO::duracionMinutos))
                            .filter(fila -> disponibles.stream()
                                    .anyMatch(repartidor -> fila.repartidorId().equals(repartidor.getId())))
                            .distinct()
                            .limit(10)
                            .toList();
                    if (conRutaDirecta.isEmpty()) {
                        var resultados = comparacion.repartidores().stream().filter(fila -> disponibles.stream()
                                .anyMatch(r -> r.getId().equals(fila.repartidorId()))).toList();
                        if (resultados.isEmpty()) return Flux.empty();
                        if (resultados.stream().allMatch(f -> "DESTINO_FUERA_COBERTURA".equals(f.estado())))
                            return Flux.error(new AsignacionPendienteException("DESTINO_FUERA_COBERTURA",
                                    "El destino está fuera de la cobertura vial."));
                        if (resultados.stream().allMatch(f -> "VEHICULO_NO_COMPATIBLE".equals(f.estado())))
                            return Flux.error(new AsignacionPendienteException("VEHICULO_NO_COMPATIBLE",
                                    "Los vehículos elegibles no tienen un perfil de ruta compatible."));
                        return Flux.error(new AsignacionPendienteException("SIN_RUTA",
                                "No se encontró una ruta vial para los repartidores elegibles."));
                    }
                    java.util.concurrent.atomic.AtomicReference<OsrmOperationalException> falloTemporal =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    return Flux.fromIterable(conRutaDirecta)
                            .flatMap(fila -> {
                                Repartidor repartidor = disponibles.stream()
                                        .filter(item -> fila.repartidorId().equals(item.getId()))
                                        .findFirst().orElseThrow();
                                return estimarCumplimientoConCola(repartidor, destinoDto, fila.duracionMinutos())
                                        .map(minutos -> Map.entry(repartidor, minutos))
                                        .doOnError(OsrmOperationalException.class, falloTemporal::set)
                                        .onErrorResume(ApiException.class, error -> error.getStatus() == HttpStatus.NOT_FOUND
                                                ? Mono.empty() : Mono.error(error));
                            })
                            .sort(Map.Entry.comparingByValue())
                            .switchIfEmpty(Mono.defer(() -> {
                                OsrmOperationalException transitorio = falloTemporal.get();
                                return Mono.error(transitorio != null ? transitorio : new AsignacionPendienteException(
                                        "SIN_RUTA", "No se encontró una ruta válida para las paradas de los repartidores."));
                            }));
                });
    }

    private Mono<Double> estimarCumplimientoConCola(
            Repartidor repartidor, UbicacionDTO destino, Double tiempoDirectoMinutos) {
        return colaOperativa(repartidor.getId()).flatMap(cola -> {
                    if (cola.isEmpty()) return Mono.just(tiempoDirectoMinutos);
                    List<UbicacionDTO> paradas = new ArrayList<>();
                    paradas.add(new UbicacionDTO(
                            repartidor.getUbicacionActual().getLatitud(),
                            repartidor.getUbicacionActual().getLongitud()));
                    cola.stream().map(parada -> parada.pedido().getUbicacionEntrega())
                            .filter(this::coordenadasValidas)
                            .map(ubicacion -> new UbicacionDTO(ubicacion.getLatitud(), ubicacion.getLongitud()))
                            .forEach(paradas::add);
                    paradas.add(destino);
                    return osrmService.calcularDuracionSecuencial(paradas, repartidor);
                });
    }

    Mono<List<ColaOperativa.Parada>> colaOperativa(String repartidorId) {
        var individuales = pedidoRepository.findByRepartidorId(repartidorId).collectList();
        if (entregaParcialRepository == null) return individuales.map(p -> ColaOperativa.ordenar(p, List.of(), Map.of()));
        var parciales = entregaParcialRepository.findByRepartidorId(repartidorId)
                .filter(e -> e.getEstado() == EstadoEntregaParcial.EN_CAMINO || e.getEstado() == EstadoEntregaParcial.ASIGNADA
                        || e.getEstado() == EstadoEntregaParcial.PREPARADA).collectList();
        return Mono.zip(individuales, parciales).flatMap(datos -> Flux.fromIterable(datos.getT2())
                .map(EntregaParcial::getPedidoId).distinct().flatMap(pedidoRepository::findById, 8)
                .collectMap(Pedido::getId)
                .map(padres -> ColaOperativa.ordenar(datos.getT1(), datos.getT2(), padres)));
    }

    public Mono<Void> asignarPedidosSinRepartidor() {
        return asignarPedidosSinRepartidor(false);
    }

    /** Reevalúa sin backoff después de que un evento real libera una moto. */
    public Mono<Void> reevaluarColaPendientePorEvento() {
        return asignarPedidosSinRepartidor(true);
    }

    private Mono<Void> asignarPedidosSinRepartidor(boolean ignorarBackoff) {
        String token = UUID.randomUUID().toString();
        return pedidoRepository.iniciarLeaseCola(token)
                .flatMap(adquirido -> {
                    if (!adquirido) return Mono.empty();
                    return procesarColaPendiente(ignorarBackoff)
                            .timeout(Duration.ofSeconds(120))
                            .then(pedidoRepository.liberarLeaseCola(token))
                            .onErrorResume(error -> pedidoRepository.liberarLeaseCola(token)
                                    .onErrorResume(liberacion -> {
                                        log.error("No se pudo liberar el lease de la cola de pedidos", liberacion);
                                        return Mono.empty();
                                    })
                                    .then(Mono.error(error)));
                });
    }

    private Mono<Void> procesarColaPendiente(boolean ignorarBackoff) {
        Date ahora = new Date();
        return pedidoRepository.findAll()
                .filter(pedido -> !StringUtils.hasText(pedido.getRepartidorId()))
                .filter(pedido -> pedido.getEstado() == EstadoPedido.PENDIENTE
                        || pedido.getEstado() == EstadoPedido.CONFIRMADO
                        || pedido.getEstado() == EstadoPedido.EN_PREPARACION
                        || (pedido.getModalidadReparto() == com.example.backend.model.ModalidadReparto.MULTIPLE
                        && pedido.getEstado() == EstadoPedido.ENTREGA_FALLIDA))
                .filter(pedido -> !"REQUIERE_REVISION".equals(pedido.getEstadoAsignacion()))
                .filter(pedido -> ignorarBackoff || pedido.getProximoIntentoAsignacion() == null
                        || !pedido.getProximoIntentoAsignacion().after(ahora))
                .filter(pedido -> coordenadasValidas(pedido.getUbicacionEntrega()))
                .collectList()
                .flatMapMany(pedidos -> {
                    pedidos.sort(Comparator.comparing(Pedido::getCreadoEn,
                                    Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(Pedido::getId, Comparator.nullsLast(Comparator.naturalOrder())));
                    return Flux.fromIterable(pedidos);
                })
                .concatMap(pedido -> asignarRepartidorAutomatico(pedido.getId())
                        .timeout(Duration.ofMillis(Math.max(1000L, timeoutReintentoPorPedidoMs)))
                        .onErrorResume(error -> {
                            log.warn("No se pudo reintentar la asignación del pedido {}", pedido.getId(), error);
                            return registrarFalloAsignacion(pedido.getId(), error)
                                    .onErrorResume(registroError -> {
                                        log.error("No se pudo guardar el motivo del pedido {}; queda para el siguiente ciclo",
                                                pedido.getId(), registroError);
                                        return Mono.empty();
                                    })
                                    .then(Mono.<PedidoDTO.Response>empty());
                        }))
                .then();
    }

    private boolean coordenadasValidas(Ubicacion ubicacion) {
        return ubicacion != null
                && ubicacion.getLatitud() != null
                && ubicacion.getLongitud() != null
                && Double.isFinite(ubicacion.getLatitud())
                && Double.isFinite(ubicacion.getLongitud())
                && ubicacion.getLatitud() >= -90 && ubicacion.getLatitud() <= 90
                && ubicacion.getLongitud() >= -180 && ubicacion.getLongitud() <= 180;
    }

    public Mono<PedidoDTO.Response> cambiarEstado(String pedidoId, EstadoPedido nuevoEstado) {
        return cambiarEstado(pedidoId, nuevoEstado, null);
    }

    public Mono<PedidoDTO.Response> cambiarEstado(String pedidoId, EstadoPedido nuevoEstado, String comentario) {
        return cambiarEstado(pedidoId, nuevoEstado, comentario, null, null);
    }

    private Mono<PedidoDTO.Response> cambiarEstado(String pedidoId, EstadoPedido nuevoEstado, String comentario,
                                                   String entregaEsperada, String repartidorEsperado) {
        return uidActual()
                .flatMap(uid -> buscar(pedidoId)
                        .flatMap(pedido -> {
                            if (pedido.getEstado() == nuevoEstado) return enriquecer(pedido);
                            return validarTransicion(pedido, nuevoEstado)
                                    .doOnNext(actualizado -> agregarHistorial(actualizado, nuevoEstado, uid, comentario))
                                    .flatMap(actualizado -> aplicarEfectosSecundarios(actualizado, nuevoEstado,
                                            entregaEsperada, repartidorEsperado))
                                    .flatMap(actualizado -> notificarCliente(
                                            actualizado,
                                            "Actualizacion de tu pedido",
                                            "Tu pedido #" + corto(actualizado.getId()) + " ahora esta " + nuevoEstado.name()
                                    ).thenReturn(actualizado))
                                    .flatMap(this::enriquecer);
                        }));
    }

    /** Cancellation tied to a verified reservation; the reservation service checks caller access first. */
    public Mono<PedidoDTO.Response> cancelarDesdeReservacion(String pedidoId, String reservacionId) {
        return buscar(pedidoId).flatMap(pedido -> {
            if (pedido.getObservaciones() == null || !pedido.getObservaciones().contains("Reserva programada ID: " + reservacionId))
                return Mono.error(new ApiException(HttpStatus.CONFLICT, "El pedido no corresponde a esta reservaci?n."));
            if (pedido.getEstado() == EstadoPedido.CANCELADO) return enriquecer(pedido);
            if (pedido.getEstado() == EstadoPedido.ENTREGADO)
                return Mono.error(new OperacionInvalidaException("El pedido ya fue entregado y no se puede cancelar."));
            return cambiarEstado(pedidoId, EstadoPedido.CANCELADO, "Cancelaci?n de reservaci?n " + reservacionId);
        });
    }

    public Mono<PedidoDTO.Response> validar(String pedidoId) {
        return buscar(pedidoId)
                .flatMap(pedido -> {
                    if (pedido.getEstado() == EstadoPedido.CONFIRMADO) {
                        return enriquecer(pedido);
                    }
                    if (pedido.getEstado() != EstadoPedido.PENDIENTE) {
                        return Mono.error(new OperacionInvalidaException(
                                "Solo se puede validar un pedido PENDIENTE; estado actual: " + pedido.getEstado()
                        ));
                    }
                    // A confirmation must follow a successful assignment and its stock reservation.
                    // Validation retries assignment instead of changing the commercial state directly.
                    return asignarRepartidorAutomatico(pedidoId)
                            .onErrorResume(error -> registrarFalloAsignacion(pedidoId, error)
                                    .onErrorResume(registroError -> {
                                        log.error("Could not persist assignment failure for order {}", pedidoId, registroError);
                                        return Mono.empty();
                                    })
                                    .then(buscar(pedidoId).flatMap(this::enriquecer)));
                });
    }

    public Mono<PedidoDTO.Response> cambiarEstadoComo(String pedidoId,
                                                      EstadoPedido nuevoEstado,
                                                      String comentario,
                                                      String uid,
                                                      Rol rol,
                                                      String entregaEsperada) {
        if (rol != Rol.REPARTIDOR) {
            return cambiarEstado(pedidoId, nuevoEstado, comentario);
        }

        if (nuevoEstado == EstadoPedido.CANCELADO) {
            return repartidorDe(uid).flatMap(repartidor -> buscar(pedidoId).flatMap(pedido -> {
                if (pedido.getModalidadReparto() == com.example.backend.model.ModalidadReparto.MULTIPLE) {
                    return entregaParcialRepository.findByPedidoId(pedidoId)
                            .filter(entrega -> repartidor.getId().equals(entrega.getRepartidorId())
                                    && entrega.getEstado() == EstadoEntregaParcial.EN_CAMINO
                                    && (entregaEsperada == null || entregaEsperada.equals(entrega.getId())))
                            .next().switchIfEmpty(Mono.error(new ApiException(
                                    entregaEsperada == null ? HttpStatus.FORBIDDEN : HttpStatus.CONFLICT,
                                    "Solo el repartidor del intento activo puede solicitar la cancelación.")))
                            .flatMap(e -> cambiarEstado(pedidoId, EstadoPedido.CANCELADO, comentario, e.getId(), repartidor.getId()));
                }
                return verificarRepartidorAsignado(pedido, uid)
                        .then(pedido.getEstado() == EstadoPedido.EN_CAMINO
                                ? cambiarEstado(pedidoId, EstadoPedido.CANCELADO, comentario)
                                : Mono.error(new OperacionInvalidaException("Solo se puede cancelar desde una entrega en camino.")));
            }));
        }

        if (nuevoEstado != EstadoPedido.EN_CAMINO && nuevoEstado != EstadoPedido.ENTREGADO) {
            return Mono.error(new ApiException(
                    HttpStatus.FORBIDDEN,
                    "El repartidor solo puede marcar EN_CAMINO o ENTREGADO"
            ));
        }

        return buscar(pedidoId)
                .flatMap(pedido -> verificarRepartidorAsignado(pedido, uid)
                        .then((nuevoEstado == EstadoPedido.EN_CAMINO || nuevoEstado == EstadoPedido.ENTREGADO
                                || nuevoEstado == EstadoPedido.ENTREGA_FALLIDA)
                                ? validarSiguienteEntrega(pedido) : Mono.empty())
                        .then(Mono.defer(() -> {
                            if (nuevoEstado == EstadoPedido.EN_CAMINO
                                    && pedido.getEstado() == EstadoPedido.CONFIRMADO) {
                                return cambiarEstado(
                                                pedidoId,
                                                EstadoPedido.EN_PREPARACION,
                                                "Pedido pasa a preparación antes de salir a ruta"
                                        )
                                        .then(cambiarEstado(pedidoId, nuevoEstado, comentario));
                            }
                            return cambiarEstado(pedidoId, nuevoEstado, comentario);
                        })));
    }

    /** Evita que el repartidor adelante paradas de su cola persistente. */
    private Mono<Void> validarSiguienteEntrega(Pedido pedido) {
        if (!StringUtils.hasText(pedido.getRepartidorId())) {
            return Mono.error(new ApiException(HttpStatus.FORBIDDEN, "El pedido no tiene repartidor asignado."));
        }
        return pedidoRepository.findByRepartidorId(pedido.getRepartidorId())
                .filter(item -> item.getEstado() != EstadoPedido.ENTREGADO
                        && item.getEstado() != EstadoPedido.CANCELADO)
                .sort(Comparator.comparing(Pedido::getOrdenEntrega,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Pedido::getCreadoEn,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .next()
                .filter(siguiente -> pedido.getId().equals(siguiente.getId()))
                .switchIfEmpty(Mono.error(new OperacionInvalidaException(
                        "Debes completar primero la siguiente entrega de tu cola.")))
                .then();
    }

    public Mono<PedidoDTO.Response> rechazar(String pedidoId, String observaciones) {
        return buscar(pedidoId)
                .flatMap(pedido -> {
                    if (pedido.getEstado() == EstadoPedido.CANCELADO) {
                        return enriquecer(pedido);
                    }
                    if (pedido.getEstado() != EstadoPedido.PENDIENTE
                            && pedido.getEstado() != EstadoPedido.CONFIRMADO) {
                        return Mono.error(new OperacionInvalidaException(
                                "Solo se puede rechazar un pedido PENDIENTE o CONFIRMADO; estado actual: "
                                        + pedido.getEstado()
                        ));
                    }

                    return cambiarEstado(
                            pedidoId,
                            EstadoPedido.CANCELADO,
                            "Rechazado por supervisión: " + observaciones
                    );
                });
    }

    private Mono<Pedido> validarTransicion(Pedido pedido, EstadoPedido nuevoEstado) {
        if (pedido.getEstado() == EstadoPedido.PENDIENTE
                && nuevoEstado == EstadoPedido.CONFIRMADO) {
            return Mono.error(new OperacionInvalidaException(
                    "No se puede confirmar sin asignacion y reserva de inventario. Reintente la asignacion del pedido."
            ));
        }

        EnumSet<EstadoPedido> permitidos = EnumSet.noneOf(EstadoPedido.class);
        permitidos.addAll(List.of(siguientesEstados(pedido.getEstado())));

        if (!permitidos.contains(nuevoEstado)) {
            return Mono.error(new OperacionInvalidaException(
                    "No se puede pasar de " + pedido.getEstado() + " a " + nuevoEstado
            ));
        }

        pedido.setEstado(nuevoEstado);

        if (nuevoEstado == EstadoPedido.ENTREGADO) {
            pedido.setEntregadoEn(new Date());
        }

        return Mono.just(pedido);
    }

    private EstadoPedido[] siguientesEstados(EstadoPedido actual) {
        return switch (actual) {
            case PENDIENTE -> new EstadoPedido[]{
                    EstadoPedido.CONFIRMADO,
                    EstadoPedido.CANCELADO
            };
            case CONFIRMADO -> new EstadoPedido[]{
                    EstadoPedido.EN_PREPARACION,
                    EstadoPedido.CANCELADO
            };
            case EN_PREPARACION -> new EstadoPedido[]{
                    EstadoPedido.EN_CAMINO,
                    EstadoPedido.CANCELADO
            };
            case EN_CAMINO -> new EstadoPedido[]{
                    EstadoPedido.ENTREGADO,
                    EstadoPedido.ENTREGA_FALLIDA,
                    EstadoPedido.CANCELADO
            };
            case ENTREGA_FALLIDA -> new EstadoPedido[]{
                    EstadoPedido.EN_CAMINO,
                    EstadoPedido.CANCELADO
            };
            case ENTREGADO, CANCELADO -> new EstadoPedido[]{};
        };
    }

    private Mono<Pedido> aplicarEfectosSecundarios(Pedido pedido, EstadoPedido nuevoEstado,
                                                  String entregaEsperada, String repartidorEsperado) {
        if (nuevoEstado == EstadoPedido.CANCELADO && pedido.getModalidadReparto() == com.example.backend.model.ModalidadReparto.MULTIPLE) {
            // La transacción guarda el pedido sin sobrescribir el progreso de las partes ya confirmadas.
            return inventarioVehiculoRepository.cancelarPlanMultiple(pedido, entregaEsperada, repartidorEsperado)
                    .then(buscar(pedido.getId()));
        }
        Mono<Void> movimientoStock;
        if (nuevoEstado == EstadoPedido.CANCELADO) {
            movimientoStock = reponerReservaPlantaLegada(pedido)
                    .then(inventarioVehiculoRepository.liberarReserva(pedido.getId()));
        } else if (nuevoEstado == EstadoPedido.ENTREGADO) {
            movimientoStock = inventarioVehiculoRepository.confirmarEntregaPedido(pedido.getId());
        } else {
            movimientoStock = Mono.empty();
        }

        return movimientoStock.then(pedidoRepository.save(pedido))
                .flatMap(guardado -> {
                    Mono<Void> efectos = Mono.empty();

                    if (StringUtils.hasText(guardado.getRepartidorId())) {
                        EstadoRepartidor estadoRepartidor = switch (nuevoEstado) {
                            case EN_CAMINO -> EstadoRepartidor.EN_RUTA;
                            case ENTREGADO, CANCELADO -> EstadoRepartidor.DISPONIBLE;
                            default -> null;
                        };

                        if (estadoRepartidor != null) {
                            efectos = efectos.then(estadoRepartidor == EstadoRepartidor.DISPONIBLE
                                    ? liberarRepartidorSiLibre(guardado.getRepartidorId())
                                    : actualizarEstadoRepartidor(guardado.getRepartidorId(), estadoRepartidor).then());
                        }
                    }

                    return efectos
                            .then(nuevoEstado == EstadoPedido.ENTREGADO
                                    ? repartidorRepository.iniciarSiguienteEntrega(guardado.getRepartidorId())
                                            .then(reevaluarColaPendientePorEvento()
                                                    .onErrorResume(error -> {
                                                        log.error("La entrega {} se completó, pero falló la reevaluación inmediata de la cola",
                                                                guardado.getId(), error);
                                                        return Mono.empty();
                                                    }))
                                            .then(notificarSiguienteEntrega(guardado.getRepartidorId()))
                                    : Mono.empty())
                            .thenReturn(guardado);
        });
    }

    private Mono<Void> notificarSiguienteEntrega(String repartidorId) {
        if (!StringUtils.hasText(repartidorId)) return Mono.empty();
        return pedidoRepository.findByRepartidorId(repartidorId)
                .filter(pedido -> pedido.getEstado() != EstadoPedido.ENTREGADO
                        && pedido.getEstado() != EstadoPedido.CANCELADO)
                .collectList()
                .flatMap(pedidos -> pedidos.stream()
                        .sorted(Comparator.comparing(Pedido::getOrdenEntrega,
                                        Comparator.nullsLast(Comparator.naturalOrder()))
                                .thenComparing(Pedido::getCreadoEn,
                                        Comparator.nullsLast(Comparator.naturalOrder()))
                                .thenComparing(Pedido::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                        .findFirst()
                        .map(siguiente -> repartidorRepository.findById(repartidorId)
                                .flatMap(repartidor -> notificacionService.crear(
                                        repartidor.getUsuarioId(),
                                        "Siguiente entrega lista",
                                        "Continúa con el pedido #" + corto(siguiente.getId()) + " en " + siguiente.getDireccionEntrega() + "."
                                )))
                        .orElseGet(Mono::empty))
                .onErrorResume(error -> {
                    log.warn("No se pudo notificar la siguiente entrega del repartidor {}", repartidorId, error);
                    return Mono.empty();
                });
    }

    private Mono<Void> liberarRepartidorSiLibre(String repartidorId) {
        if (!StringUtils.hasText(repartidorId)) {
            return Mono.empty();
        }
        return pedidoRepository.findByRepartidorId(repartidorId)
                .filter(pedido -> pedido.getEstado() != EstadoPedido.ENTREGADO
                        && pedido.getEstado() != EstadoPedido.CANCELADO)
                .hasElements()
                .flatMap(tienePedidosActivos -> tienePedidosActivos ? Mono.just(true)
                        : entregaParcialRepository.findByRepartidorId(repartidorId)
                                .filter(entrega -> entrega.getEstado() != com.example.backend.model.EstadoEntregaParcial.ENTREGADA
                                        && entrega.getEstado() != com.example.backend.model.EstadoEntregaParcial.CANCELADA
                                        && entrega.getEstado() != com.example.backend.model.EstadoEntregaParcial.RESUELTA)
                                .hasElements())
                .flatMap(tieneObligaciones -> {
                    if (tieneObligaciones) return Mono.empty();
                    return repartidorRepository.findById(repartidorId)
                            .filter(Repartidor::isActivo)
                            .flatMap(repartidor -> StringUtils.hasText(repartidor.getVehiculoId())
                                    ? vehiculoRepository.findById(repartidor.getVehiculoId())
                                            .filter(vehiculo -> vehiculo.isActivo()
                                                    && repartidorId.equals(vehiculo.getRepartidorId())
                                                    && com.example.backend.model.EstadoOperativoVehiculo.permiteAsignacion(
                                                            com.example.backend.model.EstadoOperativoVehiculo.resolver(vehiculo.getEstadoOperativo(), null)))
                                            .flatMap(vehiculo -> actualizarEstadoRepartidor(repartidorId,
                                                    EstadoRepartidor.DISPONIBLE).then())
                                    : Mono.empty());
                });
    }

    private Mono<Void> reservarStockVehiculo(Pedido pedido) {
        if (!StringUtils.hasText(pedido.getRepartidorId())) {
            return Mono.empty();
        }
        return detallePedidoRepository.findByPedidoId(pedido.getId())
                .collectList()
                .flatMap(detalles -> {
                    Map<String, Integer> cantidades = new LinkedHashMap<>();
                    for (DetallePedido detalle : detalles) {
                        cantidades.merge(detalle.getProductoId(), detalle.getCantidad(), Math::addExact);
                    }
                    if (cantidades.isEmpty()) {
                        return Mono.empty();
                    }
                    return vehiculoRepository.findByField("repartidorId", pedido.getRepartidorId())
                            .next()
                            .switchIfEmpty(Mono.error(new OperacionInvalidaException(
                                    "El repartidor no tiene un vehículo asignado.")))
                            .flatMap(vehiculo -> inventarioVehiculoRepository.reservarParaPedido(
                                    pedido.getId(),
                                    vehiculo.getId(),
                                    pedido.getRepartidorId(),
                                    cantidades
                            ));
                })
                .onErrorMap(IllegalStateException.class,
                        error -> new OperacionInvalidaException(error.getMessage()));
    }

    private Mono<Void> inicializarProgresoIndividual(Pedido pedido) {
        return detallePedidoRepository.findByPedidoId(pedido.getId()).collectList().doOnNext(detalles -> {
            Map<String, Integer> cantidades = new LinkedHashMap<>();
            detalles.forEach(detalle -> cantidades.merge(detalle.getProductoId(), detalle.getCantidad(), Math::addExact));
            pedido.setModalidadReparto(com.example.backend.model.ModalidadReparto.INDIVIDUAL);
            pedido.setProgresoProductos(cantidades.entrySet().stream()
                    .map(entrada -> new com.example.backend.model.ProgresoProductoPedido(
                            entrada.getKey(), entrada.getValue(), entrada.getValue(), 0, entrada.getValue()))
                    .toList());
        }).then();
    }

    private Mono<Repartidor> actualizarEstadoRepartidor(String repartidorId, EstadoRepartidor estado) {
        return repartidorRepository.actualizarEstado(repartidorId, estado)
                .then(repartidorRepository.findById(repartidorId));
    }

    private Mono<Void> reponerReservaPlantaLegada(Pedido pedido) {
        return detallePedidoRepository.findByPedidoId(pedido.getId())
                .collectList()
                .flatMap(detalles -> {
                    Map<String, Integer> cantidades = new LinkedHashMap<>();
                    for (DetallePedido detalle : detalles) {
                        cantidades.merge(detalle.getProductoId(), detalle.getCantidad(), Math::addExact);
                    }
                    return inventarioService.reponerReservaPlantaLegada(pedido.getId(), cantidades);
                });
    }

    private Mono<Void> notificarCliente(Pedido pedido, String titulo, String mensaje) {
        if (!StringUtils.hasText(pedido.getClienteId())) {
            return Mono.empty();
        }

        return clienteRepository.findById(pedido.getClienteId())
                .flatMap(cliente -> notificacionService.crear(
                        cliente.getUsuarioId(),
                        titulo,
                        mensaje
                ))
                .onErrorResume(e -> Mono.empty())
                .then();
    }


    private Mono<Void> notificarRepartidorAsignado(Pedido pedido) {
        if (!StringUtils.hasText(pedido.getRepartidorId())) return Mono.empty();
        return repartidorRepository.findById(pedido.getRepartidorId())
                .flatMap(repartidor -> notificacionService.crearAsignacionPedido(
                        repartidor.getUsuarioId(), pedido.getId(),
                        StringUtils.hasText(pedido.getNumeroComercial()) ? pedido.getNumeroComercial() : "#" + corto(pedido.getId()),
                        "individual:" + pedido.getId() + ":" + repartidor.getId() + ":"
                                + (pedido.getAsignadoEn() == null ? "sin-fecha" : pedido.getAsignadoEn().getTime())))
                .onErrorResume(error -> {
                    log.warn("No se pudo notificar la asignación del pedido {}", pedido.getId(), error);
                    return Mono.empty();
                });
    }

    public Mono<PedidoDTO.Response> registrarLlegada(String pedidoId, String uid) {
        return buscar(pedidoId)
                .flatMap(pedido -> verificarRepartidorAsignado(pedido, uid)
                        .then(Mono.defer(() -> {
                            if (pedido.getEstado() != EstadoPedido.EN_CAMINO) {
                                return Mono.error(new OperacionInvalidaException(
                                        "Solo puedes marcar llegada en un pedido EN_CAMINO"
                                ));
                            }
                            return pedidoRepository.registrarLlegada(pedidoId, uid)
                                    .onErrorMap(IllegalStateException.class,
                                            error -> new OperacionInvalidaException(error.getMessage()))
                                    .flatMap(registrada -> pedidoRepository.findById(pedidoId)
                                            .flatMap(actual -> (registrada
                                                    ? notificarCliente(actual, "Tu repartidor llego",
                                                            "Tu pedido #" + corto(actual.getId()) + " esta en la puerta.")
                                                    : Mono.empty())
                                                    .then(enriquecer(actual))));
                        })));
    }

    public Mono<PedidoDTO.Response> iniciarEntregaParcial(String pedidoId, String entregaId, String uid) {
        return entregaParcialRepository.transicionar(pedidoId, entregaId, uid,
                        com.example.backend.model.EstadoEntregaParcial.EN_CAMINO, null, false)
                .then(buscar(pedidoId)).flatMap(this::enriquecer);
    }

    public Mono<PedidoDTO.Response> registrarLlegadaParcial(String pedidoId, String entregaId, String uid) {
        return entregaParcialRepository.transicionar(pedidoId, entregaId, uid,
                        com.example.backend.model.EstadoEntregaParcial.EN_CAMINO, null, true)
                .then(buscar(pedidoId)).flatMap(this::enriquecer);
    }

    public Mono<PedidoDTO.Response> registrarEntregaParcialFallida(
            String pedidoId, String entregaId, String uid, PedidoDTO.EntregaFallidaRequest request) {
        if (request.getTipo() == null) {
            return entregaParcialRepository.transicionar(pedidoId, entregaId, uid,
                            com.example.backend.model.EstadoEntregaParcial.FALLIDA, request.getMotivo(), false)
                    .flatMap(entrega -> repartidorRepository.iniciarSiguienteEntrega(entrega.getRepartidorId())
                            .onErrorResume(error -> Mono.empty()).then(buscar(pedidoId))).flatMap(this::enriquecer);
        }
        boolean productoDanado = request.getTipo() == TipoIncidencia.PRODUCTO_DANADO;
        boolean fallaVehiculo = request.getTipo() == TipoIncidencia.MECANICA
                || request.getTipo() == TipoIncidencia.FALLA_MOTOR || request.getTipo() == TipoIncidencia.NEUMATICO
                || request.getTipo() == TipoIncidencia.FRENOS || request.getTipo() == TipoIncidencia.PROBLEMA_ELECTRICO
                || request.getTipo() == TipoIncidencia.ACCIDENTE;
        String key = request.getIdempotencyKey() == null || request.getIdempotencyKey().isBlank()
                ? "incidencia:" + entregaId : request.getIdempotencyKey();
        return inventarioVehiculoRepository.liberarReservaIncidencia(pedidoId, entregaId, uid, request.getMotivo(), productoDanado, fallaVehiculo, key)
                .flatMap(entrega -> repartidorRepository.iniciarSiguienteEntrega(entrega.getRepartidorId())
                        .onErrorResume(error -> {
                            log.error("No se pudo avanzar la cola tras cerrar por incidencia {}", entregaId, error);
                            return Mono.empty();
                        }).then(asignarRepartidorAutomatico(pedidoId)
                                .onErrorResume(error -> {
                                    log.info("El saldo del pedido {} queda pendiente para el siguiente ciclo de asignación: {}",
                                            pedidoId, error.getMessage());
                                    return Mono.empty();
                                })).then(buscar(pedidoId))).flatMap(this::enriquecer);
    }

    public Mono<PedidoDTO.Response> resolverEntregaParcialFallida(String pedidoId, String entregaId, String uid,
            PedidoDTO.ResolverEntregaRequest request) {
        return inventarioVehiculoRepository.resolverEntregaFallida(pedidoId, entregaId, uid, request)
                .flatMap(entrega -> buscar(pedidoId).flatMap(this::enriquecer));
    }

    public Mono<PedidoDTO.Response> confirmarEntregaParcial(String pedidoId, String entregaId, String uid) {
        return inventarioVehiculoRepository.confirmarEntregaParcial(pedidoId, entregaId, uid)
                .flatMap(entrega -> {
                    Mono<Void> avanzarMoto = entrega.getEstado() == com.example.backend.model.EstadoEntregaParcial.ENTREGADA
                            ? repartidorRepository.iniciarSiguienteEntrega(entrega.getRepartidorId())
                                    .onErrorResume(error -> {
                                        log.error("La entrega parcial {} terminó, pero no se pudo iniciar la siguiente parada", entregaId, error);
                                        return Mono.empty();
                                    }) : Mono.empty();
                    Mono<Void> reevaluar = entrega.getEstado() == com.example.backend.model.EstadoEntregaParcial.ENTREGADA
                            ? reevaluarColaPendientePorEvento().onErrorResume(error -> {
                                log.error("La entrega parcial {} terminó, pero no se pudo reevaluar la cola global", entregaId, error);
                                return Mono.empty();
                            }) : Mono.empty();
                    return avanzarMoto.then(reevaluar).then(buscar(pedidoId)).flatMap(this::enriquecer);
                });
    }

    public Mono<PedidoDTO.Response> registrarEntregaFallida(String pedidoId,
                                                            String uid,
                                                            PedidoDTO.EntregaFallidaRequest request) {
        if (request.getTipo() == null) return registrarEntregaFallidaManual(pedidoId, uid, request);
        return repartidorDe(uid)
                .flatMap(repartidor -> buscar(pedidoId)
                        .flatMap(pedido -> {
                            if (request.getIdempotencyKey() != null
                                    && request.getIdempotencyKey().equals(pedido.getUltimaIncidenciaCierreId())) {
                                return incidenciaService.obtenerPorId(request.getIdempotencyKey(), repartidor.getId())
                                        .then(enriquecer(pedido));
                            }
                            if (!repartidor.getId().equals(pedido.getRepartidorId())) {
                                return Mono.error(new ApiException(
                                        HttpStatus.FORBIDDEN,
                                        "Este pedido no está asignado al repartidor autenticado"
                                ));
                            }

                            if (pedido.getEstado() != EstadoPedido.EN_CAMINO
                                    && pedido.getEstado() != EstadoPedido.ENTREGA_FALLIDA) {
                                return Mono.error(new OperacionInvalidaException(
                                        "Solo se puede registrar entrega fallida de un pedido EN_CAMINO"
                                ));
                            }

                            TipoIncidencia tipo = request.getTipo() != null
                                    ? request.getTipo()
                                    : TipoIncidencia.OTRO;

                            Mono<Void> cerrarEstado = pedido.getEstado() == EstadoPedido.EN_CAMINO
                                    ? cambiarEstado(pedidoId, EstadoPedido.ENTREGA_FALLIDA, request.getMotivo()).then()
                                    : Mono.empty();
                            String key = request.getIdempotencyKey() == null || request.getIdempotencyKey().isBlank()
                                    ? "incidencia-" + UUID.randomUUID() : request.getIdempotencyKey();
                            return cerrarEstado
                                    .then(incidenciaService.registrar(repartidor.getId(), new IncidenciaDTO.CrearRequest(
                                            pedidoId, tipo, "Entrega fallida: " + request.getMotivo(), key)))
                                    .then(inventarioVehiculoRepository.liberarReserva(pedidoId,
                                            tipo == TipoIncidencia.PRODUCTO_DANADO,
                                            uid, "Incidencia " + tipo + ": " + request.getMotivo()))
                                    .then(pedidoRepository.findById(pedidoId).flatMap(actual -> {
                                        List<HistorialEstado> historial = actual.getHistorialEstados() == null
                                                ? new ArrayList<>() : new ArrayList<>(actual.getHistorialEstados());
                                        historial.add(new HistorialEstado(EstadoPedido.EN_PREPARACION, new Date(), uid,
                                                "Intento cerrado por incidencia; saldo disponible para una nueva asignación."));
                                        actual.setEstado(EstadoPedido.EN_PREPARACION);
                                        actual.setRepartidorId(null);
                                        actual.setEntregaAceptada(false);
                                        actual.setUltimoRepartidorIncidenciaId(repartidor.getId());
                                        actual.setUltimaIncidenciaCierreId(key);
                                        actual.setHistorialEstados(historial);
                                        return pedidoRepository.save(actual);
                                    }))
                                    .then(tipo == TipoIncidencia.MECANICA || tipo == TipoIncidencia.FALLA_MOTOR
                                            || tipo == TipoIncidencia.NEUMATICO || tipo == TipoIncidencia.FRENOS
                                            || tipo == TipoIncidencia.PROBLEMA_ELECTRICO || tipo == TipoIncidencia.ACCIDENTE
                                            ? vehiculoRepository.findById(repartidor.getVehiculoId()).flatMap(vehiculo -> {
                                                vehiculo.setEstadoOperativo("PENDIENTE_REVISION");
                                                return vehiculoRepository.save(vehiculo);
                                            }).then() : Mono.empty())
                                    .then(repartidorRepository.limpiarEntregaActivaSiCoincide(repartidor.getId(), pedidoId))
                                    .then(repartidorRepository.iniciarSiguienteEntrega(repartidor.getId())
                                            .onErrorResume(error -> Mono.empty()))
                                    .then(asignarRepartidorAutomatico(pedidoId).onErrorResume(error -> {
                                        log.info("El pedido individual {} queda pendiente de reasignación: {}", pedidoId, error.getMessage());
                                        return Mono.empty();
                                    }))
                                    .then(buscar(pedidoId)).flatMap(this::enriquecer);
                        }));
    }

    private Mono<PedidoDTO.Response> registrarEntregaFallidaManual(String pedidoId, String uid,
            PedidoDTO.EntregaFallidaRequest request) {
        return repartidorDe(uid).flatMap(repartidor -> buscar(pedidoId).flatMap(pedido -> {
            if (!repartidor.getId().equals(pedido.getRepartidorId()))
                return Mono.error(new ApiException(HttpStatus.FORBIDDEN,
                        "Este pedido no está asignado al repartidor autenticado"));
            if (pedido.getEstado() != EstadoPedido.EN_CAMINO)
                return Mono.error(new OperacionInvalidaException("Solo se puede registrar entrega fallida durante la ruta."));
            TipoIncidencia tipo = TipoIncidencia.OTRO;
            String key = request.getIdempotencyKey() == null || request.getIdempotencyKey().isBlank()
                    ? "incidencia-" + UUID.randomUUID() : request.getIdempotencyKey();
            return cambiarEstado(pedidoId, EstadoPedido.ENTREGA_FALLIDA, request.getMotivo())
                    .flatMap(response -> incidenciaService.registrar(repartidor.getId(), new IncidenciaDTO.CrearRequest(
                            pedidoId, tipo, "Entrega fallida: " + request.getMotivo(), key)).thenReturn(response));
        }));
    }

    public Mono<PedidoDTO.Response> calificar(String pedidoId,
                                              String uidSolicitante,
                                              PedidoDTO.CalificarRequest request) {
        return buscar(pedidoId)
                .flatMap(pedido -> verificarPropietario(pedido, uidSolicitante)
                        .then(Mono.defer(() -> {
                            if (pedido.getEstado() != EstadoPedido.ENTREGADO) {
                                return Mono.error(new OperacionInvalidaException(
                                        "Solo se puede calificar un pedido ya ENTREGADO"
                                ));
                            }

                            pedido.setCalificacion(new Calificacion(
                                    request.getEstrellas(),
                                    request.getComentario(),
                                    new Date()
                            ));

                            return pedidoRepository.save(pedido);
                        })))
                .flatMap(this::enriquecer);
    }

    public Mono<PedidoDTO.Response> guardarEvidencia(String pedidoId,
                                                     String uidSolicitante,
                                                     byte[] contenido,
                                                     String contentType,
                                                     String nombreArchivo) {
        if (contenido == null || contenido.length == 0 || contenido.length > EVIDENCIA_MAX_BYTES) {
            return Mono.error(new OperacionInvalidaException(
                    "El comprobante debe tener contenido y no superar 2 MB"));
        }
        String tipoDetectado = detectarTipoEvidencia(contenido);
        if (tipoDetectado == null
                || !TIPOS_EVIDENCIA_PERMITIDOS.contains(contentType)
                || !tipoDetectado.equals(contentType)) {
            return Mono.error(new OperacionInvalidaException(
                    "El comprobante debe ser un JPG, PNG, WEBP o PDF válido"));
        }
        return buscar(pedidoId)
                .flatMap(pedido -> verificarPropietario(pedido, uidSolicitante)
                        .then(Mono.defer(() -> {
                            if (pedido.getMetodoPago() == MetodoPago.EFECTIVO) {
                                return Mono.error(new OperacionInvalidaException(
                                        "El pago en efectivo no requiere comprobante"
                                ));
                            }

                            return subirArchivo(
                                    pedidoId,
                                    contenido,
                                    tipoDetectado,
                                    nombreArchivo
                            ).flatMap(ruta -> {
                                pedido.setEvidenciaStoragePath(ruta);
                                pedido.setEvidenciaUrl(
                                        "/api/pedidos/" + pedidoId + "/evidencia/archivo");
                                pedido.setEvidenciaContentType(tipoDetectado);
                                pedido.setEvidenciaNombreArchivo(
                                        nombreSeguro(nombreArchivo));
                                pedido.setEvidenciaTamanoBytes((long) contenido.length);
                                pedido.setEvidenciaSubidaEn(new Date());
                                return pedidoRepository.save(pedido).onErrorResume(error ->
                                        Mono.fromCallable(() -> storage.delete(storageBucketName, ruta))
                                                .subscribeOn(Schedulers.boundedElastic())
                                                .then(Mono.error(error)));
                            });
                        })))
                .flatMap(this::enriquecer);
    }

    public Mono<EvidenciaArchivo> descargarEvidencia(String pedidoId,
                                                     String uidSolicitante,
                                                     Rol rolSolicitante) {
        return buscar(pedidoId)
                .flatMap(pedido -> {
                    Mono<Void> autorizacion = rolSolicitante == Rol.CLIENTE
                            ? verificarPropietario(pedido, uidSolicitante)
                            : (rolSolicitante == Rol.ADMINISTRADOR || rolSolicitante == Rol.SUPERVISOR)
                                    ? Mono.empty()
                                    : Mono.error(new ApiException(
                                            HttpStatus.FORBIDDEN,
                                            "No tiene permiso para ver este comprobante"));

                    return autorizacion.then(Mono.defer(() -> {
                        String ruta = pedido.getEvidenciaStoragePath();
                        boolean esLegado = !StringUtils.hasText(ruta);
                        if (esLegado) {
                            ruta = extraerRutaStorageLegada(pedido.getEvidenciaUrl());
                        }
                        if (!StringUtils.hasText(ruta)) {
                            return Mono.error(new RecursoNoEncontradoException(
                                    "El pedido no tiene un comprobante disponible"));
                        }

                        String rutaFinal = ruta;
                        return Mono.fromCallable(() -> {
                            Blob blob = storage.get(BlobId.of(storageBucketName, rutaFinal));
                            if (blob == null) {
                                throw new RecursoNoEncontradoException(
                                        "No se encontró el comprobante en Firebase Storage");
                            }
                            byte[] bytes = storage.readAllBytes(blob.getBlobId());
                            String contentType = StringUtils.hasText(blob.getContentType())
                                    ? blob.getContentType()
                                    : detectarTipoEvidencia(bytes);
                            if (!StringUtils.hasText(contentType)) {
                                contentType = "application/octet-stream";
                            }
                            String nombreArchivo = StringUtils.hasText(
                                    pedido.getEvidenciaNombreArchivo())
                                    ? pedido.getEvidenciaNombreArchivo()
                                    : nombreSeguro(blob.getName());
                            return new EvidenciaLeida(
                                    new EvidenciaArchivo(
                                            bytes,
                                            contentType,
                                            nombreSeguro(nombreArchivo)),
                                    blob,
                                    rutaFinal,
                                    esLegado);
                        }).subscribeOn(Schedulers.boundedElastic())
                                .flatMap(evidencia -> {
                                    if (!evidencia.esLegado()) {
                                        return Mono.just(evidencia.archivo());
                                    }
                                    return Mono.fromCallable(() -> {
                                                revocarTokenDescarga(evidencia.blob());
                                                return true;
                                            })
                                            .subscribeOn(Schedulers.boundedElastic())
                                            .then(Mono.defer(() -> {
                                                pedido.setEvidenciaStoragePath(evidencia.ruta());
                                                pedido.setEvidenciaContentType(
                                                        evidencia.archivo().contentType());
                                                pedido.setEvidenciaNombreArchivo(
                                                        evidencia.archivo().nombreArchivo());
                                                pedido.setEvidenciaTamanoBytes(
                                                        (long) evidencia.archivo().contenido().length);
                                                if (pedido.getEvidenciaSubidaEn() == null) {
                                                    pedido.setEvidenciaSubidaEn(new Date());
                                                }
                                                pedido.setEvidenciaUrl(
                                                        "/api/pedidos/" + pedido.getId()
                                                                + "/evidencia/archivo");
                                                return pedidoRepository.save(pedido)
                                                        .thenReturn(evidencia.archivo());
                                            }));
                                });
                    }));
                });
    }

    private Mono<String> subirArchivo(String pedidoId,
                                      byte[] contenido,
                                      String contentType,
                                      String nombreArchivo) {
        String nombre = nombreSeguro(nombreArchivo);
        String ruta = "evidencias/" + pedidoId + "/" + UUID.randomUUID() + "-" + nombre;
        return Mono.fromCallable(() -> {
            BlobInfo info = BlobInfo.newBuilder(storageBucketName, ruta)
                    .setContentType(contentType)
                    .build();
            Blob blob = storage.create(info, contenido);
            if (blob == null) {
                throw new IllegalStateException("No se pudo guardar el comprobante");
            }
            return ruta;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static String detectarTipoEvidencia(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47
                && bytes[4] == 0x0D
                && bytes[5] == 0x0A
                && bytes[6] == 0x1A
                && bytes[7] == 0x0A) {
            return "image/png";
        }
        if (bytes.length >= 12
                && bytes[0] == 0x52
                && bytes[1] == 0x49
                && bytes[2] == 0x46
                && bytes[3] == 0x46
                && bytes[8] == 0x57
                && bytes[9] == 0x45
                && bytes[10] == 0x42
                && bytes[11] == 0x50) {
            return "image/webp";
        }
        if (bytes.length >= 5
                && bytes[0] == 0x25
                && bytes[1] == 0x50
                && bytes[2] == 0x44
                && bytes[3] == 0x46
                && bytes[4] == 0x2D) {
            return "application/pdf";
        }
        return null;
    }

    private static String nombreSeguro(String nombreArchivo) {
        String nombre = StringUtils.hasText(nombreArchivo)
                ? nombreArchivo.replace('\\', '/').replaceAll("^.*/", "")
                        .replaceAll("[^A-Za-z0-9._-]", "_")
                : "comprobante";
        return nombre.length() > 100 ? nombre.substring(nombre.length() - 100) : nombre;
    }

    private static String extraerRutaStorageLegada(String evidenciaUrl) {
        if (!StringUtils.hasText(evidenciaUrl)) {
            return null;
        }
        try {
            String rawPath = URI.create(evidenciaUrl).getRawPath();
            int objectStart = rawPath.indexOf("/o/");
            if (objectStart < 0) {
                return null;
            }
            return URLDecoder.decode(
                    rawPath.substring(objectStart + 3),
                    StandardCharsets.UTF_8);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private void revocarTokenDescarga(Blob blob) {
        Map<String, String> metadata = new HashMap<>(
                blob.getMetadata() == null ? Map.of() : blob.getMetadata());
        metadata.remove("firebaseStorageDownloadTokens");
        storage.update(BlobInfo.newBuilder(blob.getBlobId())
                .setContentType(blob.getContentType())
                .setMetadata(metadata)
                .build());
    }

    public record EvidenciaArchivo(
            byte[] contenido,
            String contentType,
            String nombreArchivo) {
    }

    private record EvidenciaLeida(
            EvidenciaArchivo archivo,
            Blob blob,
            String ruta,
            boolean esLegado) {
    }

    private Mono<Void> verificarPropietario(Pedido pedido, String uidSolicitante) {
        return clienteRepository.findById(pedido.getClienteId())
                .switchIfEmpty(Mono.error(new OperacionInvalidaException(
                        "Cliente del pedido no encontrado"
                )))
                .flatMap(cliente -> {
                    if (!cliente.getUsuarioId().equals(uidSolicitante)) {
                        return Mono.error(new ApiException(
                                HttpStatus.FORBIDDEN,
                                "Este pedido no pertenece al usuario autenticado"
                        ));
                    }
                    return Mono.empty();
                })
                .then();
    }

    private Mono<Void> verificarRepartidorAsignado(Pedido pedido, String uid) {
        return repartidorRepository.findByUsuarioId(uid)
                .filter(r -> r.getId().equals(pedido.getRepartidorId()))
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn(
                            "Acceso de repartidor rechazado: pedido={}, repartidorAsignado={}, usuarioAutenticado={}",
                            pedido.getId(),
                            pedido.getRepartidorId(),
                            uid
                    );
                    return Mono.empty();
                }))
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.FORBIDDEN,
                        "Este pedido no está asignado al repartidor autenticado"
                )))
                .then();
    }
}
