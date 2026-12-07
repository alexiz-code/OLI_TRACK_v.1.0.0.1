import { Ubicacion } from './ubicacion.models';
import { TipoIncidencia } from './incidencia.models';

export type EstadoPedido =
  | 'PENDIENTE'
  | 'CONFIRMADO'
  | 'EN_PREPARACION'
  | 'EN_CAMINO'
  | 'ENTREGADO'
  | 'ENTREGA_FALLIDA'
  | 'CANCELADO';

export type MetodoPago = 'EFECTIVO' | 'YAPE' | 'PLIN';

export type ModalidadReparto = 'INDIVIDUAL' | 'MULTIPLE';

export type EstadoEntregaParcial =
  | 'ASIGNADA'
  | 'PREPARADA'
  | 'EN_CAMINO'
  | 'ENTREGADA'
  | 'FALLIDA'
  | 'CANCELADA'
  | 'PENDIENTE_RESOLUCION'
  | 'RESUELTA';

export type AccionResolucionEntrega = 'REINTENTAR_MISMA_MOTO' | 'REASIGNAR_OTRA_MOTO' | 'DEVOLVER_A_PLANTA' | 'REGISTRAR_PERDIDA_O_DANO';

export interface ResolucionEntregaParcial {
  id: string;
  accion: AccionResolucionEntrega;
  responsableId: string;
  fecha: string;
  motivo: string;
  cantidades: Record<string, number>;
  vehiculoAnteriorId: string;
  vehiculoNuevoId?: string;
  confirmacionFisica: boolean;
  transferenciaFisica?: boolean;
  nuevaEntregaId?: string;
}

export interface ProgresoProductoPedido {
  productoId: string;
  cantidadSolicitada: number;
  cantidadAsignada: number;
  cantidadEntregada: number;
  cantidadPendiente: number;
}

export interface EntregaParcial {
  id: string;
  pedidoId: string;
  repartidorId: string;
  vehiculoId: string;
  ubicacionRepartidor?: Ubicacion;
  productos: LineaEntregaParcial[];
  estado: EstadoEntregaParcial;
  reservaId: string;
  asignadoEn: string;
  inicioOperativoEn?: string;
  llegadaEn?: string;
  entregadoEn?: string;
  incidencias?: string[];
  motivoEntregaFallida?: string;
  historialEstados?: HistorialEntregaParcial[];
  operacionId: string;
  reservaEstado?: string;
  montoACobrar?: number;
  estadoCobro?: 'PAGADO' | 'POR_COBRAR' | 'POR_VERIFICAR';
  resoluciones?: ResolucionEntregaParcial[];
}

export interface LineaEntregaParcial {
  productoId: string;
  cantidadAsignada: number;
  cantidadEntregada: number;
}

export interface HistorialEntregaParcial {
  estado: EstadoEntregaParcial;
  fecha: string;
  usuarioId: string;
  comentario?: string;
}

export interface DetallePedidoLinea {
  productoId: string;
  cantidad: number;
  precioUnitario?: number;
  subtotal?: number;
}

export interface Calificacion {
  estrellas: number;
  comentario?: string;
  fecha: string;
}

export interface HistorialEstado {
  estado: EstadoPedido;
  fecha: string;
  usuarioId: string;
  comentario?: string;
}

export interface Pedido {
  id: string;
  numeroComercial?: string;
  clienteId: string;
  repartidorId?: string;
  modalidadReparto?: ModalidadReparto;
  progresoProductos?: ProgresoProductoPedido[];
  entregasParciales?: EntregaParcial[];
  estadoAsignacion?: string;
  codigoMotivoAsignacion?: string;
  detalleMotivoAsignacion?: string;
  intentosAsignacion?: number;
  estado: EstadoPedido;
  total: number;
  direccionEntrega: string;
  distritoEntrega?: string;
  ubicacionEntrega?: Ubicacion;
  observaciones?: string;
  metodoPago: MetodoPago;
  costoEnvio: number;
  evidenciaUrl?: string;
  evidenciaContentType?: string;
  evidenciaNombreArchivo?: string;
  evidenciaTamanoBytes?: number;
  evidenciaSubidaEn?: string;
  calificacion?: Calificacion;
  productos: DetallePedidoLinea[];
  creadoEn: string;
  entregadoEn?: string;
  historialEstados: HistorialEstado[];
  entregaAceptada: boolean;
  llegadaEn?: string;
  tiempoEstimadoMinutos?: number;
  tiempoAtencionMinutos?: number;
  ordenEntrega?: number;
  asignadoEn?: string;
}

export interface PedidoCrearRequest {
  direccionEntrega: string;
  distritoEntrega?: string;
  ubicacionEntrega?: Ubicacion;
  observaciones?: string;
  metodoPago: MetodoPago;
  productos: { productoId: string; cantidad: number }[];
}

export interface CalificarRequest {
  estrellas: number;
  comentario?: string;
}

export interface EntregaFallidaRequest {
  motivo: string;
  tipo?: TipoIncidencia;
}

export interface RechazarRequest {
  observaciones: string;
}

export interface ReasignarRequest {
  repartidorId: string;
  comentario?: string;
}

export interface AlertasResponse {
  retrasados: Pedido[];
  sinAsignar: Pedido[];
}
