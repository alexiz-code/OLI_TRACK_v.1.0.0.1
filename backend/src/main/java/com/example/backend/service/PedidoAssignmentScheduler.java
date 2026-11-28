package com.example.backend.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Reprocesa pedidos persistidos que siguen sin asignación después de un reinicio o falta de recursos. */
@Component
public class PedidoAssignmentScheduler {
    private static final Logger log = LoggerFactory.getLogger(PedidoAssignmentScheduler.class);
    private final PedidoService pedidoService;

    public PedidoAssignmentScheduler(PedidoService pedidoService) {
        this.pedidoService = pedidoService;
    }

    @Scheduled(initialDelayString = "${app.pedidos.reintento-inicial-ms:30000}",
            fixedDelayString = "${app.pedidos.reintento-ms:30000}")
    public void reintentarPendientesPersistidos() {
        try {
            pedidoService.asignarPedidosSinRepartidor().block(Duration.ofMinutes(4));
        } catch (RuntimeException error) {
            log.error("Falló la reevaluación de pedidos sin asignar", error);
        }
    }
}
