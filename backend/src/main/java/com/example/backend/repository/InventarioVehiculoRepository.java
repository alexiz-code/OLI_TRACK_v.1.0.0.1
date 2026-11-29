package com.example.backend.repository;

import com.example.backend.model.Inventario;
import com.example.backend.model.InventarioVehiculo;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.model.MovimientoInventarioVehiculo;
import com.example.backend.model.Kardex;
import com.example.backend.model.TipoMovimiento;
import com.example.backend.model.TipoMovimientoVehiculo;
import com.example.backend.exception.AsignacionPendienteException;
import com.example.backend.util.Colecciones;
import com.example.backend.util.ReactiveFirebase;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.QuerySnapshot;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Date;

@Repository
public class InventarioVehiculoRepository extends FirestoreRepository<InventarioVehiculo> {
    private final Firestore firestore;

    public InventarioVehiculoRepository(Firestore firestore) {
        super(firestore, Colecciones.INVENTARIO_VEHICULOS, InventarioVehiculo.class);
        this.firestore = firestore;
    }

    public Flux<InventarioVehiculo> listarPorVehiculo(String vehiculoId) {
        return findByField("vehiculoId", vehiculoId);
    }

    public Mono<Void> reservarParaPedido(
            String pedidoId,
            String vehiculoId,
            String repartidorId,
            java.util.Map<String, Integer> cantidades
    ) {
        DocumentReference operacionRef = firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (operacion.exists()) {
                boolean mismaAsignacion = vehiculoId.equals(operacion.getString("vehiculoId"))
                        && repartidorId.equals(operacion.getString("repartidorId"))
                        && "RESERVADA".equals(operacion.getString("estado"));
                if (!mismaAsignacion) {
                    throw new IllegalStateException("El pedido ya tiene una reserva activa para otro vehículo o repartidor.");
                }
                return null;
            }
            java.util.List<java.util.Map.Entry<String, Integer>> entradas =
                    new java.util.ArrayList<>(cantidades.entrySet());
            java.util.Map<String, InventarioVehiculo> stocks = new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<String, Integer> entrada : entradas) {
                if (entrada.getValue() == null || entrada.getValue() <= 0) {
                    throw new IllegalArgumentException("La cantidad reservada debe ser mayor que cero.");
                }
                DocumentSnapshot stockSnapshot = buscarStock(transaction, vehiculoId, entrada.getKey());
                if (!stockSnapshot.exists()) {
                    throw new AsignacionPendienteException("SIN_STOCK", "SIN_STOCK productoId=" + entrada.getKey()
                            + " cantidadSolicitada=" + entrada.getValue() + " documentoInventario=ausente");
                }
                InventarioVehiculo stock = stockSnapshot.toObject(InventarioVehiculo.class);
                if (stock == null || (stock.getVehiculoId() != null && !vehiculoId.equals(stock.getVehiculoId()))
                        || (stock.getProductoId() != null && !entrada.getKey().equals(stock.getProductoId()))) {
                    throw new AsignacionPendienteException("INVENTARIO_INCONSISTENTE",
                            "El documento de inventario no corresponde al vehículo y producto solicitados.");
                }
                stock.setVehiculoId(vehiculoId);
                stock.setProductoId(entrada.getKey());
                if (stock == null || stock.getDisponible() < entrada.getValue()) {
                    int fisico = stock == null ? 0 : stock.getCargado() - stock.getVendido()
                            - stock.getEntregado() + stock.getDevuelto();
                    int reservado = stock == null ? 0 : stock.getReservado();
                    int disponible = stock == null ? 0 : stock.getDisponible();
                    throw new AsignacionPendienteException("SIN_STOCK", "SIN_STOCK productoId=" + entrada.getKey()
                            + " solicitado=" + entrada.getValue() + " fisico=" + fisico
                            + " reservado=" + reservado + " disponible=" + disponible);
                }
                stock.setId(stockSnapshot.getId());
                stocks.put(entrada.getKey(), stock);
            }
            for (java.util.Map.Entry<String, Integer> entrada : entradas) {
                InventarioVehiculo stock = stocks.get(entrada.getKey());
                stock.setReservado(stock.getReservado() + entrada.getValue());
                stock.setRepartidorId(repartidorId);
                stock.setActualizadoEn(new Date());
                transaction.set(collection().document(stock.getId()), stock);
            }
            transaction.set(operacionRef, java.util.Map.of(
                    "pedidoId", pedidoId,
                    "vehiculoId", vehiculoId,
                    "repartidorId", repartidorId,
                    "estado", "RESERVADA",
                    "cantidades", cantidades,
                    "creadoEn", new Date()
            ));
            return null;
        })).then();
    }

    public Mono<Void> liberarReserva(String pedidoId) {
        DocumentReference operacionRef = firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (!operacion.exists()) {
                return null;
            }
            String estado = operacion.getString("estado");
            if ("LIBERADA".equals(estado) || "ENTREGADA".equals(estado)) {
                return null;
            }
            String vehiculoId = operacion.getString("vehiculoId");
            Object cantidadesValor = operacion.get("cantidades");
            if (!(cantidadesValor instanceof java.util.Map<?, ?> cantidades)) {
                throw new IllegalStateException("La reserva no contiene cantidades válidas.");
            }
            java.util.List<InventarioVehiculo> stocksLiberar = new java.util.ArrayList<>();
            for (java.util.Map.Entry<?, ?> entrada : cantidades.entrySet()) {
                String productoId = String.valueOf(entrada.getKey());
                int cantidad = ((Number) entrada.getValue()).intValue();
                DocumentSnapshot stockSnapshot = buscarStock(transaction, vehiculoId, productoId);
                if (!stockSnapshot.exists()) {
                    continue;
                }
                InventarioVehiculo stock = stockSnapshot.toObject(InventarioVehiculo.class);
                stock.setId(stockSnapshot.getId());
                stock.setReservado(Math.max(0, stock.getReservado() - cantidad));
                stock.setActualizadoEn(new Date());
                stocksLiberar.add(stock);
            }
            for (InventarioVehiculo stock : stocksLiberar) {
                DocumentReference stockRef = collection().document(stock.getId());
                transaction.set(stockRef, stock);
            }
            transaction.update(operacionRef, "estado", "LIBERADA", "actualizadoEn", new Date());
            return null;
        })).then();
    }

    public Mono<Void> confirmarEntregaPedido(String pedidoId) {
        DocumentReference operacionRef = firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (!operacion.exists()) {
                return null;
            }
            String estado = operacion.getString("estado");
            if ("ENTREGADA".equals(estado)) {
                return null;
            }
            if (!"RESERVADA".equals(estado)) {
                throw new IllegalStateException("No existe una reserva activa que pueda convertirse en entrega.");
            }
            String vehiculoId = operacion.getString("vehiculoId");
            Object cantidadesValor = operacion.get("cantidades");
            if (!(cantidadesValor instanceof java.util.Map<?, ?> cantidades)) {
                throw new IllegalStateException("La reserva no contiene cantidades válidas.");
            }
            java.util.List<InventarioVehiculo> stocksEntregar = new java.util.ArrayList<>();
            for (java.util.Map.Entry<?, ?> entrada : cantidades.entrySet()) {
                String productoId = String.valueOf(entrada.getKey());
                int cantidad = ((Number) entrada.getValue()).intValue();
                DocumentSnapshot stockSnapshot = buscarStock(transaction, vehiculoId, productoId);
                if (!stockSnapshot.exists()) {
                    throw new IllegalStateException("No existe el stock reservado del pedido.");
                }
                InventarioVehiculo stock = stockSnapshot.toObject(InventarioVehiculo.class);
                stock.setId(stockSnapshot.getId());
                if (cantidad <= 0 || stock.getReservado() < cantidad) {
                    throw new IllegalStateException("La reserva del pedido no coincide con el stock reservado.");
                }
                int fisicoAnterior = stock.getStockFisico();
                stock.setReservado(stock.getReservado() - cantidad);
                stock.setEntregado(stock.getEntregado() + cantidad);
                stock.setActualizadoEn(new Date());
                stocksEntregar.add(stock);
                Kardex kardex = new Kardex();
                kardex.setId("entrega_" + pedidoId + "_" + productoId);
                kardex.setProductoId(productoId);
                kardex.setTipoMovimiento(TipoMovimiento.SALIDA);
                kardex.setCantidad(cantidad);
                kardex.setStockAnterior(fisicoAnterior);
                kardex.setStockNuevo(fisicoAnterior - cantidad);
                kardex.setMotivo("ENTREGA PEDIDO " + pedidoId + " · VEHICULO " + vehiculoId);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);
                MovimientoInventarioVehiculo movimiento = crearMovimiento(pedidoId + "_entrega_" + productoId,
                        vehiculoId, operacion.getString("repartidorId"), productoId, cantidad,
                        "Entrega confirmada del pedido " + pedidoId, null, TipoMovimientoVehiculo.ENTREGA_PEDIDO);
                transaction.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                        .document(movimiento.getId()), movimiento);
            }
            for (InventarioVehiculo stock : stocksEntregar) {
                DocumentReference stockRef = collection().document(stock.getId());
                transaction.set(stockRef, stock);
            }
            transaction.update(operacionRef, "estado", "ENTREGADA", "actualizadoEn", new Date());
            return null;
        })).then();
    }

    public Mono<Void> reasignarReservaPedido(String pedidoId, String repartidorAnteriorId,
                                              String nuevoRepartidorId, long nuevoOrden) {
        DocumentReference operacionRef = firestore.collection(Colecciones.RESERVAS_STOCK).document(pedidoId);
        DocumentReference pedidoRef = firestore.collection(Colecciones.PEDIDOS).document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            DocumentSnapshot pedido = transaction.get(pedidoRef).get();
            if (!operacion.exists() || !pedido.exists() || !"RESERVADA".equals(operacion.getString("estado"))) {
                throw new IllegalStateException("No existe una reserva activa para reasignar.");
            }
            if (!repartidorAnteriorId.equals(pedido.getString("repartidorId"))) {
                throw new IllegalStateException("La asignación del pedido cambió; actualiza e inténtalo nuevamente.");
            }
            String vehiculoAnteriorId = operacion.getString("vehiculoId");
            String vehiculoNuevoId;
            DocumentReference nuevoRepartidorRef = firestore.collection(Colecciones.REPARTIDORES)
                    .document(nuevoRepartidorId);
            DocumentSnapshot nuevoRepartidor = transaction.get(nuevoRepartidorRef).get();
            if (!nuevoRepartidor.exists() || !Boolean.TRUE.equals(nuevoRepartidor.getBoolean("activo"))) {
                throw new IllegalStateException("El nuevo repartidor no está activo.");
            }
            vehiculoNuevoId = nuevoRepartidor.getString("vehiculoId");
            if (vehiculoNuevoId == null || vehiculoNuevoId.isBlank() || vehiculoNuevoId.equals(vehiculoAnteriorId)) {
                throw new IllegalStateException("El nuevo repartidor no tiene otro vehículo disponible.");
            }
            DocumentReference vehiculoNuevoRef = firestore.collection(Colecciones.VEHICULOS).document(vehiculoNuevoId);
            DocumentSnapshot vehiculoNuevo = transaction.get(vehiculoNuevoRef).get();
            if (!vehiculoNuevo.exists() || !Boolean.TRUE.equals(vehiculoNuevo.getBoolean("activo"))
                    || !"DISPONIBLE".equals(EstadoOperativoVehiculo.resolver(
                            vehiculoNuevo.getString("estadoOperativo"), vehiculoNuevo.getString("estado")))
                    || !nuevoRepartidorId.equals(vehiculoNuevo.getString("repartidorId"))) {
                throw new IllegalStateException("El vehículo del nuevo repartidor no está operativo o no coincide con su asignación.");
            }
            Object cantidadesValor = operacion.get("cantidades");
            if (!(cantidadesValor instanceof java.util.Map<?, ?> cantidades)) {
                throw new IllegalStateException("La reserva del pedido no contiene cantidades válidas.");
            }
            java.util.Map<String, Integer> productos = new java.util.LinkedHashMap<>();
            java.util.Map<String, InventarioVehiculo> stockOrigen = new java.util.LinkedHashMap<>();
            java.util.Map<String, InventarioVehiculo> stockDestino = new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<?, ?> entry : cantidades.entrySet()) {
                String productoId = String.valueOf(entry.getKey());
                int cantidad = ((Number) entry.getValue()).intValue();
                DocumentSnapshot origenSnapshot = buscarStock(transaction, vehiculoAnteriorId, productoId);
                DocumentSnapshot destinoSnapshot = buscarStock(transaction, vehiculoNuevoId, productoId);
                if (!origenSnapshot.exists() || !destinoSnapshot.exists()) {
                    throw new IllegalStateException("Falta el stock de un producto para completar la reasignación.");
                }
                InventarioVehiculo origen = origenSnapshot.toObject(InventarioVehiculo.class);
                InventarioVehiculo destino = destinoSnapshot.toObject(InventarioVehiculo.class);
                if (origen == null || origen.getReservado() < cantidad
                        || destino == null || destino.getDisponible() < cantidad) {
                    throw new IllegalStateException("El vehículo de destino no tiene stock disponible suficiente.");
                }
                origen.setId(origenSnapshot.getId());
                destino.setId(destinoSnapshot.getId());
                productos.put(productoId, cantidad);
                stockOrigen.put(productoId, origen);
                stockDestino.put(productoId, destino);
            }
            java.util.Date ahora = new java.util.Date();
            for (String productoId : productos.keySet()) {
                int cantidad = productos.get(productoId);
                InventarioVehiculo origen = stockOrigen.get(productoId);
                origen.setReservado(origen.getReservado() - cantidad);
                origen.setActualizadoEn(ahora);
                transaction.set(collection().document(origen.getId()), origen);
                InventarioVehiculo destino = stockDestino.get(productoId);
                destino.setReservado(destino.getReservado() + cantidad);
                destino.setRepartidorId(nuevoRepartidorId);
                destino.setActualizadoEn(ahora);
                transaction.set(collection().document(destino.getId()), destino);
            }
            transaction.update(operacionRef, "vehiculoId", vehiculoNuevoId,
                    "repartidorId", nuevoRepartidorId, "actualizadoEn", ahora);
            transaction.update(pedidoRef, "repartidorId", nuevoRepartidorId,
                    "ordenEntrega", nuevoOrden, "asignadoEn", ahora, "entregaAceptada", true);
            return null;
        })).then();
    }

    public Mono<InventarioVehiculo> cargarDesdePlanta(
            String operacionId,
            String vehiculoId,
            String repartidorId,
            java.util.Map<String, Integer> cantidades,
            String motivo,
            String usuarioResponsableId
    ) {
        DocumentReference operacionRef = firestore.collection(Colecciones.OPERACIONES_VEHICULO)
                .document(operacionId);
        DocumentReference vehiculoRef = firestore.collection(Colecciones.VEHICULOS).document(vehiculoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (operacion.exists()) {
                String productoExistente = operacion.getString("productoPrincipalId");
                if (productoExistente == null) return null;
                DocumentSnapshot existente = buscarStock(transaction, vehiculoId, productoExistente);
                return existente.exists() ? existente.toObject(InventarioVehiculo.class) : null;
            }
            if (cantidades == null || cantidades.isEmpty()) {
                throw new IllegalArgumentException("Indica al menos un producto para transferir.");
            }
            DocumentSnapshot vehiculo = transaction.get(vehiculoRef).get();
            if (!vehiculo.exists()) {
                throw new IllegalStateException("No existe el vehículo seleccionado.");
            }

            java.util.List<MovimientoCarga> movimientos = new java.util.ArrayList<>();
            for (var entrada : cantidades.entrySet()) {
                String productoId = entrada.getKey();
                int cantidad = entrada.getValue() == null ? 0 : entrada.getValue();
                if (cantidad <= 0) throw new IllegalArgumentException("La cantidad debe ser mayor que cero.");
                QuerySnapshot plantaResult = transaction.get(firestore.collection(Colecciones.INVENTARIOS)
                        .whereEqualTo("productoId", productoId)).get();
                if (plantaResult.size() != 1) throw new IllegalStateException("Inventario de planta inexistente o duplicado para " + productoId);
                DocumentSnapshot planta = plantaResult.getDocuments().get(0);
                Inventario inventarioPlanta = planta.toObject(Inventario.class);
                if (inventarioPlanta == null || inventarioPlanta.getStockActual() < cantidad)
                    throw new IllegalStateException("Stock insuficiente en planta para " + productoId);
                DocumentSnapshot stockSnap = buscarStock(transaction, vehiculoId, productoId);
                DocumentReference stockRef = stockSnap.exists() ? stockSnap.getReference()
                        : collection().document(vehiculoId + "_" + productoId);
                InventarioVehiculo stock = stockSnap.exists() ? stockSnap.toObject(InventarioVehiculo.class) : new InventarioVehiculo();
                if (stock == null) stock = new InventarioVehiculo();
                int anteriorPlanta = inventarioPlanta.getStockActual();
                stock.setId(stockRef.getId());
                stock.setVehiculoId(vehiculoId);
                stock.setRepartidorId(repartidorId);
                stock.setProductoId(productoId);
                stock.setCargado(stock.getCargado() + cantidad);
                stock.setActualizadoEn(new Date());
                stock.setUltimaCargaEn(new Date());
                movimientos.add(new MovimientoCarga(planta.getReference(), stockRef, inventarioPlanta,
                        stock, productoId, cantidad, anteriorPlanta));
            }
            for (MovimientoCarga movimiento : movimientos) {
                int nuevoPlanta = movimiento.inventarioPlanta().getStockActual() - movimiento.cantidad();
                transaction.update(movimiento.plantaRef(), "stockActual", nuevoPlanta, "actualizadoEn", new Date());
                transaction.set(movimiento.stockRef(), movimiento.stock());
                Kardex kardex = new Kardex(null, movimiento.productoId(), TipoMovimiento.SALIDA,
                        movimiento.cantidad(), movimiento.anterior(), nuevoPlanta,
                        motivo == null ? "CARGA A VEHICULO" : motivo, null);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(), kardex);
                MovimientoInventarioVehiculo registro = crearMovimiento(operacionId, vehiculoId, repartidorId,
                        movimiento.productoId(), movimiento.cantidad(), motivo, usuarioResponsableId,
                        TipoMovimientoVehiculo.CARGA_PLANTA);
                transaction.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                        .document(registro.getId()), registro);
            }
            transaction.set(operacionRef, java.util.Map.of(
                    "tipo", "CARGA_PLANTA",
                    "vehiculoId", vehiculoId,
                    "productoPrincipalId", cantidades.keySet().iterator().next(),
                    "productos", cantidades,
                    "repartidorId", repartidorId,
                    "usuarioResponsableId", usuarioResponsableId,
                    "creadoEn", new Date()
            ));
            return movimientos.get(0).stock();
        }));
    }

    public Mono<InventarioVehiculo> devolverAPlanta(String operacionId, String vehiculoId, String repartidorId,
            java.util.Map<String, Integer> cantidades, String motivo, String usuarioResponsableId) {
        DocumentReference operacionRef = firestore.collection(Colecciones.OPERACIONES_VEHICULO).document(operacionId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacionExistente = transaction.get(operacionRef).get();
            if (operacionExistente.exists()) {
                Object lineas = operacionExistente.get("productos");
                if (lineas instanceof java.util.Map<?, ?> mapa && !mapa.isEmpty()) {
                    String productoId = String.valueOf(mapa.keySet().iterator().next());
                    DocumentSnapshot existente = buscarStock(transaction, vehiculoId, productoId);
                    return existente.exists() ? existente.toObject(InventarioVehiculo.class) : null;
                }
                return null;
            }
            if (cantidades == null || cantidades.isEmpty()) throw new IllegalArgumentException("Indica productos para devolver.");
            java.util.List<MovimientoDevolucion> cambios = new java.util.ArrayList<>();
            for (var entrada : cantidades.entrySet()) {
                int cantidad = entrada.getValue() == null ? 0 : entrada.getValue();
                if (cantidad <= 0) throw new IllegalArgumentException("La cantidad debe ser mayor que cero.");
                String productoId = entrada.getKey();
                DocumentSnapshot stockSnapshot = buscarStock(transaction, vehiculoId, productoId);
                if (!stockSnapshot.exists()) throw new IllegalStateException("No existe stock del producto en el vehículo.");
                InventarioVehiculo stock = stockSnapshot.toObject(InventarioVehiculo.class);
                if (stock == null || stock.getDisponible() < cantidad) throw new IllegalStateException("La devolución supera el stock físico disponible (sin reservas).");
                QuerySnapshot plantaResult = transaction.get(firestore.collection(Colecciones.INVENTARIOS).whereEqualTo("productoId", productoId)).get();
                if (plantaResult.size() != 1) throw new IllegalStateException("Inventario de planta inexistente o duplicado para " + productoId);
                DocumentSnapshot plantaDoc = plantaResult.getDocuments().get(0);
                Inventario planta = plantaDoc.toObject(Inventario.class);
                if (planta == null) throw new IllegalStateException("No se pudo leer inventario de planta.");
                stock.setId(stockSnapshot.getId());
                cambios.add(new MovimientoDevolucion(stockSnapshot.getReference(), plantaDoc.getReference(), stock, planta,
                        productoId, cantidad, planta.getStockActual()));
            }
            for (MovimientoDevolucion cambio : cambios) {
                cambio.stock().setCargado(cambio.stock().getCargado() - cambio.cantidad());
                cambio.stock().setActualizadoEn(new Date());
                transaction.set(cambio.stockRef(), cambio.stock());
                int nuevo = cambio.stockPlanta().getStockActual() + cambio.cantidad();
                transaction.update(cambio.plantaRef(), "stockActual", nuevo, "actualizadoEn", new Date());
                Kardex kardex = new Kardex(null, cambio.productoId(), TipoMovimiento.ENTRADA, cambio.cantidad(),
                        cambio.stockPlanta().getStockActual(), nuevo, motivo == null ? "DEVOLUCION VEHICULO" : motivo, null);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(), kardex);
                MovimientoInventarioVehiculo registro = crearMovimiento(operacionId, vehiculoId, repartidorId,
                        cambio.productoId(), cambio.cantidad(), motivo, usuarioResponsableId,
                        TipoMovimientoVehiculo.DEVOLUCION);
                registro.setVehiculoOrigenId(vehiculoId);
                transaction.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS).document(registro.getId()), registro);
            }
            transaction.set(operacionRef, java.util.Map.of("tipo", "DEVOLUCION_PLANTA", "vehiculoId", vehiculoId,
                    "repartidorId", repartidorId == null ? "" : repartidorId, "productos", cantidades, "usuarioResponsableId", usuarioResponsableId,
                    "creadoEn", new Date()));
            return cambios.get(0).stock();
        }));
    }

    private MovimientoInventarioVehiculo crearMovimiento(String operacionId, String vehiculoId, String repartidorId,
            String productoId, int cantidad, String motivo, String usuario, TipoMovimientoVehiculo tipo) {
        MovimientoInventarioVehiculo movimiento = new MovimientoInventarioVehiculo();
        movimiento.setId(java.util.UUID.randomUUID().toString()); movimiento.setOperacionId(operacionId);
        movimiento.setVehiculoId(vehiculoId); movimiento.setVehiculoDestinoId(vehiculoId);
        movimiento.setRepartidorId(repartidorId); movimiento.setProductoId(productoId);
        movimiento.setTipoMovimiento(tipo); movimiento.setCantidad(cantidad); movimiento.setMotivo(motivo);
        movimiento.setUsuarioResponsableId(usuario);
        return movimiento;
    }

    /** Resuelve el mismo registro incluso si una versión anterior usó un ID de documento distinto. */
    private DocumentSnapshot buscarStock(com.google.cloud.firestore.Transaction transaction,
                                         String vehiculoId, String productoId) throws Exception {
        QuerySnapshot porVehiculo = transaction.get(collection().whereEqualTo("vehiculoId", vehiculoId)).get();
        java.util.List<com.google.cloud.firestore.QueryDocumentSnapshot> porClaves = porVehiculo.getDocuments().stream()
                .filter(documento -> productoId.equals(documento.getString("productoId")))
                .toList();
        if (porClaves.size() > 1) {
            throw new IllegalStateException("Hay inventarios duplicados para vehiculoId=" + vehiculoId
                    + " productoId=" + productoId);
        }
        if (!porClaves.isEmpty()) return porClaves.get(0);
        DocumentReference canonico = collection().document(vehiculoId + "_" + productoId);
        DocumentSnapshot documento = transaction.get(canonico).get();
        if (documento.exists()) {
            String vehiculoRegistrado = documento.getString("vehiculoId");
            String productoRegistrado = documento.getString("productoId");
            if ((vehiculoRegistrado != null && !vehiculoId.equals(vehiculoRegistrado))
                    || (productoRegistrado != null && !productoId.equals(productoRegistrado))) {
                throw new IllegalStateException("El ID de inventario canónico apunta a otro vehículo o producto.");
            }
        }
        return documento;
    }

    private record MovimientoCarga(DocumentReference plantaRef, DocumentReference stockRef, Inventario inventarioPlanta,
            InventarioVehiculo stock, String productoId, int cantidad, int anterior) { }
    private record MovimientoDevolucion(DocumentReference stockRef, DocumentReference plantaRef, InventarioVehiculo stock,
            Inventario stockPlanta, String productoId, int cantidad, int anterior) { }
}
