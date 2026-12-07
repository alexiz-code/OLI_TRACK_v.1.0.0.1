export interface ParadaOperativa {
  pedidoId: string;
  numero?: string;
  entregaId?: string;
  activa: boolean;
  orden: number;
}

export interface Seguimiento {
  colas: { repartidorId: string; vehiculoId?: string; paradas: ParadaOperativa[] }[];
  pendientes: { pedidoId: string; numero?: string; estado?: string; codigo?: string; detalle?: string }[];
}

export interface EventoPedido {
  fecha?: string;
  tipo: string;
  responsable?: string;
  motivo?: string;
  referencia?: string;
}

export interface LineaTurno {
  productoId: string;
  inicial: number;
  cargado: number;
  entregado: number;
  devuelto: number;
  otrosCambios: number;
  esperado: number;
  declarado?: number;
  diferencia?: number;
}

export interface Turno {
  fecha: string;
  repartidorId: string;
  vehiculoId: string;
  stock: LineaTurno[];
  efectivoEsperado: number;
  efectivoDeclarado?: number;
  diferencia?: number;
  cobrosPorVerificar: number;
  observacion?: string;
  revisadoEn?: string;
  revisadoPor?: string;
}

export interface DeclaracionTurno {
  efectivo: number;
  stock: Record<string, number>;
  observacion: string;
}

export interface ComparacionEta {
  zona: string;
  horaPedido: string;
  entregas: number;
  estimado: number;
  real: number;
  diferencia: number;
}

export interface AlertaOperativa {
  id: string;
  tipo: string;
  referencia?: string;
  mensaje: string;
  desde: string;
}
