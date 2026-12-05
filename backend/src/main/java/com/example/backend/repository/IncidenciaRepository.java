package com.example.backend.repository;

import com.example.backend.model.EstadoIncidencia;
import com.example.backend.model.Incidencia;
import com.example.backend.model.HistorialIncidencia;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.util.Colecciones;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;

@Repository
public class IncidenciaRepository extends FirestoreRepository<Incidencia> {

    public IncidenciaRepository(Firestore firestore) {
        super(firestore, Colecciones.INCIDENCIAS, Incidencia.class);
    }

    public Flux<Incidencia> findByPedidoId(String pedidoId) {
        return findByField("pedidoId", pedidoId);
    }

    public Flux<Incidencia> findByRepartidorId(String repartidorId) {
        return findByField("repartidorId", repartidorId);
    }

    public Flux<Incidencia> findByEstado(EstadoIncidencia estado) {
        return findByField("estado", estado.name());
    }

    public reactor.core.publisher.Mono<Incidencia> transicionarEstado(String id, EstadoIncidencia esperado,
            EstadoIncidencia destino, String actorId, String motivo, String operacionId) {
        DocumentReference ref = collection().document(id);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot snapshot = tx.get(ref).get();
            if (!snapshot.exists()) throw new IllegalArgumentException("No existe la incidencia solicitada.");
            Incidencia incidencia = snapshot.toObject(Incidencia.class);
            if (incidencia == null) throw new IllegalStateException("No se pudo leer la incidencia.");
            java.util.List<HistorialIncidencia> historial = incidencia.getHistorialCambios() == null
                    ? new java.util.ArrayList<>() : new java.util.ArrayList<>(incidencia.getHistorialCambios());
            HistorialIncidencia repetida = historial.stream()
                    .filter(item -> operacionId.equals(item.getOperacionId())).findFirst().orElse(null);
            if (repetida != null) {
                if (repetida.getEstado() == destino && actorId.equals(repetida.getResponsableId())
                        && motivo.equals(repetida.getMotivo())) return incidencia;
                throw new IllegalStateException("El identificador de operación ya fue usado para otro cambio.");
            }
            if (incidencia.getEstado() != esperado)
                throw new IllegalStateException("La incidencia cambió de estado; actualiza el caso antes de continuar.");
            boolean transicionValida = (esperado == EstadoIncidencia.ABIERTA && destino == EstadoIncidencia.EN_REVISION)
                    || (esperado == EstadoIncidencia.EN_REVISION && destino == EstadoIncidencia.CERRADA);
            if (!transicionValida) throw new IllegalStateException("La transición de estado solicitada no está permitida.");

            if (destino == EstadoIncidencia.CERRADA) validarCierre(tx, incidencia);
            java.util.Date ahora = new java.util.Date();
            historial.add(new HistorialIncidencia(destino, ahora, actorId, motivo.trim(), operacionId));
            incidencia.setEstado(destino);
            incidencia.setHistorialCambios(historial);
            if (destino == EstadoIncidencia.CERRADA) incidencia.setCerradoEn(ahora);
            tx.set(ref, incidencia);
            return incidencia;
        })).onErrorMap(error -> error instanceof IllegalStateException || error instanceof IllegalArgumentException,
                error -> new com.example.backend.exception.ApiException(
                        error.getMessage() != null && error.getMessage().contains("cambió de estado")
                                ? org.springframework.http.HttpStatus.CONFLICT
                                : org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                        error.getMessage()));
    }

    private void validarCierre(com.google.cloud.firestore.Transaction tx, Incidencia incidencia) throws Exception {
        if (incidencia.getEntregaParcialId() != null && !incidencia.getEntregaParcialId().isBlank()) {
            DocumentSnapshot entrega = tx.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                    .document(incidencia.getEntregaParcialId())).get();
            if (entrega.exists()) {
                String estado = entrega.getString("estado");
                if (estado != null && java.util.Set.of(EstadoEntregaParcial.ENTREGADA.name(),
                        EstadoEntregaParcial.RESUELTA.name(), EstadoEntregaParcial.FALLIDA.name(),
                        EstadoEntregaParcial.CANCELADA.name()).contains(estado)) return;
                throw new IllegalStateException("La entrega asociada sigue " + (estado == null ? "sin estado conocido" : estado)
                        + "; resuélvela antes de cerrar la incidencia.");
            }
        }
        if (incidencia.getPedidoId() != null && !incidencia.getPedidoId().isBlank()) {
            DocumentSnapshot pedido = tx.get(firestore.collection(Colecciones.PEDIDOS).document(incidencia.getPedidoId())).get();
            if (pedido.exists()) {
                String estado = pedido.getString("estado");
                if (estado != null && java.util.Set.of(EstadoPedido.ENTREGADO.name(), EstadoPedido.CANCELADO.name(),
                        EstadoPedido.ENTREGA_FALLIDA.name()).contains(estado)) return;
                throw new IllegalStateException("El pedido asociado sigue " + (estado == null ? "sin estado conocido" : estado)
                        + "; no se puede cerrar el caso todavía.");
            }
        }
        if (incidencia.getVehiculoId() != null && !incidencia.getVehiculoId().isBlank())
            throw new IllegalStateException("El reporte requiere finalizar el mantenimiento desde la gestión del vehículo.");
        throw new IllegalStateException("No hay un pedido o entrega resuelta que permita cerrar esta incidencia.");
    }

    public reactor.core.publisher.Mono<Incidencia> registrarAveriaVehiculo(Incidencia incidencia, boolean inseguro) {
        DocumentReference incidenciaRef = collection().document();
        DocumentReference vehiculoRef = firestore.collection(Colecciones.VEHICULOS).document(incidencia.getVehiculoId());
        incidencia.setId(incidenciaRef.getId());
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot vehiculo = transaction.get(vehiculoRef).get();
            if (!vehiculo.exists()) throw new IllegalStateException("No existe el vehículo asignado.");
            if (!incidencia.getRepartidorId().equals(vehiculo.getString("repartidorId")))
                throw new IllegalStateException("El vehículo ya no está asignado a este repartidor.");
            transaction.set(incidenciaRef, incidencia);
            if (inseguro) transaction.update(vehiculoRef, "estadoOperativo", "PENDIENTE_REVISION", "actualizadoEn", new java.util.Date());
            return incidencia;
        }));
    }
}
