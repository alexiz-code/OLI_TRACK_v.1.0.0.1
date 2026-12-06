package com.example.backend.repository;

import com.example.backend.model.EstadoPedido;
import com.example.backend.model.Pedido;
import com.example.backend.model.HistorialEstado;
import com.example.backend.util.Colecciones;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import org.springframework.stereotype.Repository;
import org.springframework.beans.factory.annotation.Value;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Map;

@Repository
public class PedidoRepository extends FirestoreRepository<Pedido> {

    @Value("${app.pedidos.asignacion-lease-ms:90000}")
    private long asignacionLeaseMs = 90000;
    @Value("${app.pedidos.asignacion-reintento-timeout-ms:70000}")
    private long asignacionRetryTimeoutMs = 70000;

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

    /** Registra una sola llegada aunque el cliente repita la petición o existan instancias concurrentes. */
    public Mono<Boolean> registrarLlegada(String pedidoId, String uid) {
        DocumentReference ref = collection().document(pedidoId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (!snapshot.exists() || !EstadoPedido.EN_CAMINO.name().equals(snapshot.getString("estado"))) {
                throw new IllegalStateException("El pedido ya no está en camino.");
            }
            if (snapshot.getDate("llegadaEn") != null) return false;
            Pedido pedido = snapshot.toObject(Pedido.class);
            java.util.List<HistorialEstado> historial = pedido.getHistorialEstados() == null
                    ? new java.util.ArrayList<>() : new java.util.ArrayList<>(pedido.getHistorialEstados());
            java.util.Date ahora = new java.util.Date();
            historial.add(new HistorialEstado(EstadoPedido.EN_CAMINO, ahora, uid, "El repartidor llegó al destino"));
            transaction.update(ref, "llegadaEn", ahora, "historialEstados", historial);
            return true;
        }));
    }

    /** Lease distribuido para que varias instancias no recorran la cola FIFO en paralelo. */
    public Mono<Boolean> iniciarLeaseCola(String token) {
        DocumentReference ref = firestore.collection(Colecciones.BLOQUEOS_OPERATIVOS).document("cola-pedidos");
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            Date ahora = new Date();
            Date hasta = snapshot.exists() ? snapshot.getDate("hasta") : null;
            if (hasta != null && hasta.after(ahora)) return false;
            transaction.set(ref, Map.of("token", token,
                    "hasta", new Date(ahora.getTime() + 150_000L), "actualizadoEn", ahora));
            return true;
        }));
    }

    public Mono<Void> liberarLeaseCola(String token) {
        DocumentReference ref = firestore.collection(Colecciones.BLOQUEOS_OPERATIVOS).document("cola-pedidos");
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(ref).get();
            if (snapshot.exists() && token.equals(snapshot.getString("token"))) transaction.delete(ref);
            return null;
        })).then();
    }

    /** Crea el pedido y reserva un número legible en la misma transacción. */
    public Mono<Pedido> crearConNumeroComercial(Pedido pedido) {
        LocalDate hoy = LocalDate.now(ZoneId.of("America/Lima"));
        String fecha = hoy.format(DateTimeFormatter.BASIC_ISO_DATE);
        DocumentReference contadorRef = firestore.collection(Colecciones.SECUENCIAS_PEDIDOS).document(fecha);
        DocumentReference pedidoRef = collection().document(pedido.getId());
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot existingOrder = transaction.get(pedidoRef).get();
            if (existingOrder.exists()) return existingOrder.toObject(Pedido.class);
            DocumentSnapshot contador = transaction.get(contadorRef).get();
            long siguiente = Math.addExact(contador.exists() && contador.getLong("secuencia") != null
                    ? contador.getLong("secuencia") : 0L, 1L);
            pedido.setNumeroComercial("PED-" + fecha + "-" + String.format("%06d", siguiente));
            transaction.set(pedidoRef, pedido);
            transaction.set(contadorRef, Map.of("secuencia", siguiente, "actualizadoEn", new Date()));
            return pedido;
        }));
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
            long leaseEfectivoMs = Math.max(Math.max(1_000L, asignacionLeaseMs),
                    Math.max(1_000L, asignacionRetryTimeoutMs) + 20_000L);
            transaction.update(ref, "asignacionToken", token,
                    "asignacionBloqueadaHasta", new java.util.Date(ahora.getTime() + leaseEfectivoMs));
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
