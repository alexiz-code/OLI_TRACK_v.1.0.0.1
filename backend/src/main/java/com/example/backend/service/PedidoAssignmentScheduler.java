package com.example.backend.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.context.event.EventListener;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Duration;

/** Reprocesa pedidos persistidos sin bloquear el hilo del scheduler de Spring. */
@Component
public class PedidoAssignmentScheduler {
    private static final Logger log = LoggerFactory.getLogger(PedidoAssignmentScheduler.class);
    private final PedidoService pedidoService;
    private Sinks.One<Void> ejecucionActiva;

    @Value("${app.pedidos.reintento-timeout-segundos:120}")
    private long timeoutEjecucionSegundos = 120;

    public PedidoAssignmentScheduler(PedidoService pedidoService) {
        this.pedidoService = pedidoService;
    }

    @Scheduled(initialDelayString = "${app.pedidos.reintento-inicial-ms:30000}",
            fixedDelayString = "${app.pedidos.reintento-ms:30000}")
    public void reintentarPendientesPersistidos() {
        iniciarReintento("scheduler-local").subscribe(
                ignored -> { }, error -> log.error("Falló el reintento local de pedidos", error));
    }

    /** Permite disparar el mismo trabajo desde Cloud Scheduler sin crear otro flujo de asignación. */
    public Mono<Void> iniciarReintentoExterno() {
        return iniciarReintento("cloud-scheduler");
    }

    @EventListener
    public void reevaluarTrasCambioDeElegibilidad(ReevaluarColaPedidosEvent event) {
        pedidoService.reevaluarColaPendientePorEvento().subscribe(
                ignored -> { },
                error -> log.error("Falló la reevaluación de la cola por evento motivo={}", event.motivo(), error));
    }

    private synchronized Mono<Void> iniciarReintento(String origen) {
        if (ejecucionActiva != null) {
            log.debug("Reintento de pedidos omitido origen={} causa=EJECUCION_EN_CURSO", origen);
            return ejecucionActiva.asMono();
        }

        Sinks.One<Void> completion = Sinks.one();
        ejecucionActiva = completion;
        Mono.defer(pedidoService::asignarPedidosSinRepartidor)
                .timeout(Duration.ofSeconds(Math.max(1L, timeoutEjecucionSegundos)))
                .doOnSuccess(ignored -> log.debug("Reintento de pedidos finalizado origen={}", origen))
                .doOnError(error -> log.error("Falló el reintento de pedidos origen={}", origen, error))
                .doFinally(signal -> liberarEjecucion(completion))
                .subscribe(ignored -> completion.tryEmitEmpty(), completion::tryEmitError,
                        () -> completion.tryEmitEmpty());
        return completion.asMono();
    }

    private synchronized void liberarEjecucion(Sinks.One<Void> completion) {
        if (ejecucionActiva == completion) ejecucionActiva = null;
    }
}
