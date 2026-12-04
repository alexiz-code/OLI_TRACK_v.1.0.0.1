package com.example.backend.repository;

import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Pedido;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.HistorialEstado;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.HistorialEntregaParcial;
import com.example.backend.model.Ubicacion;
import com.example.backend.util.GpsElegibilidad;
import com.example.backend.util.Colecciones;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.QuerySnapshot;
import com.google.cloud.firestore.Transaction;
import org.springframework.stereotype.Repository;
import org.springframework.beans.factory.annotation.Value;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import java.time.Duration;

@Repository
public class RepartidorRepository extends FirestoreRepository<Repartidor> {
    @Value("${app.pedidos.gps-max-age-minutes:10}")
    private long gpsMaxAgeMinutes = 10;

    public RepartidorRepository(Firestore firestore) {
        super(firestore, Colecciones.REPARTIDORES, Repartidor.class);
    }

    public Mono<Repartidor> findByUsuarioId(String usuarioId) {
        return findByField("usuarioId", usuarioId).next();
    }

    /** Clears only the exact active delivery being closed; a later assignment is never overwritten. */
    public Mono<Void> limpiarEntregaActivaSiCoincide(String repartidorId, String entregaId) {
        DocumentReference driverRef = collection().document(repartidorId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot driver = tx.get(driverRef).get();
            if (!driver.exists() || !entregaId.equals(driver.getString("entregaActivaId"))) return null;
            String vehicleId = driver.getString("vehiculoId");
            DocumentReference vehicleRef = vehicleId == null ? null
                    : firestore.collection(Colecciones.VEHICULOS).document(vehicleId);
            DocumentSnapshot vehicle = vehicleRef == null ? null : tx.get(vehicleRef).get();
            tx.update(driverRef, "entregaActivaId", null, "estado", EstadoRepartidor.DISPONIBLE.name());
            if (vehicle != null && vehicle.exists() && "EN_REPARTO".equals(EstadoOperativoVehiculo.normalizar(
                    EstadoOperativoVehiculo.resolver(vehicle.getString("estadoOperativo"), vehicle.getString("estado")))))
                tx.update(vehicleRef, "estadoOperativo", "DISPONIBLE", "actualizadoEn", new java.util.Date());
            return null;
        })).then();
    }

    /**
     * Aplica, sin reclamar ni cambiar el estado, los mismos requisitos persistentes
     * que se vuelven a comprobar al reservar el repartidor para un pedido.
     */
    public Mono<Boolean> esElegibleParaAsignacion(String repartidorId) {
        DocumentReference ref = collection().document(repartidorId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (!snapshot.exists()) return false;
            Repartidor repartidor = snapshot.toObject(Repartidor.class);
            if (repartidor == null || !repartidor.isActivo()
                    || repartidor.getEstado() != EstadoRepartidor.DISPONIBLE
                    || (repartidor.getEntregaActivaId() != null && !repartidor.getEntregaActivaId().isBlank())
                    || repartidor.getVehiculoId() == null || repartidor.getVehiculoId().isBlank()
                    || repartidor.getUsuarioId() == null || repartidor.getUsuarioId().isBlank()
                    || !GpsElegibilidad.ubicacionReciente(repartidor.getUbicacionActual(), gpsMaxAgeMinutes)) {
                return false;
            }
            DocumentSnapshot usuario = transaction.get(
                    firestore.collection(Colecciones.USUARIOS).document(repartidor.getUsuarioId())).get();
            if (!usuario.exists() || !Boolean.TRUE.equals(usuario.getBoolean("activo"))
                    || !"REPARTIDOR".equals(usuario.getString("rol"))) return false;

            DocumentSnapshot vehiculo = transaction.get(
                    firestore.collection(Colecciones.VEHICULOS).document(repartidor.getVehiculoId())).get();
            if (!vehiculo.exists() || !Boolean.TRUE.equals(vehiculo.getBoolean("activo"))
                    || !repartidorId.equals(vehiculo.getString("repartidorId"))
                    || !"OK".equals(EstadoOperativoVehiculo.codigoRechazo(estadoVehiculo(vehiculo)))) {
                return false;
            }
            QuerySnapshot pedidos = transaction.get(firestore.collection(Colecciones.PEDIDOS)
                    .whereEqualTo("repartidorId", repartidorId)).get();
            long activos = pedidos.getDocuments().stream().filter(document -> {
                String estado = document.getString("estado");
                return estado != null && !"ENTREGADO".equals(estado) && !"CANCELADO".equals(estado);
            }).count();
            return activos == 0;
        }));
    }

    /** Usado por GET /api/repartidores/disponibles. */
    public Flux<Repartidor> findByEstado(EstadoRepartidor estado) {
        return findByField("estado", estado.name());
    }

    /** Reclama de forma atÃ³mica un repartidor libre para impedir asignaciones simultÃ¡neas. */
    public Mono<Repartidor> reclamarDisponible(String repartidorId) {
        return reclamarDisponibleValidado(repartidorId);
    }

    /** Un supervisor puede asignar explÃ­citamente a un repartidor desconectado. */
    public Mono<Repartidor> reclamarParaAsignacionManual(String repartidorId) {
        return reclamarDisponibleValidado(repartidorId);
    }

    private Mono<Repartidor> reclamarDisponibleValidado(String repartidorId) {
        DocumentReference ref = collection().document(repartidorId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (!snapshot.exists()) {
                throw new IllegalStateException("No existe el repartidor " + repartidorId);
            }
            Repartidor repartidor = snapshot.toObject(Repartidor.class);
            boolean estadoAsignable = repartidor != null
                    && repartidor.getEstado() == EstadoRepartidor.DISPONIBLE;
            String referenciaActiva = repartidor == null ? null : repartidor.getEntregaActivaId();
            boolean referenciaTerminada = false;
            if (referenciaActiva != null && !referenciaActiva.isBlank()) {
                DocumentSnapshot pedidoReferenciado = transaction.get(
                        firestore.collection(Colecciones.PEDIDOS).document(referenciaActiva)).get();
                DocumentSnapshot entregaReferenciada = transaction.get(
                        firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(referenciaActiva)).get();
                String estadoPedido = pedidoReferenciado.exists() ? pedidoReferenciado.getString("estado") : null;
                String estadoEntrega = entregaReferenciada.exists() ? entregaReferenciada.getString("estado") : null;
                // IDs de pedidos y entregas parciales viven en colecciones distintas:
                // si existe la entrega referida, su propio estado decide si es terminal.
                referenciaTerminada = entregaReferenciada.exists()
                        ? EstadoEntregaParcial.ENTREGADA.name().equals(estadoEntrega)
                                || EstadoEntregaParcial.CANCELADA.name().equals(estadoEntrega)
                        : EstadoPedido.ENTREGADO.name().equals(estadoPedido)
                                || EstadoPedido.CANCELADO.name().equals(estadoPedido);
                if (!referenciaTerminada) {
                    String codigo = pedidoReferenciado.exists() || entregaReferenciada.exists()
                            ? "ENTREGA_ACTIVA" : "REFERENCIA_ACTIVA_NO_VERIFICABLE";
                    throw new com.example.backend.exception.AsignacionPendienteException(codigo,
                            pedidoReferenciado.exists() || entregaReferenciada.exists()
                                    ? "El repartidor todavía tiene una entrega activa."
                                    : "La referencia activa no se pudo verificar; se conserva por seguridad.");
                }
            }
            if (repartidor == null || !repartidor.isActivo() || !estadoAsignable
                    || (referenciaActiva != null && !referenciaActiva.isBlank() && !referenciaTerminada)
                    || repartidor.getVehiculoId() == null || repartidor.getVehiculoId().isBlank()
                    || repartidor.getUsuarioId() == null || repartidor.getUsuarioId().isBlank()) {
                throw new IllegalStateException("Repartidor no elegible para recibir pedidos.");
            }
            if (!GpsElegibilidad.ubicacionReciente(
                    repartidor.getUbicacionActual(), gpsMaxAgeMinutes)) {
                throw new IllegalStateException("La ubicación GPS del repartidor no es válida o está desactualizada.");
            }
            DocumentReference usuarioRef = firestore.collection(Colecciones.USUARIOS).document(repartidor.getUsuarioId());
            DocumentSnapshot usuario = transaction.get(usuarioRef).get();
            if (!usuario.exists() || !Boolean.TRUE.equals(usuario.getBoolean("activo"))
                    || !"REPARTIDOR".equals(usuario.getString("rol"))) {
                throw new IllegalStateException("El usuario del repartidor está desactivado.");
            }
            QuerySnapshot pedidosSnapshot = transaction.get(firestore.collection(Colecciones.PEDIDOS)
                    .whereEqualTo("repartidorId", repartidorId)).get();
            java.util.List<? extends DocumentSnapshot> pedidosActivos = pedidosSnapshot.getDocuments().stream()
                    .filter(document -> {
                        String estado = document.getString("estado");
                        return estado != null && !"ENTREGADO".equals(estado) && !"CANCELADO".equals(estado);
                    })
                    .sorted(java.util.Comparator.comparing(document -> document.getDate("creadoEn"),
                            java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                    .toList();
            if (!pedidosActivos.isEmpty()) {
                throw new com.example.backend.exception.AsignacionPendienteException(
                        "VEHICULO_OCUPADO", "El vehículo aún tiene una entrega u obligación activa.");
            }
            long ultimaSecuencia = Math.max(0L, repartidor.getUltimaOrdenEntrega());
            for (DocumentSnapshot pedido : pedidosActivos) {
                Long orden = pedido.getLong("ordenEntrega");
                if (orden != null) ultimaSecuencia = Math.max(ultimaSecuencia, orden);
            }
            java.util.Map<DocumentReference, java.util.Map<String, Object>> migraciones = new java.util.LinkedHashMap<>();
            for (DocumentSnapshot pedido : pedidosActivos) {
                if (pedido.getLong("ordenEntrega") == null) {
                    ultimaSecuencia = Math.addExact(ultimaSecuencia, 1L);
                    java.util.Map<String, Object> valores = new java.util.HashMap<>();
                    valores.put("ordenEntrega", ultimaSecuencia);
                    valores.put("asignadoEn", pedido.getDate("creadoEn") == null ? new java.util.Date() : pedido.getDate("creadoEn"));
                    migraciones.put(pedido.getReference(), valores);
                }
            }
            DocumentReference vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(repartidor.getVehiculoId());
            DocumentSnapshot vehicleSnapshot = transaction.get(vehicleRef).get();
            String estadoVehiculo = vehicleSnapshot.exists() ? estadoVehiculo(vehicleSnapshot) : null;
            String responsableActual = vehicleSnapshot.exists() ? vehicleSnapshot.getString("repartidorId") : null;
            boolean vehiculoActivo = vehicleSnapshot.exists() && Boolean.TRUE.equals(vehicleSnapshot.getBoolean("activo"));
            String codigoRechazo = !vehicleSnapshot.exists() ? "VEHICULO_INEXISTENTE"
                    : !vehiculoActivo ? "VEHICULO_INACTIVO"
                    : !repartidorId.equals(responsableActual) ? "SIN_CONDUCTOR_ASIGNADO"
                    : EstadoOperativoVehiculo.codigoRechazo(estadoVehiculo);
            if (!"OK".equals(codigoRechazo)) {
                org.slf4j.LoggerFactory.getLogger(RepartidorRepository.class).debug(
                        "Elegibilidad rechazada codigo={} repartidorId={} vehiculoId={} estadoVehiculo={} activo={} responsableCoincide={}",
                        codigoRechazo, repartidorId, repartidor.getVehiculoId(), estadoVehiculo,
                        vehiculoActivo, repartidorId.equals(responsableActual));
                throw new com.example.backend.exception.AsignacionPendienteException(codigoRechazo,
                        "El vehículo asignado no está disponible para nuevos pedidos (" + codigoRechazo + ").");
            }
            long nuevoOrden = Math.addExact(ultimaSecuencia, 1L);
            migraciones.forEach(transaction::update);
            java.util.Map<String, Object> cambiosRepartidor = new java.util.HashMap<>();
            cambiosRepartidor.put("estado", EstadoRepartidor.EN_RUTA.name());
            cambiosRepartidor.put("ultimaOrdenEntrega", nuevoOrden);
            if (referenciaTerminada) cambiosRepartidor.put("entregaActivaId", null);
            transaction.update(ref, cambiosRepartidor);
            if ("DISPONIBLE".equals(EstadoOperativoVehiculo.normalizar(estadoVehiculo))) {
                transaction.update(vehicleRef, "estadoOperativo", "EN_REPARTO", "actualizadoEn", new java.util.Date());
            }
            repartidor.setEstado(EstadoRepartidor.EN_RUTA);
            repartidor.setUltimaOrdenEntrega(nuevoOrden);
            return repartidor;
        }));
    }

    public Mono<Void> actualizarEstado(String repartidorId, EstadoRepartidor estado) {
        DocumentReference ref = collection().document(repartidorId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (!snapshot.exists()) {
                throw new IllegalStateException("No existe el repartidor " + repartidorId);
            }
            transaction.update(ref, "estado", estado.name());
            return null;
        })).then().retryWhen(Retry.backoff(10, Duration.ofMillis(100))
                .maxBackoff(Duration.ofSeconds(2))
                .filter(RepartidorRepository::esConflictoTransitorioFirestore));
    }

    private static boolean esConflictoTransitorioFirestore(Throwable error) {
        for (Throwable causa = error; causa != null; causa = causa.getCause()) {
            if (causa instanceof com.google.api.gax.rpc.AbortedException) return true;
            if (causa instanceof io.grpc.StatusRuntimeException status
                    && (status.getStatus().getCode() == io.grpc.Status.Code.ABORTED
                    || status.getStatus().getCode() == io.grpc.Status.Code.UNAVAILABLE)) return true;
        }
        return false;
    }

    /** Starts only the head of a driver's queue, atomically, after assignment or completion. */
    public Mono<Void> iniciarSiguienteEntrega(String repartidorId) {
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot driverSnapshot = transaction.get(collection().document(repartidorId)).get();
            Repartidor driver = driverSnapshot.exists() ? driverSnapshot.toObject(Repartidor.class) : null;
            if (driver == null || !driver.isActivo()
                    || !GpsElegibilidad.ubicacionReciente(driver.getUbicacionActual(), gpsMaxAgeMinutes)) return null;
            String assignedVehicleId = driver.getVehiculoId();
            if (assignedVehicleId == null || assignedVehicleId.isBlank()) return null;
            DocumentReference assignedVehicleRef = firestore.collection(Colecciones.VEHICULOS).document(assignedVehicleId);
            DocumentSnapshot assignedVehicleSnapshot = transaction.get(assignedVehicleRef).get();
            if (!vehicleAllowsDelivery(assignedVehicleSnapshot, repartidorId)) return null;
            QuerySnapshot snapshot = transaction.get(firestore.collection(Colecciones.PEDIDOS)
                    .whereEqualTo("repartidorId", repartidorId)).get();
            QuerySnapshot entregasSnapshot = transaction.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                    .whereEqualTo("repartidorId", repartidorId)).get();
            java.util.List<com.google.cloud.firestore.QueryDocumentSnapshot> active = snapshot.getDocuments().stream()
                    .filter(d -> !EstadoPedido.ENTREGADO.name().equals(d.getString("estado"))
                            && !EstadoPedido.CANCELADO.name().equals(d.getString("estado")))
                    .sorted(java.util.Comparator
                            .comparing((DocumentSnapshot d) -> d.getLong("ordenEntrega"),
                                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                            .thenComparing(d -> d.getDate("creadoEn"),
                                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                            .thenComparing(DocumentSnapshot::getId))
                    .toList();
            if (active.stream().anyMatch(d -> EstadoPedido.EN_CAMINO.name().equals(d.getString("estado")))) return null;
            if (entregasSnapshot.getDocuments().stream()
                    .anyMatch(d -> EstadoEntregaParcial.EN_CAMINO.name().equals(d.getString("estado")))) return null;
            DocumentSnapshot partialNext = entregasSnapshot.getDocuments().stream()
                    .filter(d -> EstadoEntregaParcial.ASIGNADA.name().equals(d.getString("estado"))
                            || EstadoEntregaParcial.PREPARADA.name().equals(d.getString("estado")))
                    .min(java.util.Comparator.comparing((DocumentSnapshot d) -> d.getDate("asignadoEn"),
                                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                            .thenComparing(DocumentSnapshot::getId)).orElse(null);
            DocumentSnapshot orderNext = active.stream()
                    .filter(d -> EstadoPedido.CONFIRMADO.name().equals(d.getString("estado"))
                            || EstadoPedido.EN_PREPARACION.name().equals(d.getString("estado")))
                    .findFirst().orElse(null);
            boolean startPartial = partialNext != null && (orderNext == null
                    || fechaAnteriorOIgual(partialNext.getDate("asignadoEn"), orderNext.getDate("asignadoEn")));
            if (startPartial) {
                EntregaParcial entrega = partialNext.toObject(EntregaParcial.class);
                if (entrega == null) return null;
                DocumentReference pedidoRef = firestore.collection(Colecciones.PEDIDOS).document(entrega.getPedidoId());
                DocumentSnapshot pedidoSnapshot = transaction.get(pedidoRef).get();
                if (!pedidoSnapshot.exists() || !pedidoStillActive(pedidoSnapshot)
                        || !assignedVehicleId.equals(entrega.getVehiculoId())
                        || !repartidorId.equals(entrega.getRepartidorId())) return null;
                DocumentReference vehicleRef = assignedVehicleRef;
                DocumentSnapshot vehicleSnapshot = assignedVehicleSnapshot;
                if (!vehicleAllowsDelivery(vehicleSnapshot, repartidorId)) return null;
                java.util.Date now = new java.util.Date();
                entrega.setEstado(EstadoEntregaParcial.EN_CAMINO);
                entrega.setInicioOperativoEn(now);
                java.util.List<HistorialEntregaParcial> entregaHistory = entrega.getHistorialEstados() == null
                        ? new java.util.ArrayList<>() : new java.util.ArrayList<>(entrega.getHistorialEstados());
                entregaHistory.add(new HistorialEntregaParcial(EstadoEntregaParcial.EN_CAMINO, now, "SISTEMA",
                        "Entrega iniciada automáticamente al quedar libre la moto."));
                entrega.setHistorialEstados(entregaHistory);
                transaction.set(partialNext.getReference(), entrega);
                Pedido parent = pedidoSnapshot.toObject(Pedido.class);
                if (parent != null && parent.getEstado() != EstadoPedido.EN_CAMINO) {
                    java.util.List<HistorialEstado> parentHistory = parent.getHistorialEstados() == null
                            ? new java.util.ArrayList<>() : new java.util.ArrayList<>(parent.getHistorialEstados());
                    parentHistory.add(new HistorialEstado(EstadoPedido.EN_CAMINO, now, "SISTEMA",
                            "Una entrega parcial en cola salió automáticamente."));
                    transaction.update(pedidoRef, "estado", EstadoPedido.EN_CAMINO.name(), "historialEstados", parentHistory);
                }
                transaction.update(collection().document(repartidorId), "entregaActivaId", entrega.getId(),
                        "estado", EstadoRepartidor.EN_RUTA.name());
                String vehicleState = estadoVehiculo(vehicleSnapshot);
                if ("DISPONIBLE".equals(EstadoOperativoVehiculo.normalizar(vehicleState))) {
                    transaction.update(vehicleRef, "estadoOperativo", "EN_REPARTO", "actualizadoEn", now);
                }
                return null;
            }
            if (orderNext == null) return null;
            DocumentSnapshot next = orderNext;
            String state = next.getString("estado");
            if (!EstadoPedido.CONFIRMADO.name().equals(state)
                    && !EstadoPedido.EN_PREPARACION.name().equals(state)) return null;

            Pedido pedido = next.toObject(Pedido.class);
            if (pedido == null || !pedidoStillActive(next)
                    || !repartidorId.equals(pedido.getRepartidorId())
                    || !vehicleAllowsDelivery(assignedVehicleSnapshot, repartidorId)) return null;
            java.util.List<HistorialEstado> history = pedido == null || pedido.getHistorialEstados() == null
                    ? new java.util.ArrayList<>() : new java.util.ArrayList<>(pedido.getHistorialEstados());
            java.util.Date now = new java.util.Date();
            if (EstadoPedido.CONFIRMADO.name().equals(state)) {
                history.add(new HistorialEstado(EstadoPedido.EN_PREPARACION, now, "SISTEMA",
                        "Preparación iniciada automáticamente tras asignar y reservar el stock."));
            }
            history.add(new HistorialEstado(EstadoPedido.EN_CAMINO, now, "SISTEMA",
                    "Flujo de reparto iniciado automáticamente; la ubicación GPS corresponde al último reporte recibido."));
            transaction.update(next.getReference(), "estado", EstadoPedido.EN_CAMINO.name(), "historialEstados", history);
            transaction.update(collection().document(repartidorId), "entregaActivaId", pedido.getId(),
                    "estado", EstadoRepartidor.EN_RUTA.name());
            if ("DISPONIBLE".equals(EstadoOperativoVehiculo.normalizar(estadoVehiculo(assignedVehicleSnapshot)))) {
                transaction.update(assignedVehicleRef, "estadoOperativo", "EN_REPARTO", "actualizadoEn", now);
            }
            return null;
        })).then().retryWhen(Retry.backoff(10, Duration.ofMillis(100))
                .maxBackoff(Duration.ofSeconds(2))
                .filter(RepartidorRepository::esConflictoTransitorioFirestore));
    }

    private boolean vehicleAllowsDelivery(DocumentSnapshot vehicle, String repartidorId) {
        if (vehicle == null || !vehicle.exists() || !Boolean.TRUE.equals(vehicle.getBoolean("activo"))) return false;
        String assignedDriver = vehicle.getString("repartidorId");
        return repartidorId.equals(assignedDriver)
                && EstadoOperativoVehiculo.permiteAsignacion(estadoVehiculo(vehicle));
    }

    private boolean pedidoStillActive(DocumentSnapshot pedido) {
        String estado = pedido.getString("estado");
        return estado != null && !EstadoPedido.ENTREGADO.name().equals(estado)
                && !EstadoPedido.CANCELADO.name().equals(estado);
    }

    private boolean fechaAnteriorOIgual(java.util.Date primera, java.util.Date segunda) {
        if (primera == null) return segunda == null;
        return segunda == null || !primera.after(segunda);
    }

    /** Sincroniza el estado de ruta sin sobrescribir mantenimiento, inactividad o bloqueo. */
    public Mono<Void> sincronizarEstadoVehiculo(String repartidorId, String estadoObjetivo) {
        if (estadoObjetivo == null || estadoObjetivo.isBlank()) return Mono.empty();
        DocumentReference driverRef = collection().document(repartidorId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot driver = transaction.get(driverRef).get();
            if (!driver.exists()) return null;
            String vehicleId = driver.getString("vehiculoId");
            if (vehicleId == null || vehicleId.isBlank()) return null;
            DocumentReference vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(vehicleId);
            DocumentSnapshot vehicle = transaction.get(vehicleRef).get();
            if (!vehicle.exists() || !repartidorId.equals(vehicle.getString("repartidorId"))) return null;
            String actual = EstadoOperativoVehiculo.normalizar(estadoVehiculo(vehicle));
            if (("DISPONIBLE".equals(actual) || "EN_REPARTO".equals(actual))
                    && !actual.equals(EstadoOperativoVehiculo.normalizar(estadoObjetivo))) {
                transaction.update(vehicleRef, "estadoOperativo", estadoObjetivo, "actualizadoEn", new java.util.Date());
            }
            return null;
        })).then();
    }

    private String estadoVehiculo(DocumentSnapshot snapshot) {
        return EstadoOperativoVehiculo.resolver(
                snapshot.getString("estadoOperativo"), snapshot.getString("estado"));
    }

    public Mono<Void> actualizarPlaca(String repartidorId, String placa) {
        DocumentReference ref = collection().document(repartidorId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (!snapshot.exists()) {
                throw new IllegalStateException("No existe el repartidor " + repartidorId);
            }
            transaction.update(ref, "placaVehiculo", placa);
            return null;
        })).then();
    }

    public Mono<Void> actualizarUbicacion(String repartidorId, Ubicacion ubicacion) {
        DocumentReference ref = collection().document(repartidorId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (!snapshot.exists()) {
                throw new IllegalStateException("No existe el repartidor " + repartidorId);
            }
            transaction.update(ref, "ubicacionActual", ubicacion);
            return null;
        })).then();
    }

    /** AsignaciÃ³n bidireccional y con exclusiÃ³n por transacciÃ³n para evitar dobles vehÃ­culos. */
    public Mono<Void> asignarVehiculo(String vehiculoId, String repartidorId, String placa, String actorId, String motivo) {
        DocumentReference driverRef = collection().document(repartidorId);
        DocumentReference vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(vehiculoId);
        DocumentReference historyRef = firestore.collection(Colecciones.HISTORIAL_VEHICULOS).document();
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot driverSnapshot = tx.get(driverRef).get();
            DocumentSnapshot vehicleSnapshot = tx.get(vehicleRef).get();
            if (!driverSnapshot.exists() || !vehicleSnapshot.exists()) throw new IllegalStateException("Repartidor o vehÃ­culo inexistente.");
            Repartidor driver = driverSnapshot.toObject(Repartidor.class);
            String currentDriver = vehicleSnapshot.getString("repartidorId");
            String currentVehicle = driver.getVehiculoId();
            if (currentVehicle != null && !currentVehicle.equals(vehiculoId)) throw new IllegalStateException("El repartidor ya tiene otro vehÃ­culo asignado.");
            DocumentReference oldVehicleRef = currentVehicle == null ? null : firestore.collection(Colecciones.VEHICULOS).document(currentVehicle);
            DocumentSnapshot oldVehicle = oldVehicleRef == null ? null : tx.get(oldVehicleRef).get();
            DocumentReference previousDriverRef = currentDriver == null || currentDriver.equals(repartidorId) ? null : collection().document(currentDriver);
            DocumentSnapshot previousDriver = previousDriverRef == null ? null : tx.get(previousDriverRef).get();
            if (oldVehicleRef != null && oldVehicle.exists() && !vehiculoId.equals(currentVehicle)) {
                tx.update(oldVehicleRef, "repartidorId", null, "actualizadoEn", new java.util.Date());
            }
            if (previousDriverRef != null && previousDriver.exists()) {
                tx.update(previousDriverRef, "vehiculoId", null, "placaVehiculo", null);
            }
            tx.update(driverRef, "vehiculoId", vehiculoId, "placaVehiculo", placa);
            tx.update(vehicleRef, "repartidorId", repartidorId, "actualizadoEn", new java.util.Date());
            java.util.Map<String, Object> history = new java.util.HashMap<>();
            history.put("vehiculoId", vehiculoId); history.put("tipo", "ASIGNACION");
            history.put("detalle", "Responsable " + (currentDriver == null ? "" : currentDriver + " â†’ ") + repartidorId + (motivo == null ? "" : ": " + motivo));
            history.put("responsableId", actorId); history.put("fecha", new java.util.Date());
            tx.set(historyRef, history);
            return null;
        })).then();
    }

    public Mono<Void> desasignarVehiculo(String vehiculoId, String actorId, String motivo) {
        DocumentReference vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(vehiculoId);
        DocumentReference historyRef = firestore.collection(Colecciones.HISTORIAL_VEHICULOS).document();
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot vehicle = tx.get(vehicleRef).get();
            if (!vehicle.exists()) throw new IllegalStateException("No existe el vehÃ­culo.");
            String driverId = vehicle.getString("repartidorId");
            DocumentReference driverRef = driverId == null ? null : collection().document(driverId);
            DocumentSnapshot driver = driverRef == null ? null : tx.get(driverRef).get();
            tx.update(vehicleRef, "repartidorId", null, "actualizadoEn", new java.util.Date());
            if (driverRef != null && driver.exists()) tx.update(driverRef, "vehiculoId", null, "placaVehiculo", null);
            java.util.Map<String, Object> history = new java.util.HashMap<>();
            history.put("vehiculoId", vehiculoId); history.put("tipo", "DESASIGNACION");
            history.put("detalle", motivo == null ? "Responsable retirado: " + driverId : motivo);
            history.put("responsableId", actorId); history.put("fecha", new java.util.Date());
            tx.set(historyRef, history);
            return null;
        })).then();
    }
}
