package com.example.backend.repository;

import com.example.backend.model.InventarioVehiculo;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.LineaEntregaParcial;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.Pedido;
import com.example.backend.model.ProgresoProductoPedido;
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

import java.util.Map;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfSystemProperty(named = "firestore.emulator.host", matches = ".+")
class InventarioVehiculoRepositoryEmulatorTest {
    private Firestore firestore;
    private InventarioVehiculoRepository repository;
    private final String suffix = UUID.randomUUID().toString().replace("-", "");

    @BeforeAll
    void conectarEmulador() {
        String host = System.getProperty("firestore.emulator.host");
        firestore = FirestoreOptions.newBuilder()
                .setProjectId("demo-olitrack-integration")
                .setEmulatorHost(host)
                .setCredentials(GoogleCredentials.create(new AccessToken("emulator", new Date(Long.MAX_VALUE))))
                .build()
                .getService();
        repository = new InventarioVehiculoRepository(firestore);
    }

    @AfterAll
    void cerrarFirestore() throws Exception {
        if (firestore != null) firestore.close();
    }

    @Test
    void reservaIdempotenteResuelveIdHistoricoYConfirmaEntregaUnaSolaVez() throws Exception {
        String vehicle = "veh-" + suffix;
        String product = "prod-" + suffix;
        String order = "order-" + suffix;
        String driver = "driver-" + suffix;
        crearStock("legacy-id-" + suffix, vehicle, product, 10);

        repository.reservarParaPedido(order, vehicle, driver, Map.of(product, 3)).block();
        repository.reservarParaPedido(order, vehicle, driver, Map.of(product, 3)).block();
        firestore.collection(Colecciones.REPARTIDORES).document(driver).set(Map.of(
                "entregaActivaId", order, "estado", "EN_RUTA")).get();
        InventarioVehiculo reservado = leerStock("legacy-id-" + suffix);
        assertEquals(3, reservado.getReservado());
        assertEquals(7, reservado.getDisponible());

        repository.confirmarEntregaPedido(order).block();
        repository.confirmarEntregaPedido(order).block();
        var repartidor = firestore.collection(Colecciones.REPARTIDORES).document(driver).get().get();
        assertEquals(null, repartidor.getString("entregaActivaId"));
        assertEquals("EN_RUTA", repartidor.getString("estado"),
                "La transacción del kardex solo suelta la referencia; PedidoService decide disponibilidad operativa.");
        InventarioVehiculo entregado = leerStock("legacy-id-" + suffix);
        assertEquals(0, entregado.getReservado());
        assertEquals(3, entregado.getEntregado());
        assertEquals(7, entregado.getStockFisico());
        var movimientosKardex = firestore.collection(Colecciones.KARDEX)
                .whereEqualTo("productoId", product).get().get().getDocuments();
        assertEquals(3, movimientosKardex.size());
        assertEquals(1, movimientosKardex.stream().filter(doc -> "SALDO_INICIAL".equals(doc.getString("tipoMovimiento"))).count());
        var reservaKardex = movimientosKardex.stream().filter(doc -> "RESERVA".equals(doc.getString("tipoMovimiento"))).findFirst().orElseThrow();
        assertEquals(10L, reservaKardex.getLong("stockFisicoAnterior"));
        assertEquals(0L, reservaKardex.getLong("reservadoAnterior"));
        assertEquals(3L, reservaKardex.getLong("reservadoNuevo"));
        var entregaKardex = movimientosKardex.stream().filter(doc -> "SALIDA".equals(doc.getString("tipoMovimiento"))).findFirst().orElseThrow();
        assertEquals(10L, entregaKardex.getLong("stockFisicoAnterior"));
        assertEquals(7L, entregaKardex.getLong("stockFisicoNuevo"));
        assertEquals("MOTO", entregaKardex.getString("ubicacionTipo"));
        assertEquals(1, firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                .whereEqualTo("productoId", product).get().get().size());
    }

    @Test
    void incidenciaLiberaReservaSinAlterarFisicoYEsIdempotente() throws Exception {
        String vehicle = "incident-vehicle-" + suffix;
        String product = "incident-product-" + suffix;
        String order = "incident-order-" + suffix;
        String driver = "incident-driver-" + suffix;
        String user = "incident-user-" + suffix;
        String delivery = "incident-delivery-" + suffix;
        String reserve = "incident-reserve-" + suffix;
        crearStock(vehicle + "_" + product, vehicle, product, 9);
        firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(vehicle + "_" + product)
                .update("reservado", 4).get();
        firestore.collection(Colecciones.USUARIOS).document(user).set(Map.of("activo", true, "rol", "REPARTIDOR")).get();
        firestore.collection(Colecciones.REPARTIDORES).document(driver).set(Map.of(
                "usuarioId", user, "vehiculoId", vehicle, "activo", true, "estado", "EN_RUTA", "entregaActivaId", delivery)).get();
        firestore.collection(Colecciones.VEHICULOS).document(vehicle).set(Map.of(
                "activo", true, "repartidorId", driver, "estadoOperativo", "EN_REPARTO")).get();
        Pedido pedido = new Pedido(); pedido.setId(order); pedido.setEstado(EstadoPedido.EN_CAMINO);
        pedido.setProgresoProductos(new java.util.ArrayList<>(java.util.List.of(
                new ProgresoProductoPedido(product, 4, 4, 0, 4))));
        firestore.collection(Colecciones.PEDIDOS).document(order).set(pedido).get();
        EntregaParcial parte = new EntregaParcial(); parte.setId(delivery); parte.setPedidoId(order);
        parte.setVehiculoId(vehicle); parte.setRepartidorId(driver); parte.setReservaId(reserve);
        parte.setEstado(EstadoEntregaParcial.EN_CAMINO);
        parte.setProductos(new java.util.ArrayList<>(java.util.List.of(new LineaEntregaParcial(product, 4, 0))));
        firestore.collection(Colecciones.ENTREGAS_PARCIALES).document(delivery).set(parte).get();
        firestore.collection(Colecciones.RESERVAS_STOCK).document(reserve).set(Map.of(
                "pedidoId", order, "entregaId", delivery, "estado", "RESERVADA",
                "cantidades", Map.of(product, 4))).get();

        repository.liberarReservaIncidencia(order, delivery, user, "falla mecánica", false, false, "incident-op-" + suffix).block();
        repository.liberarReservaIncidencia(order, delivery, user, "falla mecánica", false, false, "incident-op-" + suffix).block();

        InventarioVehiculo actualizado = leerStock(vehicle + "_" + product);
        assertEquals(9, actualizado.getStockFisico());
        assertEquals(0, actualizado.getReservado());
        assertEquals(9, actualizado.getDisponible());
        assertEquals("LIBERADA_POR_INCIDENCIA", firestore.collection(Colecciones.RESERVAS_STOCK).document(reserve)
                .get().get().getString("estado"));
        assertEquals(EstadoEntregaParcial.RESUELTA, firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                .document(delivery).get().get().toObject(EntregaParcial.class).getEstado());
        assertEquals(null, firestore.collection(Colecciones.REPARTIDORES).document(driver).get().get().getString("entregaActivaId"));
        assertEquals(1, firestore.collection(Colecciones.KARDEX).whereEqualTo("entregaId", delivery)
                .whereEqualTo("referenciaTipo", "INCIDENCIA").get().get().size());
    }

    @Test
    void stockInexistenteNoDejaReservaParcial() throws Exception {
        String vehicle = "veh-" + suffix;
        String product = "prod-atomic-" + suffix;
        crearStock("legacy-atomic-" + suffix, vehicle, product, 10);
        String order = "order-atomic-" + suffix;

        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> repository.reservarParaPedido(
                order, vehicle, "driver-" + suffix, Map.of(product, 2, "missing-" + suffix, 1)).block());

        assertEquals(0, leerStock("legacy-atomic-" + suffix).getReservado());
        assertFalse(firestore.collection(Colecciones.RESERVAS_STOCK).document(order).get().get().exists());
    }

    @Test
    void dosReservasConcurrentesNoExcedenElStockDisponible() throws Exception {
        String vehicle = "veh-race-" + suffix;
        String product = "prod-race-" + suffix;
        String inventoryId = "inv-race-" + suffix;
        crearStock(inventoryId, vehicle, product, 10);
        CompletableFuture<Boolean> first = intentarReservar("order-a-" + suffix, vehicle, product);
        CompletableFuture<Boolean> second = intentarReservar("order-b-" + suffix, vehicle, product);

        int correctas = (first.get() ? 1 : 0) + (second.get() ? 1 : 0);
        assertEquals(1, correctas);
        assertEquals(7, leerStock(inventoryId).getReservado());
    }

    @Test
    void capacidadKgIncluyeCargaFisicaExistenteYBloqueaExceso() throws Exception {
        String vehicle = "veh-cap-" + suffix, product = "prod-cap-" + suffix;
        String inventory = "inv-cap-" + suffix, order = "order-cap-" + suffix;
        firestore.collection(Colecciones.VEHICULOS).document(vehicle).set(Map.of(
                "activo", true, "capacidadMaximaKg", 10.0)).get();
        firestore.collection(Colecciones.PRODUCTOS).document(product).set(Map.of(
                "nombre", "Producto prueba", "pesoUnitarioKg", 2.0)).get();
        crearStock(inventory, vehicle, product, 6);

        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () ->
                repository.reservarParaPedido(order, vehicle, "driver-" + suffix, Map.of(product, 1)).block());

        assertEquals(0, leerStock(inventory).getReservado());
        assertFalse(firestore.collection(Colecciones.RESERVAS_STOCK).document(order).get().get().exists());
    }

    @Test
    void capacidadConfiguradaBloqueaProductoSinPesoEnLugarDeAsumirCero() throws Exception {
        String vehicle = "veh-unknown-weight-" + suffix, product = "prod-no-weight-" + suffix;
        String inventory = "inv-unknown-weight-" + suffix, order = "order-unknown-weight-" + suffix;
        firestore.collection(Colecciones.VEHICULOS).document(vehicle).set(Map.of(
                "activo", true, "capacidadMaximaKg", 25.0)).get();
        firestore.collection(Colecciones.PRODUCTOS).document(product).set(Map.of("nombre", "Legado sin peso")).get();
        crearStock(inventory, vehicle, product, 2);

        RuntimeException error = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () ->
                repository.reservarParaPedido(order, vehicle, "driver-" + suffix, Map.of(product, 1)).block());

        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("peso"), error.getMessage());
        assertEquals(0, leerStock(inventory).getReservado());
    }

    @Test
    void cargaDesdePlantaNoPuedeSuperarCapacidadConfigurada() throws Exception {
        String vehicle = "veh-load-cap-" + suffix, product = "prod-load-cap-" + suffix;
        String inventory = "inv-load-cap-" + suffix;
        firestore.collection(Colecciones.VEHICULOS).document(vehicle).set(Map.of(
                "activo", true, "capacidadMaximaKg", 10.0)).get();
        firestore.collection(Colecciones.PRODUCTOS).document(product).set(Map.of(
                "nombre", "Producto con peso verificado", "pesoUnitarioKg", 2.0)).get();
        crearStock(inventory, vehicle, product, 4);
        firestore.collection(Colecciones.INVENTARIOS).document("plant-load-cap-" + suffix).set(Map.of(
                "productoId", product, "stockActual", 10, "stockMinimo", 0, "stockMaximo", 100)).get();

        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> repository.cargarDesdePlanta(
                "load-operation-" + suffix, vehicle, "driver-" + suffix, Map.of(product, 2),
                "Prueba de exceso", "admin-" + suffix).block());

        assertEquals(4, leerStock(inventory).getStockFisico());
        assertEquals(10, firestore.collection(Colecciones.INVENTARIOS).document("plant-load-cap-" + suffix)
                .get().get().getLong("stockActual"));
    }

    @Test
    void cargaYDevolucionRegistranAmbosLadosDelKardexConUnaTransferenciaComun() throws Exception {
        String vehicle = "veh-kardex-transfer-" + suffix, product = "prod-kardex-transfer-" + suffix;
        String plantInventory = "plant-kardex-transfer-" + suffix;
        firestore.collection(Colecciones.VEHICULOS).document(vehicle).set(Map.of("activo", true)).get();
        firestore.collection(Colecciones.INVENTARIOS).document(plantInventory).set(Map.of(
                "productoId", product, "stockActual", 40, "stockMinimo", 0, "stockMaximo", 100)).get();

        repository.cargarDesdePlanta("transfer-load-" + suffix, vehicle, "driver-" + suffix,
                Map.of(product, 12), "Carga comprobada", "admin-" + suffix).block();
        assertEquals(28L, firestore.collection(Colecciones.INVENTARIOS).document(plantInventory).get().get().getLong("stockActual"));
        assertEquals(12, leerStock(vehicle + "_" + product).getStockFisico());

        repository.devolverAPlanta("transfer-return-" + suffix, vehicle, "driver-" + suffix,
                Map.of(product, 5), "Devolución comprobada", "admin-" + suffix).block();
        assertEquals(33L, firestore.collection(Colecciones.INVENTARIOS).document(plantInventory).get().get().getLong("stockActual"));
        assertEquals(7, leerStock(vehicle + "_" + product).getStockFisico());

        var ledger = firestore.collection(Colecciones.KARDEX).whereEqualTo("productoId", product).get().get().getDocuments();
        var load = ledger.stream().filter(doc -> ("transfer-load-" + suffix).equals(doc.getString("transferenciaId"))).toList();
        var returned = ledger.stream().filter(doc -> ("transfer-return-" + suffix).equals(doc.getString("transferenciaId"))).toList();
        assertEquals(2, load.size());
        assertEquals(2, returned.size());
        assertTrue(load.stream().anyMatch(doc -> "ALMACEN_PRINCIPAL".equals(doc.getString("ubicacionTipo"))
                && "TRANSFERENCIA_SALIDA".equals(doc.getString("tipoMovimiento"))));
        assertTrue(load.stream().anyMatch(doc -> "MOTO".equals(doc.getString("ubicacionTipo"))
                && "TRANSFERENCIA_ENTRADA".equals(doc.getString("tipoMovimiento"))));
        assertTrue(returned.stream().anyMatch(doc -> "MOTO".equals(doc.getString("ubicacionTipo"))
                && "TRANSFERENCIA_SALIDA".equals(doc.getString("tipoMovimiento"))));
        assertTrue(returned.stream().anyMatch(doc -> "ALMACEN_PRINCIPAL".equals(doc.getString("ubicacionTipo"))
                && "TRANSFERENCIA_ENTRADA".equals(doc.getString("tipoMovimiento"))));
    }

    private CompletableFuture<Boolean> intentarReservar(String order, String vehicle, String product) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                repository.reservarParaPedido(order, vehicle, "driver-" + suffix, Map.of(product, 7)).block();
                return true;
            } catch (RuntimeException error) {
                return false;
            }
        });
    }

    private void crearStock(String id, String vehicle, String product, int loaded) throws Exception {
        firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(id).set(Map.of(
                "vehiculoId", vehicle, "repartidorId", "driver-" + suffix,
                "productoId", product, "cargado", loaded, "reservado", 0,
                "vendido", 0, "entregado", 0, "devuelto", 0,
                // Legacy derived field: ignored on read; the Java model recomputes the value.
                "disponible", 999)).get();
    }

    private InventarioVehiculo leerStock(String id) throws Exception {
        return firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(id)
                .get().get().toObject(InventarioVehiculo.class);
    }
}
