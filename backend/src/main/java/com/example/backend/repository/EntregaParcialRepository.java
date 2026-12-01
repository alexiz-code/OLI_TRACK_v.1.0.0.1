package com.example.backend.repository;

import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.HistorialEntregaParcial;
import com.example.backend.model.HistorialEstado;
import com.example.backend.model.Pedido;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.util.Colecciones;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.QuerySnapshot;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

@Repository
public class EntregaParcialRepository extends FirestoreRepository<EntregaParcial> {
    public EntregaParcialRepository(Firestore firestore) {
        super(firestore, Colecciones.ENTREGAS_PARCIALES, EntregaParcial.class);
    }

    public Flux<EntregaParcial> findByPedidoId(String pedidoId) {
        return findByField("pedidoId", pedidoId);
    }

    public Flux<EntregaParcial> findByRepartidorId(String repartidorId) {
        return findByField("repartidorId", repartidorId);
    }

    public Mono<String> estadoReserva(String reservaId) {
        if (reservaId == null || reservaId.isBlank()) return Mono.empty();
        return com.example.backend.util.ReactiveFirebase.<com.google.cloud.firestore.DocumentSnapshot>defer(
                        () -> firestore.collection(Colecciones.RESERVAS_STOCK).document(reservaId).get())
                .filter(com.google.cloud.firestore.DocumentSnapshot::exists)
                .map(snapshot -> snapshot.getString("estado"));
    }

    /** Transiciones operativas autorizadas exclusivamente para el conductor asignado. */
    public Mono<EntregaParcial> transicionar(String pedidoId, String entregaId, String uid,
                                             EstadoEntregaParcial destino, String motivo, boolean llegada) {
        var entregaRef = collection().document(entregaId);
        var pedidoRef = firestore.collection(Colecciones.PEDIDOS).document(pedidoId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            var entregaDoc = tx.get(entregaRef).get();
            var pedidoDoc = tx.get(pedidoRef).get();
            if (!entregaDoc.exists() || !pedidoDoc.exists() || !pedidoId.equals(entregaDoc.getString("pedidoId"))) {
                throw new IllegalStateException("La entrega parcial no pertenece al pedido indicado.");
            }
            EntregaParcial entrega = entregaDoc.toObject(EntregaParcial.class);
            if (entrega == null) throw new IllegalStateException("No se pudo leer la entrega parcial.");
            var driverRef = firestore.collection(Colecciones.REPARTIDORES).document(entrega.getRepartidorId());
            var driverDoc = tx.get(driverRef).get();
            if (!driverDoc.exists() || !uid.equals(driverDoc.getString("usuarioId"))) {
                throw new SecurityException("La entrega parcial pertenece a otro repartidor.");
            }
            var vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(entrega.getVehiculoId());
            var vehicleDoc = tx.get(vehicleRef).get();
            var parent = pedidoDoc.toObject(Pedido.class);
            if (parent == null || parent.getEstado() == EstadoPedido.CANCELADO
                    || parent.getEstado() == EstadoPedido.ENTREGADO) {
                throw new IllegalStateException("El pedido ya no admite cambios operativos.");
            }

            Date ahora = new Date();
            if (llegada) {
                if (entrega.getLlegadaEn() != null) return entrega;
                if (entrega.getEstado() != EstadoEntregaParcial.EN_CAMINO) {
                    throw new IllegalStateException("Solo se puede registrar llegada durante la ruta.");
                }
                List<HistorialEntregaParcial> historiaLlegada = entrega.getHistorialEstados() == null
                        ? new ArrayList<>() : new ArrayList<>(entrega.getHistorialEstados());
                historiaLlegada.add(new HistorialEntregaParcial(EstadoEntregaParcial.EN_CAMINO, ahora, uid,
                        "Llegada registrada."));
                entrega.setLlegadaEn(ahora);
                entrega.setHistorialEstados(historiaLlegada);
                tx.set(entregaRef, entrega);
                return entrega;
            }
            if (destino == EstadoEntregaParcial.EN_CAMINO && entrega.getEstado() == EstadoEntregaParcial.EN_CAMINO) return entrega;
            if (destino == EstadoEntregaParcial.EN_CAMINO
                    && entrega.getEstado() != EstadoEntregaParcial.ASIGNADA
                    && entrega.getEstado() != EstadoEntregaParcial.PREPARADA) {
                throw new IllegalStateException("La entrega no está en un estado que permita iniciar ruta.");
            }
            if (destino == EstadoEntregaParcial.FALLIDA) {
                if (entrega.getEstado() == EstadoEntregaParcial.FALLIDA) return entrega;
                if (entrega.getEstado() == EstadoEntregaParcial.ENTREGADA
                        || entrega.getEstado() == EstadoEntregaParcial.CANCELADA) {
                    throw new IllegalStateException("La entrega ya finalizó.");
                }
                QuerySnapshot hermanas = tx.get(collection().whereEqualTo("pedidoId", pedidoId)).get();
                boolean otraActiva = hermanas.getDocuments().stream()
                        .filter(doc -> !entregaId.equals(doc.getId()))
                        .map(doc -> doc.getString("estado"))
                        .anyMatch(estado -> estado != null && List.of("ASIGNADA", "PREPARADA", "EN_CAMINO")
                                .contains(estado));
                entrega.setMotivoEntregaFallida(motivo);
                if (entrega.getIncidencias() == null) entrega.setIncidencias(new ArrayList<>());
                if (motivo != null && !motivo.isBlank()) entrega.getIncidencias().add(motivo);
                List<HistorialEntregaParcial> historial = entrega.getHistorialEstados() == null
                        ? new ArrayList<>() : new ArrayList<>(entrega.getHistorialEstados());
                historial.add(new HistorialEntregaParcial(destino, ahora, uid, motivo));
                entrega.setEstado(destino);
                entrega.setHistorialEstados(historial);
                tx.set(entregaRef, entrega);
                if (entregaId.equals(driverDoc.getString("entregaActivaId"))) {
                    tx.update(driverRef, "entregaActivaId", null, "estado", EstadoRepartidor.DISPONIBLE.name());
                }
                if (vehicleDoc.exists() && "EN_REPARTO".equals(EstadoOperativoVehiculo.normalizar(
                        EstadoOperativoVehiculo.resolver(vehicleDoc.getString("estadoOperativo"), vehicleDoc.getString("estado"))))) {
                    tx.update(vehicleRef, "estadoOperativo", "DISPONIBLE", "actualizadoEn", ahora);
                }
                if (!otraActiva && parent.getEstado() != EstadoPedido.ENTREGA_FALLIDA) {
                    List<HistorialEstado> historiaPedido = parent.getHistorialEstados() == null
                            ? new ArrayList<>() : new ArrayList<>(parent.getHistorialEstados());
                    historiaPedido.add(new HistorialEstado(EstadoPedido.ENTREGA_FALLIDA, ahora, uid,
                            "Una entrega parcial falló; el stock reservado queda pendiente de resolución."));
                    tx.update(pedidoRef, "estado", EstadoPedido.ENTREGA_FALLIDA.name(), "historialEstados", historiaPedido);
                }
                return entrega;
            }

            if (destino != EstadoEntregaParcial.EN_CAMINO) {
                throw new IllegalArgumentException("Transición parcial no admitida.");
            }
            List<HistorialEntregaParcial> historial = entrega.getHistorialEstados() == null
                    ? new ArrayList<>() : new ArrayList<>(entrega.getHistorialEstados());
            if (destino == EstadoEntregaParcial.EN_CAMINO) {
                if (!entregaId.equals(driverDoc.getString("entregaActivaId"))) {
                    throw new IllegalStateException("El conductor ya no tiene esta entrega activa.");
                }
                entrega.setEstado(EstadoEntregaParcial.EN_CAMINO);
                entrega.setInicioOperativoEn(ahora);
                historial.add(new HistorialEntregaParcial(destino, ahora, uid,
                        "El repartidor inició la ruta; GPS corresponde al último reporte."));
                if (parent.getEstado() != EstadoPedido.EN_CAMINO) {
                    List<HistorialEstado> historiaPedido = parent.getHistorialEstados() == null
                            ? new ArrayList<>() : new ArrayList<>(parent.getHistorialEstados());
                    historiaPedido.add(new HistorialEstado(EstadoPedido.EN_CAMINO, ahora, uid,
                            "Hay entregas parciales en ruta."));
                    tx.update(pedidoRef, "estado", EstadoPedido.EN_CAMINO.name(), "historialEstados", historiaPedido);
                }
                if (vehicleDoc.exists() && "DISPONIBLE".equals(EstadoOperativoVehiculo.normalizar(
                        EstadoOperativoVehiculo.resolver(vehicleDoc.getString("estadoOperativo"), vehicleDoc.getString("estado"))))) {
                    tx.update(vehicleRef, "estadoOperativo", "EN_REPARTO", "actualizadoEn", ahora);
                }
                tx.update(driverRef, "estado", EstadoRepartidor.EN_RUTA.name());
            }
            entrega.setHistorialEstados(historial);
            tx.set(entregaRef, entrega);
            return entrega;
        }));
    }
}
