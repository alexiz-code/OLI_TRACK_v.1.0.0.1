package com.example.backend.dto;

import com.example.backend.model.EstadoIncidencia;
import com.example.backend.model.TipoIncidencia;
import com.example.backend.model.HistorialIncidencia;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

public class IncidenciaDTO {

    private IncidenciaDTO() {
    }

    @Data
    @NoArgsConstructor
    public static class CrearRequest {

        @NotBlank(message = "El pedidoId es obligatorio")
        private String pedidoId;

        @NotNull(message = "El tipo de incidencia es obligatorio")
        private TipoIncidencia tipo;

        @NotBlank(message = "La descripción es obligatoria")
        private String descripcion;

        private String idempotencyKey;

        public CrearRequest(String pedidoId, TipoIncidencia tipo, String descripcion) {
            this.pedidoId = pedidoId;
            this.tipo = tipo;
            this.descripcion = descripcion;
        }

        public CrearRequest(String pedidoId, TipoIncidencia tipo, String descripcion, String idempotencyKey) {
            this(pedidoId, tipo, descripcion);
            this.idempotencyKey = idempotencyKey;
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AveriaVehiculoRequest {
        @NotNull private TipoIncidencia tipo;
        @NotBlank private String descripcion;
        @NotBlank private String gravedad;
        @NotNull private Boolean puedeContinuarTrabajando;
        private String observaciones;
        private Double latitud;
        private Double longitud;
        private java.util.List<String> evidencias;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GestionMantenimientoRequest {
        @NotBlank private String diagnostico;
        private String solucion;
        private String observaciones;
        private Double costoReparacion;
        private boolean finalizar;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CambiarEstadoRequest {
        @NotNull(message = "El estado actual esperado es obligatorio")
        private EstadoIncidencia estadoActual;
        @NotNull(message = "El estado es obligatorio")
        private EstadoIncidencia estado;
        @NotBlank(message = "El motivo del cambio es obligatorio")
        private String motivo;
        @NotBlank(message = "El identificador de operación es obligatorio")
        @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z0-9_-]{12,80}")
        private String operacionId;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AccionesResponse {
        private String incidenciaId;
        private EstadoIncidencia estadoActual;
        private java.util.List<AccionDisponible> acciones;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AccionDisponible {
        private EstadoIncidencia estadoDestino;
        private String etiqueta;
        private boolean disponible;
        private String motivoBloqueo;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Response {
        private String id;
        private String pedidoId;
        private String repartidorId;
        private TipoIncidencia tipo;
        private String descripcion;
        private EstadoIncidencia estado;
        private Date creadoEn;
        private Date cerradoEn;
        private String vehiculoId;
        private String gravedad;
        private Boolean puedeContinuarTrabajando;
        private String observaciones;
        private Double latitud;
        private Double longitud;
        private java.util.List<String> evidencias;
        private String diagnostico;
        private String solucion;
        private String autorizadoPor;
        private Double costoReparacion;
        private String entregaParcialId;
        private com.example.backend.model.EstadoEntregaParcial estadoEntrega;
        private java.util.List<HistorialIncidencia> historialCambios;
    }
}
