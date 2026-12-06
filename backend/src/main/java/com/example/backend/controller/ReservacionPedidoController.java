package com.example.backend.controller;

import com.example.backend.dto.ReservacionPedidoDTO;
import com.example.backend.security.SecurityContextUtils;
import com.example.backend.service.ClienteService;
import com.example.backend.service.ReservacionPedidoService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/reservaciones-pedido")
public class ReservacionPedidoController {
    private final ReservacionPedidoService reservaciones;
    private final ClienteService clientes;
    public ReservacionPedidoController(ReservacionPedidoService reservaciones, ClienteService clientes) {
        this.reservaciones = reservaciones; this.clientes = clientes;
    }
    @PostMapping
    @PreAuthorize("hasRole('CLIENTE')")
    public Mono<ResponseEntity<ReservacionPedidoDTO.Response>> crearPropia(@Valid @RequestBody ReservacionPedidoDTO.Request request) {
        return SecurityContextUtils.usuarioActual().flatMap(user -> clientes.obtenerPorUsuarioId(user.getUid())
                .flatMap(cliente -> reservaciones.crear(cliente.getId(), user.getUid(), request)))
                .map(response -> ResponseEntity.status(HttpStatus.CREATED).body(response));
    }
    @GetMapping("/mias")
    @PreAuthorize("hasRole('CLIENTE')")
    public Flux<ReservacionPedidoDTO.Response> listarPropias() {
        return SecurityContextUtils.usuarioActual().flatMap(user -> clientes.obtenerPorUsuarioId(user.getUid()))
                .flatMapMany(cliente -> reservaciones.listarCliente(cliente.getId()));
    }
    @PostMapping("/cliente/{clienteId}")
    @PreAuthorize("hasAnyRole('ADMINISTRADOR','SUPERVISOR')")
    public Mono<ResponseEntity<ReservacionPedidoDTO.Response>> crearParaCliente(@PathVariable String clienteId,
            @Valid @RequestBody ReservacionPedidoDTO.Request request) {
        return SecurityContextUtils.usuarioActual().flatMap(user -> reservaciones.crear(clienteId, user.getUid(), request))
                .map(response -> ResponseEntity.status(HttpStatus.CREATED).body(response));
    }
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMINISTRADOR','SUPERVISOR')")
    public Flux<ReservacionPedidoDTO.Response> listarTodas() { return reservaciones.listarTodas(); }

    @PatchMapping("/{id}/cancelar")
    @PreAuthorize("hasAnyRole('CLIENTE','ADMINISTRADOR','SUPERVISOR')")
    public Mono<ReservacionPedidoDTO.Response> cancelar(@PathVariable String id) {
        return SecurityContextUtils.usuarioActual().flatMap(user -> reservaciones.cancelar(id, user.getUid(),
                user.getRol() == com.example.backend.model.Rol.ADMINISTRADOR
                        || user.getRol() == com.example.backend.model.Rol.SUPERVISOR));
    }
}
