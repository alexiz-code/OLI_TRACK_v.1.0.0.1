package com.example.backend.repository;

import com.example.backend.dto.PedidoDTO;
import com.example.backend.model.*;
import com.example.backend.util.Colecciones;
import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreOptions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfSystemProperty(named = "firestore.emulator.host", matches = ".+")
class EntregaParcialResolucionEmulatorTest {
    private Firestore firestore;
    private InventarioVehiculoRepository repository;
    private final String suffix = UUID.randomUUID().toString().replace("-", "");

    @BeforeAll
    void conectarEmulador() {
        firestore = FirestoreOptions.newBuilder().setProjectId("demo-olitrack-integration")
                .setEmulatorHost(System.getProperty("firestore.emulator.host"))
                .setCredentials(GoogleCredentials.create(new AccessToken("emulator", new Date(Long.MAX_VALUE))))
                .build().getService();
        repository = new InventarioVehiculoRepository(firestore);
    }

    @AfterAll
    void cerrar() throws Exception { if (firestore != null) firestore.close(); }

    @Test
    void reasignacionReservaStockPropioDestinoYCustodiaReservaOrigen() throws Exception {
        Fixture f = fixture("transfer");
        cargarStockDestino(f, 2);
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-transfer-" + suffix, AccionResolucionEntrega.REASIGNAR_OTRA_MOTO,
                "Transferencia física verificada", true, f.targetDriver());

        EntregaParcial creada = repository.resolverEntregaFallida(f.order(), f.delivery(), "supervisor-uid", request).block();
        assertNotNull(creada);
        assertEquals(f.targetVehicle(), creada.getVehiculoId());
        assertEquals(EstadoEntregaParcial.ASIGNADA, creada.getEstado());
        assertEquals(EstadoEntregaParcial.PENDIENTE_RESOLUCION, firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                .document(f.delivery()).get().get().toObject(EntregaParcial.class).getEstado());
        var reservaAnterior = firestore.collection(Colecciones.RESERVAS_STOCK).document(f.reservation()).get().get();
        assertEquals("PENDIENTE_DISPOSICION", reservaAnterior.getString("estado"));
        String reservaNuevaId = creada.getReservaId();
        assertNotEquals(f.reservation(), reservaNuevaId);
        var reservaNueva = firestore.collection(Colecciones.RESERVAS_STOCK).document(reservaNuevaId).get().get();
        assertEquals(creada.getId(), reservaNueva.getString("entregaId"));
        assertEquals(f.targetVehicle(), reservaNueva.getString("vehiculoId"));
        assertEquals(f.reservation(), reservaNueva.getString("reservaAnteriorId"));
        assertEquals("RESERVADA", reservaNueva.getString("estado"));
        assertEquals(reservaNuevaId, reservaAnterior.getString("reasignadaAReservaId"));
        assertEquals(2, stock(f.sourceVehicle(), f.product()).getReservado());
        assertEquals(2, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals(2, stock(f.targetVehicle(), f.product()).getReservado());
        assertEquals(2, stock(f.targetVehicle(), f.product()).getStockFisico());
        assertEquals(0, firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                .whereEqualTo("operacionId", request.getIdempotencyKey()).get().get().size());
        assertEquals(1, firestore.collection(Colecciones.RESERVAS_STOCK).whereEqualTo("estado", "RESERVADA")
                .whereEqualTo("pedidoId", f.order()).get().get().size());

        EntregaParcial repetida = repository.resolverEntregaFallida(f.order(), f.delivery(), "supervisor-uid", request).block();
        assertEquals(creada.getId(), repetida.getId());
        assertEquals(0, firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                .whereEqualTo("operacionId", request.getIdempotencyKey()).get().get().size());
        PedidoDTO.ResolverEntregaRequest duplicateRetry = new PedidoDTO.ResolverEntregaRequest(
                "retry-after-reassign-" + suffix, AccionResolucionEntrega.REINTENTAR_MISMA_MOTO,
                "No debe duplicar una entrega ya reasignada", true, null);
        assertThrows(RuntimeException.class, () -> repository.resolverEntregaFallida(
                f.order(), f.delivery(), "supervisor-uid", duplicateRetry).block());
        PedidoDTO.ResolverEntregaRequest dispose = new PedidoDTO.ResolverEntregaRequest(
                "dispose-after-reassign-" + suffix, AccionResolucionEntrega.DEVOLVER_A_PLANTA,
                "Devolución física de mercancía retenida en origen", true, null);
        firestore.collection(Colecciones.INVENTARIOS).document("plant-after-reassign-" + suffix).set(Map.of(
                "productoId", f.product(), "stockActual", 0, "stockMinimo", 0, "stockMaximo", 100)).get();
        repository.resolverEntregaFallida(f.order(), f.delivery(), "admin-uid", dispose).block();
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getReservado());
        assertEquals(2, stock(f.targetVehicle(), f.product()).getReservado());
        assertEquals("DEVUELTA", firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(f.reservation()).get().get().getString("estado"));
    }

    @Test
    void reasignacionNoInventaStockDestinoNiLiberaReservaOrigen() throws Exception {
        Fixture f = fixture("target-short");
        cargarStockDestino(f, 1);
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-short-" + suffix, AccionResolucionEntrega.REASIGNAR_OTRA_MOTO,
                "Insuficiente", true, f.targetDriver());
        assertThrows(RuntimeException.class, () -> repository.resolverEntregaFallida(
                f.order(), f.delivery(), "supervisor-uid", request).block());
        assertEquals(1, stock(f.targetVehicle(), f.product()).getStockFisico());
        assertEquals(0, stock(f.targetVehicle(), f.product()).getReservado());
        assertEquals(2, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals("RESERVADA", firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(f.reservation()).get().get().getString("estado"));
    }

    @Test
    void trasladoFisicoConfirmadoActualizaAmbasMotosYRegistraSoloMovimientosVehiculares() throws Exception {
        Fixture f = fixture("physical-transfer");
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-physical-" + suffix, AccionResolucionEntrega.REASIGNAR_OTRA_MOTO,
                "Traslado físico de dos unidades comprobado", true, true, f.targetDriver());

        EntregaParcial result = repository.resolverEntregaFallida(f.order(), f.delivery(), "supervisor-uid", request).block();

        assertNotNull(result);
        assertEquals(EstadoEntregaParcial.RESUELTA, firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                .document(f.delivery()).get().get().toObject(EntregaParcial.class).getEstado());
        assertEquals("TRANSFERIDA", firestore.collection(Colecciones.RESERVAS_STOCK).document(f.reservation())
                .get().get().getString("estado"));
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getReservado());
        assertEquals(2, stock(f.targetVehicle(), f.product()).getStockFisico());
        assertEquals(2, stock(f.targetVehicle(), f.product()).getReservado());
        assertEquals(2, firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                .whereEqualTo("operacionId", request.getIdempotencyKey()).get().get().size());
        var kardexTransfer = firestore.collection(Colecciones.KARDEX).whereEqualTo("productoId", f.product()).get().get().getDocuments();
        assertEquals(1, kardexTransfer.stream().filter(doc -> "TRANSFERENCIA_SALIDA".equals(doc.getString("tipoMovimiento"))).count());
        assertEquals(1, kardexTransfer.stream().filter(doc -> "TRANSFERENCIA_ENTRADA".equals(doc.getString("tipoMovimiento"))).count());
    }

    @Test
    void dosReasignacionesConcurrentesNoDuplicanReservasNiTransferencias() throws Exception {
        Fixture f = fixture("race-transfer");
        cargarStockDestino(f, 2);
        PedidoDTO.ResolverEntregaRequest firstRequest = new PedidoDTO.ResolverEntregaRequest(
                "resolve-race-a-" + suffix, AccionResolucionEntrega.REASIGNAR_OTRA_MOTO,
                "ReasignaciÃ³n concurrente A", true, f.targetDriver());
        PedidoDTO.ResolverEntregaRequest secondRequest = new PedidoDTO.ResolverEntregaRequest(
                "resolve-race-b-" + suffix, AccionResolucionEntrega.REASIGNAR_OTRA_MOTO,
                "ReasignaciÃ³n concurrente B", true, f.targetDriver());
        CompletableFuture<Boolean> a = CompletableFuture.supplyAsync(() -> resolve(f, firstRequest));
        CompletableFuture<Boolean> b = CompletableFuture.supplyAsync(() -> resolve(f, secondRequest));

        assertEquals(1, (a.get() ? 1 : 0) + (b.get() ? 1 : 0));
        assertEquals(2, stock(f.sourceVehicle(), f.product()).getReservado());
        assertEquals(2, stock(f.targetVehicle(), f.product()).getReservado());
        assertEquals(1, firestore.collection(Colecciones.RESERVAS_STOCK).whereEqualTo("pedidoId", f.order())
                .whereEqualTo("estado", "RESERVADA").get().get().size());
        assertEquals(0, firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                .whereEqualTo("vehiculoOrigenId", f.sourceVehicle()).get().get().size());
    }

    @Test
    void reintentoDesdeNuevoClienteFirestoreConservaEstadoTrasReinicio() throws Exception {
        Fixture f = fixture("restart");
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-restart-" + suffix, AccionResolucionEntrega.REINTENTAR_MISMA_MOTO,
                "Reintento recuperado tras reinicio", true, null);
        EntregaParcial first = repository.resolverEntregaFallida(f.order(), f.delivery(), "supervisor-uid", request).block();
        Firestore restartedClient = FirestoreOptions.newBuilder().setProjectId("demo-olitrack-integration")
                .setEmulatorHost(System.getProperty("firestore.emulator.host"))
                .setCredentials(GoogleCredentials.create(new AccessToken("emulator", new Date(Long.MAX_VALUE))))
                .build().getService();
        try {
            InventarioVehiculoRepository restartedRepository = new InventarioVehiculoRepository(restartedClient);
            EntregaParcial retried = restartedRepository.resolverEntregaFallida(f.order(), f.delivery(), "supervisor-uid", request).block();
            assertEquals(first.getId(), retried.getId());
            assertEquals("RESERVADA", restartedClient.collection(Colecciones.RESERVAS_STOCK).document(f.reservation())
                    .get().get().getString("estado"));
            assertEquals(2, restartedClient.collection(Colecciones.ENTREGAS_PARCIALES)
                    .whereEqualTo("pedidoId", f.order()).get().get().size());
        } finally {
            restartedClient.close();
        }
    }

    private boolean resolve(Fixture fixture, PedidoDTO.ResolverEntregaRequest request) {
        try {
            repository.resolverEntregaFallida(fixture.order(), fixture.delivery(), "supervisor-uid", request).block();
            return true;
        } catch (RuntimeException expectedRaceOrConflict) {
            return false;
        }
    }

    @Test
    void devolucionFisicaActualizaPlantaYNoCompletaElPedido() throws Exception {
        Fixture f = fixture("return");
        firestore.collection(Colecciones.INVENTARIOS).document("plant-" + suffix).set(Map.of(
                "productoId", f.product(), "stockActual", 10, "stockMinimo", 0, "stockMaximo", 100)).get();
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-return-" + suffix, AccionResolucionEntrega.DEVOLVER_A_PLANTA,
                "Devolución recibida y contada en planta", true, null);

        EntregaParcial result = repository.resolverEntregaFallida(f.order(), f.delivery(), "admin-uid", request).block();

        assertEquals(EstadoEntregaParcial.RESUELTA, result.getEstado());
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getReservado());
        assertEquals("DEVUELTA", firestore.collection(Colecciones.RESERVAS_STOCK).document(f.reservation())
                .get().get().getString("estado"));
        assertEquals(12, firestore.collection(Colecciones.INVENTARIOS).document("plant-" + suffix)
                .get().get().getLong("stockActual"));
        assertTrue(firestore.collection(Colecciones.KARDEX).document("resolucion_"
                + request.getIdempotencyKey() + "_" + f.product()).get().get().exists());
        assertNotEquals("ENTREGADO", firestore.collection(Colecciones.PEDIDOS).document(f.order())
                .get().get().getString("estado"));
        Object cantidades = firestore.collection(Colecciones.RESOLUCIONES_ENTREGAS)
                .document(request.getIdempotencyKey()).get().get().get("cantidades");
        assertTrue(cantidades instanceof Map<?, ?>);
        assertEquals(2, ((Number) ((Map<?, ?>) cantidades).get(f.product())).intValue());
    }

    @Test
    void disposicionFisicaPendientePuedeCerrarseDespuesDeEntregarElPedidoSinReabrirlo() throws Exception {
        Fixture f = fixture("terminal-disposition");
        firestore.collection(Colecciones.INVENTARIOS).document("plant-terminal-" + suffix).set(Map.of(
                "productoId", f.product(), "stockActual", 10, "stockMinimo", 0, "stockMaximo", 100)).get();
        Pedido pedido = firestore.collection(Colecciones.PEDIDOS).document(f.order()).get().get().toObject(Pedido.class);
        pedido.setEstado(EstadoPedido.ENTREGADO);
        pedido.setProgresoProductos(List.of(new ProgresoProductoPedido(f.product(), 2, 2, 2, 0)));
        firestore.collection(Colecciones.PEDIDOS).document(f.order()).set(pedido).get();
        firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(f.delivery()).update("estado", "PENDIENTE_RESOLUCION").get();
        firestore.collection(Colecciones.RESERVAS_STOCK).document(f.reservation()).update("estado", "PENDIENTE_DISPOSICION").get();
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-terminal-return-" + suffix, AccionResolucionEntrega.DEVOLVER_A_PLANTA,
                "Devolución física confirmada después de completar el pedido", true, null);

        repository.resolverEntregaFallida(f.order(), f.delivery(), "admin-uid", request).block();

        Pedido saved = firestore.collection(Colecciones.PEDIDOS).document(f.order()).get().get().toObject(Pedido.class);
        assertEquals(EstadoPedido.ENTREGADO, saved.getEstado());
        assertEquals(2, saved.getProgresoProductos().get(0).getCantidadEntregada());
        assertEquals(0, saved.getProgresoProductos().get(0).getCantidadPendiente());
        assertEquals(EstadoEntregaParcial.RESUELTA, firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                .document(f.delivery()).get().get().toObject(EntregaParcial.class).getEstado());
        assertEquals("DEVUELTA", firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(f.reservation()).get().get().getString("estado"));
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals(12, firestore.collection(Colecciones.INVENTARIOS).document("plant-terminal-" + suffix)
                .get().get().getLong("stockActual"));
    }

    @Test
    void perdidaFisicaSeRegistraUnaVezYNoDevuelveStockAPlanta() throws Exception {
        Fixture f = fixture("loss");
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-loss-" + suffix, AccionResolucionEntrega.REGISTRAR_PERDIDA_O_DANO,
                "Producto dañado, verificado por supervisor", true, null);

        repository.resolverEntregaFallida(f.order(), f.delivery(), "admin-uid", request).block();
        repository.resolverEntregaFallida(f.order(), f.delivery(), "admin-uid", request).block();

        assertEquals(0, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals("PERDIDA", firestore.collection(Colecciones.RESERVAS_STOCK).document(f.reservation())
                .get().get().getString("estado"));
        assertTrue(firestore.collection(Colecciones.KARDEX).document("resolucion_"
                + request.getIdempotencyKey() + "_" + f.product()).get().get().exists());
    }

    @Test
    void reintentoEnMismaMotoConservaReservaYRegistraUnaNuevaEntrega() throws Exception {
        Fixture f = fixture("retry");
        PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                "resolve-retry-" + suffix, AccionResolucionEntrega.REINTENTAR_MISMA_MOTO,
                "Mercancía verificada bajo custodia de la misma moto", true, null);
        EntregaParcial result = repository.resolverEntregaFallida(f.order(),f.delivery(),"supervisor-uid",request).block();
        assertNotNull(result);
        assertNotEquals(f.delivery(),result.getId());
        assertEquals(f.sourceVehicle(),result.getVehiculoId());
        assertEquals(2,stock(f.sourceVehicle(),f.product()).getReservado());
        assertEquals(result.getId(),firestore.collection(Colecciones.RESERVAS_STOCK).document(f.reservation()).get().get().getString("entregaId"));
        assertEquals(2,firestore.collection(Colecciones.ENTREGAS_PARCIALES).whereEqualTo("pedidoId",f.order()).get().get().size());
    }

    @Test
    void cancelarPedidoConEntregasParcialesLiberaTodasLasNoEntregadas() throws Exception {
        Fixture f = fixture("cancel-multiple");
        String delivery = "assigned-sibling-" + suffix;
        String reservation = "assigned-reservation-" + suffix;
        InventarioVehiculo targetStock = new InventarioVehiculo();
        targetStock.setId(f.targetVehicle() + "_" + f.product()); targetStock.setVehiculoId(f.targetVehicle());
        targetStock.setRepartidorId(f.targetDriver()); targetStock.setProductoId(f.product());
        targetStock.setCargado(1); targetStock.setReservado(1);
        firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(targetStock.getId()).set(targetStock).get();
        EntregaParcial sibling = new EntregaParcial(); sibling.setId(delivery); sibling.setPedidoId(f.order());
        sibling.setRepartidorId(f.targetDriver()); sibling.setVehiculoId(f.targetVehicle());
        sibling.setReservaId(reservation); sibling.setEstado(EstadoEntregaParcial.ASIGNADA);
        sibling.setProductos(List.of(new LineaEntregaParcial(f.product(), 1, 0)));
        firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(delivery).set(sibling).get();
        firestore.collection(Colecciones.RESERVAS_STOCK).document(reservation).set(Map.of(
                "pedidoId", f.order(), "entregaId", delivery, "vehiculoId", f.targetVehicle(),
                "repartidorId", f.targetDriver(), "estado", "RESERVADA", "cantidades", Map.of(f.product(), 1))).get();
        com.example.backend.model.Pedido order = firestore.collection(Colecciones.PEDIDOS).document(f.order())
                .get().get().toObject(com.example.backend.model.Pedido.class);
        order.setEstado(EstadoPedido.CANCELADO);

        repository.cancelarPlanMultiple(order).block();

        assertEquals("CANCELADO", firestore.collection(Colecciones.PEDIDOS).document(f.order()).get().get().getString("estado"));
        assertEquals("LIBERADA", firestore.collection(Colecciones.RESERVAS_STOCK).document(f.reservation())
                .get().get().getString("estado"));
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getReservado(),
                "la cancelación libera el saldo pendiente y conserva las unidades físicas aptas en la moto");
        assertEquals(2, stock(f.sourceVehicle(), f.product()).getStockFisico());
        assertEquals(EstadoEntregaParcial.CANCELADA, firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                .document(f.delivery()).get().get().toObject(EntregaParcial.class).getEstado());
        assertEquals("LIBERADA", firestore.collection(Colecciones.RESERVAS_STOCK).document(reservation)
                .get().get().getString("estado"));
        assertEquals(0, stock(f.targetVehicle(), f.product()).getReservado());
        assertEquals(EstadoEntregaParcial.CANCELADA, firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                .document(delivery).get().get().toObject(EntregaParcial.class).getEstado());
    }

    @Test
    void dosRepartidoresConfirmanEntregasDistintasEnParaleloSinSuperarPedido() throws Exception {
        String product = "confirm-race-product-" + suffix, orderId = "confirm-race-order-" + suffix;
        Date now = new Date();
        firestore.collection(Colecciones.PRODUCTOS).document(product)
                .set(Map.of("nombre", "Producto concurrencia", "pesoUnitarioKg", 1.0)).get();
        com.example.backend.model.Pedido order = new com.example.backend.model.Pedido();
        order.setId(orderId); order.setEstado(EstadoPedido.EN_CAMINO);
        order.setProgresoProductos(List.of(new ProgresoProductoPedido(product, 2, 2, 0, 2)));
        firestore.collection(Colecciones.PEDIDOS).document(orderId).set(order).get();
        String[] drivers = new String[2], vehicles = new String[2], deliveries = new String[2], reservations = new String[2], users = new String[2];
        for (int i = 0; i < 2; i++) {
            drivers[i] = "confirm-race-driver-" + i + "-" + suffix;
            users[i] = "confirm-race-user-" + i + "-" + suffix;
            vehicles[i] = "confirm-race-vehicle-" + i + "-" + suffix;
            deliveries[i] = "confirm-race-delivery-" + i + "-" + suffix;
            reservations[i] = "confirm-race-reservation-" + i + "-" + suffix;
            firestore.collection(Colecciones.USUARIOS).document(users[i]).set(Map.of("activo", true, "rol", "REPARTIDOR")).get();
            saveDriver(drivers[i], users[i], vehicles[i], now);
            firestore.collection(Colecciones.VEHICULOS).document(vehicles[i]).set(Map.of("activo", true,
                    "repartidorId", drivers[i], "estadoOperativo", "EN_REPARTO")).get();
            InventarioVehiculo stock = new InventarioVehiculo(); stock.setId(vehicles[i] + "_" + product);
            stock.setVehiculoId(vehicles[i]); stock.setRepartidorId(drivers[i]); stock.setProductoId(product);
            stock.setCargado(1); stock.setReservado(1);
            firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(stock.getId()).set(stock).get();
            EntregaParcial delivery = new EntregaParcial(); delivery.setId(deliveries[i]); delivery.setPedidoId(orderId);
            delivery.setRepartidorId(drivers[i]); delivery.setVehiculoId(vehicles[i]); delivery.setReservaId(reservations[i]);
            delivery.setEstado(EstadoEntregaParcial.EN_CAMINO);
            delivery.setProductos(List.of(new LineaEntregaParcial(product, 1, 0)));
            firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(deliveries[i]).set(delivery).get();
            firestore.collection(Colecciones.RESERVAS_STOCK).document(reservations[i]).set(Map.of(
                    "pedidoId", orderId, "entregaId", deliveries[i], "vehiculoId", vehicles[i],
                    "repartidorId", drivers[i], "estado", "RESERVADA", "cantidades", Map.of(product, 1))).get();
        }
        CompletableFuture<Boolean> a = CompletableFuture.supplyAsync(() -> confirmar(orderId, deliveries[0], users[0]));
        CompletableFuture<Boolean> b = CompletableFuture.supplyAsync(() -> confirmar(orderId, deliveries[1], users[1]));

        assertTrue(a.get());
        assertTrue(b.get());
        var saved = firestore.collection(Colecciones.PEDIDOS).document(orderId).get().get().toObject(com.example.backend.model.Pedido.class);
        assertEquals(2, saved.getProgresoProductos().get(0).getCantidadEntregada());
        assertEquals(0, saved.getProgresoProductos().get(0).getCantidadPendiente());
        assertEquals(EstadoPedido.ENTREGADO, saved.getEstado());
        for (int i = 0; i < 2; i++) {
            assertEquals(1, stock(vehicles[i], product).getEntregado());
            assertEquals(0, stock(vehicles[i], product).getReservado());
            assertEquals("ENTREGADA", firestore.collection(Colecciones.RESERVAS_STOCK).document(reservations[i])
                    .get().get().getString("estado"));
        }
        assertEquals(2, firestore.collection(Colecciones.KARDEX).whereEqualTo("productoId", product).get().get().getDocuments().stream()
                .filter(doc -> "SALIDA".equals(doc.getString("tipoMovimiento"))).count());
    }

    @Test
    void repartidorSoloOperaSuEntregaDesdeInicioHastaConfirmacion() throws Exception {
        Fixture f = fixture("driver-actions");
        String sourceUid = "source-user-driver-actions-" + suffix;
        var deliveryRef = firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(f.delivery());
        deliveryRef.update("estado", "ASIGNADA").get();
        firestore.collection(Colecciones.REPARTIDORES).document(f.sourceDriver())
                .update("entregaActivaId", f.delivery()).get();
        firestore.collection(Colecciones.PEDIDOS).document(f.order()).update("estado", "EN_PREPARACION").get();
        firestore.collection(Colecciones.VEHICULOS).document(f.sourceVehicle())
                .update("estadoOperativo", "DISPONIBLE").get();
        EntregaParcialRepository parcialRepository = new EntregaParcialRepository(firestore);

        assertThrows(RuntimeException.class, () -> parcialRepository.transicionar(f.order(), f.delivery(),
                "otro-repartidor", EstadoEntregaParcial.EN_CAMINO, null, false).block());
        EntregaParcial started = parcialRepository.transicionar(f.order(), f.delivery(), sourceUid,
                EstadoEntregaParcial.EN_CAMINO, null, false).block();
        assertEquals(EstadoEntregaParcial.EN_CAMINO, started.getEstado());
        assertThrows(RuntimeException.class, () -> parcialRepository.transicionar(f.order(), f.delivery(),
                "otro-repartidor", EstadoEntregaParcial.EN_CAMINO, null, true).block());
        EntregaParcial arrived = parcialRepository.transicionar(f.order(), f.delivery(), sourceUid,
                EstadoEntregaParcial.EN_CAMINO, null, true).block();
        assertNotNull(arrived.getLlegadaEn());
        assertThrows(RuntimeException.class, () -> repository.confirmarEntregaParcial(
                f.order(), f.delivery(), "otro-repartidor").block());
        repository.confirmarEntregaParcial(f.order(), f.delivery(), sourceUid).block();

        assertEquals(2, stock(f.sourceVehicle(), f.product()).getEntregado());
        assertEquals(0, stock(f.sourceVehicle(), f.product()).getReservado());
        assertEquals(EstadoPedido.ENTREGADO, firestore.collection(Colecciones.PEDIDOS).document(f.order())
                .get().get().toObject(com.example.backend.model.Pedido.class).getEstado());
    }

    private boolean confirmar(String orderId, String deliveryId, String uid) {
        try { repository.confirmarEntregaParcial(orderId, deliveryId, uid).block(); return true; }
        catch (RuntimeException failure) { return false; }
    }

    private Fixture fixture(String name) throws Exception {
        String product="product-"+name+"-"+suffix, order="order-"+name+"-"+suffix;
        String delivery="delivery-"+name+"-"+suffix, reservation="reservation-"+name+"-"+suffix;
        String sourceDriver="source-driver-"+name+"-"+suffix, targetDriver="target-driver-"+name+"-"+suffix;
        String sourceVehicle="source-vehicle-"+name+"-"+suffix, targetVehicle="target-vehicle-"+name+"-"+suffix;
        Date now=new Date();
        firestore.collection(Colecciones.PRODUCTOS).document(product).set(Map.of("nombre","Hielo","pesoUnitarioKg",1.0)).get();
        firestore.collection(Colecciones.USUARIOS).document("source-user-"+name+"-"+suffix).set(Map.of("activo",true,"rol","REPARTIDOR")).get();
        firestore.collection(Colecciones.USUARIOS).document("target-user-"+name+"-"+suffix).set(Map.of("activo",true,"rol","REPARTIDOR")).get();
        saveDriver(sourceDriver,"source-user-"+name+"-"+suffix,sourceVehicle,now);
        saveDriver(targetDriver,"target-user-"+name+"-"+suffix,targetVehicle,now);
        saveVehicle(sourceVehicle,sourceDriver); saveVehicle(targetVehicle,targetDriver);
        InventarioVehiculo source=new InventarioVehiculo();source.setId(sourceVehicle+"_"+product);source.setVehiculoId(sourceVehicle);
        source.setRepartidorId(sourceDriver);source.setProductoId(product);source.setCargado(2);source.setReservado(2);
        firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(source.getId()).set(source).get();
        Pedido pedido=new Pedido();pedido.setId(order);pedido.setEstado(EstadoPedido.ENTREGA_FALLIDA);
        pedido.setProgresoProductos(List.of(new ProgresoProductoPedido(product,2,2,0,2)));
        firestore.collection(Colecciones.PEDIDOS).document(order).set(pedido).get();
        EntregaParcial parcial=new EntregaParcial();parcial.setId(delivery);parcial.setPedidoId(order);parcial.setRepartidorId(sourceDriver);
        parcial.setVehiculoId(sourceVehicle);parcial.setReservaId(reservation);parcial.setEstado(EstadoEntregaParcial.FALLIDA);
        parcial.setProductos(List.of(new LineaEntregaParcial(product,2,0)));
        firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(delivery).set(parcial).get();
        firestore.collection(Colecciones.RESERVAS_STOCK).document(reservation).set(Map.of("pedidoId",order,"entregaId",delivery,
                "vehiculoId",sourceVehicle,"repartidorId",sourceDriver,"estado","RESERVADA","cantidades",Map.of(product,2))).get();
        return new Fixture(order,delivery,reservation,product,sourceDriver,targetDriver,sourceVehicle,targetVehicle);
    }

    private void saveDriver(String id,String user,String vehicle,Date now) throws Exception {
        firestore.collection(Colecciones.REPARTIDORES).document(id).set(Map.of("usuarioId",user,"vehiculoId",vehicle,
                "activo",true,"estado","DISPONIBLE","ubicacionActual",Map.of("latitud",-13.1,"longitud",-74.2,"actualizadoEn",now))).get();
    }

    private void saveVehicle(String id,String driver) throws Exception {
        firestore.collection(Colecciones.VEHICULOS).document(id).set(Map.of("activo",true,"repartidorId",driver,
                "estadoOperativo","DISPONIBLE","capacidadMaximaKg",10.0)).get();
    }

    private InventarioVehiculo stock(String vehicle,String product) throws Exception {
        return firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(vehicle+"_"+product)
                .get().get().toObject(InventarioVehiculo.class);
    }

    private void cargarStockDestino(Fixture f, int amount) throws Exception {
        InventarioVehiculo target = new InventarioVehiculo();
        target.setId(f.targetVehicle() + "_" + f.product()); target.setVehiculoId(f.targetVehicle());
        target.setRepartidorId(f.targetDriver()); target.setProductoId(f.product()); target.setCargado(amount);
        firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(target.getId()).set(target).get();
    }

    private record Fixture(String order,String delivery,String reservation,String product,String sourceDriver,
            String targetDriver,String sourceVehicle,String targetVehicle) { }
}
