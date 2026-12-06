export type AgrupacionIngresos = 'DIA' | 'SEMANA' | 'MES';

export function agruparIngresos<T extends {
  fecha: string; repartidorId: string; pedidosEntregados: number; ingresosPedidos: number;
  ventasLibres: number; ingresosVentasLibres: number; ingresosTotales: number; entregasParciales: number;
  cobrosEfectivo: number; ingresosEfectivo: number; cobrosYape: number; ingresosYape: number;
  cobrosPlin: number; ingresosPlin: number; cobrosOtros: number; ingresosOtros: number;
}>(filas: T[], agrupacion: AgrupacionIngresos) {
  const resultado = new Map<string, any>();
  for (const fila of filas) {
    const periodo = clavePeriodo(fila.fecha, agrupacion);
    const clave = `${periodo}|${fila.repartidorId}`;
    const acumulado = resultado.get(clave) ?? {
      ...fila, fecha: periodo, fechaOrden: periodo, repartidorId: fila.repartidorId,
      pedidosEntregados: 0, ingresosPedidos: 0, ventasLibres: 0, ingresosVentasLibres: 0,
      ingresosTotales: 0, entregasParciales: 0,
      cobrosEfectivo: 0, ingresosEfectivo: 0, cobrosYape: 0, ingresosYape: 0,
      cobrosPlin: 0, ingresosPlin: 0, cobrosOtros: 0, ingresosOtros: 0
    };
    acumulado.pedidosEntregados += fila.pedidosEntregados ?? 0;
    acumulado.ingresosPedidos += fila.ingresosPedidos ?? 0;
    acumulado.ventasLibres += fila.ventasLibres ?? 0;
    acumulado.ingresosVentasLibres += fila.ingresosVentasLibres ?? 0;
    acumulado.ingresosTotales += fila.ingresosTotales ?? 0;
    acumulado.entregasParciales += fila.entregasParciales ?? 0;
    acumulado.cobrosEfectivo += fila.cobrosEfectivo ?? 0;
    acumulado.ingresosEfectivo += fila.ingresosEfectivo ?? 0;
    acumulado.cobrosYape += fila.cobrosYape ?? 0;
    acumulado.ingresosYape += fila.ingresosYape ?? 0;
    acumulado.cobrosPlin += fila.cobrosPlin ?? 0;
    acumulado.ingresosPlin += fila.ingresosPlin ?? 0;
    acumulado.cobrosOtros += fila.cobrosOtros ?? 0;
    acumulado.ingresosOtros += fila.ingresosOtros ?? 0;
    resultado.set(clave, acumulado);
  }
  return [...resultado.values()].sort((a, b) => b.fecha.localeCompare(a.fecha) || a.repartidorId.localeCompare(b.repartidorId));
}

function clavePeriodo(fecha: string, agrupacion: AgrupacionIngresos): string {
  if (agrupacion === 'DIA') return fecha;
  const [year, month, day] = fecha.split('-').map(Number);
  if (agrupacion === 'MES') return `${year}-${String(month).padStart(2, '0')}`;
  const lunes = new Date(Date.UTC(year, month - 1, day));
  const offset = (lunes.getUTCDay() + 6) % 7;
  lunes.setUTCDate(lunes.getUTCDate() - offset);
  const domingo = new Date(lunes);
  domingo.setUTCDate(domingo.getUTCDate() + 6);
  const formato = (date: Date) => `${date.getUTCFullYear()}-${String(date.getUTCMonth() + 1).padStart(2, '0')}-${String(date.getUTCDate()).padStart(2, '0')}`;
  return `${formato(lunes)} – ${formato(domingo)}`;
}
