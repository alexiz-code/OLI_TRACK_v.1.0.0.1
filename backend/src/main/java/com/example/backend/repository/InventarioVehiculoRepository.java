package com.example.backend.repository;

import com.example.backend.model.Inventario;
import com.example.backend.model.InventarioVehiculo;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.model.MovimientoInventarioVehiculo;
import com.example.backend.model.Kardex;
import com.example.backend.model.TipoMovimiento;
import com.example.backend.model.TipoMovimientoVehiculo;
import com.example.backend.model.Pedido;
import com.example.backend.model.ProgresoProductoPedido;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Vehiculo;
import com.example.backend.model.Producto;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.LineaEntregaParcial;
import com.example.backend.model.HistorialEntregaParcial;
import com.example.backend.model.ResolucionEntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.HistorialEstado;
import com.example.backend.exception.AsignacionPendienteException;
import com.example.backend.util.Colecciones;
import com.example.backend.util.ReactiveFirebase;
import com.example.backend.util.GpsElegibilidad;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.QuerySnapshot;
import com.google.cloud.firestore.Transaction;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.util.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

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

    /** Reserva todas las motos, sus existencias y entregas parciales en una sola transacción. */
    public Mono<List<EntregaParcial>> reservarPlanMultiple(String pedidoId, String leaseToken,
            Map<String, Integer> demanda, List<com.example.backend.service.PlanificadorRepartoMultiple.Asignacion> plan) {
        if (plan == null || plan.isEmpty() || plan.size() > 12 || demanda == null || demanda.isEmpty()) {
            return Mono.error(new IllegalArgumentException("El plan de reparto debe incluir de 1 a 12 motos y productos."));
        }
        Map<String, Integer> totalPlan = new HashMap<>();
        plan.forEach(asignacion -> asignacion.cantidades().forEach(
                (producto, cantidad) -> totalPlan.merge(producto, cantidad, Math::addExact)));
        if (!totalPlan.equals(demanda) || plan.stream().map(a -> a.repartidorId()).distinct().count() != plan.size()) {
            return Mono.error(new IllegalArgumentException("Las reservas del plan no coinciden exactamente con el pedido."));
        }
        String operacionId = "pedido:" + pedidoId + ":asignacion-multiple:" + leaseToken;
        DocumentReference pedidoRef = firestore.collection(Colecciones.PEDIDOS).document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot pedidoDoc = transaction.get(pedidoRef).get();
            if (!pedidoDoc.exists()) throw new IllegalStateException("No existe el pedido para asignar.");
            QuerySnapshot existentes = transaction.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                    .whereEqualTo("pedidoId", pedidoId)).get();
            List<EntregaParcial> repetidas = existentes.getDocuments().stream()
                    .filter(doc -> operacionId.equals(doc.getString("operacionId")))
                    .map(doc -> doc.toObject(EntregaParcial.class)).toList();
            if (!repetidas.isEmpty()) {
                return repetidas;
            }
            String estadoPedido = pedidoDoc.getString("estado");
            if (!EstadoPedido.PENDIENTE.name().equals(estadoPedido)
                    && !EstadoPedido.CONFIRMADO.name().equals(estadoPedido)
                    && !EstadoPedido.EN_PREPARACION.name().equals(estadoPedido)
                    && !EstadoPedido.EN_CAMINO.name().equals(estadoPedido)
                    && !EstadoPedido.ENTREGA_FALLIDA.name().equals(estadoPedido)) {
                throw new IllegalStateException("El pedido ya no acepta asignaciones.");
            }
            String repartidorPedido = pedidoDoc.getString("repartidorId");
            if (repartidorPedido != null && !repartidorPedido.isBlank()) {
                throw new IllegalStateException("El pedido ya tiene una asignación individual.");
            }
            String tokenActual = pedidoDoc.getString("asignacionToken");
            if (tokenActual == null || !tokenActual.equals(leaseToken)) {
                throw new IllegalStateException("La asignación perdió su lease antes de reservar.");
            }

            Date ahora = new Date();
            List<AsignacionLeida> leidas = new ArrayList<>();
            List<Kardex> saldosIniciales = new ArrayList<>();
            for (var asignacion : plan) {
                String repartidorId = asignacion.repartidorId();
                DocumentReference repartidorRef = firestore.collection(Colecciones.REPARTIDORES).document(repartidorId);
                DocumentSnapshot repartidorDoc = transaction.get(repartidorRef).get();
                Repartidor repartidor = repartidorDoc.exists() ? repartidorDoc.toObject(Repartidor.class) : null;
                if (repartidor == null || !repartidor.isActivo() || repartidor.getUsuarioId() == null
                        || (repartidor.getEstado() != EstadoRepartidor.DISPONIBLE
                        && repartidor.getEstado() != EstadoRepartidor.EN_RUTA)
                        || !asignacion.vehiculoId().equals(repartidor.getVehiculoId())
                        || !GpsElegibilidad.ubicacionReciente(repartidor.getUbicacionActual(), 10)) {
                    throw new AsignacionPendienteException("VEHICULO_OCUPADO", "Una de las motos ya no está disponible o su GPS está desactualizado.");
                }
                DocumentReference usuarioRef = firestore.collection(Colecciones.USUARIOS).document(repartidor.getUsuarioId());
                DocumentSnapshot usuarioDoc = transaction.get(usuarioRef).get();
                if (!usuarioDoc.exists() || !Boolean.TRUE.equals(usuarioDoc.getBoolean("activo"))
                        || !"REPARTIDOR".equals(usuarioDoc.getString("rol"))) {
                    throw new AsignacionPendienteException("REPARTIDOR_INACTIVO", "Una de las cuentas de repartidor no está activa.");
                }
                DocumentReference vehiculoRef = firestore.collection(Colecciones.VEHICULOS).document(asignacion.vehiculoId());
                DocumentSnapshot vehiculoDoc = transaction.get(vehiculoRef).get();
                Vehiculo vehiculo = vehiculoDoc.exists() ? vehiculoDoc.toObject(Vehiculo.class) : null;
                if (vehiculo == null || !vehiculo.isActivo() || !repartidorId.equals(vehiculo.getRepartidorId())
                        || !"OK".equals(EstadoOperativoVehiculo.codigoRechazo(
                                EstadoOperativoVehiculo.resolver(vehiculo.getEstadoOperativo(), vehiculoDoc.getString("estado"))))) {
                    throw new AsignacionPendienteException("VEHICULO_NO_DISPONIBLE", "Un vehículo dejó de estar habilitado.");
                }
                QuerySnapshot pedidosActivos = transaction.get(firestore.collection(Colecciones.PEDIDOS)
                        .whereEqualTo("repartidorId", repartidorId)).get();
                boolean pedidoActivo = pedidosActivos.getDocuments().stream().anyMatch(doc -> {
                    String estado = doc.getString("estado");
                    return estado != null && !EstadoPedido.ENTREGADO.name().equals(estado)
                            && !EstadoPedido.CANCELADO.name().equals(estado);
                });
                QuerySnapshot inventarios = transaction.get(collection().whereEqualTo("vehiculoId", asignacion.vehiculoId())).get();
                Map<String, DocumentSnapshot> docsPorProducto = new HashMap<>();
                for (DocumentSnapshot doc : inventarios.getDocuments()) {
                    String productoId = doc.getString("productoId");
                    if (productoId != null && asignacion.cantidades().containsKey(productoId)
                            && docsPorProducto.put(productoId, doc) != null) {
                        throw new IllegalStateException("Inventario duplicado para vehículo y producto.");
                    }
                }
                Map<String, InventarioVehiculo> stocks = new LinkedHashMap<>();
                for (var producto : asignacion.cantidades().entrySet()) {
                    DocumentSnapshot stockDoc = docsPorProducto.get(producto.getKey());
                    if (stockDoc == null) throw new AsignacionPendienteException("SIN_STOCK_COMBINADO",
                            "No existe stock para productoId=" + producto.getKey());
                    InventarioVehiculo stock = stockDoc.toObject(InventarioVehiculo.class);
                    if (stock == null || stock.getDisponible() < producto.getValue()) {
                        throw new AsignacionPendienteException("SIN_STOCK_COMBINADO",
                                "El stock disponible cambió en una de las motos.");
                    }
                    stock.setId(stockDoc.getId());
                    Kardex inicial = saldoInicialSiFalta(transaction, "MOTO", asignacion.vehiculoId(),
                            asignacion.vehiculoId(), repartidorId, producto.getKey(), stock.getStockFisico(), stock.getReservado(), new Date());
                    if (inicial != null) saldosIniciales.add(inicial);
                    stocks.put(producto.getKey(), stock);
                }
                QuerySnapshot entregasActivas = transaction.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                        .whereEqualTo("repartidorId", repartidorId)).get();
                long entregasEnCamino = entregasActivas.getDocuments().stream()
                        .filter(doc -> EstadoEntregaParcial.EN_CAMINO.name().equals(doc.getString("estado"))).count();
                if (entregasEnCamino > 1) throw new AsignacionPendienteException(
                        "ENTREGAS_ACTIVAS_INCONSISTENTES", "La moto ya tiene más de una entrega en camino.");
                boolean entregaActiva = entregasEnCamino == 1;
                boolean ocupado = repartidor.getEstado() == EstadoRepartidor.EN_RUTA
                        || (repartidor.getEntregaActivaId() != null && !repartidor.getEntregaActivaId().isBlank())
                        || pedidoActivo || entregaActiva;
                if (!ocupado && entregasActivas.getDocuments().stream().anyMatch(doc -> {
                    String estado = doc.getString("estado");
                    return estado != null && !List.of("ENTREGADA", "CANCELADA", "RESUELTA").contains(estado);
                })) throw new AsignacionPendienteException("VEHICULO_OCUPADO", "Una reserva previa está pendiente de asignación.");
                validarCapacidadCarga(transaction, asignacion.vehiculoId(), vehiculo);
                leidas.add(new AsignacionLeida(asignacion, repartidorRef, repartidor, vehiculoRef, stocks, ocupado));
            }

            List<EntregaParcial> nuevas = new ArrayList<>();
            for (AsignacionLeida leida : leidas) {
                var asignacion = leida.asignacion();
                String entregaId = UUID.nameUUIDFromBytes((pedidoId + "|" + asignacion.repartidorId() + "|" + operacionId)
                        .getBytes(StandardCharsets.UTF_8)).toString();
                EntregaParcial entrega = new EntregaParcial();
                entrega.setId(entregaId);
                entrega.setPedidoId(pedidoId);
                entrega.setRepartidorId(asignacion.repartidorId());
                entrega.setVehiculoId(asignacion.vehiculoId());
                entrega.setReservaId("reserva-" + entregaId);
                entrega.setOperacionId(operacionId);
                // Esta transacción solo acepta motos libres: reservar y poner en ruta
                // deben ser una única operación para evitar una entrega "activa" sin salida.
                boolean iniciarAhora = !leida.ocupado();
                entrega.setEstado(iniciarAhora ? EstadoEntregaParcial.EN_CAMINO : EstadoEntregaParcial.ASIGNADA);
                entrega.setAsignadoEn(ahora);
                entrega.setTiempoEstimadoMinutos(asignacion.etaMinutos());
                if (iniciarAhora) entrega.setInicioOperativoEn(ahora);
                entrega.setProductos(asignacion.cantidades().entrySet().stream()
                        .map(linea -> new LineaEntregaParcial(linea.getKey(), linea.getValue(), 0)).toList());
                List<HistorialEntregaParcial> historiaNueva = new ArrayList<>(List.of(
                        new HistorialEntregaParcial(EstadoEntregaParcial.ASIGNADA, ahora, "SISTEMA",
                                leida.ocupado() ? "Reserva confirmada; la moto está ocupada y la entrega queda en cola." : "Reserva confirmada.")));
                if (iniciarAhora) historiaNueva.add(new HistorialEntregaParcial(EstadoEntregaParcial.EN_CAMINO, ahora,
                        "SISTEMA", "Salida iniciada automáticamente al asignar la moto libre."));
                entrega.setHistorialEstados(historiaNueva);
                nuevas.add(entrega);
            }
            int numeroEscrituras = leidas.stream().mapToInt(l -> l.stocks().size() + 3).sum() + 1;
            if (numeroEscrituras > 450) throw new IllegalArgumentException("El plan excede el límite seguro de operaciones Firestore.");

            for (Kardex inicial : saldosIniciales) transaction.set(
                    firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (int i = 0; i < leidas.size(); i++) {
                AsignacionLeida leida = leidas.get(i);
                EntregaParcial entrega = nuevas.get(i);
                for (var linea : leida.asignacion().cantidades().entrySet()) {
                    InventarioVehiculo stock = leida.stocks().get(linea.getKey());
                    int fisico = stock.getStockFisico();
                    transaction.update(collection().document(stock.getId()), "reservado", stock.getReservado() + linea.getValue(),
                            "repartidorId", leida.asignacion().repartidorId(), "actualizadoEn", ahora);
                    Kardex kardex = crearKardex("reserva:" + entrega.getId(), linea.getKey(), TipoMovimiento.RESERVA,
                            linea.getValue(), "MOTO", leida.asignacion().vehiculoId(), leida.asignacion().vehiculoId(),
                            leida.asignacion().repartidorId(), fisico, stock.getReservado(), fisico,
                            stock.getReservado() + linea.getValue(), "RESERVA PEDIDO " + pedidoId, ahora);
                    kardex.setPedidoId(pedidoId); kardex.setEntregaId(entrega.getId());
                    kardex.setReferenciaTipo("PEDIDO"); kardex.setReferenciaId(pedidoId);
                    kardex.setOperacionId(operacionId); kardex.setResponsableId("SISTEMA");
                    transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);
                }
                Map<String, Object> reserva = new HashMap<>();
                reserva.put("reservaId", entrega.getReservaId());
                reserva.put("entregaId", entrega.getId());
                reserva.put("pedidoId", pedidoId);
                reserva.put("vehiculoId", entrega.getVehiculoId());
                reserva.put("repartidorId", entrega.getRepartidorId());
                reserva.put("cantidades", leida.asignacion().cantidades());
                reserva.put("estado", "RESERVADA");
                reserva.put("operacionId", operacionId);
                reserva.put("creadoEn", ahora);
                transaction.set(firestore.collection(Colecciones.RESERVAS_STOCK).document(entrega.getReservaId()), reserva);
                transaction.set(firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(entrega.getId()), entrega);
                if (!leida.ocupado()) {
                    transaction.update(leida.repartidorRef(), "entregaActivaId", entrega.getId(),
                            "estado", EstadoRepartidor.EN_RUTA.name());
                    transaction.update(leida.vehiculoRef(), "estadoOperativo", "EN_REPARTO", "actualizadoEn", ahora);
                }
            }
            Pedido pedido = pedidoDoc.toObject(Pedido.class);
            List<HistorialEstado> historial = pedido == null || pedido.getHistorialEstados() == null
                    ? new ArrayList<>() : new ArrayList<>(pedido.getHistorialEstados());
            String nuevoEstado = estadoPedido;
            if (EstadoPedido.PENDIENTE.name().equals(estadoPedido)) {
                historial.add(new HistorialEstado(EstadoPedido.CONFIRMADO, ahora, "SISTEMA", "Confirmado al reservar las entregas parciales."));
            }
            boolean algunaEnCamino = nuevas.stream().anyMatch(entrega -> entrega.getEstado() == EstadoEntregaParcial.EN_CAMINO);
            if (algunaEnCamino) nuevoEstado = EstadoPedido.EN_CAMINO.name();
            historial.add(new HistorialEstado(EstadoPedido.valueOf(nuevoEstado), ahora, "SISTEMA",
                    algunaEnCamino ? "Salida automática de las motos libres; las demás partes quedan en cola." : "Pedido reservado en la cola de reparto."));
            Map<String,ProgresoProductoPedido> progresoPorProducto = new LinkedHashMap<>();
            if (pedido != null && pedido.getProgresoProductos() != null)
                pedido.getProgresoProductos().forEach(item -> progresoPorProducto.put(item.getProductoId(), item));
            for (var item : demanda.entrySet()) {
                ProgresoProductoPedido avance = progresoPorProducto.get(item.getKey());
                if (avance == null) {
                    avance = new ProgresoProductoPedido(item.getKey(), item.getValue(), 0, 0, item.getValue());
                    progresoPorProducto.put(item.getKey(), avance);
                }
                if (avance.getCantidadEntregada() + avance.getCantidadAsignada() + item.getValue() > avance.getCantidadSolicitada())
                    throw new IllegalStateException("La reasignación excedería las unidades solicitadas del pedido.");
                avance.setCantidadAsignada(avance.getCantidadAsignada() + item.getValue());
                avance.setCantidadPendiente(Math.max(0, avance.getCantidadSolicitada() - avance.getCantidadEntregada() - avance.getCantidadAsignada()));
            }
            List<ProgresoProductoPedido> progreso = new ArrayList<>(progresoPorProducto.values());
            transaction.update(pedidoRef, "modalidadReparto", "MULTIPLE", "progresoProductos", progreso,
                    "operacionAsignacionId", operacionId, "estado", nuevoEstado, "historialEstados", historial,
                    "estadoAsignacion", "ASIGNADO", "codigoMotivoAsignacion", null,
                    "detalleMotivoAsignacion", null, "proximoIntentoAsignacion", null);
            return nuevas;
        }));
    }

    private record AsignacionLeida(
            com.example.backend.service.PlanificadorRepartoMultiple.Asignacion asignacion,
            DocumentReference repartidorRef, Repartidor repartidor,
            DocumentReference vehiculoRef, Map<String, InventarioVehiculo> stocks, boolean ocupado) { }

    public Mono<Void> reservarParaPedido(
            String pedidoId,
            String vehiculoId,
            String repartidorId,
            java.util.Map<String, Integer> cantidades
    ) {
        DocumentReference operacionRef = firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(pedidoId);
        String operacionId = "pedido:" + pedidoId + ":reserva:" + UUID.randomUUID();
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (operacion.exists()) {
                boolean mismaAsignacion = vehiculoId.equals(operacion.getString("vehiculoId"))
                        && repartidorId.equals(operacion.getString("repartidorId"))
                        && "RESERVADA".equals(operacion.getString("estado"));
                if (mismaAsignacion) return null;
                if (!"LIBERADA".equals(operacion.getString("estado"))
                        && !"LIBERADA_POR_INCIDENCIA".equals(operacion.getString("estado"))) {
                    throw new IllegalStateException("El pedido ya tiene una reserva activa para otro vehículo o repartidor.");
                }
            }
            java.util.List<java.util.Map.Entry<String, Integer>> entradas =
                    new java.util.ArrayList<>(cantidades.entrySet());
            DocumentSnapshot vehiculoSnapshot = transaction.get(firestore.collection(Colecciones.VEHICULOS)
                    .document(vehiculoId)).get();
            if (vehiculoSnapshot.exists()) {
                validarCapacidadCarga(transaction, vehiculoId, vehiculoSnapshot.toObject(Vehiculo.class));
            }
            java.util.Map<String, InventarioVehiculo> stocks = new java.util.LinkedHashMap<>();
            java.util.List<Kardex> saldosIniciales = new java.util.ArrayList<>();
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
                Kardex inicial = saldoInicialSiFalta(transaction, "MOTO", vehiculoId, vehiculoId, repartidorId,
                        entrada.getKey(), stock.getStockFisico(), stock.getReservado(), new Date());
                if (inicial != null) saldosIniciales.add(inicial);
                stocks.put(entrada.getKey(), stock);
            }
            for (Kardex inicial : saldosIniciales) transaction.set(
                    firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (java.util.Map.Entry<String, Integer> entrada : entradas) {
                InventarioVehiculo stock = stocks.get(entrada.getKey());
                int fisico = stock.getStockFisico();
                Date ahora = new Date();
                stock.setReservado(stock.getReservado() + entrada.getValue());
                stock.setRepartidorId(repartidorId);
                stock.setActualizadoEn(new Date());
                transaction.set(collection().document(stock.getId()), stock);
                Kardex kardex = crearKardex(operacionId, entrada.getKey(), TipoMovimiento.RESERVA,
                        entrada.getValue(), "MOTO", vehiculoId, vehiculoId, repartidorId, fisico,
                        stock.getReservado() - entrada.getValue(), fisico, stock.getReservado(),
                        "RESERVA PEDIDO " + pedidoId, ahora);
                kardex.setPedidoId(pedidoId); kardex.setReferenciaTipo("PEDIDO"); kardex.setReferenciaId(pedidoId);
                kardex.setOperacionId(operacionId); kardex.setResponsableId("SISTEMA");
                transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);
            }
            transaction.set(operacionRef, java.util.Map.of(
                    "pedidoId", pedidoId,
                    "vehiculoId", vehiculoId,
                    "repartidorId", repartidorId,
                    "estado", "RESERVADA",
                    "cantidades", cantidades,
                    "operacionId", operacionId,
                    "creadoEn", new Date()
            ));
            return null;
        })).then();
    }

    public Mono<Void> liberarReserva(String pedidoId) {
        return liberarReserva(pedidoId, false, "SISTEMA", "Liberación de reserva del pedido " + pedidoId);
    }

    public Mono<Void> liberarReserva(String pedidoId, boolean productoDanado, String uid, String motivo) {
        DocumentReference operacionRef = firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (!operacion.exists()) {
                return null;
            }
            String estado = operacion.getString("estado");
            if ("LIBERADA".equals(estado) || "LIBERADA_POR_INCIDENCIA".equals(estado) || "ENTREGADA".equals(estado)) {
                return null;
            }
            String vehiculoId = operacion.getString("vehiculoId");
            Object cantidadesValor = operacion.get("cantidades");
            if (!(cantidadesValor instanceof java.util.Map<?, ?> cantidades)) {
                throw new IllegalStateException("La reserva no contiene cantidades válidas.");
            }
            java.util.List<InventarioVehiculo> stocksLiberar = new java.util.ArrayList<>();
            java.util.List<Kardex> saldosIniciales = new java.util.ArrayList<>();
            java.util.List<Kardex> eventos = new java.util.ArrayList<>();
            java.util.List<MovimientoInventarioVehiculo> movimientos = new java.util.ArrayList<>();
            Date ahora = new Date();
            String operacionId = "incidencia:" + java.util.Objects.toString(operacion.getString("operacionId"), pedidoId);
            for (java.util.Map.Entry<?, ?> entrada : cantidades.entrySet()) {
                String productoId = String.valueOf(entrada.getKey());
                int cantidad = ((Number) entrada.getValue()).intValue();
                DocumentSnapshot stockSnapshot = buscarStock(transaction, vehiculoId, productoId);
                if (!stockSnapshot.exists()) {
                    continue;
                }
                InventarioVehiculo stock = stockSnapshot.toObject(InventarioVehiculo.class);
                stock.setId(stockSnapshot.getId());
                int fisico = stock.getStockFisico();
                int reservadoAntes = stock.getReservado();
                stock.setReservado(Math.max(0, stock.getReservado() - cantidad));
                if (productoDanado) stock.setCargado(Math.max(0, stock.getCargado() - cantidad));
                stock.setActualizadoEn(ahora);
                Kardex inicial = saldoInicialSiFalta(transaction, "MOTO", vehiculoId, vehiculoId,
                        operacion.getString("repartidorId"), productoId, fisico, reservadoAntes, ahora);
                if (inicial != null) saldosIniciales.add(inicial);
                stocksLiberar.add(stock);
                Kardex kardex = crearKardex(operacionId, productoId,
                        productoDanado ? TipoMovimiento.SALIDA : TipoMovimiento.LIBERACION_RESERVA,
                        Math.min(cantidad, reservadoAntes), "MOTO", vehiculoId, vehiculoId,
                        operacion.getString("repartidorId"), fisico, reservadoAntes, stock.getStockFisico(),
                        stock.getReservado(), motivo, ahora);
                kardex.setId("incidencia_liberacion_" + operacionId.replace(':', '_') + "_" + productoId);
                kardex.setPedidoId(pedidoId); kardex.setReferenciaTipo("PEDIDO"); kardex.setReferenciaId(pedidoId);
                kardex.setOperacionId(operacionId); kardex.setResponsableId(uid);
                eventos.add(kardex);
                if (productoDanado) {
                    MovimientoInventarioVehiculo ajuste = crearMovimiento(operacionId, vehiculoId,
                            operacion.getString("repartidorId"), productoId, cantidad, motivo, uid,
                            TipoMovimientoVehiculo.AJUSTE);
                    ajuste.setId(UUID.nameUUIDFromBytes((operacionId + "|" + productoId).getBytes(StandardCharsets.UTF_8)).toString());
                    movimientos.add(ajuste);
                }
            }
            for (Kardex item : saldosIniciales) transaction.set(firestore.collection(Colecciones.KARDEX).document(item.getId()), item);
            for (Kardex item : eventos) transaction.set(firestore.collection(Colecciones.KARDEX).document(item.getId()), item);
            for (MovimientoInventarioVehiculo item : movimientos) transaction.set(
                    firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS).document(item.getId()), item);
            for (InventarioVehiculo stock : stocksLiberar) {
                DocumentReference stockRef = collection().document(stock.getId());
                transaction.set(stockRef, stock);
            }
            transaction.update(operacionRef, "estado", productoDanado ? "LIBERADA_POR_INCIDENCIA" : "LIBERADA", "actualizadoEn", new Date());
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
            String repartidorId = operacion.getString("repartidorId");
            DocumentReference driverRef = repartidorId != null && !repartidorId.isBlank()
                    ? firestore.collection(Colecciones.REPARTIDORES).document(repartidorId) : null;
            DocumentSnapshot driverDoc = driverRef == null ? null : transaction.get(driverRef).get();
            if ("ENTREGADA".equals(estado)) {
                // Recuperación idempotente: una confirmación anterior pudo cerrar la reserva
                // antes de que el proceso alcanzara a soltar la referencia activa.
                if (driverDoc != null && driverDoc.exists()
                        && pedidoId.equals(driverDoc.getString("entregaActivaId"))) {
                    transaction.update(driverRef, "entregaActivaId", null);
                }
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
            java.util.List<Kardex> saldosIniciales = new java.util.ArrayList<>();
            java.util.List<Kardex> eventos = new java.util.ArrayList<>();
            java.util.List<MovimientoInventarioVehiculo> movimientosVehiculo = new java.util.ArrayList<>();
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
                Kardex inicial = saldoInicialSiFalta(transaction, "MOTO", vehiculoId, vehiculoId,
                        operacion.getString("repartidorId"), productoId, fisicoAnterior, stock.getReservado(), new Date());
                if (inicial != null) saldosIniciales.add(inicial);
                stock.setReservado(stock.getReservado() - cantidad);
                stock.setEntregado(stock.getEntregado() + cantidad);
                stock.setActualizadoEn(new Date());
                stocksEntregar.add(stock);
                Kardex kardex = crearKardex("entrega-pedido:" + pedidoId, productoId, TipoMovimiento.SALIDA,
                        cantidad, "MOTO", vehiculoId, vehiculoId, operacion.getString("repartidorId"),
                        fisicoAnterior, stock.getReservado() + cantidad, fisicoAnterior - cantidad,
                        stock.getReservado(), "ENTREGA PEDIDO " + pedidoId, new Date());
                kardex.setId("entrega_" + pedidoId + "_" + productoId);
                kardex.setMotivo("ENTREGA PEDIDO " + pedidoId + " · VEHICULO " + vehiculoId);
                kardex.setPedidoId(pedidoId); kardex.setReferenciaTipo("PEDIDO"); kardex.setReferenciaId(pedidoId);
                kardex.setResponsableId("SISTEMA"); eventos.add(kardex);
                MovimientoInventarioVehiculo movimiento = crearMovimiento(pedidoId + "_entrega_" + productoId,
                        vehiculoId, operacion.getString("repartidorId"), productoId, cantidad,
                        "Entrega confirmada del pedido " + pedidoId, null, TipoMovimientoVehiculo.ENTREGA_PEDIDO);
                movimiento.setId(UUID.nameUUIDFromBytes((pedidoId + "|entrega|" + productoId)
                        .getBytes(StandardCharsets.UTF_8)).toString());
                movimientosVehiculo.add(movimiento);
            }
            for (Kardex item : saldosIniciales) transaction.set(firestore.collection(Colecciones.KARDEX).document(item.getId()), item);
            for (Kardex item : eventos) transaction.set(firestore.collection(Colecciones.KARDEX).document(item.getId()), item);
            for (MovimientoInventarioVehiculo movimiento : movimientosVehiculo) transaction.set(
                    firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS).document(movimiento.getId()), movimiento);
            for (InventarioVehiculo stock : stocksEntregar) {
                DocumentReference stockRef = collection().document(stock.getId());
                transaction.set(stockRef, stock);
            }
            transaction.update(operacionRef, "estado", "ENTREGADA", "actualizadoEn", new Date());
            // Solo se limpia la referencia si aún apunta al pedido que esta operación cierra.
            // La lectura y la escritura son parte de la transacción que consume la reserva.
            if (driverDoc != null && driverDoc.exists()
                    && pedidoId.equals(driverDoc.getString("entregaActivaId"))) {
                transaction.update(driverRef, "entregaActivaId", null);
            }
            return null;
        })).then();
    }

    /** Consume exactamente una reserva parcial y actualiza progreso comercial en la misma transacción. */
    public Mono<EntregaParcial> confirmarEntregaParcial(String pedidoId, String entregaId, String uid) {
        DocumentReference entregaRef = firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(entregaId);
        DocumentReference pedidoRef = firestore.collection(Colecciones.PEDIDOS).document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot entregaDoc = transaction.get(entregaRef).get();
            DocumentSnapshot pedidoDoc = transaction.get(pedidoRef).get();
            if (!entregaDoc.exists() || !pedidoDoc.exists() || !pedidoId.equals(entregaDoc.getString("pedidoId"))) {
                throw new IllegalStateException("La entrega parcial no pertenece al pedido indicado.");
            }
            EntregaParcial entrega = entregaDoc.toObject(EntregaParcial.class);
            if (entrega == null) throw new IllegalStateException("No se pudo leer la entrega parcial.");
            DocumentReference driverRef = firestore.collection(Colecciones.REPARTIDORES).document(entrega.getRepartidorId());
            DocumentSnapshot driverDoc = transaction.get(driverRef).get();
            if (!driverDoc.exists() || !uid.equals(driverDoc.getString("usuarioId"))) {
                throw new SecurityException("El repartidor no está autorizado para confirmar esta entrega.");
            }
            if (entrega.getEstado() == EstadoEntregaParcial.ENTREGADA) return entrega;
            if (entrega.getEstado() != EstadoEntregaParcial.EN_CAMINO) {
                throw new IllegalStateException("Solo se puede confirmar una entrega parcial que está en camino.");
            }
            DocumentReference vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(entrega.getVehiculoId());
            DocumentSnapshot vehicleDoc = transaction.get(vehicleRef).get();
            DocumentReference reservaRef = firestore.collection(Colecciones.RESERVAS_STOCK).document(entrega.getReservaId());
            DocumentSnapshot reservaDoc = transaction.get(reservaRef).get();
            if (!reservaDoc.exists() || !"RESERVADA".equals(reservaDoc.getString("estado"))
                    || !entregaId.equals(reservaDoc.getString("entregaId"))) {
                throw new IllegalStateException("La reserva parcial no está activa o ya se consumió.");
            }
            if (entrega.getProductos() == null || entrega.getProductos().isEmpty()) {
                throw new IllegalStateException("La entrega no contiene productos reservados.");
            }
            QuerySnapshot inventarios = transaction.get(collection().whereEqualTo("vehiculoId", entrega.getVehiculoId())).get();
            Map<String, DocumentSnapshot> stockDocs = new HashMap<>();
            for (DocumentSnapshot stockDoc : inventarios.getDocuments()) {
                String productoId = stockDoc.getString("productoId");
                if (productoId != null && entrega.getProductos().stream().anyMatch(linea -> productoId.equals(linea.getProductoId()))
                        && stockDocs.put(productoId, stockDoc) != null) {
                    throw new IllegalStateException("Inventario duplicado al confirmar la entrega.");
                }
            }
            Map<String, InventarioVehiculo> stocks = new LinkedHashMap<>();
            List<Kardex> saldosIniciales = new ArrayList<>();
            for (LineaEntregaParcial linea : entrega.getProductos()) {
                DocumentSnapshot stockDoc = stockDocs.get(linea.getProductoId());
                if (stockDoc == null || linea.getCantidadAsignada() <= 0) {
                    throw new IllegalStateException("No existe el stock reservado para un producto de la entrega.");
                }
                InventarioVehiculo stock = stockDoc.toObject(InventarioVehiculo.class);
                if (stock == null || stock.getReservado() < linea.getCantidadAsignada()) {
                    throw new IllegalStateException("La reserva de inventario no coincide con la cantidad asignada.");
                }
                stock.setId(stockDoc.getId());
                Kardex inicial = saldoInicialSiFalta(transaction, "MOTO", entrega.getVehiculoId(), entrega.getVehiculoId(),
                        entrega.getRepartidorId(), linea.getProductoId(), stock.getStockFisico(), stock.getReservado(), new Date());
                if (inicial != null) saldosIniciales.add(inicial);
                stocks.put(linea.getProductoId(), stock);
            }
            Pedido pedido = pedidoDoc.toObject(Pedido.class);
            if (pedido == null || pedido.getProgresoProductos() == null || pedido.getProgresoProductos().isEmpty()) {
                throw new IllegalStateException("El pedido no tiene progreso de productos para confirmar de forma segura.");
            }
            Date ahora = new Date();
            Map<String, ProgresoProductoPedido> progreso = new LinkedHashMap<>();
            pedido.getProgresoProductos().forEach(item -> progreso.put(item.getProductoId(), item));
            for (LineaEntregaParcial linea : entrega.getProductos()) {
                ProgresoProductoPedido item = progreso.get(linea.getProductoId());
                if (item == null || item.getCantidadEntregada() + linea.getCantidadAsignada() > item.getCantidadSolicitada()) {
                    throw new IllegalStateException("La confirmación superaría la cantidad comercial solicitada.");
                }
                item.setCantidadEntregada(item.getCantidadEntregada() + linea.getCantidadAsignada());
                item.setCantidadPendiente(item.getCantidadSolicitada() - item.getCantidadEntregada());
                linea.setCantidadEntregada(linea.getCantidadAsignada());
            }
            for (Kardex inicial : saldosIniciales) transaction.set(
                    firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (LineaEntregaParcial linea : entrega.getProductos()) {
                InventarioVehiculo stock = stocks.get(linea.getProductoId());
                int anterior = stock.getStockFisico();
                stock.setReservado(stock.getReservado() - linea.getCantidadAsignada());
                stock.setEntregado(stock.getEntregado() + linea.getCantidadAsignada());
                stock.setActualizadoEn(ahora);
                transaction.update(collection().document(stock.getId()), "reservado", stock.getReservado(),
                        "entregado", stock.getEntregado(), "actualizadoEn", ahora);
                Kardex kardex = crearKardex("entrega-parcial:" + entregaId, linea.getProductoId(),
                        TipoMovimiento.SALIDA, linea.getCantidadAsignada(), "MOTO", entrega.getVehiculoId(),
                        entrega.getVehiculoId(), entrega.getRepartidorId(), anterior,
                        stock.getReservado() + linea.getCantidadAsignada(), anterior - linea.getCantidadAsignada(),
                        stock.getReservado(), "ENTREGA PARCIAL " + entregaId + " · PEDIDO " + pedidoId, ahora);
                kardex.setId("entrega_parcial_" + entregaId + "_" + linea.getProductoId());
                kardex.setPedidoId(pedidoId); kardex.setEntregaId(entregaId);
                kardex.setReferenciaTipo("ENTREGA_PARCIAL"); kardex.setReferenciaId(entregaId);
                kardex.setOperacionId(entregaId); kardex.setResponsableId(uid);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);
                MovimientoInventarioVehiculo movimiento = crearMovimiento(entregaId + "_entrega_" + linea.getProductoId(),
                        entrega.getVehiculoId(), entrega.getRepartidorId(), linea.getProductoId(),
                        linea.getCantidadAsignada(), "Entrega parcial confirmada " + entregaId, uid,
                        TipoMovimientoVehiculo.ENTREGA_PEDIDO);
                movimiento.setId(UUID.nameUUIDFromBytes((entregaId + "|" + linea.getProductoId())
                        .getBytes(StandardCharsets.UTF_8)).toString());
                transaction.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                        .document(movimiento.getId()), movimiento);
            }
            entrega.setEstado(EstadoEntregaParcial.ENTREGADA);
            entrega.setEntregadoEn(ahora);
            List<HistorialEntregaParcial> historialEntrega = entrega.getHistorialEstados() == null
                    ? new ArrayList<>() : new ArrayList<>(entrega.getHistorialEstados());
            historialEntrega.add(new HistorialEntregaParcial(EstadoEntregaParcial.ENTREGADA, ahora, uid,
                    "Cantidad asignada entregada y consumo de reserva confirmado."));
            entrega.setHistorialEstados(historialEntrega);
            transaction.set(entregaRef, entrega);
            transaction.update(reservaRef, "estado", "ENTREGADA", "actualizadoEn", ahora);

            boolean completo = progreso.values().stream().allMatch(item -> item.getCantidadPendiente() == 0);
            EstadoPedido estadoActual = pedido.getEstado();
            EstadoPedido estadoNuevo = completo ? EstadoPedido.ENTREGADO : EstadoPedido.EN_CAMINO;
            List<HistorialEstado> historialPedido = pedido.getHistorialEstados() == null
                    ? new ArrayList<>() : new ArrayList<>(pedido.getHistorialEstados());
            if (estadoNuevo != estadoActual) historialPedido.add(new HistorialEstado(estadoNuevo, ahora, uid,
                    completo ? "Todas las cantidades asignadas fueron confirmadas." : "Una entrega parcial fue confirmada."));
            Map<String, Object> cambiosPedido = new HashMap<>();
            cambiosPedido.put("progresoProductos", new ArrayList<>(progreso.values()));
            cambiosPedido.put("historialEstados", historialPedido);
            if (estadoNuevo != estadoActual) cambiosPedido.put("estado", estadoNuevo.name());
            if (completo) cambiosPedido.put("entregadoEn", ahora);
            transaction.update(pedidoRef, cambiosPedido);

            if (entrega.getId().equals(driverDoc.getString("entregaActivaId"))) {
                transaction.update(driverRef, "entregaActivaId", null, "estado", EstadoRepartidor.DISPONIBLE.name());
            }
            if (vehicleDoc.exists() && "EN_REPARTO".equals(EstadoOperativoVehiculo.normalizar(
                    EstadoOperativoVehiculo.resolver(vehicleDoc.getString("estadoOperativo"), vehicleDoc.getString("estado"))))) {
                transaction.update(vehicleRef, "estadoOperativo", "DISPONIBLE", "actualizadoEn", ahora);
            }
            return entrega;
        })).retryWhen(Retry.backoff(10, Duration.ofMillis(200)).maxBackoff(Duration.ofSeconds(3))
                .filter(InventarioVehiculoRepository::esConflictoTransitorioFirestore));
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

    /** Cancela de forma atómica toda cantidad aún no entregada y conserva el historial de las partes cerradas. */
    public Mono<Void> cancelarPlanMultiple(Pedido pedidoCancelado) {
        return cancelarPlanMultiple(pedidoCancelado, null, null);
    }

    public Mono<Void> cancelarPlanMultiple(Pedido pedidoCancelado, String entregaEsperada, String repartidorEsperado) {
        String pedidoId = pedidoCancelado.getId();
        DocumentReference pedidoRef = firestore.collection(Colecciones.PEDIDOS).document(pedidoId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot pedidoDoc = transaction.get(pedidoRef).get();
            if (!pedidoDoc.exists()) throw new IllegalStateException("No existe el pedido que se desea cancelar.");
            if (EstadoPedido.CANCELADO.name().equals(pedidoDoc.getString("estado"))) return null;
            if (EstadoPedido.ENTREGADO.name().equals(pedidoDoc.getString("estado"))) throw conflictoCancelacion();
            QuerySnapshot entregasDoc = transaction.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                    .whereEqualTo("pedidoId", pedidoId)).get();
            if (entregaEsperada != null && entregasDoc.getDocuments().stream().noneMatch(d ->
                    entregaEsperada.equals(d.getId()) && java.util.Objects.equals(repartidorEsperado, d.getString("repartidorId"))
                            && EstadoEntregaParcial.EN_CAMINO.name().equals(d.getString("estado")))) throw conflictoCancelacion();
            List<CancelacionParcial> cancelaciones = new ArrayList<>();
            List<EntregaParcial> sinSaldoPendiente = new ArrayList<>();
            List<DocumentReference> sinSaldoPendienteRefs = new ArrayList<>();
            List<Kardex> saldosIniciales = new ArrayList<>();
            for (DocumentSnapshot doc : entregasDoc.getDocuments()) {
                EntregaParcial entrega = doc.toObject(EntregaParcial.class);
                if (entrega == null || entrega.getEstado() == EstadoEntregaParcial.CANCELADA
                        || entrega.getEstado() == EstadoEntregaParcial.RESUELTA) continue;
                if (entrega.getEstado() == EstadoEntregaParcial.ENTREGADA) continue;
                if (!List.of(EstadoEntregaParcial.ASIGNADA, EstadoEntregaParcial.PREPARADA,
                        EstadoEntregaParcial.EN_CAMINO, EstadoEntregaParcial.FALLIDA,
                        EstadoEntregaParcial.PENDIENTE_RESOLUCION).contains(entrega.getEstado())) continue;
                List<LineaEntregaParcial> pendientes = entrega.getProductos() == null ? List.of()
                        : entrega.getProductos().stream().map(linea -> new LineaEntregaParcial(
                                linea.getProductoId(), Math.max(0, linea.getCantidadAsignada() - linea.getCantidadEntregada()), 0))
                                .filter(linea -> linea.getCantidadAsignada() > 0).toList();
                if (pendientes.isEmpty()) {
                    sinSaldoPendiente.add(entrega);
                    sinSaldoPendienteRefs.add(doc.getReference());
                    continue;
                }
                DocumentReference reservaRef = firestore.collection(Colecciones.RESERVAS_STOCK).document(entrega.getReservaId());
                DocumentSnapshot reservaDoc = transaction.get(reservaRef).get();
                if (!reservaDoc.exists() || !"RESERVADA".equals(reservaDoc.getString("estado"))) {
                    throw new IllegalStateException("No se puede cancelar una entrega sin su reserva activa.");
                }
                QuerySnapshot inventarios = transaction.get(collection().whereEqualTo("vehiculoId", entrega.getVehiculoId())).get();
                Map<String, DocumentSnapshot> stockDocs = new HashMap<>();
                for (DocumentSnapshot stockDoc : inventarios.getDocuments()) {
                    String productoId = stockDoc.getString("productoId");
                    if (productoId != null && entrega.getProductos().stream().anyMatch(linea -> productoId.equals(linea.getProductoId()))) {
                        stockDocs.put(productoId, stockDoc);
                    }
                }
                Map<String, InventarioVehiculo> stocks = new LinkedHashMap<>();
                for (LineaEntregaParcial linea : pendientes) {
                    DocumentSnapshot stockDoc = stockDocs.get(linea.getProductoId());
                    InventarioVehiculo stock = stockDoc == null ? null : stockDoc.toObject(InventarioVehiculo.class);
                    if (stock == null || stock.getReservado() < linea.getCantidadAsignada()) {
                        throw new IllegalStateException("La reserva no coincide con el inventario al cancelar.");
                    }
                    stock.setId(stockDoc.getId());
                    Kardex inicial = saldoInicialSiFalta(transaction, "MOTO", entrega.getVehiculoId(),
                            entrega.getVehiculoId(), entrega.getRepartidorId(), linea.getProductoId(),
                            stock.getStockFisico(), stock.getReservado(), new Date());
                    if (inicial != null) saldosIniciales.add(inicial);
                    stocks.put(linea.getProductoId(), stock);
                }
                DocumentReference driverRef = firestore.collection(Colecciones.REPARTIDORES).document(entrega.getRepartidorId());
                DocumentSnapshot driverDoc = transaction.get(driverRef).get();
                DocumentReference vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(entrega.getVehiculoId());
                DocumentSnapshot vehicleDoc = transaction.get(vehicleRef).get();
                cancelaciones.add(new CancelacionParcial(entrega, doc.getReference(), reservaRef,
                        pendientes, stocks, driverRef, driverDoc, vehicleRef, vehicleDoc));
            }
            Date ahora = new Date();
            if (cancelaciones.stream().mapToInt(item -> item.stocks().size() + 4).sum() + 1 > 450) {
                throw new IllegalArgumentException("El plan es demasiado grande para cancelar en una transacción segura.");
            }
            for (Kardex inicial : saldosIniciales) transaction.set(
                    firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (int i = 0; i < sinSaldoPendiente.size(); i++) {
                EntregaParcial entrega = sinSaldoPendiente.get(i);
                entrega.setEstado(EstadoEntregaParcial.ENTREGADA);
                transaction.set(sinSaldoPendienteRefs.get(i), entrega);
            }
            for (CancelacionParcial item : cancelaciones) {
                for (LineaEntregaParcial linea : item.pendientes()) {
                    InventarioVehiculo stock = item.stocks().get(linea.getProductoId());
                    int fisico = stock.getStockFisico(); int reservado = stock.getReservado();
                    int pendiente = linea.getCantidadAsignada();
                    transaction.update(collection().document(stock.getId()), "reservado",
                            stock.getReservado() - pendiente, "actualizadoEn", ahora);
                    Kardex liberacion = crearKardex("cancelacion:" + pedidoId + ":" + item.entrega().getId(),
                            linea.getProductoId(), TipoMovimiento.LIBERACION_RESERVA, pendiente,
                            "MOTO", item.entrega().getVehiculoId(), item.entrega().getVehiculoId(),
                            item.entrega().getRepartidorId(), fisico, reservado, fisico,
                            reservado - pendiente, "RESERVA LIBERADA POR CANCELACION " + pedidoId, ahora);
                    liberacion.setPedidoId(pedidoId); liberacion.setEntregaId(item.entrega().getId());
                    liberacion.setReferenciaTipo("PEDIDO"); liberacion.setReferenciaId(pedidoId);
                    liberacion.setResponsableId("SISTEMA");
                    transaction.set(firestore.collection(Colecciones.KARDEX).document(liberacion.getId()), liberacion);
                }
                transaction.update(item.reservaRef(), "estado", "LIBERADA", "actualizadoEn", ahora);
                EntregaParcial entrega = item.entrega();
                entrega.setEstado(EstadoEntregaParcial.CANCELADA);
                List<HistorialEntregaParcial> historia = entrega.getHistorialEstados() == null
                        ? new ArrayList<>() : new ArrayList<>(entrega.getHistorialEstados());
                historia.add(new HistorialEntregaParcial(EstadoEntregaParcial.CANCELADA, ahora,
                        "SISTEMA", "Pedido cancelado; se liberó únicamente la cantidad aún no entregada."));
                entrega.setHistorialEstados(historia);
                transaction.set(item.entregaRef(), entrega);
                if (item.driverDoc().exists() && entrega.getId().equals(item.driverDoc().getString("entregaActivaId"))) {
                    transaction.update(item.driverRef(), "entregaActivaId", null,
                            "estado", EstadoRepartidor.DISPONIBLE.name());
                }
                if (item.vehicleDoc().exists() && "EN_REPARTO".equals(EstadoOperativoVehiculo.normalizar(
                        EstadoOperativoVehiculo.resolver(item.vehicleDoc().getString("estadoOperativo"), item.vehicleDoc().getString("estado"))))) {
                    transaction.update(item.vehicleRef(), "estadoOperativo", "DISPONIBLE", "actualizadoEn", ahora);
                }
            }
            Pedido anterior = pedidoDoc.toObject(Pedido.class);
            List<com.example.backend.model.HistorialEstado> historia = anterior == null || anterior.getHistorialEstados() == null
                    ? new ArrayList<>() : new ArrayList<>(anterior.getHistorialEstados());
            if (pedidoCancelado.getHistorialEstados() != null && !pedidoCancelado.getHistorialEstados().isEmpty())
                historia.add(pedidoCancelado.getHistorialEstados().getLast());
            transaction.update(pedidoRef, "estado", EstadoPedido.CANCELADO.name(), "historialEstados", historia);
            return null;
        })).then();
    }

    private com.example.backend.exception.ApiException conflictoCancelacion() {
        return new com.example.backend.exception.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                "El pedido o el intento activo cambió antes de confirmar la cancelación.");
    }

    /** Closes a failed attempt once and releases its reservation without returning physical units to plant. */
    public Mono<EntregaParcial> liberarReservaIncidencia(String pedidoId, String entregaId, String uid, String motivo, boolean productoDanado, boolean fallaVehiculo, String idempotencyKey) {
        DocumentReference pedidoRef = firestore.collection(Colecciones.PEDIDOS).document(pedidoId);
        DocumentReference entregaRef = firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(entregaId);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot pedidoDoc = tx.get(pedidoRef).get();
            DocumentSnapshot entregaDoc = tx.get(entregaRef).get();
            if (!pedidoDoc.exists() || !entregaDoc.exists() || !pedidoId.equals(entregaDoc.getString("pedidoId")))
                throw new IllegalStateException("La entrega no pertenece al pedido indicado.");
            EntregaParcial entrega = entregaDoc.toObject(EntregaParcial.class);
            if (entrega == null) throw new IllegalStateException("No se pudo leer la entrega.");
            DocumentReference driverRef = firestore.collection(Colecciones.REPARTIDORES).document(entrega.getRepartidorId());
            DocumentSnapshot driverDoc = tx.get(driverRef).get();
            if (!driverDoc.exists() || !uid.equals(driverDoc.getString("usuarioId")))
                throw new SecurityException("Solo el repartidor asignado puede reportar esta incidencia.");
            DocumentReference reservaRef = firestore.collection(Colecciones.RESERVAS_STOCK).document(entrega.getReservaId());
            DocumentSnapshot reservaDoc = tx.get(reservaRef).get();
            if (entrega.getEstado() == EstadoEntregaParcial.RESUELTA
                    && reservaDoc.exists() && "LIBERADA_POR_INCIDENCIA".equals(reservaDoc.getString("estado"))) return entrega;
            if (entrega.getEstado() != EstadoEntregaParcial.EN_CAMINO
                    && entrega.getEstado() != EstadoEntregaParcial.FALLIDA) throw new IllegalStateException("Solo se puede cerrar una entrega activa por incidencia.");
            if (!reservaDoc.exists()
                    || !"RESERVADA".equals(reservaDoc.getString("estado"))
                    || !entregaId.equals(reservaDoc.getString("entregaId")))
                throw new IllegalStateException("El intento ya fue cerrado o su reserva cambió; no se aplicará una liberación tardía.");
            Map<String,Integer> pendientes = new LinkedHashMap<>();
            for (LineaEntregaParcial linea : entrega.getProductos()) {
                int n = linea.getCantidadAsignada() - linea.getCantidadEntregada();
                if (n < 0) throw new IllegalStateException("La entrega reporta cantidades inconsistentes.");
                if (n > 0) pendientes.put(linea.getProductoId(), n);
            }
            Map<String,InventarioVehiculo> stocks = new LinkedHashMap<>();
            List<Kardex> saldosIniciales = new ArrayList<>();
            for (String productoId : pendientes.keySet()) {
                DocumentSnapshot stockDoc = buscarStock(tx, entrega.getVehiculoId(), productoId);
                InventarioVehiculo stock = stockDoc.exists() ? stockDoc.toObject(InventarioVehiculo.class) : null;
                if (stock == null || stock.getReservado() < pendientes.get(productoId))
                    throw new IllegalStateException("La reserva de la moto no cubre las unidades pendientes.");
                stock.setId(stockDoc.getId());
                Kardex inicial = saldoInicialSiFalta(tx, "MOTO", entrega.getVehiculoId(), entrega.getVehiculoId(),
                        entrega.getRepartidorId(), productoId, stock.getStockFisico(), stock.getReservado(), new Date());
                if (inicial != null) saldosIniciales.add(inicial);
                stocks.put(productoId, stock);
            }
            DocumentReference vehicleRef = firestore.collection(Colecciones.VEHICULOS).document(entrega.getVehiculoId());
            DocumentSnapshot vehicleDoc = tx.get(vehicleRef).get();
            QuerySnapshot siblingDocs = tx.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                    .whereEqualTo("pedidoId", pedidoId)).get();
            boolean anotherActive = siblingDocs.getDocuments().stream().filter(doc -> !entregaId.equals(doc.getId()))
                    .map(doc -> doc.getString("estado"))
                    .anyMatch(state -> state != null && List.of("ASIGNADA", "PREPARADA", "EN_CAMINO").contains(state));
            Pedido pedido = pedidoDoc.toObject(Pedido.class);
            Date ahora = new Date();
            for (Kardex inicial : saldosIniciales) tx.set(firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (Map.Entry<String,Integer> item : pendientes.entrySet()) {
                InventarioVehiculo stock = stocks.get(item.getKey());
                int reservadoAntes = stock.getReservado();
                int reservadoLuego = reservadoAntes - item.getValue();
                int fisicoAntes = stock.getStockFisico();
                if (productoDanado) stock.setCargado(Math.max(0, stock.getCargado() - item.getValue()));
                int fisicoLuego = stock.getStockFisico();
                if (productoDanado) tx.update(collection().document(stock.getId()), "reservado", reservadoLuego,
                        "cargado", stock.getCargado(), "actualizadoEn", ahora);
                else tx.update(collection().document(stock.getId()), "reservado", reservadoLuego, "actualizadoEn", ahora);
                Kardex liberacion = crearKardex("incidencia-liberacion:" + entregaId, item.getKey(),
                        productoDanado ? TipoMovimiento.SALIDA : TipoMovimiento.LIBERACION_RESERVA,
                        item.getValue(), "MOTO", entrega.getVehiculoId(), entrega.getVehiculoId(), entrega.getRepartidorId(),
                        fisicoAntes, reservadoAntes, fisicoLuego, reservadoLuego, motivo, ahora);
                liberacion.setId("incidencia_liberacion_" + entregaId + "_" + item.getKey());
                liberacion.setPedidoId(pedidoId); liberacion.setEntregaId(entregaId);
                liberacion.setReferenciaTipo("INCIDENCIA"); liberacion.setReferenciaId(entregaId);
                liberacion.setOperacionId("incidencia:" + entregaId); liberacion.setResponsableId(uid);
                tx.set(firestore.collection(Colecciones.KARDEX).document(liberacion.getId()), liberacion);
                if (productoDanado) {
                    MovimientoInventarioVehiculo ajuste = crearMovimiento("incidencia:" + entregaId,
                            entrega.getVehiculoId(), entrega.getRepartidorId(), item.getKey(), item.getValue(),
                            "Producto dañado reportado: " + motivo, uid, TipoMovimientoVehiculo.AJUSTE);
                    ajuste.setId(UUID.nameUUIDFromBytes(("incidencia:" + entregaId + "|" + item.getKey())
                            .getBytes(StandardCharsets.UTF_8)).toString());
                    tx.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS).document(ajuste.getId()), ajuste);
                }
            }
            tx.update(reservaRef, "estado", "LIBERADA_POR_INCIDENCIA", "actualizadoEn", ahora,
                    "cantidadesLiberadas", pendientes, "motivoLiberacion", motivo);
            entrega.setEstado(EstadoEntregaParcial.RESUELTA);
            List<HistorialEntregaParcial> historial = entrega.getHistorialEstados() == null
                    ? new ArrayList<>() : new ArrayList<>(entrega.getHistorialEstados());
            historial.add(new HistorialEntregaParcial(EstadoEntregaParcial.RESUELTA, ahora, uid,
                    "Incidencia; reserva de cantidad pendiente liberada, stock físico conservado. " + motivo));
            entrega.setHistorialEstados(historial);
            tx.set(entregaRef, entrega);
            if (entregaId.equals(driverDoc.getString("entregaActivaId")))
                tx.update(driverRef, "entregaActivaId", null, "estado", EstadoRepartidor.DISPONIBLE.name());
            if (vehicleDoc.exists() && fallaVehiculo)
                tx.update(vehicleRef, "estadoOperativo", "PENDIENTE_REVISION", "actualizadoEn", ahora);
            else if (vehicleDoc.exists() && "EN_REPARTO".equals(EstadoOperativoVehiculo.normalizar(
                    EstadoOperativoVehiculo.resolver(vehicleDoc.getString("estadoOperativo"), vehicleDoc.getString("estado")))))
                tx.update(vehicleRef, "estadoOperativo", "DISPONIBLE", "actualizadoEn", ahora);
            if (pedido != null && pedido.getProgresoProductos() != null) {
                for (ProgresoProductoPedido progreso : pedido.getProgresoProductos()) {
                    int baja = pendientes.getOrDefault(progreso.getProductoId(), 0);
                    progreso.setCantidadAsignada(Math.max(progreso.getCantidadEntregada(), progreso.getCantidadAsignada() - baja));
                    progreso.setCantidadPendiente(progreso.getCantidadSolicitada() - progreso.getCantidadEntregada());
                }
                tx.update(pedidoRef, "progresoProductos", pedido.getProgresoProductos(),
                        "ultimaIncidenciaCierreId", idempotencyKey,
                        "ultimoRepartidorIncidenciaId", entrega.getRepartidorId());
            }
            if (pedido != null && (pedido.getEstado() == EstadoPedido.EN_CAMINO
                    || pedido.getEstado() == EstadoPedido.ENTREGA_FALLIDA)) {
                EstadoPedido next = anotherActive ? EstadoPedido.EN_CAMINO : EstadoPedido.EN_PREPARACION;
                List<HistorialEstado> orderHistory = pedido.getHistorialEstados() == null
                        ? new ArrayList<>() : new ArrayList<>(pedido.getHistorialEstados());
                orderHistory.add(new HistorialEstado(next, ahora, uid,
                        anotherActive ? "Incidencia cerró un intento; otras motos continúan." : "Incidencia cerró un intento; saldo pendiente para reasignación automática."));
                tx.update(pedidoRef, "estado", next.name(), "historialEstados", orderHistory);
            }
            return entrega;
        })).retryWhen(Retry.backoff(8, Duration.ofMillis(100)).maxBackoff(Duration.ofSeconds(2))
                .filter(InventarioVehiculoRepository::esConflictoTransitorioFirestore));
    }

    public Mono<EntregaParcial> resolverEntregaFallida(String pedidoId, String entregaId, String uid,
            com.example.backend.dto.PedidoDTO.ResolverEntregaRequest request) {
        if (request.getIdempotencyKey() == null || !request.getIdempotencyKey().matches("[A-Za-z0-9_-]{12,80}"))
            return Mono.error(new IllegalArgumentException("La clave idempotente debe tener entre 12 y 80 caracteres."));
        if (request.getMotivo() == null || request.getMotivo().isBlank() || request.getMotivo().length() > 500
                || request.getAccion() == null) return Mono.error(new IllegalArgumentException("Acción y motivo son obligatorios."));
        var accion = request.getAccion();
        if (!Boolean.TRUE.equals(request.getConfirmacionFisica()))
            return Mono.error(new IllegalArgumentException("Confirma físicamente la operación antes de registrarla."));
        if (accion == com.example.backend.model.AccionResolucionEntrega.REASIGNAR_OTRA_MOTO
                && (request.getNuevoRepartidorId() == null || request.getNuevoRepartidorId().isBlank()))
            return Mono.error(new IllegalArgumentException("Selecciona un repartidor destino."));
        String rid = request.getIdempotencyKey();
        DocumentReference eRef = firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(entregaId);
        DocumentReference pRef = firestore.collection(Colecciones.PEDIDOS).document(pedidoId);
        DocumentReference auditRef = firestore.collection(Colecciones.RESOLUCIONES_ENTREGAS).document(rid);
        return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            DocumentSnapshot eDoc = tx.get(eRef).get(), pDoc = tx.get(pRef).get(), auditDoc = tx.get(auditRef).get();
            if (!eDoc.exists() || !pDoc.exists() || !pedidoId.equals(eDoc.getString("pedidoId"))) throw new IllegalStateException("Entrega y pedido no coinciden.");
            EntregaParcial failed = eDoc.toObject(EntregaParcial.class);
            Pedido order = pDoc.toObject(Pedido.class);
            if (failed == null || order == null) throw new IllegalStateException("Pedido o entrega ilegibles.");
            if (auditDoc.exists()) {
                if (!entregaId.equals(auditDoc.getString("entregaId")) || !accion.name().equals(auditDoc.getString("accion")))
                    throw new IllegalStateException("La clave idempotente ya se usó en otra operación.");
                String resultId = auditDoc.getString("resultadoEntregaId");
                if (resultId == null || resultId.equals(entregaId)) return failed;
                DocumentSnapshot resultDoc = tx.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(resultId)).get();
                return resultDoc.exists() ? resultDoc.toObject(EntregaParcial.class) : failed;
            }
            if (failed.getEstado() != EstadoEntregaParcial.FALLIDA && failed.getEstado() != EstadoEntregaParcial.PENDIENTE_RESOLUCION)
                throw new IllegalStateException("Solo se resuelven entregas fallidas pendientes.");
            boolean yaReasignada = failed.getResoluciones() != null && failed.getResoluciones().stream()
                    .anyMatch(r -> r.getAccion() == com.example.backend.model.AccionResolucionEntrega.REASIGNAR_OTRA_MOTO);
            if (yaReasignada && (accion == com.example.backend.model.AccionResolucionEntrega.REASIGNAR_OTRA_MOTO
                    || accion == com.example.backend.model.AccionResolucionEntrega.REINTENTAR_MISMA_MOTO))
                throw new IllegalStateException("Esta entrega ya fue reasignada; resuelve primero físicamente el inventario de origen.");
            boolean pedidoTerminal = order.getEstado() == EstadoPedido.CANCELADO
                    || order.getEstado() == EstadoPedido.ENTREGADO;
            if (pedidoTerminal && (accion == com.example.backend.model.AccionResolucionEntrega.REASIGNAR_OTRA_MOTO
                    || accion == com.example.backend.model.AccionResolucionEntrega.REINTENTAR_MISMA_MOTO))
                throw new IllegalStateException("No se puede reintentar ni reasignar una entrega de un pedido terminado.");

            Map<String,Integer> qty = cantidadesPendientes(failed);
            if (qty.isEmpty() || !qty.equals(cantidadesReserva(tx, failed.getReservaId())))
                throw new IllegalStateException("La reserva protegida no coincide con las cantidades pendientes.");
            DocumentReference srcDriverRef = firestore.collection(Colecciones.REPARTIDORES).document(failed.getRepartidorId());
            DocumentReference srcVehicleRef = firestore.collection(Colecciones.VEHICULOS).document(failed.getVehiculoId());
            DocumentReference reserveRef = firestore.collection(Colecciones.RESERVAS_STOCK).document(failed.getReservaId());
            DocumentSnapshot srcDriver = tx.get(srcDriverRef).get(), srcVehicle = tx.get(srcVehicleRef).get(), reserve = tx.get(reserveRef).get();
            if (!reserve.exists()) throw new IllegalStateException("La reserva no está activa para esta entrega.");
            String reserveState = reserve.getString("estado");
            boolean sameDelivery = entregaId.equals(reserve.getString("entregaId"));
            boolean activeReservation = "RESERVADA".equals(reserveState) && sameDelivery;
            boolean heldForDisposition = "PENDIENTE_DISPOSICION".equals(reserveState) && sameDelivery;
            if (!(activeReservation || heldForDisposition))
                throw new IllegalStateException("La reserva no está activa para esta entrega.");
            Map<String, InventarioVehiculo> sourceStocks = leerStocks(tx, failed.getVehiculoId(), qty);
            for (var item : qty.entrySet()) {
                InventarioVehiculo stock = sourceStocks.get(item.getKey());
                if (stock.getReservado() < item.getValue() || stock.getStockFisico() < item.getValue())
                    throw new IllegalStateException("Inventario reservado insuficiente para " + item.getKey());
            }
            QuerySnapshot siblings = tx.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES).whereEqualTo("pedidoId", pedidoId)).get();
            boolean otherActive = siblings.getDocuments().stream().filter(d -> !entregaId.equals(d.getId()))
                    .map(d -> d.getString("estado")).anyMatch(s -> s != null && List.of("ASIGNADA","PREPARADA","EN_CAMINO").contains(s));

            String targetDriverId = failed.getRepartidorId(), targetVehicleId = failed.getVehiculoId();
            DocumentReference targetDriverRef = srcDriverRef, targetVehicleRef = srcVehicleRef;
            DocumentSnapshot targetDriver = srcDriver, targetVehicle = srcVehicle;
            Map<String, InventarioVehiculo> targetStocks = Map.of();
            boolean reassign = accion == com.example.backend.model.AccionResolucionEntrega.REASIGNAR_OTRA_MOTO;
            boolean retry = accion == com.example.backend.model.AccionResolucionEntrega.REINTENTAR_MISMA_MOTO;
            boolean transferFisica = reassign && Boolean.TRUE.equals(request.getTransferenciaFisica());
            if (retry || reassign) {
                if (reassign) {
                    targetDriverId = request.getNuevoRepartidorId();
                    targetDriverRef = firestore.collection(Colecciones.REPARTIDORES).document(targetDriverId);
                    targetDriver = tx.get(targetDriverRef).get();
                    targetVehicleId = targetDriver.getString("vehiculoId");
                    if (targetVehicleId == null || targetVehicleId.isBlank() || targetVehicleId.equals(failed.getVehiculoId()))
                        throw new IllegalStateException("La moto destino debe ser distinta y estar asignada al repartidor.");
                    targetVehicleRef = firestore.collection(Colecciones.VEHICULOS).document(targetVehicleId);
                    targetVehicle = tx.get(targetVehicleRef).get();
                }
                String targetUid = targetDriver.getString("usuarioId");
                DocumentSnapshot targetUser = targetUid == null ? null
                        : tx.get(firestore.collection(Colecciones.USUARIOS).document(targetUid)).get();
                if (targetUser == null || !targetUser.exists() || !Boolean.TRUE.equals(targetUser.getBoolean("activo"))
                        || !"REPARTIDOR".equals(targetUser.getString("rol")))
                    throw new IllegalStateException("La cuenta del repartidor destino debe estar activa y tener rol REPARTIDOR.");
                validarDestinoResolucion(targetDriver, targetVehicle, targetDriverId);
                if (retry) validarCapacidadCarga(tx, targetVehicleId, targetVehicle.toObject(Vehiculo.class));
                QuerySnapshot busyOrders = tx.get(firestore.collection(Colecciones.PEDIDOS).whereEqualTo("repartidorId", targetDriverId)).get();
                if (busyOrders.getDocuments().stream().anyMatch(d -> !List.of("ENTREGADO","CANCELADO").contains(d.getString("estado"))))
                    throw new IllegalStateException("El repartidor destino ya tiene un pedido activo.");
                QuerySnapshot busyDeliveries = tx.get(firestore.collection(Colecciones.ENTREGAS_PARCIALES).whereEqualTo("repartidorId", targetDriverId)).get();
                if (busyDeliveries.getDocuments().stream().anyMatch(d -> !entregaId.equals(d.getId()) && List.of("ASIGNADA","PREPARADA","EN_CAMINO").contains(d.getString("estado"))))
                    throw new IllegalStateException("La moto destino ya tiene una entrega activa.");
                if (reassign) {
                    targetStocks = leerStocksDestino(tx, targetVehicleId, targetDriverId, qty);
                    if (transferFisica) {
                        if (!Boolean.TRUE.equals(request.getConfirmacionFisica()))
                            throw new IllegalStateException("Confirma el traslado físico antes de actualizar el stock de ambas motos.");
                        validarCapacidadCargaConTransferencia(tx, targetVehicleId, targetVehicle.toObject(Vehiculo.class), qty);
                    } else {
                        validarCapacidadCarga(tx, targetVehicleId, targetVehicle.toObject(Vehiculo.class));
                        for (var item : qty.entrySet()) {
                            InventarioVehiculo stockDestino = targetStocks.get(item.getKey());
                            if (stockDestino.getDisponible() < item.getValue())
                                throw new IllegalStateException("La moto destino no tiene stock propio disponible suficiente para " + item.getKey());
                        }
                    }
                }
            }
            Map<String,DocumentSnapshot> plantStocks = accion == com.example.backend.model.AccionResolucionEntrega.DEVOLVER_A_PLANTA
                    ? leerStocksPlanta(tx, qty.keySet()) : Map.of();
            Date now = new Date();
            List<Kardex> saldosIniciales = new ArrayList<>();
            for (var item : qty.entrySet()) {
                InventarioVehiculo sourceStock = sourceStocks.get(item.getKey());
                Kardex inicialOrigen = saldoInicialSiFalta(tx, "MOTO", failed.getVehiculoId(), failed.getVehiculoId(),
                        failed.getRepartidorId(), item.getKey(), sourceStock.getStockFisico(), sourceStock.getReservado(), now);
                if (inicialOrigen != null) saldosIniciales.add(inicialOrigen);
                InventarioVehiculo destinationStock = targetStocks.get(item.getKey());
                if (destinationStock != null) {
                    Kardex inicialDestino = saldoInicialSiFalta(tx, "MOTO", targetVehicleId, targetVehicleId,
                            targetDriverId, item.getKey(), destinationStock.getStockFisico(), destinationStock.getReservado(), now);
                    if (inicialDestino != null) saldosIniciales.add(inicialDestino);
                }
                DocumentSnapshot plantStock = plantStocks.get(item.getKey());
                if (plantStock != null) {
                    Inventario plantInventory = plantStock.toObject(Inventario.class);
                    Kardex inicialPlanta = saldoInicialSiFalta(tx, "ALMACEN_PRINCIPAL", "ALMACEN_PRINCIPAL",
                            null, null, item.getKey(), plantInventory.getStockActual(), 0, now);
                    if (inicialPlanta != null) saldosIniciales.add(inicialPlanta);
                }
            }
            for (Kardex inicial : saldosIniciales) tx.set(firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            String newId = retry || reassign ? UUID.nameUUIDFromBytes((entregaId + "|" + rid).getBytes(StandardCharsets.UTF_8)).toString() : null;
            String newReservationId = reassign ? "reserva-" + newId : failed.getReservaId();
            List<ResolucionEntregaParcial> resolutions = failed.getResoluciones() == null ? new ArrayList<>() : new ArrayList<>(failed.getResoluciones());
            resolutions.add(new ResolucionEntregaParcial(rid, accion, uid, now, request.getMotivo().trim(), Map.copyOf(qty),
                    failed.getVehiculoId(), targetVehicleId, Boolean.TRUE.equals(request.getConfirmacionFisica()), transferFisica, newId));
            failed.setResoluciones(resolutions);
            // La asignación nueva usa unidades que ya estaban físicamente en la moto destino.
            // La reserva original y sus unidades quedan protegidas hasta registrar devolución o pérdida.
            failed.setEstado(reassign && !transferFisica ? EstadoEntregaParcial.PENDIENTE_RESOLUCION : EstadoEntregaParcial.RESUELTA);
            List<HistorialEntregaParcial> history = failed.getHistorialEstados() == null ? new ArrayList<>() : new ArrayList<>(failed.getHistorialEstados());
            history.add(new HistorialEntregaParcial(reassign && !transferFisica ? EstadoEntregaParcial.PENDIENTE_RESOLUCION : EstadoEntregaParcial.RESUELTA,
                    now, uid, accion.name() + " · " + request.getMotivo().trim()));
            failed.setHistorialEstados(history);
            EntregaParcial result = failed;
            if (newId != null) {
                EntregaParcial next = nextResult(failed, newId, targetDriverId, targetVehicleId, qty, now, uid, rid, accion);
                next.setReservaId(newReservationId);
                result = next;
                tx.set(firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(newId), next);
                if (reassign) {
                    if (transferFisica) {
                        transferirReservado(tx, rid, failed, targetVehicleId, targetDriverId, qty,
                                sourceStocks, targetStocks, now, uid, request.getMotivo());
                    } else {
                        for (var item : qty.entrySet()) {
                            InventarioVehiculo stockDestino = targetStocks.get(item.getKey());
                            int fisicoAntes = stockDestino.getStockFisico(), reservadoAntes = stockDestino.getReservado();
                            stockDestino.setReservado(Math.addExact(stockDestino.getReservado(), item.getValue()));
                            stockDestino.setActualizadoEn(now);
                            tx.set(collection().document(stockDestino.getId()), stockDestino);
                            Kardex reserva = crearKardex("resolucion-reserva:" + rid, item.getKey(),
                                    TipoMovimiento.RESERVA, item.getValue(), "MOTO", targetVehicleId, targetVehicleId,
                                    targetDriverId, fisicoAntes, reservadoAntes, fisicoAntes, stockDestino.getReservado(),
                                    request.getMotivo(), now);
                            reserva.setPedidoId(pedidoId); reserva.setEntregaId(newId);
                            reserva.setReferenciaTipo("ENTREGA_PARCIAL"); reserva.setReferenciaId(newId);
                            reserva.setResponsableId(uid);
                            tx.set(firestore.collection(Colecciones.KARDEX).document(reserva.getId()), reserva);
                        }
                    }
                    tx.update(reserveRef, "reasignadaAEntregaId", newId, "reasignadaAReservaId", newReservationId,
                            "estado", transferFisica ? "TRANSFERIDA" : "PENDIENTE_DISPOSICION", "actualizadoEn", now,
                            "motivoReasignacion", request.getMotivo().trim());
                    Map<String,Object> nextReservation = new HashMap<>();
                    nextReservation.put("reservaId", newReservationId);
                    nextReservation.put("entregaId", newId);
                    nextReservation.put("pedidoId", pedidoId);
                    nextReservation.put("vehiculoId", targetVehicleId);
                    nextReservation.put("repartidorId", targetDriverId);
                    nextReservation.put("cantidades", qty);
                    nextReservation.put("estado", "RESERVADA");
                    nextReservation.put("operacionId", rid);
                    nextReservation.put("reservaAnteriorId", failed.getReservaId());
                    nextReservation.put("creadoEn", now);
                    tx.create(firestore.collection(Colecciones.RESERVAS_STOCK).document(newReservationId), nextReservation);
                } else {
                    tx.update(reserveRef, "entregaId", newId, "vehiculoId", targetVehicleId, "repartidorId", targetDriverId,
                            "estado", "RESERVADA", "actualizadoEn", now);
                }
                tx.update(targetDriverRef, "entregaActivaId", newId);
                order.setEstado(otherActive ? EstadoPedido.EN_CAMINO : EstadoPedido.EN_PREPARACION);
            } else {
                boolean loss = accion == com.example.backend.model.AccionResolucionEntrega.REGISTRAR_PERDIDA_O_DANO;
                cerrarReservaFallida(tx, rid, failed, qty, sourceStocks, plantStocks, reserveRef, now, uid, request.getMotivo(), loss);
                if (!pedidoTerminal) {
                    if (order.getProgresoProductos() != null) for (ProgresoProductoPedido item : order.getProgresoProductos())
                        item.setCantidadAsignada(Math.max(item.getCantidadEntregada(), item.getCantidadAsignada() - qty.getOrDefault(item.getProductoId(), 0)));
                    order.setEstado(otherActive ? EstadoPedido.EN_CAMINO : EstadoPedido.ENTREGA_FALLIDA);
                }
            }
            List<HistorialEstado> orderHistory = order.getHistorialEstados() == null ? new ArrayList<>() : new ArrayList<>(order.getHistorialEstados());
            orderHistory.add(new HistorialEstado(order.getEstado(), now, uid, "Resolución administrativa " + accion.name() + " de entrega " + entregaId));
            Map<String,Object> orderFields = new HashMap<>();
            orderFields.put("estado", order.getEstado().name()); orderFields.put("historialEstados", orderHistory);
            if (order.getProgresoProductos() != null) orderFields.put("progresoProductos", order.getProgresoProductos());
            tx.update(pRef, orderFields);
            tx.set(eRef, failed);
            Map<String,Object> audit = new HashMap<>();
            audit.put("id", rid); audit.put("pedidoId", pedidoId); audit.put("entregaId", entregaId);
            audit.put("resultadoEntregaId", newId == null ? entregaId : newId); audit.put("accion", accion.name());
            audit.put("responsableId", uid); audit.put("fecha", now); audit.put("motivo", request.getMotivo().trim());
            audit.put("cantidades", qty); audit.put("vehiculoAnteriorId", failed.getVehiculoId());
            audit.put("vehiculoNuevoId", targetVehicleId); audit.put("confirmacionFisica", Boolean.TRUE.equals(request.getConfirmacionFisica()));
            if (reassign) audit.put("inventarioDestino", transferFisica ? "TRASLADO_FISICO_CONFIRMADO" : "STOCK_PROPIO_RESERVADO");
            tx.create(auditRef, audit);
            return result;
        }));
    }

    private Map<String,Integer> cantidadesReserva(Transaction tx, String reservaId) throws Exception {
        DocumentSnapshot doc = tx.get(firestore.collection(Colecciones.RESERVAS_STOCK).document(reservaId)).get();
        if (!doc.exists() || !(doc.get("cantidades") instanceof Map<?,?> raw)) return Map.of();
        Map<String,Integer> result = new LinkedHashMap<>();
        raw.forEach((k,v) -> { if (k instanceof String id && v instanceof Number n) result.put(id,n.intValue()); });
        return result;
    }

    private Map<String,Integer> cantidadesPendientes(EntregaParcial entrega) {
        Map<String,Integer> result = new LinkedHashMap<>();
        for (LineaEntregaParcial line : entrega.getProductos()) {
            int pending = line.getCantidadAsignada() - line.getCantidadEntregada();
            if (pending > 0) result.put(line.getProductoId(), pending);
            if (pending < 0) throw new IllegalStateException("La cantidad entregada supera la asignada.");
        }
        return result;
    }

    private Map<String,InventarioVehiculo> leerStocks(Transaction tx, String vehicleId, Map<String,Integer> qty) throws Exception {
        Map<String,InventarioVehiculo> stocks = new LinkedHashMap<>();
        for (String productId : qty.keySet()) {
            DocumentSnapshot doc = buscarStock(tx, vehicleId, productId);
            InventarioVehiculo stock = doc.exists() ? doc.toObject(InventarioVehiculo.class) : null;
            if (stock == null) throw new IllegalStateException("No existe stock para " + productId);
            stock.setId(doc.getId()); stocks.put(productId, stock);
        }
        return stocks;
    }

    private Map<String,InventarioVehiculo> leerStocksDestino(Transaction tx, String vehicleId, String driverId, Map<String,Integer> qty) throws Exception {
        Map<String,InventarioVehiculo> stocks = new LinkedHashMap<>();
        for (String productId : qty.keySet()) {
            DocumentSnapshot doc = buscarStock(tx, vehicleId, productId);
            InventarioVehiculo stock = doc.exists() ? doc.toObject(InventarioVehiculo.class) : new InventarioVehiculo();
            stock.setId(doc.exists() ? doc.getId() : vehicleId + "_" + productId);
            stock.setVehiculoId(vehicleId); stock.setRepartidorId(driverId); stock.setProductoId(productId);
            stocks.put(productId, stock);
        }
        return stocks;
    }

    private Map<String,DocumentSnapshot> leerStocksPlanta(Transaction tx, java.util.Set<String> products) throws Exception {
        Map<String,DocumentSnapshot> stocks = new LinkedHashMap<>();
        for (String productId : products) {
            QuerySnapshot found = tx.get(firestore.collection(Colecciones.INVENTARIOS).whereEqualTo("productoId", productId)).get();
            if (found.size() != 1) throw new IllegalStateException("Inventario de planta inexistente o duplicado para " + productId);
            stocks.put(productId, found.getDocuments().get(0));
        }
        return stocks;
    }

    private void validarDestinoResolucion(DocumentSnapshot driver, DocumentSnapshot vehicle, String driverId) {
        Repartidor repartidor = driver.exists() ? driver.toObject(Repartidor.class) : null;
        if (repartidor == null || !repartidor.isActivo() || repartidor.getEstado() != EstadoRepartidor.DISPONIBLE
                || !com.example.backend.util.GpsElegibilidad.ubicacionReciente(repartidor.getUbicacionActual(), 10)
                || (repartidor.getEntregaActivaId() != null && !repartidor.getEntregaActivaId().isBlank()))
            throw new IllegalStateException("Repartidor inactivo, ocupado o sin GPS reciente.");
        Vehiculo moto = vehicle.exists() ? vehicle.toObject(Vehiculo.class) : null;
        if (moto == null || !moto.isActivo() || !driverId.equals(moto.getRepartidorId())
                || !"OK".equals(EstadoOperativoVehiculo.codigoRechazo(
                        EstadoOperativoVehiculo.resolver(moto.getEstadoOperativo(), vehicle.getString("estado")))))
            throw new IllegalStateException("La moto no está activa y disponible para asignación.");
    }

    private EntregaParcial nextResult(EntregaParcial old, String id, String driverId, String vehicleId,
            Map<String,Integer> qty, Date now, String uid, String resolutionId,
            com.example.backend.model.AccionResolucionEntrega action) {
        EntregaParcial next = new EntregaParcial(); next.setId(id); next.setPedidoId(old.getPedidoId());
        next.setRepartidorId(driverId); next.setVehiculoId(vehicleId); next.setReservaId(old.getReservaId());
        next.setOperacionId("resolucion:" + resolutionId); next.setEstado(EstadoEntregaParcial.ASIGNADA); next.setAsignadoEn(now);
        next.setProductos(qty.entrySet().stream().map(e -> new LineaEntregaParcial(e.getKey(),e.getValue(),0)).toList());
        next.setHistorialEstados(new ArrayList<>(List.of(new HistorialEntregaParcial(EstadoEntregaParcial.ASIGNADA,now,uid,"Reintento " + action.name()))));
        return next;
    }

    private void transferirReservado(Transaction tx, String operationId, EntregaParcial old, String targetVehicleId,
            String targetDriverId, Map<String,Integer> qty, Map<String,InventarioVehiculo> source,
            Map<String,InventarioVehiculo> target, Date now, String uid, String reason) {
        for (String productId : qty.keySet()) {
            int amount=qty.get(productId); InventarioVehiculo src=source.get(productId), dst=target.get(productId);
            int sourcePhysicalBefore=src.getStockFisico(), sourceReservedBefore=src.getReservado();
            int targetPhysicalBefore=dst.getStockFisico(), targetReservedBefore=dst.getReservado();
            src.setReservado(src.getReservado()-amount); src.setCargado(src.getCargado()-amount); src.setActualizadoEn(now);
            dst.setCargado(dst.getCargado()+amount); dst.setReservado(dst.getReservado()+amount); dst.setActualizadoEn(now);
            tx.set(collection().document(src.getId()),src); tx.set(collection().document(dst.getId()),dst);
            Kardex salida = crearKardex("resolucion-transferencia-salida:" + operationId, productId,
                    TipoMovimiento.TRANSFERENCIA_SALIDA, amount, "MOTO", old.getVehiculoId(), old.getVehiculoId(),
                    old.getRepartidorId(), sourcePhysicalBefore, sourceReservedBefore, src.getStockFisico(),
                    src.getReservado(), reason, now);
            completarTransferencia(salida, operationId, "MOTO", old.getVehiculoId(), "MOTO", targetVehicleId, uid);
            salida.setPedidoId(old.getPedidoId()); salida.setEntregaId(old.getId());
            Kardex entrada = crearKardex("resolucion-transferencia-entrada:" + operationId, productId,
                    TipoMovimiento.TRANSFERENCIA_ENTRADA, amount, "MOTO", targetVehicleId, targetVehicleId,
                    targetDriverId, targetPhysicalBefore, targetReservedBefore, dst.getStockFisico(),
                    dst.getReservado(), reason, now);
            completarTransferencia(entrada, operationId, "MOTO", old.getVehiculoId(), "MOTO", targetVehicleId, uid);
            entrada.setPedidoId(old.getPedidoId()); entrada.setEntregaId(old.getId());
            tx.set(firestore.collection(Colecciones.KARDEX).document(salida.getId()), salida);
            tx.set(firestore.collection(Colecciones.KARDEX).document(entrada.getId()), entrada);
            for (TipoMovimientoVehiculo type : List.of(TipoMovimientoVehiculo.TRANSFERENCIA_SALIDA,TipoMovimientoVehiculo.TRANSFERENCIA_ENTRADA)) {
                String side=type==TipoMovimientoVehiculo.TRANSFERENCIA_SALIDA?"salida":"entrada";
                MovimientoInventarioVehiculo move=crearMovimiento(operationId, type==TipoMovimientoVehiculo.TRANSFERENCIA_SALIDA?old.getVehiculoId():targetVehicleId,
                        type==TipoMovimientoVehiculo.TRANSFERENCIA_SALIDA?old.getRepartidorId():targetDriverId,productId,amount,reason,uid,type);
                move.setId(UUID.nameUUIDFromBytes((operationId+"|"+side+"|"+productId).getBytes(StandardCharsets.UTF_8)).toString());
                move.setVehiculoOrigenId(old.getVehiculoId());move.setVehiculoDestinoId(targetVehicleId);
                tx.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS).document(move.getId()),move);
            }
        }
    }

    private void cerrarReservaFallida(Transaction tx, String operationId, EntregaParcial old, Map<String,Integer> qty,
            Map<String,InventarioVehiculo> source, Map<String,DocumentSnapshot> plant, DocumentReference reserveRef,
            Date now, String uid, String reason, boolean loss) {
        for(String productId:qty.keySet()) {
            int amount=qty.get(productId);InventarioVehiculo stock=source.get(productId);
            int physicalBefore=stock.getStockFisico(), reservedBefore=stock.getReservado();
            stock.setReservado(stock.getReservado()-amount);stock.setCargado(stock.getCargado()-amount);stock.setActualizadoEn(now);
            tx.set(collection().document(stock.getId()),stock);
            Kardex salidaMoto=crearKardex("resolucion-moto-salida:"+operationId,productId,
                    loss?TipoMovimiento.SALIDA:TipoMovimiento.TRANSFERENCIA_SALIDA,amount,"MOTO",
                    old.getVehiculoId(),old.getVehiculoId(),old.getRepartidorId(),physicalBefore,reservedBefore,
                    stock.getStockFisico(),stock.getReservado(),reason,now);
            salidaMoto.setId("resolucion_"+operationId+"_"+productId);
            salidaMoto.setPedidoId(old.getPedidoId());salidaMoto.setEntregaId(old.getId());
            salidaMoto.setReferenciaTipo("RESOLUCION_ENTREGA");salidaMoto.setReferenciaId(operationId);
            salidaMoto.setResponsableId(uid);
            if(!loss){salidaMoto.setTransferenciaId(operationId);salidaMoto.setOrigenTipo("MOTO");
                salidaMoto.setOrigenId(old.getVehiculoId());salidaMoto.setDestinoTipo("ALMACEN_PRINCIPAL");
                salidaMoto.setDestinoId("ALMACEN_PRINCIPAL");}
            if(!loss){DocumentSnapshot pDoc=plant.get(productId);Inventario p=pDoc.toObject(Inventario.class);int before=p.getStockActual();int after=Math.addExact(before,amount);
                tx.update(pDoc.getReference(),"stockActual",after,"actualizadoEn",now);
                Kardex entradaPlanta=crearKardex("resolucion-planta-entrada:"+operationId,productId,
                        TipoMovimiento.TRANSFERENCIA_ENTRADA,amount,"ALMACEN_PRINCIPAL","ALMACEN_PRINCIPAL",
                        null,null,before,0,after,0,reason,now);
                completarTransferencia(entradaPlanta,operationId,"MOTO",old.getVehiculoId(),
                        "ALMACEN_PRINCIPAL","ALMACEN_PRINCIPAL",uid);
                entradaPlanta.setPedidoId(old.getPedidoId());entradaPlanta.setEntregaId(old.getId());
                tx.set(firestore.collection(Colecciones.KARDEX).document(entradaPlanta.getId()),entradaPlanta);
            }
            tx.set(firestore.collection(Colecciones.KARDEX).document(salidaMoto.getId()),salidaMoto);
            MovimientoInventarioVehiculo move=crearMovimiento(operationId,old.getVehiculoId(),old.getRepartidorId(),productId,amount,reason,uid,
                    loss?TipoMovimientoVehiculo.AJUSTE:TipoMovimientoVehiculo.DEVOLUCION);
            move.setId(UUID.nameUUIDFromBytes((operationId+"|"+productId).getBytes(StandardCharsets.UTF_8)).toString());
            move.setVehiculoOrigenId(old.getVehiculoId());tx.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS).document(move.getId()),move);
        }
        tx.update(reserveRef,"estado",loss?"PERDIDA":"DEVUELTA","actualizadoEn",now);
    }

    private record CancelacionParcial(EntregaParcial entrega, DocumentReference entregaRef,
            DocumentReference reservaRef, List<LineaEntregaParcial> pendientes,
            Map<String, InventarioVehiculo> stocks,
            DocumentReference driverRef, DocumentSnapshot driverDoc,
            DocumentReference vehicleRef, DocumentSnapshot vehicleDoc) { }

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
            java.util.List<Kardex> saldosIniciales = new java.util.ArrayList<>();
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
                Kardex inicialPlanta = saldoInicialSiFalta(transaction, "ALMACEN_PRINCIPAL", "ALMACEN_PRINCIPAL",
                        null, null, productoId, anteriorPlanta, 0, new Date());
                if (inicialPlanta != null) saldosIniciales.add(inicialPlanta);
                Kardex inicialMoto = saldoInicialSiFalta(transaction, "MOTO", vehiculoId, vehiculoId, repartidorId,
                        productoId, stock.getStockFisico() - cantidad, stock.getReservado(), new Date());
                if (inicialMoto != null) saldosIniciales.add(inicialMoto);
                movimientos.add(new MovimientoCarga(planta.getReference(), stockRef, inventarioPlanta,
                        stock, productoId, cantidad, anteriorPlanta));
            }
            validarCapacidadCargaConTransferencia(transaction, vehiculoId, vehiculo.toObject(Vehiculo.class), cantidades);
            for (Kardex inicial : saldosIniciales) transaction.set(firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (MovimientoCarga movimiento : movimientos) {
                int nuevoPlanta = movimiento.inventarioPlanta().getStockActual() - movimiento.cantidad();
                Date ahora = new Date();
                transaction.update(movimiento.plantaRef(), "stockActual", nuevoPlanta, "actualizadoEn", ahora);
                transaction.set(movimiento.stockRef(), movimiento.stock());
                String detalle = motivo == null ? "CARGA A VEHICULO" : motivo;
                Kardex salida = crearKardex("transferencia-salida:" + operacionId, movimiento.productoId(),
                        TipoMovimiento.TRANSFERENCIA_SALIDA, movimiento.cantidad(), "ALMACEN_PRINCIPAL",
                        "ALMACEN_PRINCIPAL", null, null, movimiento.anterior(), 0, nuevoPlanta, 0, detalle, ahora);
                completarTransferencia(salida, operacionId, "ALMACEN_PRINCIPAL", "ALMACEN_PRINCIPAL", "MOTO", vehiculoId, usuarioResponsableId);
                Kardex entrada = crearKardex("transferencia-entrada:" + operacionId, movimiento.productoId(),
                        TipoMovimiento.TRANSFERENCIA_ENTRADA, movimiento.cantidad(), "MOTO", vehiculoId,
                        vehiculoId, repartidorId, movimiento.stock().getStockFisico() - movimiento.cantidad(),
                        movimiento.stock().getReservado(), movimiento.stock().getStockFisico(),
                        movimiento.stock().getReservado(), detalle, ahora);
                completarTransferencia(entrada, operacionId, "ALMACEN_PRINCIPAL", "ALMACEN_PRINCIPAL", "MOTO", vehiculoId, usuarioResponsableId);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(salida.getId()), salida);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(entrada.getId()), entrada);
                MovimientoInventarioVehiculo registro = crearMovimiento(operacionId, vehiculoId, repartidorId,
                        movimiento.productoId(), movimiento.cantidad(), motivo, usuarioResponsableId,
                        TipoMovimientoVehiculo.CARGA_PLANTA);
                registro.setVehiculoOrigenId("ALMACEN_PRINCIPAL"); registro.setVehiculoDestinoId(vehiculoId);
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
            java.util.List<Kardex> saldosIniciales = new java.util.ArrayList<>();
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
                Kardex inicialMoto = saldoInicialSiFalta(transaction, "MOTO", vehiculoId, vehiculoId, repartidorId,
                        productoId, stock.getStockFisico(), stock.getReservado(), new Date());
                if (inicialMoto != null) saldosIniciales.add(inicialMoto);
                Kardex inicialPlanta = saldoInicialSiFalta(transaction, "ALMACEN_PRINCIPAL", "ALMACEN_PRINCIPAL",
                        null, null, productoId, planta.getStockActual(), 0, new Date());
                if (inicialPlanta != null) saldosIniciales.add(inicialPlanta);
                cambios.add(new MovimientoDevolucion(stockSnapshot.getReference(), plantaDoc.getReference(), stock, planta,
                        productoId, cantidad, planta.getStockActual()));
            }
            for (Kardex inicial : saldosIniciales) transaction.set(firestore.collection(Colecciones.KARDEX).document(inicial.getId()), inicial);
            for (MovimientoDevolucion cambio : cambios) {
                int fisicoMotoAntes = cambio.stock().getStockFisico();
                int reservadoMotoAntes = cambio.stock().getReservado();
                int fisicoPlantaAntes = cambio.stockPlanta().getStockActual();
                cambio.stock().setCargado(cambio.stock().getCargado() - cambio.cantidad());
                cambio.stock().setActualizadoEn(new Date());
                transaction.set(cambio.stockRef(), cambio.stock());
                int nuevo = cambio.stockPlanta().getStockActual() + cambio.cantidad();
                transaction.update(cambio.plantaRef(), "stockActual", nuevo, "actualizadoEn", new Date());
                Date ahora = new Date(); String detalle = motivo == null ? "DEVOLUCION VEHICULO" : motivo;
                Kardex salida = crearKardex("transferencia-salida:" + operacionId, cambio.productoId(),
                        TipoMovimiento.TRANSFERENCIA_SALIDA, cambio.cantidad(), "MOTO", vehiculoId, vehiculoId,
                        repartidorId, fisicoMotoAntes, reservadoMotoAntes, cambio.stock().getStockFisico(),
                        reservadoMotoAntes, detalle, ahora);
                completarTransferencia(salida, operacionId, "MOTO", vehiculoId, "ALMACEN_PRINCIPAL", "ALMACEN_PRINCIPAL", usuarioResponsableId);
                Kardex entrada = crearKardex("transferencia-entrada:" + operacionId, cambio.productoId(),
                        TipoMovimiento.TRANSFERENCIA_ENTRADA, cambio.cantidad(), "ALMACEN_PRINCIPAL",
                        "ALMACEN_PRINCIPAL", null, null, fisicoPlantaAntes, 0, nuevo, 0, detalle, ahora);
                completarTransferencia(entrada, operacionId, "MOTO", vehiculoId, "ALMACEN_PRINCIPAL", "ALMACEN_PRINCIPAL", usuarioResponsableId);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(salida.getId()), salida);
                transaction.set(firestore.collection(Colecciones.KARDEX).document(entrada.getId()), entrada);
                MovimientoInventarioVehiculo registro = crearMovimiento(operacionId, vehiculoId, repartidorId,
                        cambio.productoId(), cambio.cantidad(), motivo, usuarioResponsableId,
                        TipoMovimientoVehiculo.DEVOLUCION);
                registro.setVehiculoOrigenId(vehiculoId);
                registro.setVehiculoDestinoId("ALMACEN_PRINCIPAL");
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

    private Kardex saldoInicialSiFalta(Transaction transaction, String ubicacionTipo, String ubicacionId,
            String vehiculoId, String repartidorId, String productoId, int fisico, int reservado, Date ahora)
            throws Exception {
        String id = kardexId("saldo-inicial", ubicacionTipo + "|" + ubicacionId, productoId);
        DocumentReference ref = firestore.collection(Colecciones.KARDEX).document(id);
        if (transaction.get(ref).get().exists()) return null;
        Kardex inicial = crearKardex("saldo-inicial", productoId, TipoMovimiento.SALDO_INICIAL, 0,
                ubicacionTipo, ubicacionId, vehiculoId, repartidorId, fisico, reservado,
                fisico, reservado, "Saldo inicial verificado al iniciar el kardex", ahora);
        inicial.setId(id);
        inicial.setReferenciaTipo("SALDO_INICIAL");
        inicial.setReferenciaId(ubicacionTipo + ":" + ubicacionId + ":" + productoId);
        return inicial;
    }

    private Kardex crearKardex(String operacionId, String productoId, TipoMovimiento tipo, int cantidad,
            String ubicacionTipo, String ubicacionId, String vehiculoId, String repartidorId,
            int fisicoAnterior, int reservadoAnterior, int fisicoNuevo, int reservadoNuevo,
            String motivo, Date ahora) {
        Kardex item = new Kardex();
        item.setId(kardexId(operacionId, ubicacionTipo + "|" + ubicacionId, productoId));
        item.setProductoId(productoId); item.setTipoMovimiento(tipo); item.setCantidad(cantidad);
        item.setUbicacionTipo(ubicacionTipo); item.setUbicacionId(ubicacionId);
        item.setVehiculoId(vehiculoId); item.setRepartidorId(repartidorId);
        item.setStockAnterior(fisicoAnterior); item.setStockNuevo(fisicoNuevo);
        item.setStockFisicoAnterior(fisicoAnterior); item.setStockFisicoNuevo(fisicoNuevo);
        item.setReservadoAnterior(reservadoAnterior); item.setReservadoNuevo(reservadoNuevo);
        item.setDisponibleAnterior(fisicoAnterior - reservadoAnterior);
        item.setDisponibleNuevo(fisicoNuevo - reservadoNuevo);
        item.setMotivo(motivo); item.setCreadoEn(ahora); item.setOperacionId(operacionId);
        return item;
    }

    private void completarTransferencia(Kardex item, String transferenciaId, String origenTipo,
            String origenId, String destinoTipo, String destinoId, String responsableId) {
        item.setTransferenciaId(transferenciaId); item.setReferenciaTipo("TRANSFERENCIA");
        item.setReferenciaId(transferenciaId); item.setOperacionId(transferenciaId);
        item.setOrigenTipo(origenTipo); item.setOrigenId(origenId);
        item.setDestinoTipo(destinoTipo); item.setDestinoId(destinoId);
        item.setResponsableId(responsableId);
    }

    private String kardexId(String operacionId, String ubicacion, String productoId) {
        return UUID.nameUUIDFromBytes((operacionId + "|" + ubicacion + "|" + productoId)
                .getBytes(StandardCharsets.UTF_8)).toString();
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

    /** Checks all physical stock still carried by a vehicle; unknown weights are never treated as zero. */
    private void validarCapacidadCarga(Transaction transaction, String vehiculoId, Vehiculo vehiculo) throws Exception {
        if (vehiculo == null) throw new AsignacionPendienteException("VEHICULO_NO_DISPONIBLE", "No se pudo leer el vehículo.");
        Double capacidad = vehiculo.getCapacidadMaximaKg();
        if (capacidad == null) return; // Legacy vehicle: capacity remains unconfigured until the admin sets it.
        if (!Double.isFinite(capacidad) || capacidad <= 0) {
            throw new AsignacionPendienteException("CAPACIDAD_VEHICULO_INVALIDA", "Configure una capacidad máxima válida en kg.");
        }
        QuerySnapshot carga = transaction.get(collection().whereEqualTo("vehiculoId", vehiculoId)).get();
        double pesoTotalKg = 0d;
        for (DocumentSnapshot stockDoc : carga.getDocuments()) {
            InventarioVehiculo stock = stockDoc.toObject(InventarioVehiculo.class);
            if (stock == null) throw new AsignacionPendienteException("CARGA_VEHICULO_INCONSISTENTE", "No se pudo validar el inventario físico de la moto.");
            int fisico = stock.getStockFisico();
            if (fisico < 0) throw new AsignacionPendienteException("CARGA_VEHICULO_INCONSISTENTE", "El inventario físico tiene cantidades inconsistentes.");
            if (fisico == 0) continue;
            if (stock.getProductoId() == null || stock.getProductoId().isBlank()) {
                throw new AsignacionPendienteException("PESO_PRODUCTO_DESCONOCIDO", "Hay carga a bordo sin producto identificable; no se puede validar el peso.");
            }
            DocumentSnapshot productoDoc = transaction.get(firestore.collection(Colecciones.PRODUCTOS)
                    .document(stock.getProductoId())).get();
            Producto producto = productoDoc.exists() ? productoDoc.toObject(Producto.class) : null;
            java.math.BigDecimal peso = producto == null ? null : producto.getPesoUnitarioKg();
            if (peso == null || peso.signum() <= 0) {
                throw new AsignacionPendienteException("PESO_PRODUCTO_DESCONOCIDO",
                        "Configure el peso unitario real en kg del producto " + stock.getProductoId() + " antes de asignar carga a esta moto.");
            }
            pesoTotalKg += peso.doubleValue() * fisico;
            if (!Double.isFinite(pesoTotalKg)) throw new AsignacionPendienteException("CARGA_VEHICULO_INCONSISTENTE", "No se pudo calcular el peso total de la carga.");
        }
        if (pesoTotalKg > capacidad + 1e-6) {
            throw new AsignacionPendienteException("CAPACIDAD_VEHICULO_EXCEDIDA",
                    String.format(java.util.Locale.ROOT, "La carga física total es %.3f kg y supera la capacidad de %.3f kg.", pesoTotalKg, capacidad));
        }
    }

    private void validarCapacidadCargaConTransferencia(Transaction transaction, String vehiculoId, Vehiculo vehiculo,
            Map<String,Integer> transferencias) throws Exception {
        if (vehiculo == null || vehiculo.getCapacidadMaximaKg() == null) return;
        if (!Double.isFinite(vehiculo.getCapacidadMaximaKg()) || vehiculo.getCapacidadMaximaKg() <= 0)
            throw new IllegalStateException("Configure una capacidad válida en kg para la moto destino.");
        QuerySnapshot stockDocs = transaction.get(collection().whereEqualTo("vehiculoId",vehiculoId)).get();
        Map<String,Integer> cantidades = new LinkedHashMap<>();
        for(DocumentSnapshot doc:stockDocs.getDocuments()){
            InventarioVehiculo stock=doc.toObject(InventarioVehiculo.class);
            if(stock!=null&&stock.getProductoId()!=null) cantidades.put(stock.getProductoId(),stock.getStockFisico());
        }
        transferencias.forEach((id,n)->cantidades.merge(id,n,Integer::sum));
        double total=0;
        for(var entry:cantidades.entrySet()){
            if(entry.getValue()<=0)continue;
            DocumentSnapshot productDoc=transaction.get(firestore.collection(Colecciones.PRODUCTOS).document(entry.getKey())).get();
            Producto product=productDoc.exists()?productDoc.toObject(Producto.class):null;
            if(product==null||product.getPesoUnitarioKg()==null||product.getPesoUnitarioKg().signum()<=0)
                throw new IllegalStateException("Configure el peso real en kg del producto "+entry.getKey()+" antes de transferirlo.");
            total+=product.getPesoUnitarioKg().doubleValue()*entry.getValue();
        }
        if(total>vehiculo.getCapacidadMaximaKg()+1e-6)
            throw new IllegalStateException("La carga transferida supera la capacidad de la moto destino.");
    }
}
