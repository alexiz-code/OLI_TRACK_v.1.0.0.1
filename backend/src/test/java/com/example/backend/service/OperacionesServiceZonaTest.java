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
        pedido.setDireccionEntrega("Av. Mariscal Cáceres");
        pedido.setDistritoEntrega("San Juan Bautista");
        Zona zona = new Zona();
        zona.setNombre("Zona San Juan Bautista");
        zona.setDistrito("San Juan Bautista");

        assertEquals("Zona San Juan Bautista", OperacionesService.zonaVerificada(pedido, List.of(zona)));
        assertEquals("Zona no identificada", OperacionesService.zonaVerificada(pedido, List.of()));
        Zona duplicate = new Zona();
        duplicate.setNombre("Otra zona San Juan Bautista"); duplicate.setDistrito("San Juan Bautista");
        assertEquals("Zona no identificada", OperacionesService.zonaVerificada(pedido, List.of(zona, duplicate)));
    }

    @Test
    void legacyOrdersMayStillUseAnUnambiguousDistrictInAddress() {
        Pedido pedido = new Pedido();
        pedido.setDireccionEntrega("Jr. Los Álamos 123, San Juan Bautista");
        Zona zona = new Zona(); zona.setNombre("Zona San Juan Bautista"); zona.setDistrito("San Juan Bautista");
        assertEquals("Zona San Juan Bautista", OperacionesService.zonaVerificada(pedido, List.of(zona)));
        assertEquals("Zona no identificada", OperacionesService.zonaVerificada(pedido, List.of(zona, zona)));
    }
}
