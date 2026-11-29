package com.example.backend.controller;

import com.example.backend.security.CloudSchedulerOidcVerifier;
import com.example.backend.service.PedidoAssignmentScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PedidoAssignmentJobControllerTest {
    private static final String VALID_BEARER = "Bearer signed-google-oidc-token";

    @Test
    void configurationMissingFailsClosed() {
        PedidoAssignmentScheduler scheduler = mock(PedidoAssignmentScheduler.class);
        CloudSchedulerOidcVerifier verifier = mock(CloudSchedulerOidcVerifier.class);
        PedidoAssignmentJobController controller = new PedidoAssignmentJobController(scheduler, verifier);
        when(verifier.isConfigured()).thenReturn(false);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                controller.reintentar(VALID_BEARER).block().getStatusCode());
        verify(scheduler, never()).iniciarReintentoExterno();
    }

    @Test
    void missingMalformedAndInvalidTokensAreRejected() {
        PedidoAssignmentScheduler scheduler = mock(PedidoAssignmentScheduler.class);
        CloudSchedulerOidcVerifier verifier = mock(CloudSchedulerOidcVerifier.class);
        PedidoAssignmentJobController controller = new PedidoAssignmentJobController(scheduler, verifier);
        when(verifier.isConfigured()).thenReturn(true);
        when(verifier.isValid("invalid")).thenReturn(false);

        assertEquals(HttpStatus.UNAUTHORIZED, controller.reintentar(null).block().getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, controller.reintentar("Basic invalid").block().getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, controller.reintentar("Bearer ").block().getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, controller.reintentar("Bearer invalid").block().getStatusCode());
        verify(scheduler, never()).iniciarReintentoExterno();
    }

    @Test
    void validOidcIdentityStartsTheExistingRetryFlow() {
        PedidoAssignmentScheduler scheduler = mock(PedidoAssignmentScheduler.class);
        CloudSchedulerOidcVerifier verifier = mock(CloudSchedulerOidcVerifier.class);
        PedidoAssignmentJobController controller = new PedidoAssignmentJobController(scheduler, verifier);
        when(verifier.isConfigured()).thenReturn(true);
        when(verifier.isValid("signed-google-oidc-token")).thenReturn(true);
        when(scheduler.iniciarReintentoExterno()).thenReturn(Mono.empty());

        assertEquals(HttpStatus.ACCEPTED,
                controller.reintentar(VALID_BEARER).block().getStatusCode());
        verify(scheduler).iniciarReintentoExterno();
    }
}
