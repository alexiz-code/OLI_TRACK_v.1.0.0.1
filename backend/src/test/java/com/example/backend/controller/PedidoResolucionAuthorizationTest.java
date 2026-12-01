package com.example.backend.controller;

import com.example.backend.dto.PedidoDTO;
import com.example.backend.model.Rol;
import com.example.backend.security.UsuarioAutenticado;
import com.example.backend.service.ClienteService;
import com.example.backend.service.PedidoService;
import com.example.backend.service.RepartidorService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PedidoResolucionAuthorizationTest {
    @Test
    void endpointPermiteAdministradorYSupervisorYRechazaClienteYRepartidor() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(TestConfig.class)) {
            PedidoController controller = context.getBean(PedidoController.class);
            PedidoService service = context.getBean(PedidoService.class);
            PedidoDTO.ResolverEntregaRequest request = new PedidoDTO.ResolverEntregaRequest(
                    "authorization-key-123", com.example.backend.model.AccionResolucionEntrega.REINTENTAR_MISMA_MOTO,
                    "Prueba autorización", true, null);
            when(service.resolverEntregaParcialFallida(eq("pedido"), eq("entrega"), any(), eq(request)))
                    .thenReturn(Mono.just(new PedidoDTO.Response()));

            for (Rol rol : List.of(Rol.ADMINISTRADOR, Rol.SUPERVISOR)) {
                StepVerifier.create(controller.resolverEntregaParcial("pedido", "entrega", request)
                                .contextWrite(ReactiveSecurityContextHolder.withAuthentication(authentication(rol))))
                        .expectNextCount(1).verifyComplete();
            }
            for (Rol rol : List.of(Rol.CLIENTE, Rol.REPARTIDOR)) {
                StepVerifier.create(controller.resolverEntregaParcial("pedido", "entrega", request)
                                .contextWrite(ReactiveSecurityContextHolder.withAuthentication(authentication(rol))))
                        .expectError(AccessDeniedException.class).verify();
            }
            verify(service, org.mockito.Mockito.times(2))
                    .resolverEntregaParcialFallida(eq("pedido"), eq("entrega"), any(), eq(request));
        }
    }

    private static UsernamePasswordAuthenticationToken authentication(Rol rol) {
        return new UsernamePasswordAuthenticationToken(new UsuarioAutenticado("uid", "test@example.test", rol), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + rol.name())));
    }

    @Configuration
    @EnableReactiveMethodSecurity
    static class TestConfig {
        @Bean PedidoService pedidoService() { return mock(PedidoService.class); }
        @Bean ClienteService clienteService() { return mock(ClienteService.class); }
        @Bean PedidoController pedidoController(PedidoService p, ClienteService c) {
            return new PedidoController(p, c, null);
        }
    }
}
