package com.example.backend.model;

import java.util.Locale;

/** Estados operativos que admiten nuevas asignaciones. */
public final class EstadoOperativoVehiculo {
    private EstadoOperativoVehiculo() { }

    public static boolean permiteAsignacion(String estado) {
        if (estado == null) return false;
        String normalizado = estado.trim().toUpperCase(Locale.ROOT);
        return "DISPONIBLE".equals(normalizado) || "EN_REPARTO".equals(normalizado);
    }

    public static String normalizar(String estado) {
        return estado == null ? "" : estado.trim().toUpperCase(Locale.ROOT);
    }
}
