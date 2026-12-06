package com.example.backend.service;

import com.example.backend.config.FirebaseProperties;
import com.example.backend.dto.CompararRepartidoresDTO;
import com.example.backend.dto.DetallePedidoDTO;
import com.example.backend.dto.PedidoDTO;
import com.example.backend.dto.UbicacionDTO;
import com.example.backend.mapper.EntityMapper;
import com.example.backend.model.ConfiguracionEmpresa;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.MetodoPago;
import com.example.backend.model.Pedido;
import com.example.backend.model.Producto;
import com.example.backend.repository.ClienteRepository;
import com.example.backend.repository.DetallePedidoRepository;
import com.example.backend.repository.InventarioVehiculoRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.ProductoRepository;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.VehiculoRepository;
import com.example.backend.util.Colecciones;
import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreOptions;
import com.google.cloud.storage.Storage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Flujo integrado en Firestore Emulator: crear -> reservar -> asignar -> consultar Mis entregas. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfSystemProperty(named = "firestore.emulator.host", matches = ".+")
class PedidoAsignacionEmulatorTest {
    private Firestore firestore;
    private PedidoRepository pedidos;
    private DetallePedidoRepository detalles;
    private RepartidorRepository repartidores;
    private VehiculoRepository vehiculos;
    private InventarioVehiculoRepository inventarioVehiculo;
    private final String suffix = UUID.randomUUID().toString().replace("-", "");

    @BeforeAll
    void prepararEmulador() {
        firestore = FirestoreOptions.newBuilder()
                .setProjectId("demo-olitrack-assignment")
                .setEmulatorHost(System.getProperty("firestore.emulator.host"))
                .setCredentials(GoogleCredentials.create(new AccessToken("emulator", new Date(Long.MAX_VALUE))))
                .build().getService();
        pedidos = new PedidoRepository(firestore);
        detalles = new DetallePedidoRepository(firestore);
        repartidores = new RepartidorRepository(firestore);
        vehiculos = new VehiculoRepository(firestore);
        inventarioVehiculo = new InventarioVehiculoRepository(firestore);
    }

    @AfterAll
    void cerrarEmulador() throws Exception {
        if (firestore != null) firestore.close();
    }

    @Test
    void leaseDistribuidoImpideProcesarLaColaEnDosInstancias() {
        String token = UUID.randomUUID().toString();
        assertTrue(pedidos.iniciarLeaseCola(token).block());
        assertFalse(pedidos.iniciarLeaseCola(UUID.randomUUID().toString()).block());
        pedidos.liberarLeaseCola(token).block();
        String segundoToken = UUID.randomUUID().toString();
        assertTrue(pedidos.iniciarLeaseCola(segundoToken).block());
        pedidos.liberarLeaseCola(segundoToken).block();
    }

    @Test
    void llegadaSeRegistraUnaSolaVez() throws Exception {
        String id = "arrival-" + suffix;
        Pedido pedido = new Pedido();
        pedido.setId(id);
        pedido.setEstado(EstadoPedido.EN_CAMINO);
        firestore.collection(Colecciones.PEDIDOS).document(id).set(pedido).get();

        assertTrue(pedidos.registrarLlegada(id, "driver-uid").block());
        assertFalse(pedidos.registrarLlegada(id, "driver-uid").block());
        Pedido guardado = pedidos.findById(id).block();
        assertNotNull(guardado.getLlegadaEn());
        assertEquals(1, guardado.getHistorialEstados().size());
    }

    @Test
    void pedidoCreadoReservaStockSeAsignaYQuedaVisibleEnMisEntregas() throws Exception {
        String userId = "user-" + suffix;
        String driverId = "driver-" + suffix;
        String vehicleId = "vehicle-" + suffix;
        String productId = "product-" + suffix;
        firestore.collection(Colecciones.USUARIOS).document(userId)
                .set(Map.of("activo", true, "rol", "REPARTIDOR")).get();
        firestore.collection(Colecciones.REPARTIDORES).document(driverId).set(Map.of(
                "usuarioId", userId, "vehiculoId", vehicleId, "placaVehiculo", "INT-123",
                "estado", "DISPONIBLE", "activo", true, "ultimaOrdenEntrega", 0L,
                "ubicacionActual", Map.of("latitud", -13.1588, "longitud", -74.2239, "actualizadoEn", new Date())
        )).get();
        firestore.collection(Colecciones.VEHICULOS).document(vehicleId).set(Map.of(
                "placa", "INT-123", "repartidorId", driverId, "activo", true,
                "estadoOperativo", "DISPONIBLE"
        )).get();
        firestore.collection(Colecciones.INVENTARIO_VEHICULOS).document(vehicleId + "_" + productId).set(Map.of(
                "vehiculoId", vehicleId, "repartidorId", driverId, "productoId", productId,
                "cargado", 22, "reservado", 0, "vendido", 0, "entregado", 0, "devuelto", 0
        )).get();

        Producto producto = new Producto();
        producto.setId(productId);
        producto.setNombre("Hielo prueba");
        producto.setPrecioUnitario(new BigDecimal("2.50"));
        ProductoRepository productos = mock(ProductoRepository.class);
        when(productos.findById(productId)).thenReturn(Mono.just(producto));
        ConfiguracionService configuracion = mock(ConfiguracionService.class);
        ConfiguracionEmpresa config = new ConfiguracionEmpresa();
        config.setMetodosPagoHabilitados(List.of(MetodoPago.EFECTIVO));
        when(configuracion.obtener()).thenReturn(Mono.just(config));
        RepartidorService repartidorService = mock(RepartidorService.class);
        when(repartidorService.sincronizarEstados()).thenReturn(Mono.empty());
        OsrmService osrm = mock(OsrmService.class);
        when(osrm.compararRepartidores(any(UbicacionDTO.class))).thenReturn(Mono.just(
                new CompararRepartidoresDTO("OK", driverId, List.of(
                        new CompararRepartidoresDTO.ResultadoRepartidorDTO(driverId, "OK", 1.0, 5.0))
        )));
        NotificacionService notificaciones = mock(NotificacionService.class);
        when(notificaciones.crear(anyString(), anyString(), anyString())).thenReturn(Mono.empty());
        ClienteRepository clientes = mock(ClienteRepository.class);
        when(clientes.findById("cliente-integracion")).thenReturn(Mono.empty());
        FirebaseProperties firebaseProperties = mock(FirebaseProperties.class);
        when(firebaseProperties.getStorageBucket()).thenReturn("emulator-bucket");
        InventarioService inventarioPlanta = mock(InventarioService.class);
        when(inventarioPlanta.obtenerPorProductoId(productId)).thenReturn(Mono.just(
                new com.example.backend.dto.InventarioDTO.Response("planta-1", productId, 100, 0, 0, null)));

        PedidoService service = new PedidoService(pedidos, detalles, productos, repartidores, repartidorService,
                clientes, inventarioPlanta, notificaciones, configuracion,
                mock(IncidenciaService.class), vehiculos, inventarioVehiculo, mock(Storage.class),
                firebaseProperties, new EntityMapper());
        ReflectionTestUtils.setField(service, "osrmService", osrm);

        PedidoDTO.CrearRequest request = new PedidoDTO.CrearRequest("Dirección integrada",
                new UbicacionDTO(-13.1600, -74.2250), null, MetodoPago.EFECTIVO,
                List.of(new DetallePedidoDTO(null, productId, 10, null, null)));
        PedidoDTO.Response creado = service.crearPendiente("cliente-integracion", request).block();

        assertNotNull(creado);
        assertEquals(driverId, creado.getRepartidorId());
        assertEquals(EstadoPedido.CONFIRMADO, creado.getEstado());
        var stock = inventarioVehiculo.listarPorVehiculo(vehicleId).single().block();
        assertNotNull(stock);
        assertEquals(10, stock.getReservado());
        assertEquals(12, stock.getDisponible());
        assertEquals("RESERVADA", firestore.collection(Colecciones.RESERVAS_STOCK)
                .document(creado.getId()).get().get().getString("estado"));

        List<PedidoDTO.Response> visibles = service.listarPorRepartidor(driverId).collectList().block();
        assertNotNull(visibles);
        assertEquals(1, visibles.size());
        assertEquals(creado.getId(), visibles.getFirst().getId());
    }
}
