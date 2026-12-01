package com.example.backend.repository;

import com.example.backend.model.InventarioVehiculo;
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
        crearStock("legacy-id-" + suffix, vehicle, product, 10);

        repository.reservarParaPedido(order, vehicle, "driver-" + suffix, Map.of(product, 3)).block();
        repository.reservarParaPedido(order, vehicle, "driver-" + suffix, Map.of(product, 3)).block();
        InventarioVehiculo reservado = leerStock("legacy-id-" + suffix);
        assertEquals(3, reservado.getReservado());
        assertEquals(7, reservado.getDisponible());

        repository.confirmarEntregaPedido(order).block();
        repository.confirmarEntregaPedido(order).block();
        InventarioVehiculo entregado = leerStock("legacy-id-" + suffix);
        assertEquals(0, entregado.getReservado());
        assertEquals(3, entregado.getEntregado());
        assertEquals(7, entregado.getStockFisico());
        assertEquals(1, firestore.collection(Colecciones.KARDEX)
                .whereEqualTo("productoId", product).get().get().size());
        assertEquals(1, firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                .whereEqualTo("productoId", product).get().get().size());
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
