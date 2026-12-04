package com.example.backend.model;

/**
 * Tipo de movimiento aplicado sobre el stock de un producto.
 */
public enum TipoMovimiento {
    ENTRADA,
    SALIDA,
    AJUSTE,
    RESERVA,
    LIBERACION_RESERVA,
    TRANSFERENCIA_ENTRADA,
    TRANSFERENCIA_SALIDA,
    VENTA_LIBRE,
    SALDO_INICIAL
}
