package com.example.backend.repository;

import com.example.backend.model.EstadoPedido;
import com.example.backend.model.Pedido;
import com.example.backend.model.Repartidor;
import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.Ubicacion;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfSystemProperty(named = "firestore.emulator.host", matches = ".+")
class RepartidorQueueEmulatorTest {
    private Firestore firestore;
    private RepartidorRepository repository;
    private final String suffix = UUID.randomUUID().toString().replace("-", "");

    @BeforeAll
    void conectarEmulador() {
        firestore = FirestoreOptions.newBuilder().setProjectId("demo-olitrack-integration")
                .setEmulatorHost(System.getProperty("firestore.emulator.host"))
                .setCredentials(GoogleCredentials.create(new AccessToken("emulator", new Date(Long.MAX_VALUE))))
                .build().getService();
        repository = new RepartidorRepository(firestore);
    }

    @AfterAll
    void cerrarFirestore() throws Exception { if (firestore != null) firestore.close(); }

    @Test
    void iniciaSoloElPrimeroYAvanzaAlSiguienteDespuesDeCompletar() throws Exception {
        String driver = "queue-driver-" + suffix;
        Repartidor repartidor = new Repartidor();
        repartidor.setId(driver); repartidor.setUsuarioId("user-" + suffix);
        repartidor.setActivo(true); repartidor.setEstado(EstadoRepartidor.EN_RUTA);
        repartidor.setUbicacionActual(new Ubicacion(-13.16, -74.22));
        firestore.collection(Colecciones.REPARTIDORES).document(driver).set(repartidor).get();
        Pedido first = pedido(driver, "queue-first-" + suffix, 1L, EstadoPedido.CONFIRMADO);
        Pedido second = pedido(driver, "queue-second-" + suffix, 2L, EstadoPedido.CONFIRMADO);
        firestore.collection(Colecciones.PEDIDOS).document(first.getId()).set(first).get();
        firestore.collection(Colecciones.PEDIDOS).document(second.getId()).set(second).get();

        repository.iniciarSiguienteEntrega(driver).block();
        repository.iniciarSiguienteEntrega(driver).block();
        assertEquals(EstadoPedido.EN_CAMINO, leer(first.getId()).getEstado());
        assertEquals(EstadoPedido.CONFIRMADO, leer(second.getId()).getEstado());
        assertEquals("SISTEMA", leer(first.getId()).getHistorialEstados().get(1).getUsuarioId());

        firestore.collection(Colecciones.PEDIDOS).document(first.getId())
                .update("estado", EstadoPedido.ENTREGADO.name()).get();
        repository.iniciarSiguienteEntrega(driver).block();
        assertEquals(EstadoPedido.EN_CAMINO, leer(second.getId()).getEstado());
    }

    @Test
    void noIniciaLaColaSinGpsRecienteYArrancaAlRecibirUnaUbicacionValida() throws Exception {
        String driverId = "queue-no-gps-" + suffix;
        String orderId = "queue-no-gps-order-" + suffix;
        Repartidor driver = new Repartidor();
        driver.setId(driverId); driver.setUsuarioId("user-no-gps-" + suffix);
        driver.setActivo(true); driver.setEstado(EstadoRepartidor.EN_RUTA);
        firestore.collection(Colecciones.REPARTIDORES).document(driverId).set(driver).get();
        firestore.collection(Colecciones.PEDIDOS).document(orderId)
                .set(pedido(driverId, orderId, 1L, EstadoPedido.CONFIRMADO)).get();

        repository.iniciarSiguienteEntrega(driverId).block();
        assertEquals(EstadoPedido.CONFIRMADO, leer(orderId).getEstado());

        firestore.collection(Colecciones.REPARTIDORES).document(driverId)
                .update("ubicacionActual", new Ubicacion(-13.16, -74.22)).get();
        repository.iniciarSiguienteEntrega(driverId).block();
        assertEquals(EstadoPedido.EN_CAMINO, leer(orderId).getEstado());
    }

    private Pedido pedido(String driver, String id, long order, EstadoPedido state) {
        Pedido pedido = new Pedido();
        pedido.setId(id); pedido.setRepartidorId(driver); pedido.setOrdenEntrega(order);
        pedido.setEstado(state); pedido.setCreadoEn(new Date());
        pedido.setHistorialEstados(new java.util.ArrayList<>());
        return pedido;
    }

    private Pedido leer(String id) throws Exception {
        return firestore.collection(Colecciones.PEDIDOS).document(id).get().get().toObject(Pedido.class);
    }
}
