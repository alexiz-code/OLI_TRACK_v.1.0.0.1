package com.example.backend.model;

import com.google.cloud.firestore.annotation.DocumentId;
import com.google.cloud.firestore.annotation.IgnoreExtraProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@IgnoreExtraProperties
public class EntregaParcial implements EntidadFirestore {
    @DocumentId
    private String id;
    private String pedidoId;
    private String repartidorId;
    private String vehiculoId;
    private List<LineaEntregaParcial> productos = new ArrayList<>();
    private EstadoEntregaParcial estado = EstadoEntregaParcial.ASIGNADA;
    private String reservaId;
    private Date asignadoEn;
    private Double tiempoEstimadoMinutos;
    private Date inicioOperativoEn;
    private Date llegadaEn;
    private Date entregadoEn;
    private List<String> incidencias = new ArrayList<>();
    private String motivoEntregaFallida;
    private List<HistorialEntregaParcial> historialEstados = new ArrayList<>();
    private String operacionId;
    private List<ResolucionEntregaParcial> resoluciones = new ArrayList<>();
}
