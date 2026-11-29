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

    /** Código interno para explicar por qué un vehículo no pasó la política de asignación. */
    public static String codigoRechazo(String estado) {
        return switch (normalizar(estado)) {
            case "MANTENIMIENTO", "EN_MANTENIMIENTO" -> "VEHICULO_MANTENIMIENTO";
            case "INACTIVO" -> "VEHICULO_INACTIVO";
            case "BLOQUEADO", "PENDIENTE_REVISION", "BLOQUEADO_INCIDENCIA" -> "VEHICULO_BLOQUEADO";
            case "DISPONIBLE", "EN_REPARTO" -> "OK";
            default -> "ESTADO_VEHICULO_INVALIDO";
        };
    }

    public static String normalizar(String estado) {
        return estado == null ? "" : estado.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Compatibilidad de lectura para documentos antiguos que guardaban el estado
     * en `estado`. Un valor desconocido se conserva como desconocido para que las
     * reglas de elegibilidad lo rechacen; nunca se infiere DISPONIBLE de `activo`.
     */
    public static String resolver(String estadoOperativo, String estadoLegado) {
        String canonico = normalizar(estadoOperativo);
        if (!canonico.isBlank()) return canonico;
        String legado = normalizar(estadoLegado);
        return legado.isBlank() ? null : legado;
    }
}
