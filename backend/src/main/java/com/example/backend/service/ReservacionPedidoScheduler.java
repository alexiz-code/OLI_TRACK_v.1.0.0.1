package com.example.backend.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.time.Clock;
import reactor.core.publisher.Mono;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.atomic.AtomicLong;

@Component
@ConditionalOnProperty(name = "app.reservaciones.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class ReservacionPedidoScheduler {
    private static final Logger log = LoggerFactory.getLogger(ReservacionPedidoScheduler.class);
    private final ReservacionPedidoService reservaciones;
    private final Clock clock;
    private final AtomicLong ejecuciones = new AtomicLong();

    public ReservacionPedidoScheduler(ReservacionPedidoService reservaciones, Clock clock) {
        this.reservaciones = reservaciones;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.reservaciones.intervalo-ms:30000}")
    public void activarVencidas() {
        ejecuciones.incrementAndGet();
        Mono.defer(() -> reservaciones.activarPendientes(clock.instant()))
                .doOnError(error -> log.warn("No se pudo revisar la cola de reservaciones", error))
                .onErrorResume(error -> Mono.empty()).subscribe();
    }

    public long getEjecuciones() { return ejecuciones.get(); }
}
