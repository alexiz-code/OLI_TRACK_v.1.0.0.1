package com.example.backend.repository;

import com.example.backend.model.EstadoPedido;
import com.example.backend.model.Pedido;
import com.example.backend.util.Colecciones;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Repository
public class PedidoRepository extends FirestoreRepository<Pedido> {

    public PedidoRepository(Firestore firestore) {
        super(firestore, Colecciones.PEDIDOS, Pedido.class);
    }

    public Flux<Pedido> findByClienteId(String clienteId) {
        return findByField("clienteId", clienteId);
    }

    public Flux<Pedido> findByRepartidorId(String repartidorId) {
        return findByField("repartidorId", repartidorId);
    }

    public Flux<Pedido> findByEstado(EstadoPedido estado) {
        return findByField("estado", estado.name());
    }

    public Mono<Boolean> iniciarAsignacion(String pedidoId, String token) {
        DocumentReference ref = collection().document(pedidoId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            String repartidorId = snapshot.exists() ? snapshot.getString("repartidorId") : null;
            if (!snapshot.exists() || (repartidorId != null && !repartidorId.isBlank())) return false;
            java.util.Date ahora = new java.util.Date();
            java.util.Date bloqueadoHasta = snapshot.getDate("asignacionBloqueadaHasta");
            if (bloqueadoHasta != null && bloqueadoHasta.after(ahora)) return false;
            transaction.update(ref, "asignacionToken", token,
                    "asignacionBloqueadaHasta", new java.util.Date(ahora.getTime() + 60_000));
            return true;
        }));
    }

    public Mono<Void> finalizarAsignacion(String pedidoId, String token) {
        DocumentReference ref = collection().document(pedidoId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (snapshot.exists() && token.equals(snapshot.getString("asignacionToken"))) {
                transaction.update(ref, "asignacionToken", null, "asignacionBloqueadaHasta", null);
            }
            return null;
        })).then();
    }
}
