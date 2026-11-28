package com.example.backend.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EstadoOperativoVehiculoTest {
    @Test
    void admiteVehiculosDisponiblesYEnRepartoPeroBloqueaEstadosNoSeguros() {
        assertTrue(EstadoOperativoVehiculo.permiteAsignacion("DISPONIBLE"));
        assertTrue(EstadoOperativoVehiculo.permiteAsignacion("EN_REPARTO"));
        assertFalse(EstadoOperativoVehiculo.permiteAsignacion("MANTENIMIENTO"));
        assertFalse(EstadoOperativoVehiculo.permiteAsignacion("INACTIVO"));
        assertFalse(EstadoOperativoVehiculo.permiteAsignacion("PENDIENTE_REVISION"));
        assertFalse(EstadoOperativoVehiculo.permiteAsignacion("BLOQUEADO"));
        assertFalse(EstadoOperativoVehiculo.permiteAsignacion(null));
    }
}
