package com.example.backend.exception;

/** Motivo estructurado por el que el motor automático debe dejar un pedido en espera. */
public class AsignacionPendienteException extends OperacionInvalidaException {
    private final String codigo;

    public AsignacionPendienteException(String codigo, String mensaje) {
        super(mensaje);
        this.codigo = codigo;
    }

    public String getCodigo() {
        return codigo;
    }
}
