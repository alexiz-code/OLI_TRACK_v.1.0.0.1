package com.example.backend.model;

import com.google.cloud.firestore.annotation.Exclude;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventarioVehiculoTest {
    @Test
    void disponibleEsCalculadoYNoSePersisteEnFirestore() throws Exception {
        InventarioVehiculo inventory = new InventarioVehiculo();
        inventory.setCargado(22);
        inventory.setReservado(0);
        inventory.setVendido(0);
        inventory.setEntregado(0);
        inventory.setDevuelto(0);

        assertEquals(22, inventory.getDisponible());
        assertTrue(InventarioVehiculo.class.getMethod("getDisponible").isAnnotationPresent(Exclude.class));
    }
}
