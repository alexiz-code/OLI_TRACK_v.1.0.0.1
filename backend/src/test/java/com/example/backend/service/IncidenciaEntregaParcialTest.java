package com.example.backend.service;

import com.example.backend.dto.IncidenciaDTO;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.mapper.EntityMapper;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.Incidencia;
import com.example.backend.model.Pedido;
import com.example.backend.model.TipoIncidencia;
import com.example.backend.repository.EntregaParcialRepository;
import com.example.backend.repository.IncidenciaRepository;
import com.example.backend.repository.PedidoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IncidenciaEntregaParcialTest {
    private final IncidenciaRepository incidenciaRepository = mock(IncidenciaRepository.class);
    private final PedidoRepository pedidoRepository = mock(PedidoRepository.class);
    private final EntregaParcialRepository entregaParcialRepository = mock(EntregaParcialRepository.class);
    private IncidenciaService service;

    @BeforeEach
    void setUp() {
        service = new IncidenciaService(incidenciaRepository, pedidoRepository, new EntityMapper(),
                null, null, null, entregaParcialRepository, null, null);
    }

    @Test
    void repartidorAsignadoPuedeReportarIncidenciaEnSuEntregaParcial() {
        Pedido pedido = new Pedido();
        pedido.setId("pedido-multiple");
        EntregaParcial entrega = new EntregaParcial();
        entrega.setId("entrega-conductor-a");
        entrega.setPedidoId(pedido.getId());
        entrega.setRepartidorId("conductor-a");
        entrega.setEstado(EstadoEntregaParcial.EN_CAMINO);

        when(pedidoRepository.findById(pedido.getId())).thenReturn(Mono.just(pedido));
        when(entregaParcialRepository.findByPedidoId(pedido.getId())).thenReturn(Flux.just(entrega));
        when(incidenciaRepository.save(any(Incidencia.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.registrar("conductor-a", new IncidenciaDTO.CrearRequest(
                        pedido.getId(), TipoIncidencia.MECANICA, "Incidencia sintética")))
                .assertNext(response -> assertEquals(pedido.getId(), response.getPedidoId()))
                .verifyComplete();

        org.mockito.ArgumentCaptor<Incidencia> guardada = org.mockito.ArgumentCaptor.forClass(Incidencia.class);
        verify(incidenciaRepository).save(guardada.capture());
        assertEquals("entrega-conductor-a", guardada.getValue().getEntregaParcialId());
    }

    @Test
    void repartidorDeOtraEntregaNoPuedeReportarIncidencia() {
        Pedido pedido = new Pedido();
        pedido.setId("pedido-multiple");
        EntregaParcial entrega = new EntregaParcial();
        entrega.setId("entrega-conductor-a");
        entrega.setPedidoId(pedido.getId());
        entrega.setRepartidorId("conductor-a");
        entrega.setEstado(EstadoEntregaParcial.EN_CAMINO);

        when(pedidoRepository.findById(pedido.getId())).thenReturn(Mono.just(pedido));
        when(entregaParcialRepository.findByPedidoId(pedido.getId())).thenReturn(Flux.just(entrega));

        StepVerifier.create(service.registrar("conductor-b", new IncidenciaDTO.CrearRequest(
                        pedido.getId(), TipoIncidencia.MECANICA, "Incidencia sintética")))
                .expectError(OperacionInvalidaException.class)
                .verify();

        verify(incidenciaRepository, never()).save(any(Incidencia.class));
    }
}
