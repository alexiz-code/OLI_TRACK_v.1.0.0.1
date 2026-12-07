package com.example.backend.model;

import com.google.cloud.firestore.annotation.DocumentId;
import com.google.cloud.firestore.annotation.ServerTimestamp;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Documento de la colección "pedidos".
 * El detalle (productos y cantidades) vive en la colección aparte "detallePedidos",
 * relacionado mediante pedidoId.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Pedido implements EntidadFirestore {

    @DocumentId
    private String id;

    /** Número visible y estable; el ID Firestore sigue siendo la referencia interna. */
    private String numeroComercial;

    /** Referencia al documento en "clientes". */
    private String clienteId;

    /** Referencia al documento en "repartidores"; null hasta que se asigna uno. */
    private String repartidorId;

    /** Modalidad aditiva: los pedidos históricos sin este campo se interpretan como INDIVIDUAL. */
    private ModalidadReparto modalidadReparto = ModalidadReparto.INDIVIDUAL;
    private List<ProgresoProductoPedido> progresoProductos = new ArrayList<>();

    private EstadoPedido estado = EstadoPedido.PENDIENTE;
    private BigDecimal total;
    private String direccionEntrega;
    /** District is stored separately from the visible street/address for reliable reporting. */
    private String distritoEntrega;
    private Ubicacion ubicacionEntrega;
    private String observaciones;

    /** Solo informativa: no cambia ningún flujo del backend. */
    private MetodoPago metodoPago;

    /** Fijo en 0.00 por ahora (no hay zonas de reparto con tarifa en el backend todavía). */
    private BigDecimal costoEnvio = BigDecimal.ZERO;

    /** Se llena solo si metodoPago != EFECTIVO (comprobante de Yape/Plin/Tarjeta). */
    private String evidenciaUrl;

    /** Ruta privada del objeto en Firebase Storage; no es una URL pública. */
    private String evidenciaStoragePath;

    private String evidenciaContentType;

    private String evidenciaNombreArchivo;

    private Long evidenciaTamanoBytes;

    private Date evidenciaSubidaEn;

    /** Se llena solo después de que el pedido llega a ENTREGADO. */
    private Calificacion calificacion;

    /** Trazabilidad de cada cambio de estado (quién, cuándo, comentario). */
    private List<HistorialEstado> historialEstados = new ArrayList<>();

    /** El repartidor asignado confirmó que realizará la entrega. */
    private boolean entregaAceptada;

    /** Momento en que el repartidor marcó "llegué al destino". */
    private Date llegadaEn;

    private Integer tiempoEstimadoMinutos;
    private Double etaRutaMinutos;

    /** Posición persistente de este pedido en la cola del repartidor asignado. */
    private Long ordenEntrega;

    private Date asignadoEn;

    /** Lease corta para impedir que dos instancias asignen simultáneamente el mismo pedido. */
    private String asignacionToken;
    private Date asignacionBloqueadaHasta;

    /** Estado interno persistente del motor de asignación automática. */
    private String estadoAsignacion;
    private String codigoMotivoAsignacion;
    private String detalleMotivoAsignacion;
    private String motivoAsignacion;
    private String ultimoRepartidorIncidenciaId;
    private String ultimaIncidenciaCierreId;
    private String operacionAsignacionId;
    private Integer intentosAsignacion;
    private Date ultimoIntentoAsignacion;
    private Date proximoIntentoAsignacion;

    @ServerTimestamp
    private Date creadoEn;

    private Date entregadoEn;
    /** Requested delivery instant for orders created from a scheduled reservation. */
    private Date entregaProgramadaEn;
}
