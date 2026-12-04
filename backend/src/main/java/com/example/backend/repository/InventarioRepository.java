package com.example.backend.repository;

import com.example.backend.model.Inventario;
import com.example.backend.model.Kardex;
import com.example.backend.model.TipoMovimiento;
import com.example.backend.util.Colecciones;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.QuerySnapshot;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class InventarioRepository extends FirestoreRepository<Inventario> {

    public InventarioRepository(Firestore firestore) {
        super(firestore, Colecciones.INVENTARIOS, Inventario.class);
    }

    /** Cada producto tiene, a lo sumo, un documento de inventario. */
    public Mono<Inventario> findByProductoId(String productoId) {
        return findByField("productoId", productoId).next();
    }

    /** Aplica en una sola transacción todos los movimientos de inventario de un pedido. */
    public Mono<Void> aplicarMovimientoPedido(String operacionId, Map<String, Integer> cantidades,
                                               boolean descontar, String motivo) {
        if (cantidades.isEmpty()) {
            return Mono.empty();
        }
        if (cantidades.size() > 249) {
            return Mono.error(new IllegalArgumentException("El pedido contiene demasiados productos"));
        }

        DocumentReference operacionRef = firestore.collection(Colecciones.OPERACIONES_STOCK_PEDIDOS)
                .document(operacionId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (operacion.exists()) {
                return null;
            }

            List<MovimientoPendiente> movimientos = new ArrayList<>();
            List<Kardex> saldosIniciales = new ArrayList<>();
            for (Map.Entry<String, Integer> entrada : cantidades.entrySet()) {
                String productoId = entrada.getKey();
                int cantidad = entrada.getValue();
                if (cantidad <= 0) {
                    throw new IllegalArgumentException("La cantidad debe ser mayor que cero para " + productoId);
                }

                QuerySnapshot resultado = transaction.get(collection()
                        .whereEqualTo("productoId", productoId)).get();
                if (resultado.isEmpty()) {
                    throw new IllegalStateException("No existe inventario para el producto " + productoId);
                }
                if (resultado.size() > 1) {
                    throw new IllegalStateException("Hay más de un inventario para el producto " + productoId);
                }

                DocumentSnapshot documento = resultado.getDocuments().get(0);
                Inventario inventario = documento.toObject(Inventario.class);
                if (inventario == null) {
                    throw new IllegalStateException("No se pudo leer el inventario del producto " + productoId);
                }
                int anterior = inventario.getStockActual();
                int nuevo = descontar ? anterior - cantidad : anterior + cantidad;
                if (descontar && nuevo < 0) {
                    throw new IllegalStateException("Stock insuficiente para el producto " + productoId
                            + " (disponible: " + anterior + ", solicitado: " + cantidad + ")");
                }
                if (nuevo < 0) {
                    throw new IllegalStateException("El movimiento dejaría stock negativo para " + productoId);
                }
                movimientos.add(new MovimientoPendiente(documento.getReference(), productoId,
                        cantidad, anterior, nuevo));
                Kardex inicial = saldoInicial(transaction, productoId, anterior);
                if (inicial != null) saldosIniciales.add(inicial);
            }

            // Todas las lecturas ocurren antes de escribir, como exige Firestore.
            for (Kardex inicial : saldosIniciales) transaction.set(
                    firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (MovimientoPendiente movimiento : movimientos) {
                transaction.update(movimiento.inventarioRef(), Map.of(
                        "stockActual", movimiento.stockNuevo(),
                        "actualizadoEn", new Date()
                ));

                Kardex kardex = new Kardex();
                kardex.setId(kardexId(operacionId, "ALMACEN_PRINCIPAL", movimiento.productoId()));
                kardex.setProductoId(movimiento.productoId());
                kardex.setTipoMovimiento(descontar ? TipoMovimiento.SALIDA : TipoMovimiento.ENTRADA);
                kardex.setCantidad(movimiento.cantidad());
                kardex.setStockAnterior(movimiento.stockAnterior());
                kardex.setStockNuevo(movimiento.stockNuevo());
                kardex.setMotivo(motivo);
                kardex.setUbicacionTipo("ALMACEN_PRINCIPAL"); kardex.setUbicacionId("ALMACEN_PRINCIPAL");
                kardex.setStockFisicoAnterior(movimiento.stockAnterior()); kardex.setStockFisicoNuevo(movimiento.stockNuevo());
                kardex.setDisponibleAnterior(movimiento.stockAnterior()); kardex.setDisponibleNuevo(movimiento.stockNuevo());
                kardex.setReferenciaTipo("PEDIDO"); kardex.setReferenciaId(operacionId);
                kardex.setPedidoId(operacionId.replaceFirst("^(reserva-|reposicion-)", ""));
                kardex.setOperacionId(operacionId); kardex.setCreadoEn(new Date());
                transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);
            }
            transaction.set(operacionRef, Map.of(
                    "tipo", descontar ? "RESERVA" : "REPOSICION",
                    "creadoEn", new Date()
            ));
            return null;
        })).then();
    }

    private record MovimientoPendiente(DocumentReference inventarioRef, String productoId,
                                       int cantidad, int stockAnterior, int stockNuevo) { }

    /** Revierte solo salidas de planta registradas por el flujo anterior de pedidos. */
    public Mono<Void> reponerReservaPlantaLegada(String pedidoId, Map<String, Integer> cantidades) {
        DocumentReference reservaRef = firestore.collection(Colecciones.OPERACIONES_STOCK_PEDIDOS)
                .document("reserva-" + pedidoId);
        DocumentReference reposicionRef = firestore.collection(Colecciones.OPERACIONES_STOCK_PEDIDOS)
                .document("reposicion-" + pedidoId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot reserva = transaction.get(reservaRef).get();
            DocumentSnapshot reposicion = transaction.get(reposicionRef).get();
            if (!reserva.exists() || !"RESERVA".equals(reserva.getString("tipo")) || reposicion.exists()) return null;
            List<MovimientoPendiente> movimientos = new ArrayList<>();
            List<Kardex> saldosIniciales = new ArrayList<>();
            for (Map.Entry<String, Integer> entrada : cantidades.entrySet()) {
                if (entrada.getValue() == null || entrada.getValue() <= 0) {
                    throw new IllegalArgumentException("La cantidad de compensación debe ser positiva.");
                }
                QuerySnapshot resultado = transaction.get(collection().whereEqualTo("productoId", entrada.getKey())).get();
                if (resultado.size() != 1) {
                    throw new IllegalStateException("Inventario de planta inexistente o duplicado para " + entrada.getKey());
                }
                DocumentSnapshot documento = resultado.getDocuments().get(0);
                Inventario inventario = documento.toObject(Inventario.class);
                if (inventario == null) throw new IllegalStateException("No se pudo leer el inventario para " + entrada.getKey());
                int anterior = inventario.getStockActual();
                movimientos.add(new MovimientoPendiente(documento.getReference(), entrada.getKey(),
                        entrada.getValue(), anterior, Math.addExact(anterior, entrada.getValue())));
                Kardex inicial = saldoInicial(transaction, entrada.getKey(), anterior);
                if (inicial != null) saldosIniciales.add(inicial);
            }
            Date ahora = new Date();
            for (Kardex inicial : saldosIniciales) transaction.set(
                    firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (MovimientoPendiente movimiento : movimientos) {
                transaction.update(movimiento.inventarioRef(), Map.of(
                        "stockActual", movimiento.stockNuevo(), "actualizadoEn", ahora));
                Kardex kardex = new Kardex();
                kardex.setId("reposicion_" + pedidoId + "_" + movimiento.productoId());
                kardex.setProductoId(movimiento.productoId());
                kardex.setTipoMovimiento(TipoMovimiento.ENTRADA);
                kardex.setCantidad(movimiento.cantidad());
                kardex.setStockAnterior(movimiento.stockAnterior());
                kardex.setStockNuevo(movimiento.stockNuevo());
                kardex.setMotivo("COMPENSACION DE RESERVA DE PLANTA LEGADA " + pedidoId);
                kardex.setUbicacionTipo("ALMACEN_PRINCIPAL"); kardex.setUbicacionId("ALMACEN_PRINCIPAL");
                kardex.setStockFisicoAnterior(movimiento.stockAnterior()); kardex.setStockFisicoNuevo(movimiento.stockNuevo());
                kardex.setDisponibleAnterior(movimiento.stockAnterior()); kardex.setDisponibleNuevo(movimiento.stockNuevo());
                kardex.setReferenciaTipo("PEDIDO"); kardex.setReferenciaId(pedidoId); kardex.setPedidoId(pedidoId);
                kardex.setOperacionId("reposicion-" + pedidoId); kardex.setCreadoEn(ahora);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);
            }
            transaction.set(reposicionRef, Map.of("tipo", "REPOSICION_LEGADA", "pedidoId", pedidoId, "creadoEn", ahora));
            return null;
        })).then();
    }

    /** Actualiza un movimiento manual sin perder cambios concurrentes sobre el mismo inventario. */
    public Mono<Inventario> aplicarMovimientoManual(String inventarioId, TipoMovimiento tipo,
                                                     int cantidad, String motivo, String operacionId) {
        return aplicarMovimientoManual(inventarioId, tipo, cantidad, motivo, operacionId, "SISTEMA");
    }

    public Mono<Inventario> aplicarMovimientoManual(String inventarioId, TipoMovimiento tipo,
                                                     int cantidad, String motivo, String operacionId,
                                                     String responsableId) {
        String op = operacionId == null || operacionId.isBlank() ? UUID.randomUUID().toString() : operacionId;
        DocumentReference inventarioRef = collection().document(inventarioId);
        return com.example.backend.util.ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot snapshot = transaction.get(inventarioRef).get();
            if (!snapshot.exists()) {
                throw new IllegalStateException("No se encontró el inventario " + inventarioId);
            }
            Inventario inventario = snapshot.toObject(Inventario.class);
            if (inventario == null) {
                throw new IllegalStateException("No se pudo leer el inventario " + inventarioId);
            }
            Kardex kardexExistente = null;
            DocumentReference kardexRef = firestore.collection(Colecciones.KARDEX)
                    .document(kardexId(op, "ALMACEN_PRINCIPAL", inventario.getProductoId()));
            DocumentSnapshot movimientoExistente = transaction.get(kardexRef).get();
            if (movimientoExistente.exists()) return inventario;
            int anterior = inventario.getStockActual();
            int nuevo = switch (tipo) {
                case ENTRADA -> Math.addExact(anterior, cantidad);
                case SALIDA -> Math.subtractExact(anterior, cantidad);
                case AJUSTE -> cantidad;
                default -> throw new IllegalArgumentException("Este tipo de movimiento no se puede registrar manualmente.");
            };
            if (nuevo < 0) {
                throw new IllegalStateException("El movimiento dejaría el stock en negativo (actual: "
                        + anterior + ", solicitado: " + cantidad + ")");
            }

            Date ahora = new Date();
            Kardex inicial = saldoInicial(transaction, inventario.getProductoId(), anterior);
            if (inicial != null) transaction.set(firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            transaction.update(inventarioRef, Map.of(
                    "stockActual", nuevo,
                    "actualizadoEn", ahora
            ));
            Kardex kardex = new Kardex();
            kardex.setId(kardexRef.getId());
            kardex.setProductoId(inventario.getProductoId());
            kardex.setTipoMovimiento(tipo);
            kardex.setCantidad(cantidad);
            kardex.setStockAnterior(anterior);
            kardex.setStockNuevo(nuevo);
            kardex.setMotivo(motivo);
            kardex.setUbicacionTipo("ALMACEN_PRINCIPAL"); kardex.setUbicacionId("ALMACEN_PRINCIPAL");
            kardex.setStockFisicoAnterior(anterior); kardex.setStockFisicoNuevo(nuevo);
            kardex.setDisponibleAnterior(anterior); kardex.setDisponibleNuevo(nuevo);
            kardex.setReferenciaTipo("AJUSTE_MANUAL"); kardex.setReferenciaId(op);
            kardex.setOperacionId(op); kardex.setMotivo(motivo); kardex.setCreadoEn(ahora);
            kardex.setResponsableId(responsableId);
            transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);
            inventario.setStockActual(nuevo);
            inventario.setActualizadoEn(ahora);
            return inventario;
        }));
    }

    private String kardexId(String operationId, String location, String productId) {
        return UUID.nameUUIDFromBytes((operationId + "|" + location + "|" + productId)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private Kardex saldoInicial(com.google.cloud.firestore.Transaction transaction, String productoId,
            int stockFisico) throws Exception {
        String id = kardexId("saldo-inicial", "ALMACEN_PRINCIPAL", productoId);
        DocumentReference ref = firestore.collection(Colecciones.KARDEX).document(id);
        if (transaction.get(ref).get().exists()) return null;
        Kardex inicial = new Kardex();
        inicial.setId(id); inicial.setProductoId(productoId); inicial.setTipoMovimiento(TipoMovimiento.SALDO_INICIAL);
        inicial.setCantidad(0); inicial.setStockAnterior(stockFisico); inicial.setStockNuevo(stockFisico);
        inicial.setStockFisicoAnterior(stockFisico); inicial.setStockFisicoNuevo(stockFisico);
        inicial.setDisponibleAnterior(stockFisico); inicial.setDisponibleNuevo(stockFisico);
        inicial.setUbicacionTipo("ALMACEN_PRINCIPAL"); inicial.setUbicacionId("ALMACEN_PRINCIPAL");
        inicial.setReferenciaTipo("SALDO_INICIAL"); inicial.setReferenciaId("ALMACEN_PRINCIPAL:" + productoId);
        inicial.setMotivo("Saldo inicial verificado al iniciar el kardex"); inicial.setCreadoEn(new Date());
        return inicial;
    }
}
