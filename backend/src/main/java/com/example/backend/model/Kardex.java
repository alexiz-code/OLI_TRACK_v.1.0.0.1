package com.example.backend.model;

import com.google.cloud.firestore.annotation.DocumentId;
import com.google.cloud.firestore.annotation.ServerTimestamp;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

/**
 * Documento de la colección "kardex". Cada registro es inmutable: una línea
 * por cada movimiento de stock, para trazabilidad histórica. Nunca se edita,
 * solo se crea.
 */
@Data
@NoArgsConstructor
public class Kardex implements EntidadFirestore {

    @DocumentId
    private String id;

    private String productoId;
    private TipoMovimiento tipoMovimiento;
    private int cantidad;
    private int stockAnterior;
    private int stockNuevo;
    private String motivo;

    /** ALMACEN_PRINCIPAL o MOTO. Campos nulos en los registros históricos legados. */
    private String ubicacionTipo;
    private String ubicacionId;
    private String vehiculoId;
    private String repartidorId;
    private int stockFisicoAnterior;
    private int stockFisicoNuevo;
    private int reservadoAnterior;
    private int reservadoNuevo;
    private int disponibleAnterior;
    private int disponibleNuevo;
    private String origenTipo;
    private String origenId;
    private String destinoTipo;
    private String destinoId;
    private String responsableId;
    private String referenciaTipo;
    private String referenciaId;
    private String pedidoId;
    private String entregaId;
    private String transferenciaId;
    private String operacionId;

    @ServerTimestamp
    private Date creadoEn;

    /** Constructor legado para mantener los registros existentes. */
    public Kardex(String id, String productoId, TipoMovimiento tipoMovimiento, int cantidad,
                  int stockAnterior, int stockNuevo, String motivo, Date creadoEn) {
        this.id = id;
        this.productoId = productoId;
        this.tipoMovimiento = tipoMovimiento;
        this.cantidad = cantidad;
        this.stockAnterior = stockAnterior;
        this.stockNuevo = stockNuevo;
        this.motivo = motivo;
        this.creadoEn = creadoEn;
    }
}
