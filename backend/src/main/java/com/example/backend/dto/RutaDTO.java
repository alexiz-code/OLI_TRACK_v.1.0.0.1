package com.example.backend.dto;

import java.util.List;

public record RutaDTO(
        String estado,
        Double distanciaKm,
        Double duracionMinutos,
        List<CoordenadaDTO> geometria,
        String repartidorId,
        String tipoEstimacion
) {
    public RutaDTO(String estado, Double distanciaKm, Double duracionMinutos,
                   List<CoordenadaDTO> geometria, String repartidorId) {
        this(estado, distanciaKm, duracionMinutos, geometria, repartidorId, "ESTIMACION_BASE");
    }
    public record CoordenadaDTO(double latitud, double longitud) {
    }
}
