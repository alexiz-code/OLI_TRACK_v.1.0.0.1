package com.example.backend.repository;

import com.example.backend.model.ReservacionPedido;
import com.example.backend.util.Colecciones;
import com.google.cloud.firestore.Firestore;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;

@Repository
public class ReservacionPedidoRepository extends FirestoreRepository<ReservacionPedido> {
    public ReservacionPedidoRepository(Firestore firestore) { super(firestore, Colecciones.RESERVACIONES_PEDIDO, ReservacionPedido.class); }
    public Flux<ReservacionPedido> listarPorCliente(String clienteId) { return findByField("clienteId", clienteId); }
}
