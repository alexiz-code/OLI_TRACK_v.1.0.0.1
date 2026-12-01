package com.example.backend.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProgresoProductoPedido {
    private String productoId;
    private int cantidadSolicitada;
    private int cantidadAsignada;
    private int cantidadEntregada;
    private int cantidadPendiente;
}
