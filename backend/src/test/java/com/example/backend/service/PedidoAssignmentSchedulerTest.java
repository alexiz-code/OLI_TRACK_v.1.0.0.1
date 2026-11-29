package com.example.backend.service;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PedidoAssignmentSchedulerTest {

    @Test
    void llamadasSimultaneasCompartenUnaEjecucionYNoBloqueanElCaller() {
        PedidoService pedidoService = mock(PedidoService.class);
        when(pedidoService.asignarPedidosSinRepartidor()).thenReturn(Mono.never());
        PedidoAssignmentScheduler scheduler = new PedidoAssignmentScheduler(pedidoService);

        scheduler.reintentarPendientesPersistidos();
        StepVerifier.create(scheduler.iniciarReintentoExterno())
                .expectSubscription()
                .thenCancel()
                .verify(Duration.ofSeconds(1));

        verify(pedidoService, times(1)).asignarPedidosSinRepartidor();
    }

    @Test
    void liberaLaEjecucionParaPermitirElSiguienteCiclo() {
        PedidoService pedidoService = mock(PedidoService.class);
        when(pedidoService.asignarPedidosSinRepartidor()).thenReturn(Mono.empty());
        PedidoAssignmentScheduler scheduler = new PedidoAssignmentScheduler(pedidoService);

        StepVerifier.create(scheduler.iniciarReintentoExterno()).verifyComplete();
        StepVerifier.create(scheduler.iniciarReintentoExterno()).verifyComplete();

        verify(pedidoService, times(2)).asignarPedidosSinRepartidor();
    }
}
