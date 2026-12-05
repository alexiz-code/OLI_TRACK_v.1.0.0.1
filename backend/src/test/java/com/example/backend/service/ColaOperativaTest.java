package com.example.backend.service;

import com.example.backend.model.*;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ColaOperativaTest {
    @Test
    void combinaColasSinCambiarElOrdenDeLosPedidosIndividuales() {
        Pedido primero = individual("primero", 1L, 30, EstadoPedido.CONFIRMADO);
        Pedido segundo = individual("segundo", 2L, 10, EstadoPedido.EN_PREPARACION);
        Pedido activo = individual("activo", 3L, 40, EstadoPedido.EN_CAMINO);
        Pedido padre = individual("padre", null, 0, EstadoPedido.EN_CAMINO);
        padre.setModalidadReparto(ModalidadReparto.MULTIPLE);
        EntregaParcial parte = new EntregaParcial();
        parte.setId("parte");
        parte.setPedidoId(padre.getId());
        parte.setAsignadoEn(new Date(20));
        parte.setEstado(EstadoEntregaParcial.ASIGNADA);

        var cola = ColaOperativa.ordenar(List.of(segundo, primero, activo), List.of(parte), Map.of(padre.getId(), padre));

        assertEquals(List.of("activo", "parte", "primero", "segundo"), cola.stream().map(ColaOperativa.Parada::id).toList());
    }

    @Test
    void omiteParadasResueltasYPartesDePedidosCancelados() {
        Pedido padre = individual("cancelado", null, 0, EstadoPedido.CANCELADO);
        EntregaParcial parte = new EntregaParcial();
        parte.setId("parte");
        parte.setPedidoId(padre.getId());
        parte.setEstado(EstadoEntregaParcial.EN_CAMINO);
        var cola = ColaOperativa.ordenar(List.of(), List.of(parte), Map.of(padre.getId(), padre));
        assertEquals(List.of(), cola);
    }

    private static Pedido individual(String id, Long orden, long asignado, EstadoPedido estado) {
        Pedido p = new Pedido();
        p.setId(id);
        p.setOrdenEntrega(orden);
        p.setCreadoEn(new Date(asignado));
        p.setAsignadoEn(new Date(asignado));
        p.setEstado(estado);
        return p;
    }
}
