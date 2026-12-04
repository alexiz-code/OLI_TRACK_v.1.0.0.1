export type TipoMovimiento = 'ENTRADA' | 'SALIDA' | 'AJUSTE' | 'RESERVA' | 'LIBERACION_RESERVA' | 'TRANSFERENCIA_ENTRADA' | 'TRANSFERENCIA_SALIDA' | 'VENTA_LIBRE' | 'SALDO_INICIAL';

export interface Inventario {
  id: string;
  productoId: string;
  stockActual: number;
  stockMinimo: number;
  stockMaximo: number;
  actualizadoEn: string;
}

export interface MovimientoRequest {
  tipo: TipoMovimiento;
  cantidad: number;
  motivo?: string;
  operacionId?: string;
}

export interface Kardex {
  id: string;
  productoId: string;
  tipoMovimiento: TipoMovimiento;
  cantidad: number;
  stockAnterior: number;
  stockNuevo: number;
  motivo?: string;
  creadoEn: string;
  ubicacionTipo?: 'ALMACEN_PRINCIPAL' | 'MOTO' | string;
  ubicacionId?: string;
  vehiculoId?: string;
  repartidorId?: string;
  stockFisicoAnterior?: number;
  stockFisicoNuevo?: number;
  reservadoAnterior?: number;
  reservadoNuevo?: number;
  disponibleAnterior?: number;
  disponibleNuevo?: number;
  origenTipo?: string;
  origenId?: string;
  destinoTipo?: string;
  destinoId?: string;
  responsableId?: string;
  referenciaTipo?: string;
  referenciaId?: string;
  pedidoId?: string;
  entregaId?: string;
  transferenciaId?: string;
  operacionId?: string;
}
