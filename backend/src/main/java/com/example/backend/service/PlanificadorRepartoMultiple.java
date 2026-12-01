package com.example.backend.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Selección limitada y determinista: minimiza motos y luego ETA acumulada. */
public final class PlanificadorRepartoMultiple {
    private static final int MAX_CANDIDATOS = 12;
    private static final int MAX_COMBINACIONES = 50_000;

    private PlanificadorRepartoMultiple() { }

    public record Candidato(String repartidorId, String vehiculoId, double etaMinutos,
                            Map<String, Integer> stockDisponible) { }
    public record Asignacion(String repartidorId, String vehiculoId, double etaMinutos,
                             Map<String, Integer> cantidades) { }
    private record Resultado(List<Candidato> candidatos, double etaTotal) { }

    public static List<Asignacion> planificar(Map<String, Integer> solicitado, List<Candidato> candidatos) {
        if (solicitado == null || solicitado.isEmpty()) return List.of();
        if (solicitado.values().stream().anyMatch(cantidad -> cantidad == null || cantidad <= 0)) return List.of();
        List<Candidato> elegibles = candidatos == null ? List.of() : candidatos.stream()
                .filter(c -> c != null && c.stockDisponible() != null)
                .sorted(Comparator.comparingDouble(Candidato::etaMinutos)
                        .thenComparing(Candidato::repartidorId))
                .limit(MAX_CANDIDATOS).toList();
        for (int cantidadMotos = 1; cantidadMotos <= elegibles.size(); cantidadMotos++) {
            Resultado mejor = buscar(solicitado, elegibles, cantidadMotos);
            if (mejor != null) return distribuir(solicitado, mejor.candidatos());
        }
        return List.of();
    }

    private static Resultado buscar(Map<String, Integer> pedido, List<Candidato> candidatos, int objetivo) {
        Contador contador = new Contador();
        return combinar(pedido, candidatos, 0, objetivo, new ArrayList<>(), null, contador);
    }

    private static Resultado combinar(Map<String, Integer> pedido, List<Candidato> todos, int inicio,
                                       int faltan, List<Candidato> actual, Resultado mejor, Contador contador) {
        if (++contador.estados > MAX_COMBINACIONES) return mejor;
        if (faltan == 0) {
            if (!cubre(pedido, actual)) return mejor;
            double eta = actual.stream().mapToDouble(Candidato::etaMinutos).sum();
            return mejor == null || eta < mejor.etaTotal() ? new Resultado(List.copyOf(actual), eta) : mejor;
        }
        for (int i = inicio; i <= todos.size() - faltan && contador.estados < MAX_COMBINACIONES; i++) {
            actual.add(todos.get(i));
            mejor = combinar(pedido, todos, i + 1, faltan - 1, actual, mejor, contador);
            actual.remove(actual.size() - 1);
        }
        return mejor;
    }

    private static boolean cubre(Map<String, Integer> pedido, List<Candidato> candidatos) {
        for (var demanda : pedido.entrySet()) {
            long total = 0;
            for (Candidato candidato : candidatos) total += Math.max(0,
                    candidato.stockDisponible().getOrDefault(demanda.getKey(), 0));
            if (total < demanda.getValue()) return false;
        }
        return true;
    }

    private static List<Asignacion> distribuir(Map<String, Integer> solicitado, List<Candidato> seleccionados) {
        List<Candidato> ordenados = seleccionados.stream()
                .sorted(Comparator.comparingDouble(Candidato::etaMinutos)
                        .thenComparing(Candidato::repartidorId)).toList();
        Map<String, Map<String, Integer>> reparto = new LinkedHashMap<>();
        for (Candidato candidato : ordenados) reparto.put(candidato.repartidorId(), new LinkedHashMap<>());
        for (var demanda : solicitado.entrySet()) {
            int pendiente = demanda.getValue();
            for (Candidato candidato : ordenados) {
                int asignable = Math.min(pendiente, Math.max(0,
                        candidato.stockDisponible().getOrDefault(demanda.getKey(), 0)));
                if (asignable > 0) reparto.get(candidato.repartidorId()).put(demanda.getKey(), asignable);
                pendiente -= asignable;
            }
            if (pendiente != 0) return List.of();
        }
        return ordenados.stream().filter(c -> !reparto.get(c.repartidorId()).isEmpty())
                .map(c -> new Asignacion(c.repartidorId(), c.vehiculoId(), c.etaMinutos(),
                        Map.copyOf(reparto.get(c.repartidorId())))).toList();
    }

    private static final class Contador { private int estados; }
}
