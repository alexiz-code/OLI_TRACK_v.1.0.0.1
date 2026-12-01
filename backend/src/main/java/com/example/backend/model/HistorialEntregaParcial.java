package com.example.backend.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class HistorialEntregaParcial {
    private EstadoEntregaParcial estado;
    private Date fecha;
    private String usuarioId;
    private String comentario;
}
