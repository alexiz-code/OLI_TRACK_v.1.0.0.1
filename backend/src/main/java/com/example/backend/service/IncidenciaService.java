package com.example.backend.service;

import com.example.backend.dto.IncidenciaDTO;
import com.example.backend.exception.ApiException;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.exception.RecursoNoEncontradoException;
import com.example.backend.mapper.EntityMapper;
import com.example.backend.model.EstadoIncidencia;
import com.example.backend.model.Incidencia;
import com.example.backend.repository.IncidenciaRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.VehiculoRepository;
import com.example.backend.repository.UsuarioRepository;
import com.example.backend.repository.EntregaParcialRepository;
import com.example.backend.service.NotificacionService;
import com.example.backend.model.Rol;
import com.example.backend.model.Usuario;
import com.example.backend.model.Vehiculo;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.HistorialIncidencia;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Date;

@Service
public class IncidenciaService {

    private final IncidenciaRepository incidenciaRepository;
    private final PedidoRepository pedidoRepository;
    private final EntityMapper mapper;
    private final RepartidorRepository repartidorRepository;
    private final VehiculoRepository vehiculoRepository;
    private final UsuarioRepository usuarioRepository;
    private final EntregaParcialRepository entregaParcialRepository;
    private final NotificacionService notificacionService;
    private final AuditService auditService;

    public IncidenciaService(IncidenciaRepository incidenciaRepository, PedidoRepository pedidoRepository, EntityMapper mapper,
                             RepartidorRepository repartidorRepository, VehiculoRepository vehiculoRepository,
                             UsuarioRepository usuarioRepository, EntregaParcialRepository entregaParcialRepository,
                             NotificacionService notificacionService,
                             AuditService auditService) {
        this.incidenciaRepository = incidenciaRepository;
        this.pedidoRepository = pedidoRepository;
        this.mapper = mapper;
        this.repartidorRepository = repartidorRepository;
        this.vehiculoRepository = vehiculoRepository;
        this.usuarioRepository = usuarioRepository;
        this.entregaParcialRepository = entregaParcialRepository;
        this.notificacionService = notificacionService;
        this.auditService = auditService;
    }

    public Mono<IncidenciaDTO.Response> registrarAveriaVehiculo(String repartidorId, IncidenciaDTO.AveriaVehiculoRequest request) {
        return repartidorRepository.findById(repartidorId)
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Repartidor", repartidorId)))
                .flatMap(repartidor -> {
                    if (repartidor.getVehiculoId() == null) return Mono.error(new OperacionInvalidaException("No tienes un vehículo asignado."));
                    return vehiculoRepository.findById(repartidor.getVehiculoId())
                            .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Vehículo", repartidor.getVehiculoId())))
                            .flatMap(vehiculo -> guardarAveria(repartidorId, vehiculo, request));
                });
    }

    private Mono<IncidenciaDTO.Response> guardarAveria(String repartidorId, Vehiculo vehiculo, IncidenciaDTO.AveriaVehiculoRequest request) {
        Incidencia incidencia = new Incidencia();
        incidencia.setRepartidorId(repartidorId); incidencia.setVehiculoId(vehiculo.getId());
        incidencia.setTipo(request.getTipo()); incidencia.setDescripcion(request.getDescripcion());
        incidencia.setGravedad(request.getGravedad()); incidencia.setPuedeContinuarTrabajando(request.getPuedeContinuarTrabajando());
        incidencia.setObservaciones(request.getObservaciones()); incidencia.setLatitud(request.getLatitud());
        incidencia.setLongitud(request.getLongitud()); incidencia.setEvidencias(request.getEvidencias() == null ? java.util.List.of() : request.getEvidencias());
        incidencia.setHistorialCambios(new java.util.ArrayList<>(java.util.List.of(new HistorialIncidencia(
                EstadoIncidencia.ABIERTA, new Date(), repartidorId, request.getDescripcion(), null))));
        return incidenciaRepository.registrarAveriaVehiculo(incidencia, !Boolean.TRUE.equals(request.getPuedeContinuarTrabajando()))
                .flatMap(guardada -> {
            Mono<Void> notificar = usuarioRepository.findAll()
                    .filter(usuario -> usuario.getRol() == Rol.ADMINISTRADOR || usuario.getRol() == Rol.SUPERVISOR)
                    .flatMap(usuario -> notificacionService.crear(usuario.getId(), "Avería reportada · " + vehiculo.getPlaca(),
                            request.getTipo() + ": " + request.getDescripcion()), 4)
                    .then();
            return notificar.thenReturn(mapper.toDTO(guardada));
        });
    }

    /** Solo el repartidor asignado al pedido puede registrar una incidencia sobre él. */
    public Mono<IncidenciaDTO.Response> registrar(String repartidorId, IncidenciaDTO.CrearRequest request) {
        if (request.getIdempotencyKey() != null && !request.getIdempotencyKey().isBlank()) {
            if (!request.getIdempotencyKey().matches("[A-Za-z0-9_-]{12,80}"))
                return Mono.error(new IllegalArgumentException("La clave idempotente de incidencia no es válida."));
            return incidenciaRepository.findById(request.getIdempotencyKey())
                    .flatMap(existing -> existing.getPedidoId().equals(request.getPedidoId())
                            && repartidorId.equals(existing.getRepartidorId())
                            ? Mono.just(mapper.toDTO(existing))
                            : Mono.error(new ApiException(HttpStatus.FORBIDDEN,
                                    "La clave idempotente pertenece a otra incidencia.")))
                    .switchIfEmpty(Mono.defer(() -> registrarNueva(repartidorId, request)));
        }
        return registrarNueva(repartidorId, request);
    }

    private Mono<IncidenciaDTO.Response> registrarNueva(String repartidorId, IncidenciaDTO.CrearRequest request) {
        return pedidoRepository.findById(request.getPedidoId())
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Pedido", request.getPedidoId())))
                .flatMap(pedido -> {
                    if (repartidorId.equals(pedido.getRepartidorId())) {
                        Incidencia incidencia = nuevaIncidencia(request, repartidorId);
                        inicializarHistorial(incidencia, repartidorId, request.getDescripcion());
                        return incidenciaRepository.save(incidencia)
                                .map(mapper::toDTO);
                    }
                    return entregaParcialRepository.findByPedidoId(pedido.getId())
                            .filter(entrega -> repartidorId.equals(entrega.getRepartidorId()))
                            .filter(entrega -> entrega.getEstado() == EstadoEntregaParcial.ASIGNADA
                                    || entrega.getEstado() == EstadoEntregaParcial.PREPARADA
                                    || entrega.getEstado() == EstadoEntregaParcial.EN_CAMINO)
                            .next()
                            .switchIfEmpty(Mono.error(new OperacionInvalidaException(
                                    "Solo el repartidor asignado a una entrega activa puede registrar una incidencia")))
                            .flatMap(entrega -> {
                                Incidencia incidencia = nuevaIncidencia(request, repartidorId);
                                incidencia.setEntregaParcialId(entrega.getId());
                                inicializarHistorial(incidencia, repartidorId, request.getDescripcion());
                                return incidenciaRepository.save(incidencia).map(mapper::toDTO);
                            });
                });
    }

    /** El supervisor puede registrar una incidencia sobre cualquier pedido (HU-043). */
    public Mono<IncidenciaDTO.Response> registrarComoSupervisor(IncidenciaDTO.CrearRequest request, String actorId) {
        return pedidoRepository.findById(request.getPedidoId())
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Pedido", request.getPedidoId())))
                .flatMap(pedido -> {
                    Incidencia incidencia = nuevaIncidencia(request, pedido.getRepartidorId());
                    inicializarHistorial(incidencia, actorId, request.getDescripcion());
                    return incidenciaRepository.save(incidencia);
                })
                .map(mapper::toDTO);
    }

    private void inicializarHistorial(Incidencia incidencia, String actorId, String motivo) {
        incidencia.setHistorialCambios(new java.util.ArrayList<>(java.util.List.of(new HistorialIncidencia(
                EstadoIncidencia.ABIERTA, new Date(), actorId, motivo, incidencia.getId()))));
    }

    private Incidencia nuevaIncidencia(IncidenciaDTO.CrearRequest request, String repartidorId) {
        Incidencia incidencia = mapper.toModel(request, repartidorId);
        String key = request.getIdempotencyKey();
        if (key != null && !key.isBlank()) {
            if (!key.matches("[A-Za-z0-9_-]{12,80}"))
                throw new IllegalArgumentException("La clave idempotente de incidencia no es válida.");
            incidencia.setId(key);
        }
        return incidencia;
    }

    public Mono<IncidenciaDTO.Response> obtenerPorId(String id, String repartidorId) {
        return incidenciaRepository.findById(id)
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Incidencia", id)))
                .flatMap(incidencia -> {
                    if (repartidorId != null && !repartidorId.equals(incidencia.getRepartidorId())) {
                        return Mono.error(new ApiException(HttpStatus.FORBIDDEN,
                                "No tienes acceso a esta incidencia"));
                    }
                    return Mono.just(incidencia);
                })
                .flatMap(incidencia -> {
                    IncidenciaDTO.Response response = mapper.toDTO(incidencia);
                    if (incidencia.getEntregaParcialId() == null || incidencia.getEntregaParcialId().isBlank()) {
                        return Mono.just(response);
                    }
                    return entregaParcialRepository.findById(incidencia.getEntregaParcialId())
                            .map(entrega -> {
                                response.setEstadoEntrega(entrega.getEstado());
                                return response;
                            })
                            .defaultIfEmpty(response);
                });
    }

    public Flux<IncidenciaDTO.Response> listar() {
        return incidenciaRepository.findAll().map(mapper::toDTO);
    }

    public Flux<IncidenciaDTO.Response> listarPorPedido(String pedidoId, String repartidorId) {
        Mono<Void> acceso = repartidorId == null
                ? Mono.empty()
                : pedidoRepository.findById(pedidoId)
                        .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Pedido", pedidoId)))
                        .flatMap(pedido -> repartidorId.equals(pedido.getRepartidorId())
                                ? Mono.empty()
                                : Mono.error(new ApiException(HttpStatus.FORBIDDEN,
                                        "No tienes acceso a las incidencias de este pedido")))
                        .then();
        return acceso.thenMany(incidenciaRepository.findByPedidoId(pedidoId)
                .filter(incidencia -> repartidorId == null
                        || repartidorId.equals(incidencia.getRepartidorId()))
                .map(mapper::toDTO));
    }

    public Flux<IncidenciaDTO.Response> listarPorRepartidor(String repartidorId) {
        return incidenciaRepository.findByRepartidorId(repartidorId).map(mapper::toDTO);
    }

    public Mono<IncidenciaDTO.Response> cambiarEstado(String id, IncidenciaDTO.CambiarEstadoRequest request, String actorId) {
        if (request.getMotivo() == null || request.getMotivo().isBlank())
            return Mono.error(new OperacionInvalidaException("El motivo del cambio es obligatorio."));
        return incidenciaRepository.transicionarEstado(id, request.getEstadoActual(), request.getEstado(), actorId,
                request.getMotivo(), request.getOperacionId()).map(mapper::toDTO);
    }

    public Mono<IncidenciaDTO.AccionesResponse> accionesDisponibles(String id) {
        return incidenciaRepository.findById(id)
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Incidencia", id)))
                .flatMap(this::accionesDisponibles);
    }

    public Flux<IncidenciaDTO.AccionesResponse> accionesPendientes() {
        return incidenciaRepository.findByEstado(EstadoIncidencia.EN_REVISION).flatMap(this::accionesDisponibles, 8);
    }

    private Mono<IncidenciaDTO.AccionesResponse> accionesDisponibles(Incidencia incidencia) {
                    String id = incidencia.getId();
                    if (incidencia.getEstado() == EstadoIncidencia.ABIERTA) {
                        return Mono.just(new IncidenciaDTO.AccionesResponse(id, incidencia.getEstado(), java.util.List.of(
                                new IncidenciaDTO.AccionDisponible(EstadoIncidencia.EN_REVISION, "Pasar a revisión", true, null),
                                new IncidenciaDTO.AccionDisponible(EstadoIncidencia.CERRADA, "Cerrar caso", false,
                                        "Primero registra la revisión del caso."))));
                    }
                    if (incidencia.getEstado() == EstadoIncidencia.EN_REVISION) {
                        return validarCierreDisponible(incidencia).map(resultado ->
                                new IncidenciaDTO.AccionesResponse(id, incidencia.getEstado(), java.util.List.of(
                                        new IncidenciaDTO.AccionDisponible(EstadoIncidencia.EN_REVISION,
                                                "Pasar a revisión", false, "El caso ya está en revisión."),
                                        new IncidenciaDTO.AccionDisponible(EstadoIncidencia.CERRADA, "Cerrar caso",
                                                resultado.disponible(), resultado.motivo()))));
                    }
                    return Mono.just(new IncidenciaDTO.AccionesResponse(id, incidencia.getEstado(), java.util.List.of(
                            new IncidenciaDTO.AccionDisponible(EstadoIncidencia.EN_REVISION, "Pasar a revisión", false,
                                    "El caso ya está cerrado."),
                            new IncidenciaDTO.AccionDisponible(EstadoIncidencia.CERRADA, "Cerrar caso", false,
                                    "El caso ya está cerrado."))));
    }

    private Mono<CierreDisponible> validarCierreDisponible(Incidencia incidencia) {
        if (incidencia.getVehiculoId() != null && !incidencia.getVehiculoId().isBlank()
                && (incidencia.getPedidoId() == null || incidencia.getPedidoId().isBlank())) {
            return Mono.just(new CierreDisponible(false,
                    "Este reporte corresponde a un vehículo; finaliza su mantenimiento desde la gestión del vehículo."));
        }
        if (incidencia.getEntregaParcialId() != null && !incidencia.getEntregaParcialId().isBlank()) {
            return entregaParcialRepository.findById(incidencia.getEntregaParcialId())
                    .map(entrega -> esEntregaTerminal(entrega.getEstado())
                            ? new CierreDisponible(true, null)
                            : new CierreDisponible(false, "La entrega asociada sigue " + entrega.getEstado() + "."))
                    .switchIfEmpty(Mono.just(new CierreDisponible(false, "La entrega asociada ya no está disponible.")));
        }
        if (incidencia.getPedidoId() != null && !incidencia.getPedidoId().isBlank()) {
            return pedidoRepository.findById(incidencia.getPedidoId())
                    .map(pedido -> pedido.getEstado() == com.example.backend.model.EstadoPedido.ENTREGADO
                            || pedido.getEstado() == com.example.backend.model.EstadoPedido.CANCELADO
                            || pedido.getEstado() == com.example.backend.model.EstadoPedido.ENTREGA_FALLIDA
                            ? new CierreDisponible(true, null)
                            : new CierreDisponible(false, "El pedido asociado sigue " + pedido.getEstado() + "."))
                    .switchIfEmpty(Mono.just(new CierreDisponible(false, "El pedido asociado no está disponible.")));
        }
        return Mono.just(new CierreDisponible(false, "No hay un pedido o entrega resuelta que permita cerrar esta incidencia."));
    }

    private boolean esEntregaTerminal(EstadoEntregaParcial estado) {
        return estado == EstadoEntregaParcial.ENTREGADA || estado == EstadoEntregaParcial.RESUELTA
                || estado == EstadoEntregaParcial.FALLIDA || estado == EstadoEntregaParcial.CANCELADA;
    }

    private record CierreDisponible(boolean disponible, String motivo) { }

    public Mono<IncidenciaDTO.Response> gestionarMantenimiento(String incidenciaId, IncidenciaDTO.GestionMantenimientoRequest request, String actorId) {
        return incidenciaRepository.findById(incidenciaId)
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Incidencia", incidenciaId)))
                .flatMap(incidencia -> {
                    if (incidencia.getVehiculoId() == null) return Mono.error(new OperacionInvalidaException("La incidencia no corresponde a un vehículo."));
                    incidencia.setDiagnostico(request.getDiagnostico()); incidencia.setSolucion(request.getSolucion());
                    incidencia.setObservaciones(request.getObservaciones()); incidencia.setCostoReparacion(request.getCostoReparacion());
                    if (request.isFinalizar()) {
                        if (request.getSolucion() == null || request.getSolucion().isBlank()) return Mono.error(new OperacionInvalidaException("Indica la reparación antes de finalizar el mantenimiento."));
                        return vehiculoRepository.findById(incidencia.getVehiculoId())
                                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de("Vehículo", incidencia.getVehiculoId())))
                                .flatMap(vehiculo -> pedidoRepository.findByRepartidorId(incidencia.getRepartidorId())
                                        .filter(p -> p.getEstado() != com.example.backend.model.EstadoPedido.ENTREGADO && p.getEstado() != com.example.backend.model.EstadoPedido.CANCELADO)
                                        .hasElements().flatMap(pendientes -> {
                                            if (pendientes) return Mono.error(new OperacionInvalidaException("Resuelve los pedidos activos antes de autorizar el regreso."));
                                            vehiculo.setEstadoOperativo("DISPONIBLE"); vehiculo.setActualizadoEn(new Date());
                                            incidencia.setEstado(EstadoIncidencia.CERRADA); incidencia.setCerradoEn(new Date()); incidencia.setAutorizadoPor(actorId);
                                            agregarHistorial(incidencia, actorId, "Mantenimiento finalizado: " + request.getSolucion(),
                                                    "mantenimiento-finalizado-" + incidenciaId);
                                            return vehiculoRepository.save(vehiculo).then(incidenciaRepository.save(incidencia))
                                                    .flatMap(guardada -> auditService.registrar(actorId, "MANTENIMIENTO_FINALIZADO", "vehiculo", vehiculo.getId(),
                                                            "Incidencia " + incidenciaId + ", costo=" + request.getCostoReparacion())
                                                            .then(repartidorRepository.findById(incidencia.getRepartidorId())
                                                                    .flatMap(repartidor -> notificacionService.crear(repartidor.getUsuarioId(), "Vehículo autorizado", "El mantenimiento de " + vehiculo.getPlaca() + " fue finalizado.")).then())
                                                            .thenReturn(guardada));
                                        }));
                    }
                    agregarHistorial(incidencia, actorId, request.getDiagnostico(), "mantenimiento-diagnostico-" + incidenciaId);
                    return incidenciaRepository.save(incidencia).flatMap(guardada -> auditService.registrar(actorId,
                            "DIAGNOSTICO_MANTENIMIENTO", "vehiculo", incidencia.getVehiculoId(), "Incidencia " + incidenciaId)
                            .thenReturn(guardada));
                })
                .map(mapper::toDTO);
    }

    private void agregarHistorial(Incidencia incidencia, String actorId, String motivo, String operationId) {
        java.util.List<HistorialIncidencia> historial = incidencia.getHistorialCambios() == null
                ? new java.util.ArrayList<>() : new java.util.ArrayList<>(incidencia.getHistorialCambios());
        if (historial.stream().anyMatch(item -> operationId.equals(item.getOperacionId()))) return;
        historial.add(new HistorialIncidencia(incidencia.getEstado(), new Date(), actorId, motivo, operationId));
        incidencia.setHistorialCambios(historial);
    }
}
