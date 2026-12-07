package com.example.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Date;
import java.util.List;

public final class ReservacionPedidoDTO {
    private ReservacionPedidoDTO() { }
    @Data @NoArgsConstructor
    public static class Request {
        @NotBlank private String idempotencyKey;
        @NotNull private LocalDate fechaEntrega;
        @NotNull private LocalTime horaEntrega;
        private String metodoPago;
        private String direccionEntrega;
        private String distritoEntrega;
        @NotEmpty @Valid private List<LineaRequest> productos;
    }
    @Data @NoArgsConstructor
    public static class LineaRequest {
        @NotBlank private String productoId;
        @NotNull @Min(1) private Integer cantidad;
    }
    @Data @NoArgsConstructor
    public static class Response {
        private String id;
        private String clienteId;
        private List<LineaResponse> productos;
        private String fechaEntrega;
        private String horaEntrega;
        private String zonaHoraria;
        private String direccionEntrega;
        private String distritoEntrega;
        private String metodoPago;
        private BigDecimal totalReferencial;
        private String estado;
        private String pedidoId;
        private String numeroPedido;
        private String codigoMotivoPendiente;
        private String motivoPendiente;
        private Date creadoEn;
    }
    @Data @NoArgsConstructor
    public static class LineaResponse {
        private String productoId;
        private String nombreProducto;
        private Integer cantidad;
        private BigDecimal precioUnitario;
        private BigDecimal subtotal;
    }
}
