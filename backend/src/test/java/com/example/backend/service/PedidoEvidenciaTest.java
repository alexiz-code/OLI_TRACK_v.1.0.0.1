package com.example.backend.service;

import com.example.backend.config.FirebaseProperties;
import com.example.backend.dto.PedidoDTO;
import com.example.backend.dto.UbicacionDTO;
import com.example.backend.exception.ApiException;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.model.Cliente;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.ModalidadReparto;
import com.example.backend.model.MetodoPago;
import com.example.backend.model.DetallePedido;
import com.example.backend.model.LineaEntregaParcial;
import com.example.backend.model.Pedido;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Rol;
import com.example.backend.model.Ubicacion;
import com.example.backend.mapper.EntityMapper;
import com.example.backend.repository.ClienteRepository;
import com.example.backend.repository.DetallePedidoRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.ProductoRepository;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.VehiculoRepository;
import com.example.backend.repository.InventarioVehiculoRepository;
import com.example.backend.repository.EntregaParcialRepository;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.Storage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PedidoEvidenciaTest {

    @Mock
    PedidoRepository pedidoRepository;

    @Mock
    DetallePedidoRepository detallePedidoRepository;

    @Mock
    ProductoRepository productoRepository;

    @Mock
    RepartidorRepository repartidorRepository;

    @Mock
    RepartidorService repartidorService;

    @Mock
    ClienteRepository clienteRepository;

    @Mock
    InventarioService inventarioService;

    @Mock
    NotificacionService notificacionService;

    @Mock
    ConfiguracionService configuracionService;

    @Mock
    IncidenciaService incidenciaService;

    @Mock
    VehiculoRepository vehiculoRepository;

    @Mock
    InventarioVehiculoRepository inventarioVehiculoRepository;

    @Mock
    EntregaParcialRepository entregaParcialRepository;

    @Mock
    Storage storage;

    @Mock
    FirebaseProperties firebaseProperties;

    @Mock
    EntityMapper mapper;

    PedidoService pedidoService;

    @BeforeEach
    void setUp() {
        when(firebaseProperties.getStorageBucket()).thenReturn("bucket");
        pedidoService = new PedidoService(
                pedidoRepository,
                detallePedidoRepository,
                productoRepository,
                repartidorRepository,
                repartidorService,
                clienteRepository,
                inventarioService,
                notificacionService,
                configuracionService,
                incidenciaService,
                vehiculoRepository,
                inventarioVehiculoRepository,
                storage,
                firebaseProperties,
                mapper);
        ReflectionTestUtils.setField(pedidoService, "entregaParcialRepository", entregaParcialRepository);
    }

    @Test
    void rechazaComprobanteQueSuperaDosMegabytes() {
        byte[] archivo = new byte[2 * 1024 * 1024 + 1];

        StepVerifier.create(pedidoService.guardarEvidencia(
                        "pedido-1",
                        "uid-cliente",
                        archivo,
                        "image/jpeg",
                        "pago.jpg"))
                .expectError(OperacionInvalidaException.class)
                .verify();

        verifyNoInteractions(pedidoRepository, storage);
    }

    @Test
    void rechazaTipoMimeQueNoCoincideConElContenido() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

        StepVerifier.create(pedidoService.guardarEvidencia(
                        "pedido-1",
                        "uid-cliente",
                        jpeg,
                        "image/png",
                        "pago.png"))
                .expectError(OperacionInvalidaException.class)
                .verify();

        verifyNoInteractions(pedidoRepository, storage);
    }

    @Test
    void misEntregasConservaGpsEnriquecidoYCalculaSoloElCobroPropio() {
        ReflectionTestUtils.setField(pedidoService, "mapper", new EntityMapper());
        Pedido pedido = new Pedido();
        pedido.setId("pedido-dividido");
        pedido.setEstado(com.example.backend.model.EstadoPedido.EN_CAMINO);
        pedido.setModalidadReparto(ModalidadReparto.MULTIPLE);
        pedido.setMetodoPago(MetodoPago.EFECTIVO);
        pedido.setTotal(new java.math.BigDecimal("31.50"));

        EntregaParcial propia = entrega("entrega-11", "repartidor-propio", 11);
        EntregaParcial ajena = entrega("entrega-10", "repartidor-ajeno", 10);
        when(pedidoRepository.findByRepartidorId("repartidor-propio")).thenReturn(Flux.empty());
        when(entregaParcialRepository.findByRepartidorId("repartidor-propio")).thenReturn(Flux.just(propia));
        when(pedidoRepository.findById("pedido-dividido")).thenReturn(Mono.just(pedido));
        when(detallePedidoRepository.findByPedidoId("pedido-dividido")).thenReturn(Flux.just(
                new DetallePedido("detalle-1", "pedido-dividido", "bolsa", 21,
                        new java.math.BigDecimal("1.50"), new java.math.BigDecimal("31.50"))));
        when(entregaParcialRepository.findByPedidoId("pedido-dividido")).thenReturn(Flux.just(propia, ajena));
        when(entregaParcialRepository.estadoReserva(anyString())).thenReturn(Mono.just("RESERVADA"));
        when(repartidorRepository.findById("repartidor-propio")).thenReturn(Mono.just(repartidor("repartidor-propio")));
        when(repartidorRepository.findById("repartidor-ajeno")).thenReturn(Mono.just(repartidor("repartidor-ajeno")));

        StepVerifier.create(pedidoService.listarPorRepartidor("repartidor-propio").collectList())
                .assertNext(pedidos -> {
                    assertEquals(1, pedidos.size());
                    var entregasPropias = pedidos.getFirst().getEntregasParciales();
                    assertEquals(1, entregasPropias.size());
                    assertEquals("entrega-11", entregasPropias.getFirst().getId());
                    assertNotNull(entregasPropias.getFirst().getUbicacionRepartidor());
                    assertEquals("POR_COBRAR", entregasPropias.getFirst().getEstadoCobro());
                    assertEquals(new java.math.BigDecimal("16.50"), entregasPropias.getFirst().getMontoACobrar());
                    assertTrue(entregasPropias.stream().noneMatch(entrega -> "repartidor-ajeno".equals(entrega.getRepartidorId())));
                    assertFalse(entregasPropias.getFirst().getUbicacionRepartidor().getLatitud() == null);
                }).verifyComplete();
    }

    private EntregaParcial entrega(String id, String repartidorId, int cantidad) {
        EntregaParcial entrega = new EntregaParcial();
        entrega.setId(id);
        entrega.setPedidoId("pedido-dividido");
        entrega.setRepartidorId(repartidorId);
        entrega.setReservaId("reserva-" + id);
        entrega.setEstado(EstadoEntregaParcial.EN_CAMINO);
        entrega.setProductos(java.util.List.of(new LineaEntregaParcial("bolsa", cantidad, 0)));
        return entrega;
    }

    private Repartidor repartidor(String id) {
        Repartidor repartidor = new Repartidor();
        repartidor.setId(id);
        repartidor.setActivo(true);
        repartidor.setUbicacionActual(new Ubicacion(-13.16, -74.22));
        return repartidor;
    }

    @Test
    void clienteNoPuedeDescargarComprobanteDeOtroCliente() {
        Pedido pedido = new Pedido();
        pedido.setId("pedido-1");
        pedido.setClienteId("cliente-1");
        pedido.setEvidenciaStoragePath("evidencias/pedido-1/pago.jpg");

        Cliente cliente = new Cliente();
        cliente.setUsuarioId("uid-propietario");

        when(pedidoRepository.findById("pedido-1")).thenReturn(Mono.just(pedido));
        when(clienteRepository.findById("cliente-1")).thenReturn(Mono.just(cliente));

        StepVerifier.create(pedidoService.descargarEvidencia(
                        "pedido-1",
                        "uid-otro",
                        Rol.CLIENTE))
                .expectErrorSatisfies(error -> {
                    ApiException apiError = (ApiException) error;
                    assertEquals(HttpStatus.FORBIDDEN, apiError.getStatus());
                })
                .verify();

        verifyNoInteractions(storage);
    }

    @Test
    void supervisorPuedeSolicitarComprobanteProtegido() {
        Pedido pedido = new Pedido();
        pedido.setId("pedido-1");
        pedido.setEvidenciaStoragePath("evidencias/pedido-1/pago.jpg");

        when(pedidoRepository.findById("pedido-1")).thenReturn(Mono.just(pedido));
        when(storage.get(any(BlobId.class))).thenReturn(null);

        StepVerifier.create(pedidoService.descargarEvidencia(
                        "pedido-1",
                        "uid-supervisor",
                        Rol.SUPERVISOR))
                .expectError()
                .verify();

        verify(storage).get(any(BlobId.class));
    }

    @Test
    void administradorPuedeSolicitarComprobanteProtegido() {
        Pedido pedido = new Pedido();
        pedido.setId("pedido-1");
        pedido.setEvidenciaStoragePath("evidencias/pedido-1/pago.jpg");
        when(pedidoRepository.findById("pedido-1")).thenReturn(Mono.just(pedido));
        when(storage.get(any(BlobId.class))).thenReturn(null);

        StepVerifier.create(pedidoService.descargarEvidencia("pedido-1", "uid-admin", Rol.ADMINISTRADOR))
                .expectError()
                .verify();
        verify(storage).get(any(BlobId.class));
    }

    @Test
    void repartidorNoPuedeDescargarComprobanteDelPedido() {
        Pedido pedido = new Pedido();
        pedido.setId("pedido-1");
        pedido.setEvidenciaStoragePath("evidencias/pedido-1/pago.jpg");
        when(pedidoRepository.findById("pedido-1")).thenReturn(Mono.just(pedido));

        StepVerifier.create(pedidoService.descargarEvidencia("pedido-1", "uid-repartidor", Rol.REPARTIDOR))
                .expectErrorSatisfies(error -> {
                    ApiException apiError = (ApiException) error;
                    assertEquals(HttpStatus.FORBIDDEN, apiError.getStatus());
                }).verify();
        verifyNoInteractions(storage);
    }

    @Test
    void clienteSoloRecibeGpsDeEntregasDeSuPedidoYNoPuedeConsultarOtroCliente() {
        Pedido own = new Pedido(); own.setId("own-order"); own.setClienteId("owner-client");
        own.setEstado(com.example.backend.model.EstadoPedido.EN_CAMINO);
        Cliente owner = new Cliente(); owner.setId("owner-client"); owner.setUsuarioId("owner-uid");
        when(pedidoRepository.findById("own-order")).thenReturn(Mono.just(own));
        when(clienteRepository.findById("owner-client")).thenReturn(Mono.just(owner));
        when(detallePedidoRepository.findByPedidoId("own-order")).thenReturn(Flux.empty());
        PedidoDTO.Response mappedOrder = new PedidoDTO.Response(); mappedOrder.setId("own-order");
        when(mapper.toDTO(org.mockito.ArgumentMatchers.eq(own), org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(mappedOrder);

        EntregaParcial first = delivery("own-delivery-1", "own-order", "driver-1", "reservation-1");
        EntregaParcial second = delivery("own-delivery-2", "own-order", "driver-2", "reservation-2");
        when(entregaParcialRepository.findByPedidoId("own-order")).thenReturn(Flux.just(first, second));
        when(entregaParcialRepository.estadoReserva("reservation-1")).thenReturn(Mono.just("RESERVADA"));
        when(entregaParcialRepository.estadoReserva("reservation-2")).thenReturn(Mono.just("RESERVADA"));
        when(mapper.toDTO(first)).thenReturn(deliveryResponse(first));
        when(mapper.toDTO(second)).thenReturn(deliveryResponse(second));
        Repartidor driver1 = driver("driver-1", -13.1, -74.2);
        Repartidor driver2 = driver("driver-2", -13.2, -74.3);
        when(repartidorRepository.findById("driver-1")).thenReturn(Mono.just(driver1));
        when(repartidorRepository.findById("driver-2")).thenReturn(Mono.just(driver2));
        when(mapper.toDTO(org.mockito.ArgumentMatchers.any(Ubicacion.class))).thenAnswer(invocation -> {
            Ubicacion location = invocation.getArgument(0);
            return new UbicacionDTO(location.getLatitud(), location.getLongitud());
        });

        StepVerifier.create(pedidoService.obtenerPorId("own-order", "owner-uid", Rol.CLIENTE))
                .assertNext(response -> {
                    assertEquals(2, response.getEntregasParciales().size());
                    assertEquals(-13.1, response.getEntregasParciales().get(0).getUbicacionRepartidor().getLatitud());
                    assertEquals(-13.2, response.getEntregasParciales().get(1).getUbicacionRepartidor().getLatitud());
                }).verifyComplete();

        Pedido other = new Pedido(); other.setId("other-order"); other.setClienteId("owner-client");
        when(pedidoRepository.findById("other-order")).thenReturn(Mono.just(other));
        StepVerifier.create(pedidoService.obtenerPorId("other-order", "intruder-uid", Rol.CLIENTE))
                .expectErrorMatches(error -> error instanceof ApiException api && api.getStatus() == HttpStatus.FORBIDDEN)
                .verify();
        verify(entregaParcialRepository, org.mockito.Mockito.never()).findByPedidoId("other-order");
    }

    private EntregaParcial delivery(String id, String order, String driverId, String reservation) {
        EntregaParcial delivery = new EntregaParcial(); delivery.setId(id); delivery.setPedidoId(order);
        delivery.setRepartidorId(driverId); delivery.setReservaId(reservation);
        delivery.setEstado(EstadoEntregaParcial.EN_CAMINO); return delivery;
    }

    private PedidoDTO.EntregaParcialResponse deliveryResponse(EntregaParcial delivery) {
        PedidoDTO.EntregaParcialResponse response = new PedidoDTO.EntregaParcialResponse();
        response.setId(delivery.getId()); response.setPedidoId(delivery.getPedidoId());
        response.setRepartidorId(delivery.getRepartidorId()); response.setReservaId(delivery.getReservaId()); return response;
    }

    private Repartidor driver(String id, double lat, double lng) {
        Repartidor driver = new Repartidor(); driver.setId(id);
        driver.setUbicacionActual(new Ubicacion(lat, lng, new java.util.Date())); return driver;
    }
}
