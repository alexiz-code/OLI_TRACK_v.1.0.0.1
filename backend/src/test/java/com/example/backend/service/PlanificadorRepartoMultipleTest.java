package com.example.backend.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanificadorRepartoMultipleTest {
    @Test
    void distribuyeCincuentaEntreTresMotosMinimizandoMotos() {
        var plan = PlanificadorRepartoMultiple.planificar(Map.of("hielo", 50), List.of(
                candidato("r1", "v1", 3, Map.of("hielo", 20)),
                candidato("r2", "v2", 4, Map.of("hielo", 20)),
                candidato("r3", "v3", 5, Map.of("hielo", 10)),
                candidato("r4", "v4", 1, Map.of("hielo", 4))));

        assertEquals(3, plan.size());
        assertEquals(Map.of("hielo", 50), sumar(plan));
        assertEquals(20, plan.get(0).cantidades().get("hielo"));
        assertEquals(20, plan.get(1).cantidades().get("hielo"));
        assertEquals(10, plan.get(2).cantidades().get("hielo"));
    }

    @Test
    void dividePedidoEntreExactamenteDosMotos() {
        var plan = PlanificadorRepartoMultiple.planificar(Map.of("hielo", 25), List.of(
                candidato("r1", "v1", 2, Map.of("hielo", 10)),
                candidato("r2", "v2", 3, Map.of("hielo", 15)),
                candidato("r3", "v3", 1, Map.of("hielo", 4))));

        assertEquals(2, plan.size());
        assertEquals(Map.of("hielo", 25), sumar(plan));
    }

    @Test
    void dividePedidoEntreCuatroMotosCuandoNingunGrupoMenorAlcanza() {
        var plan = PlanificadorRepartoMultiple.planificar(Map.of("hielo", 40), List.of(
                candidato("r1", "v1", 1, Map.of("hielo", 10)),
                candidato("r2", "v2", 2, Map.of("hielo", 10)),
                candidato("r3", "v3", 3, Map.of("hielo", 10)),
                candidato("r4", "v4", 4, Map.of("hielo", 10)),
                candidato("r5", "v5", 0.5, Map.of("hielo", 2))));

        assertEquals(4, plan.size());
        assertEquals(Map.of("hielo", 40), sumar(plan));
    }

    @Test
    void combinaProductosDiferentesYEligeUnaMotaQuePuedeCubrirTodo() {
        var plan = PlanificadorRepartoMultiple.planificar(
                Map.of("hielo", 10, "bebida", 6), List.of(
                        candidato("r1", "v1", 2, Map.of("hielo", 10, "bebida", 6)),
                        candidato("r2", "v2", 1, Map.of("hielo", 10)),
                        candidato("r3", "v3", 2, Map.of("bebida", 6))));

        assertEquals(1, plan.size());
        assertEquals("r1", plan.get(0).repartidorId());
        assertEquals(Map.of("hielo", 10, "bebida", 6), plan.get(0).cantidades());
    }

    @Test
    void noCreaAsignacionParcialSiElStockCombinadoNoAlcanza() {
        var plan = PlanificadorRepartoMultiple.planificar(Map.of("hielo", 50), List.of(
                candidato("r1", "v1", 1, Map.of("hielo", 20)),
                candidato("r2", "v2", 2, Map.of("hielo", 10)),
                candidato("r3", "v3", 3, Map.of("hielo", 5))));

        assertTrue(plan.isEmpty());
    }

    private static PlanificadorRepartoMultiple.Candidato candidato(
            String repartidor, String vehiculo, double eta, Map<String, Integer> stock) {
        return new PlanificadorRepartoMultiple.Candidato(repartidor, vehiculo, eta, stock);
    }

    private static Map<String, Integer> sumar(List<PlanificadorRepartoMultiple.Asignacion> plan) {
        java.util.Map<String, Integer> total = new java.util.HashMap<>();
        plan.forEach(asignacion -> asignacion.cantidades().forEach(
                (producto, cantidad) -> total.merge(producto, cantidad, Integer::sum)));
        return total;
    }
}
