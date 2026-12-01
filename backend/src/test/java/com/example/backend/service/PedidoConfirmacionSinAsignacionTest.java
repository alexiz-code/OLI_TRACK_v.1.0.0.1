package com.example.backend.service;

import com.example.backend.config.FirebaseProperties;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.mapper.EntityMapper;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.Pedido;
import com.example.backend.repository.ClienteRepository;
import com.example.backend.repository.DetallePedidoRepository;
import com.example.backend.repository.InventarioVehiculoRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.ProductoRepository;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.VehiculoRepository;
import com.google.cloud.storage.Storage;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PedidoConfirmacionSinAsignacionTest {

    @Test
    void noPermiteConfirmacionAdministrativaDirectaSinAsignacionNiReserva() {
        String orderId = "pending-without-assignment";
        Pedido pending = new Pedido();
        pending.setId(orderId);
        pending.setEstado(EstadoPedido.PENDIENTE);

        PedidoRepository orders = mock(PedidoRepository.class);
        when(orders.findById(orderId)).thenReturn(Mono.just(pending));
        FirebaseProperties firebase = mock(FirebaseProperties.class);
        when(firebase.getStorageBucket()).thenReturn("local-test-bucket");

        PedidoService service = new PedidoService(
                orders,
                mock(DetallePedidoRepository.class),
                mock(ProductoRepository.class),
                mock(RepartidorRepository.class),
                mock(RepartidorService.class),
                mock(ClienteRepository.class),
                mock(InventarioService.class),
                mock(NotificacionService.class),
                mock(ConfiguracionService.class),
                mock(IncidenciaService.class),
                mock(VehiculoRepository.class),
                mock(InventarioVehiculoRepository.class),
                mock(Storage.class),
                firebase,
                new EntityMapper());

        assertThrows(OperacionInvalidaException.class,
                () -> service.cambiarEstado(orderId, EstadoPedido.CONFIRMADO).block());
        verify(orders, never()).save(any(Pedido.class));
    }
}
