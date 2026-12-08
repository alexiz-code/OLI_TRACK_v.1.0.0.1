package com.example.backend.util;

import com.example.backend.model.Ubicacion;

import java.time.Duration;
import java.util.Date;

/** Validación compartida de coordenadas recientes del repartidor. */
public final class GpsElegibilidad {
    private GpsElegibilidad() { }

    public static boolean coordenadasValidas(Ubicacion ubicacion) {
        return ubicacion != null && ubicacion.getLatitud() != null && ubicacion.getLongitud() != null
                && Double.isFinite(ubicacion.getLatitud()) && Double.isFinite(ubicacion.getLongitud())
                && Math.abs(ubicacion.getLatitud()) <= 90 && Math.abs(ubicacion.getLongitud()) <= 180;
    }

    public static boolean ubicacionReciente(Ubicacion ubicacion, long edadMaximaMinutos) {
        if (!coordenadasValidas(ubicacion)) return false;
        Date actualizado = ubicacion.getActualizadoEn();
        if (actualizado == null || edadMaximaMinutos < 1) return false;
        long edadMs = System.currentTimeMillis() - actualizado.getTime();
        return edadMs >= -Duration.ofMinutes(1).toMillis()
                && edadMs <= Duration.ofMinutes(edadMaximaMinutos).toMillis();
    }
}
