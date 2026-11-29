package com.example.backend.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    @Test
    void resuelveCampoLegadoSinConvertirDesconocidosEnDisponibles() {
        assertEquals("DISPONIBLE", EstadoOperativoVehiculo.resolver(null, "disponible"));
        assertEquals("MANTENIMIENTO", EstadoOperativoVehiculo.resolver(null, "MANTENIMIENTO"));
        assertEquals("DISPONIBLE", EstadoOperativoVehiculo.resolver("disponible", "MANTENIMIENTO"));
        assertEquals("ESTADO_ANTIGUO", EstadoOperativoVehiculo.resolver(null, "estado_antiguo"));
        assertNull(EstadoOperativoVehiculo.resolver(null, null));
        assertFalse(EstadoOperativoVehiculo.permiteAsignacion(
                EstadoOperativoVehiculo.resolver(null, "ACTIVO")));
    }
}
