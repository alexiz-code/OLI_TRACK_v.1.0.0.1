package com.example.backend.service;

import com.example.backend.model.*;
import java.util.*;

final class ColaOperativa {
    private ColaOperativa() {}

    record Parada(Pedido pedido, EntregaParcial entrega) {
        Date asignada() { return entrega == null ? pedido.getAsignadoEn() : entrega.getAsignadoEn(); }
        String id() { return entrega == null ? pedido.getId() : entrega.getId(); }
        boolean activa() {
            return entrega == null ? pedido.getEstado() == EstadoPedido.EN_CAMINO
                    : entrega.getEstado() == EstadoEntregaParcial.EN_CAMINO;
        }
    }

    static boolean vigente(Pedido pedido) {
        return pedido.getEstado() != EstadoPedido.ENTREGADO && pedido.getEstado() != EstadoPedido.CANCELADO;
    }

    static List<Parada> ordenar(List<Pedido> pedidos, List<EntregaParcial> entregas, Map<String, Pedido> padres) {
        var fechas = Comparator.nullsLast(Comparator.<Date>naturalOrder());
        var individuales = new ArrayDeque<>(pedidos.stream().filter(ColaOperativa::vigente)
                .filter(p -> p.getModalidadReparto() != ModalidadReparto.MULTIPLE)
                .filter(p -> p.getEstado() == EstadoPedido.EN_CAMINO || p.getEstado() == EstadoPedido.CONFIRMADO
                        || p.getEstado() == EstadoPedido.EN_PREPARACION)
                .sorted(Comparator.comparing(Pedido::getOrdenEntrega, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Pedido::getCreadoEn, fechas).thenComparing(Pedido::getId))
                .map(p -> new Parada(p, null)).toList());
        var parciales = new ArrayDeque<>(entregas.stream()
                .filter(e -> e.getEstado() == EstadoEntregaParcial.EN_CAMINO || e.getEstado() == EstadoEntregaParcial.ASIGNADA
                        || e.getEstado() == EstadoEntregaParcial.PREPARADA)
                .filter(e -> padres.containsKey(e.getPedidoId()) && vigente(padres.get(e.getPedidoId())))
                .map(e -> new Parada(padres.get(e.getPedidoId()), e))
                .sorted(Comparator.comparing(Parada::asignada, fechas).thenComparing(Parada::id)).toList());

        List<Parada> resultado = new ArrayList<>();
        individuales.stream().filter(Parada::activa).forEach(resultado::add);
        parciales.stream().filter(Parada::activa).forEach(resultado::add);
        individuales.removeIf(Parada::activa);
        parciales.removeIf(Parada::activa);
        // El iniciador compara la cabeza de las dos colas, no las mezcla por fecha.
        while (!individuales.isEmpty() && !parciales.isEmpty()) {
            resultado.add(fechas.compare(parciales.peek().asignada(), individuales.peek().asignada()) <= 0
                    ? parciales.remove() : individuales.remove());
        }
        resultado.addAll(individuales);
        resultado.addAll(parciales);
        return resultado;
    }
}
