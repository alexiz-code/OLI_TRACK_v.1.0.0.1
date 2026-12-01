package com.example.backend.repository;

import com.example.backend.model.InventarioVehiculo;
import com.example.backend.model.ModalidadReparto;
import com.example.backend.model.Pedido;
import com.example.backend.service.PlanificadorRepartoMultiple;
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

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfSystemProperty(named = "firestore.emulator.host", matches = ".+")
class RepartoMultipleEmulatorTest {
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
    void cerrarEmulador() throws Exception { if (firestore != null) firestore.close(); }

    @Test
    void reservaPedidoCompletoEnExactamenteDosMotos() throws Exception {
        ejecutarAsignacion(2, 10);
    }

    @Test
    void reservaPedidoCompletoEnCuatroMotos() throws Exception {
        ejecutarAsignacion(4, 10);
    }

    @Test
    void documentoHistoricoSinModalidadSigueSiendoPedidoIndividual() throws Exception {
        String legacyId = "legacy-order-" + suffix;
        firestore.collection(Colecciones.PEDIDOS).document(legacyId)
                .set(Map.of("estado", "EN_CAMINO", "repartidorId", "legacy-driver")).get();

        Pedido legacy = firestore.collection(Colecciones.PEDIDOS).document(legacyId).get().get().toObject(Pedido.class);

        assertEquals(ModalidadReparto.INDIVIDUAL, legacy.getModalidadReparto());
        assertEquals("legacy-driver", legacy.getRepartidorId());
    }

    private void ejecutarAsignacion(int cantidadMotos, int stockPorMoto) throws Exception {
        String pedido = "multi-order-" + cantidadMotos + "-" + suffix;
        String producto = "multi-product-" + cantidadMotos + "-" + suffix;
        String token = "lease-" + cantidadMotos + "-" + suffix;
        int solicitado = cantidadMotos * stockPorMoto;
        firestore.collection(Colecciones.PRODUCTOS).document(producto)
                .set(Map.of("nombre", "Producto de prueba", "pesoUnitarioKg", 1.0)).get();
        firestore.collection(Colecciones.PEDIDOS).document(pedido).set(Map.of(
                "estado", "CONFIRMADO", "asignacionToken", token, "modalidadReparto", "INDIVIDUAL")).get();

        Map<String,Integer> stockDisponible = new HashMap<>();
        for (int i = 0; i < cantidadMotos + 1; i++) {
            String repartidor = "multi-driver-" + cantidadMotos + "-" + i + "-" + suffix;
            String usuario = "multi-user-" + cantidadMotos + "-" + i + "-" + suffix;
            String vehiculo = "multi-vehicle-" + cantidadMotos + "-" + i + "-" + suffix;
            int stock = i < cantidadMotos ? stockPorMoto : 1;
            firestore.collection(Colecciones.USUARIOS).document(usuario)
                    .set(Map.of("activo", true, "rol", "REPARTIDOR")).get();
            firestore.collection(Colecciones.REPARTIDORES).document(repartidor).set(Map.of(
                    "usuarioId", usuario, "vehiculoId", vehiculo, "activo", true, "estado", "DISPONIBLE",
                    "ubicacionActual", Map.of("latitud", -13.1, "longitud", -74.2, "actualizadoEn", new Date()))).get();
            firestore.collection(Colecciones.VEHICULOS).document(vehiculo).set(Map.of(
                    "activo", true, "repartidorId", repartidor, "estadoOperativo", "DISPONIBLE")).get();
            String inventoryId = vehiculo + "_" + producto;
            InventarioVehiculo inventario = new InventarioVehiculo();
            inventario.setId(inventoryId); inventario.setVehiculoId(vehiculo); inventario.setRepartidorId(repartidor);
            inventario.setProductoId(producto); inventario.setCargado(stock);
            firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(inventoryId).set(inventario).get();
            stockDisponible.put(repartidor, stock);
        }
        List<PlanificadorRepartoMultiple.Candidato> candidates = new java.util.ArrayList<>();
        for (int i = 0; i < cantidadMotos + 1; i++) {
            String repartidor = "multi-driver-" + cantidadMotos + "-" + i + "-" + suffix;
            String vehiculo = "multi-vehicle-" + cantidadMotos + "-" + i + "-" + suffix;
            candidates.add(new PlanificadorRepartoMultiple.Candidato(repartidor, vehiculo, i + 1,
                    Map.of(producto, stockDisponible.get(repartidor))));
        }
        List<PlanificadorRepartoMultiple.Asignacion> plan = PlanificadorRepartoMultiple.planificar(
                Map.of(producto, solicitado), candidates);

        var entregas = repository.reservarPlanMultiple(pedido, token, Map.of(producto, solicitado), plan).block();

        assertEquals(cantidadMotos, entregas.size());
        assertEquals(cantidadMotos, firestore.collection(Colecciones.ENTREGAS_PARCIALES)
                .whereEqualTo("pedidoId", pedido).get().get().size());
        var reservasActivas = firestore.collection(Colecciones.RESERVAS_STOCK).whereEqualTo("pedidoId", pedido)
                .whereEqualTo("estado", "RESERVADA").get().get();
        assertEquals(cantidadMotos, reservasActivas.size());
        int totalReservado = reservasActivas.getDocuments().stream()
                .mapToInt(doc -> ((Number) ((Map<?,?>) doc.get("cantidades")).get(producto)).intValue()).sum();
        assertEquals(solicitado, totalReservado);
        assertTrue(entregas.stream().allMatch(entrega -> entrega.getProductos().stream()
                .allMatch(linea -> linea.getCantidadAsignada() > 0)));

        var repetido = repository.reservarPlanMultiple(pedido, token, Map.of(producto, solicitado), plan).block();
        assertEquals(cantidadMotos, repetido.size());
        assertEquals(cantidadMotos, firestore.collection(Colecciones.RESERVAS_STOCK)
                .whereEqualTo("pedidoId", pedido).whereEqualTo("estado", "RESERVADA").get().get().size());
    }
}
