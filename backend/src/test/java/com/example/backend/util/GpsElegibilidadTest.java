package com.example.backend.util;

import com.example.backend.model.Ubicacion;
import org.junit.jupiter.api.Test;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GpsElegibilidadTest {
    @Test
    void requiereCoordenadasValidasYActualizadas() {
        assertTrue(GpsElegibilidad.ubicacionReciente(new Ubicacion(-13.1, -74.2), 10));
        assertFalse(GpsElegibilidad.ubicacionReciente(new Ubicacion(-13.1, -74.2, null), 10));
        assertFalse(GpsElegibilidad.ubicacionReciente(new Ubicacion(-13.1, -74.2,
                new Date(System.currentTimeMillis() - 11 * 60_000L)), 10));
        assertFalse(GpsElegibilidad.ubicacionReciente(new Ubicacion(100.0, -74.2), 10));
    }
}
