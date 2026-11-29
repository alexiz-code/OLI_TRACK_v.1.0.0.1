package com.example.backend.controller;

import com.example.backend.security.CloudSchedulerOidcVerifier;
import com.example.backend.service.PedidoAssignmentScheduler;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Entrada limitada a la identidad OIDC dedicada de Cloud Scheduler. */
@RestController
@RequestMapping("/internal/jobs/pedidos")
public class PedidoAssignmentJobController {
    private final PedidoAssignmentScheduler scheduler;
    private final CloudSchedulerOidcVerifier oidcVerifier;

    public PedidoAssignmentJobController(PedidoAssignmentScheduler scheduler,
                                         CloudSchedulerOidcVerifier oidcVerifier) {
        this.scheduler = scheduler;
        this.oidcVerifier = oidcVerifier;
    }

    @PostMapping("/reintentar")
    public Mono<ResponseEntity<Void>> reintentar(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!oidcVerifier.isConfigured()) {
            return Mono.just(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build());
        }
        String token = extraerBearer(authorization);
        if (token == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        return Mono.fromCallable(() -> oidcVerifier.isValid(token))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(valid -> valid
                        ? scheduler.iniciarReintentoExterno()
                                .thenReturn(ResponseEntity.accepted().<Void>build())
                        : Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()));
    }

    private String extraerBearer(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) return null;
        String token = authorization.substring(7).trim();
        return token.isEmpty() || token.chars().anyMatch(Character::isWhitespace) ? null : token;
    }
}
