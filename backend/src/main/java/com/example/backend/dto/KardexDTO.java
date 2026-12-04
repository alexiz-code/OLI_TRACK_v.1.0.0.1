package com.example.backend.dto;

import com.example.backend.model.TipoMovimiento;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

public class KardexDTO {

    private KardexDTO() {
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Response {
        private String id;
        private String productoId;
        private TipoMovimiento tipoMovimiento;
        private int cantidad;
        private int stockAnterior;
        private int stockNuevo;
        private String motivo;
        private Date creadoEn;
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
    }
}
