package com.example.backend.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test
    void diagnosticaEstadosNoElegiblesSinConfundirlosConOsrmOStock() {
        assertEquals("OK", EstadoOperativoVehiculo.codigoRechazo("EN_REPARTO"));
        assertEquals("VEHICULO_MANTENIMIENTO", EstadoOperativoVehiculo.codigoRechazo("MANTENIMIENTO"));
        assertEquals("VEHICULO_INACTIVO", EstadoOperativoVehiculo.codigoRechazo("INACTIVO"));
        assertEquals("VEHICULO_BLOQUEADO", EstadoOperativoVehiculo.codigoRechazo("BLOQUEADO"));
        assertEquals("ESTADO_VEHICULO_INVALIDO", EstadoOperativoVehiculo.codigoRechazo("EN_RUTA"));
    }
}
