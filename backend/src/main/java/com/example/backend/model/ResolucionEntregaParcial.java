package com.example.backend.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;
import java.util.Map;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ResolucionEntregaParcial {
    private String id;
    private AccionResolucionEntrega accion;
    private String responsableId;
    private Date fecha;
    private String motivo;
    private Map<String, Integer> cantidades;
    private String vehiculoAnteriorId;
    private String vehiculoNuevoId;
    private boolean confirmacionFisica;
    private boolean transferenciaFisica;
    private String nuevaEntregaId;
}
