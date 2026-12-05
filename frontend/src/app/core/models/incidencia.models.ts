export type TipoIncidencia =
  | 'RETRASO'
  | 'PRODUCTO_DANADO'
  | 'DIRECCION_INCORRECTA'
  | 'CLIENTE_AUSENTE'
  | 'RECHAZO_CLIENTE'
  | 'MECANICA'
  | 'TRAFICO'
  | 'OPERATIVO'
  | 'OTRO';

export type EstadoIncidencia = 'ABIERTA' | 'EN_REVISION' | 'CERRADA';

export interface Incidencia {
  id: string;
  pedidoId: string;
  repartidorId: string;
  tipo: TipoIncidencia;
  descripcion: string;
  estado: EstadoIncidencia;
  creadoEn: string;
  cerradoEn?: string;
  entregaParcialId?: string;
  estadoEntrega?: string;
  vehiculoId?: string;
  gravedad?: string;
  puedeContinuarTrabajando?: boolean;
  observaciones?: string;
  evidencias?: string[];
  diagnostico?: string;
  solucion?: string;
  autorizadoPor?: string;
  costoReparacion?: number;
  historialCambios?: HistorialIncidencia[];
}

export interface HistorialIncidencia {
  estado: EstadoIncidencia;
  fecha: string;
  responsableId: string;
  motivo: string;
  operacionId?: string;
}

export interface AccionIncidencia {
  estadoDestino: EstadoIncidencia;
  etiqueta: string;
  disponible: boolean;
  motivoBloqueo?: string;
}

export interface AccionesIncidencia {
  incidenciaId: string;
  estadoActual: EstadoIncidencia;
  acciones: AccionIncidencia[];
}

export interface IncidenciaCrearRequest {
  pedidoId: string;
  tipo: TipoIncidencia;
  descripcion: string;
}
