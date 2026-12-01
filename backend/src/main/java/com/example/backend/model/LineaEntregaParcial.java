package com.example.backend.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class LineaEntregaParcial {
    private String productoId;
    private int cantidadAsignada;
    private int cantidadEntregada;
}
