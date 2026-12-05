package com.example.backend.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class HistorialIncidencia {
    private EstadoIncidencia estado;
    private Date fecha;
    private String responsableId;
    private String motivo;
    private String operacionId;
}
