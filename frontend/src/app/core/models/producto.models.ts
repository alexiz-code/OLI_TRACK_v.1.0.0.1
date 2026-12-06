export interface Producto {
  id: string;
  nombre: string;
  descripcion?: string;
  categoria: string;
  precioUnitario: number;
  unidadMedida: string;
  /** Peso real de una unidad comercial, en kg. Ausente en productos legados sin configurar. */
  pesoUnitarioKg?: number | null;
  imagenUrl?: string;
  activo: boolean;
  creadoEn: string;
  stockDisponible?: number;
  disponible?: boolean;
}

export interface ProductoRequest {
  nombre: string;
  descripcion?: string;
  categoria: string;
  precioUnitario: number;
  unidadMedida: string;
  pesoUnitarioKg?: number | null;
  imagenUrl?: string;
  /** Stock inicial opcional; el backend crea el inventario en cero si se omite. */
  stockInicial?: number;
}
