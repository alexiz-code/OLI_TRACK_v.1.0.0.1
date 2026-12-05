package com.example.backend.controller;

import com.example.backend.exception.ApiException;
import com.example.backend.security.SecurityContextUtils;
import com.example.backend.service.AlertasOperativas;
import com.example.backend.service.OperacionesService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/operaciones")
@PreAuthorize("hasAnyRole('ADMINISTRADOR', 'SUPERVISOR')")
@RequiredArgsConstructor
public class OperacionesController {
    private final OperacionesService operaciones;
    private final AlertasOperativas alertas;

    @GetMapping("/cola")
    public Mono<OperacionesService.Seguimiento> cola() { return operaciones.seguimiento(); }

    @GetMapping("/pedidos/{id}/historial")
    public Mono<List<OperacionesService.Evento>> historial(@PathVariable String id) {
        return SecurityContextUtils.usuarioActual().flatMap(u -> operaciones.historial(id, u.getUid(), u.getRol()));
    }

    @GetMapping("/turno")
    public Mono<OperacionesService.Turno> turno(@RequestParam LocalDate fecha,
            @RequestParam String repartidorId, @RequestParam String vehiculoId) {
        return operaciones.leerTurno(fecha, repartidorId, vehiculoId);
    }

    @GetMapping("/turno/vehiculos")
    public Mono<List<String>> vehiculosTurno(@RequestParam LocalDate fecha, @RequestParam String repartidorId) {
        return operaciones.vehiculosTurno(fecha, repartidorId);
    }

    @PutMapping("/turno")
    public Mono<OperacionesService.Turno> cerrar(@RequestParam LocalDate fecha,
            @RequestParam String repartidorId, @RequestParam String vehiculoId,
            @RequestBody OperacionesService.Declaracion declaracion) {
        return SecurityContextUtils.usuarioActual()
                .flatMap(u -> operaciones.cerrar(fecha, repartidorId, vehiculoId, declaracion, u.getUid()));
    }

    @GetMapping("/calidad-eta")
    public Mono<List<OperacionesService.ComparacionEta>> calidad(@RequestParam LocalDate desde, @RequestParam LocalDate hasta) {
        if (hasta.isBefore(desde) || hasta.isAfter(desde.plusDays(366)))
            return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "Elige un rango válido de hasta 367 días."));
        return operaciones.calidad(desde, hasta);
    }

    @GetMapping("/alertas")
    public Mono<List<AlertasOperativas.Alerta>> alertas() { return alertas.activas(); }
}
