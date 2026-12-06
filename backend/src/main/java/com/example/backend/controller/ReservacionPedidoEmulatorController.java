package com.example.backend.controller;

import com.example.backend.dto.ReservacionPedidoDTO;
import com.example.backend.service.ReservacionPedidoService;
import com.example.backend.config.EmulatorClock;
import com.example.backend.service.ReservacionPedidoScheduler;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import reactor.core.publisher.Mono;

import java.time.Instant;

/** Deterministic clock hook available only with the local Firebase Emulator profile. */
@RestController
@RequestMapping("/api/reservaciones-pedido/test")
@Profile("emulator")
@ConditionalOnProperty(name = "app.reservaciones.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class ReservacionPedidoEmulatorController {
    private final ReservacionPedidoService service;
    private final EmulatorClock clock;
    private final ReservacionPedidoScheduler scheduler;
    public ReservacionPedidoEmulatorController(ReservacionPedidoService service, EmulatorClock clock, ReservacionPedidoScheduler scheduler) { this.service = service; this.clock = clock; this.scheduler = scheduler; }

    /** Moves the clock only; the scheduled job remains responsible for activation. */
    @PutMapping("/reloj")
    @PreAuthorize("hasAnyRole('ADMINISTRADOR','SUPERVISOR')")
    public Mono<Void> fijarReloj(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant ahora) {
        clock.setInstant(ahora);
        return Mono.empty();
    }

    @GetMapping("/scheduler")
    @PreAuthorize("hasAnyRole('ADMINISTRADOR','SUPERVISOR')")
    public Mono<java.util.Map<String, Object>> estadoScheduler() {
        return Mono.just(java.util.Map.of("ejecuciones", scheduler.getEjecuciones(), "ahora", clock.instant().toString()));
    }

    @PostMapping("/activar")
    @PreAuthorize("hasAnyRole('ADMINISTRADOR','SUPERVISOR')")
    public Mono<Void> activar(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant ahora,
            @RequestParam(required = false) String id) {
        return id == null || id.isBlank() ? service.activarPendientes(ahora)
                : service.activar(id, ahora).then();
    }
}
