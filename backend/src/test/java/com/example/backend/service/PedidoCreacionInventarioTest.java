package com.example.backend.service;

import com.example.backend.config.FirebaseProperties;
import com.example.backend.dto.DetallePedidoDTO;
import com.example.backend.dto.PedidoDTO;
import com.example.backend.exception.AsignacionPendienteException;
import com.example.backend.mapper.EntityMapper;
import com.example.backend.model.ConfiguracionEmpresa;
import com.example.backend.model.DetallePedido;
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
import com.google.cloud.storage.Storage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PedidoCreacionInventarioTest {
    @Mock PedidoRepository pedidoRepository;
    @Mock DetallePedidoRepository detallePedidoRepository;
    @Mock ProductoRepository productoRepository;
    @Mock RepartidorRepository repartidorRepository;
    @Mock RepartidorService repartidorService;
    @Mock ClienteRepository clienteRepository;
    @Mock InventarioService inventarioService;
    @Mock NotificacionService notificacionService;
    @Mock ConfiguracionService configuracionService;
    @Mock IncidenciaService incidenciaService;
    @Mock VehiculoRepository vehiculoRepository;
    @Mock InventarioVehiculoRepository inventarioVehiculoRepository;
    @Mock Storage storage;
    @Mock FirebaseProperties firebaseProperties;
    @Mock EntityMapper mapper;

    PedidoService pedidoService;

    @BeforeEach
    void setUp() {
        when(firebaseProperties.getStorageBucket()).thenReturn("bucket");
        pedidoService = org.mockito.Mockito.spy(new PedidoService(pedidoRepository, detallePedidoRepository,
                productoRepository, repartidorRepository, repartidorService, clienteRepository, inventarioService,
                notificacionService, configuracionService, incidenciaService, vehiculoRepository,
                inventarioVehiculoRepository, storage, firebaseProperties, mapper));
    }

    @Test
    void crearPedidoNoDescuentaInventarioDePlantaYDejaPendienteSiNoHayMotosElegibles() {
        ConfiguracionEmpresa config = new ConfiguracionEmpresa();
        config.setMetodosPagoHabilitados(List.of(MetodoPago.EFECTIVO));
        when(configuracionService.obtener()).thenReturn(Mono.just(config));
        when(mapper.toModel((com.example.backend.dto.UbicacionDTO) null)).thenReturn(null);
        when(clienteRepository.findById("cliente-1")).thenReturn(Mono.empty());
        Producto producto = new Producto();
        producto.setId("producto-1");
        producto.setPrecioUnitario(new BigDecimal("3.50"));
        when(productoRepository.findById("producto-1")).thenReturn(Mono.just(producto));
        when(inventarioService.obtenerPorProductoId("producto-1")).thenReturn(Mono.just(
                new com.example.backend.dto.InventarioDTO.Response("inv-1", "producto-1", 10, 0, 0, null)));
        java.util.concurrent.atomic.AtomicInteger saves = new java.util.concurrent.atomic.AtomicInteger();
        when(pedidoRepository.crearConNumeroComercial(any(Pedido.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(pedidoRepository.save(any(Pedido.class))).thenAnswer(invocation -> saves.incrementAndGet() == 1
                ? Mono.error(new IllegalStateException("Firestore no disponible al guardar el reintento"))
                : Mono.just(invocation.getArgument(0)));
        when(pedidoRepository.findById(anyString())).thenAnswer(invocation -> {
            Pedido saved = new Pedido();
            saved.setId(invocation.getArgument(0));
            return Mono.just(saved);
        });
        when(detallePedidoRepository.save(any(DetallePedido.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(detallePedidoRepository.findByPedidoId(anyString())).thenReturn(Flux.empty());
        when(mapper.toDTO(any(Pedido.class), any())).thenReturn(new PedidoDTO.Response());
        doReturn(Mono.error(new AsignacionPendienteException("SIN_STOCK", "No hay stock asignable")))
                .when(pedidoService).asignarRepartidorAutomatico(anyString());

        PedidoDTO.CrearRequest request = new PedidoDTO.CrearRequest("Dirección de prueba", null,
                null, MetodoPago.EFECTIVO,
                List.of(new DetallePedidoDTO(null, "producto-1", 10, null, null)));

        pedidoService.crearPendiente("cliente-1", request).block();

        verify(inventarioService, never()).aplicarMovimientoPedido(anyString(), any(), any(Boolean.class), anyString());
        verify(inventarioVehiculoRepository, never()).confirmarEntregaPedido(anyString());
        verify(pedidoRepository).crearConNumeroComercial(any(Pedido.class));
        verify(pedidoRepository).save(any(Pedido.class));
        verify(pedidoRepository, never()).deleteById(anyString());
        verify(detallePedidoRepository, never()).deleteByPedidoId(anyString());
    }

}
