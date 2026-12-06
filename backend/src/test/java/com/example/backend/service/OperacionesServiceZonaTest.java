package com.example.backend.service;

import com.example.backend.model.Pedido;
import com.example.backend.model.Zona;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OperacionesServiceZonaTest {
    @Test
    void identifiesOnlyAnExplicitlyMatchedDeliveryDistrict() {
        Pedido pedido = new Pedido();
        pedido.setDireccionEntrega("Jr. Los Alamos 123, San Juan Bautista");
        Zona zona = new Zona();
        zona.setNombre("Zona San Juan Bautista");
        zona.setDistrito("San Juan Bautista");

        assertEquals("Zona San Juan Bautista", OperacionesService.zonaVerificada(pedido, List.of(zona)));
        assertEquals("Zona no identificada", OperacionesService.zonaVerificada(pedido, List.of()));
    }
}
