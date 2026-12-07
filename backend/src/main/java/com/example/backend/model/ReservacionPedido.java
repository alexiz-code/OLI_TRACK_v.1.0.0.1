package com.example.backend.model;

import com.google.cloud.firestore.annotation.DocumentId;
import com.google.cloud.firestore.annotation.ServerTimestamp;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;

/** Future delivery reservation. It is deliberately separate from dispatch orders/queues. */
@Data
@NoArgsConstructor
public class ReservacionPedido implements EntidadFirestore {
    @DocumentId private String id;
    private String clienteId;
    private String creadoPorUid;
    private String idempotencyKey;
    private List<Linea> productos;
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
    private String tokenActivacion;
    private Date leaseActivacionHasta;
    private Date ultimoIntentoActivacion;
    private Date activadoEn;
    @ServerTimestamp private Date creadoEn;

    @Data @NoArgsConstructor
    public static class Linea {
        private String productoId;
        private String nombreProducto;
        private Integer cantidad;
        private BigDecimal precioUnitario;
        private BigDecimal subtotal;
    }
}
