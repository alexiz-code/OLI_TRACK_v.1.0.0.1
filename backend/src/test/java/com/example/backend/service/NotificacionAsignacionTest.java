package com.example.backend.service;

import com.example.backend.mapper.EntityMapper;
import com.example.backend.model.Notificacion;
import com.example.backend.repository.NotificacionRepository;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NotificacionAsignacionTest {
    @Test
    void asignacionGeneraAvisoNavegableConIdEstableParaReintentos() {
        NotificacionRepository repository = mock(NotificacionRepository.class);
        when(repository.save(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        NotificacionService service = new NotificacionService(repository, mock(EntityMapper.class));
        String[] ids = new String[2];

        StepVerifier.create(service.crearAsignacionPedido("uid-driver", "pedido-id", "PED-0001", "asignacion-1")
                .then(service.crearAsignacionPedido("uid-driver", "pedido-id", "PED-0001", "asignacion-1")))
                .verifyComplete();

        org.mockito.ArgumentCaptor<Notificacion> captor = org.mockito.ArgumentCaptor.forClass(Notificacion.class);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(2)).save(captor.capture());
        var avisos = captor.getAllValues();
        ids[0] = avisos.get(0).getId(); ids[1] = avisos.get(1).getId();
        assertEquals(ids[0], ids[1]);
        assertEquals("ASIGNACION_PEDIDO", avisos.get(0).getTipo());
        assertEquals("pedido-id", avisos.get(0).getPedidoId());
        assertEquals("Nuevo pedido asignado", avisos.get(0).getTitulo());
        assertEquals("Se te asignó el pedido PED-0001.", avisos.get(0).getMensaje());
    }
}
