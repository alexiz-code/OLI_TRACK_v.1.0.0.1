import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Kardex, TipoMovimiento } from '../../core/models/olitrack.models';
import { OlitrackService } from '../../core/services/olitrack.service';

@Component({
  selector: 'app-kardex-consulta',
  standalone: true,
  imports: [FormsModule, DatePipe],
  template: `
    <section class="space-y-4 rounded-2xl border border-slate-200 bg-white p-4 shadow-sm sm:p-5">
      <header><h2 class="text-xl font-black text-slate-900">Kardex de inventario</h2><p class="mt-1 text-sm text-slate-500">Movimientos del almacén principal y de cada vehículo, con saldos físicos, reservados y disponibles.</p></header>
      <div class="grid gap-3 sm:grid-cols-2 xl:grid-cols-5">
        <label class="text-xs font-semibold text-slate-700">Desde<input type="date" [(ngModel)]="desde" class="mt-1 w-full rounded-lg border p-2 text-sm" /></label>
        <label class="text-xs font-semibold text-slate-700">Hasta<input type="date" [(ngModel)]="hasta" class="mt-1 w-full rounded-lg border p-2 text-sm" /></label>
        <label class="text-xs font-semibold text-slate-700">Producto<select [(ngModel)]="productoId" class="mt-1 w-full rounded-lg border bg-white p-2 text-sm"><option value="">Todos</option>@for (producto of service.productos(); track producto.id) {<option [value]="producto.id">{{producto.nombre}}</option>}</select></label>
        <label class="text-xs font-semibold text-slate-700">Ubicación<select [(ngModel)]="ubicacion" class="mt-1 w-full rounded-lg border bg-white p-2 text-sm"><option value="">Todas</option><option value="ALMACEN_PRINCIPAL">Almacén principal</option>@for (vehiculo of vehiculos(); track vehiculo.id) {<option [value]="'MOTO:' + vehiculo.id">{{vehiculoVisible(vehiculo.id)}}</option>}</select></label>
        <label class="text-xs font-semibold text-slate-700">Tipo de movimiento<select [(ngModel)]="tipoMovimiento" class="mt-1 w-full rounded-lg border bg-white p-2 text-sm"><option value="">Todos</option>@for (tipo of tipos; track tipo) {<option [value]="tipo">{{etiqueta(tipo)}}</option>}</select></label>
      </div>
      <div class="flex flex-wrap items-center gap-2"><button type="button" (click)="buscar()" [disabled]="cargando()" class="rounded-lg bg-blue-700 px-4 py-2 text-sm font-bold text-white disabled:opacity-50">{{cargando() ? 'Consultando…' : 'Consultar'}}</button><button type="button" (click)="limpiar()" class="rounded-lg border px-4 py-2 text-sm font-semibold">Limpiar filtros</button><p class="text-xs text-slate-500" role="status">{{filas().length}} movimientos</p></div>
      @if (error()) {<p role="alert" class="rounded-lg bg-red-50 p-3 text-sm text-red-700">{{error()}}</p>}
      <div class="hidden overflow-x-auto rounded-xl border border-slate-200 md:block">
        <table class="w-full min-w-[1400px] text-left text-xs">
          <thead class="bg-slate-50 text-slate-600"><tr><th class="p-3">Fecha</th><th class="p-3">Producto</th><th class="p-3">Ubicación</th><th class="p-3">Movimiento</th><th class="p-3">Cantidad</th><th class="p-3">Físico</th><th class="p-3">Reservado</th><th class="p-3">Disponible</th><th class="p-3">Referencia / transferencia</th><th class="min-w-48 p-3">Responsable</th><th class="min-w-48 p-3">Motivo</th></tr></thead>
          <tbody>@for (fila of filas(); track fila.id) {<tr class="border-t align-top"><td class="whitespace-nowrap p-3">{{fila.creadoEn | date:'dd/MM/yyyy HH:mm':'-0500'}}</td><td class="p-3 font-semibold">{{service.nombreProductoVisible(fila.productoId)}}</td><td class="p-3">{{ubicacionNombre(fila)}}</td><td class="p-3">{{etiqueta(fila.tipoMovimiento)}}</td><td class="p-3 font-bold">{{fila.cantidad}}</td><td class="whitespace-nowrap p-3">{{saldo(fila.stockFisicoAnterior, fila.stockAnterior)}} → {{saldo(fila.stockFisicoNuevo, fila.stockNuevo)}}</td><td class="whitespace-nowrap p-3">{{saldo(fila.reservadoAnterior)}} → {{saldo(fila.reservadoNuevo)}}</td><td class="whitespace-nowrap p-3">{{saldo(fila.disponibleAnterior)}} → {{saldo(fila.disponibleNuevo)}}</td><td class="max-w-72 whitespace-normal break-words p-3">{{referenciaVisible(fila)}}<details class="text-xs"><summary class="cursor-pointer text-blue-700">IDs internos</summary><code class="mt-1 block break-all">{{detalleIds(fila)}}</code></details></td><td class="max-w-56 whitespace-normal break-words p-3 font-medium">{{responsableVisible(fila)}}</td><td class="max-w-56 whitespace-normal break-words p-3 text-slate-600">{{fila.motivo || 'Motivo no registrado'}}</td></tr>} @empty {<tr><td colspan="11" class="p-8 text-center text-slate-500">No hay movimientos que coincidan con los filtros.</td></tr>}</tbody>
        </table>
      </div>
      <div class="space-y-3 md:hidden">
        @for (fila of filas(); track fila.id) {
          <article class="space-y-2 rounded-xl border border-slate-200 p-3 text-sm">
            <header class="flex flex-wrap items-start justify-between gap-2"><b>{{service.nombreProductoVisible(fila.productoId)}}</b><span class="text-xs text-slate-500">{{fila.creadoEn | date:'dd/MM/yyyy HH:mm':'-0500'}}</span></header>
            <p><b>Ubicación:</b> {{ubicacionNombre(fila)}} · {{etiqueta(fila.tipoMovimiento)}} ({{fila.cantidad}})</p>
            <p class="text-xs"><b>Saldos físico / reservado / disponible:</b> {{saldo(fila.stockFisicoAnterior, fila.stockAnterior)}}→{{saldo(fila.stockFisicoNuevo, fila.stockNuevo)}} / {{saldo(fila.reservadoAnterior)}}→{{saldo(fila.reservadoNuevo)}} / {{saldo(fila.disponibleAnterior)}}→{{saldo(fila.disponibleNuevo)}}</p>
            <p class="break-words"><b>Referencia / transferencia:</b> {{referenciaVisible(fila)}}</p>
            <p class="break-words"><b>Responsable:</b> {{responsableVisible(fila)}}</p>
            <p class="break-words text-slate-600"><b>Motivo:</b> {{fila.motivo || 'Motivo no registrado'}}</p>
            <details class="text-xs"><summary class="cursor-pointer text-blue-700">IDs internos</summary><code class="mt-1 block break-all">{{detalleIds(fila)}}</code></details>
          </article>
        } @empty {<p class="rounded-xl border p-6 text-center text-sm text-slate-500">No hay movimientos que coincidan con los filtros.</p>}
      </div>
      <p class="text-[11px] text-slate-500">Los registros históricos sin saldo desglosado conservan los saldos originales. Los saldos iniciales se registran al comenzar a observar una ubicación, sin inventar movimientos previos.</p>
    </section>
  `
})
export class KardexConsultaComponent implements OnInit {
  readonly service = inject(OlitrackService);
  readonly filas = signal<Kardex[]>([]);
  readonly vehiculos = signal<any[]>([]);
  readonly cargando = signal(false);
  readonly error = signal('');
  readonly tipos: TipoMovimiento[] = ['SALDO_INICIAL', 'ENTRADA', 'SALIDA', 'AJUSTE', 'RESERVA', 'LIBERACION_RESERVA', 'TRANSFERENCIA_ENTRADA', 'TRANSFERENCIA_SALIDA', 'VENTA_LIBRE'];
  desde = '';
  hasta = '';
  productoId = '';
  ubicacion = '';
  tipoMovimiento = '';

  async ngOnInit(): Promise<void> {
    try {
      const cargas: Promise<unknown>[] = [this.service.listarVehiculos(), this.service.reloadRepartidores(), this.service.reloadProductos(), this.service.reloadPedidosAdmin()];
      if (this.service.currentRole() === 'ADMINISTRADOR') cargas.push(this.service.reloadUsuarios());
      const [vehiculos] = await Promise.all(cargas);
      this.vehiculos.set(vehiculos as any[]);
    } catch { this.error.set('No se pudieron cargar los nombres de las ubicaciones relacionadas.'); }
    await this.buscar();
  }

  async buscar(): Promise<void> {
    this.cargando.set(true); this.error.set('');
    try {
      const [ubicacionTipo, ubicacionId] = this.ubicacion.includes(':') ? this.ubicacion.split(':', 2) : [this.ubicacion, ''];
      this.filas.set(await this.service.consultarKardex({
        desde: this.desde ? `${this.desde}T00:00:00-05:00` : undefined,
        hasta: this.hasta ? `${this.hasta}T23:59:59.999-05:00` : undefined,
        productoId: this.productoId || undefined,
        ubicacionTipo: ubicacionTipo || undefined,
        ubicacionId: ubicacionId || undefined,
        tipoMovimiento: this.tipoMovimiento || undefined
      }));
    } catch (error) { this.error.set(this.service.mensajeError(error, 'No se pudo consultar el kardex.')); }
    finally { this.cargando.set(false); }
  }

  limpiar(): void { this.desde = ''; this.hasta = ''; this.productoId = ''; this.ubicacion = ''; this.tipoMovimiento = ''; void this.buscar(); }
  etiqueta(tipo: string): string { return ({ SALDO_INICIAL: 'Saldo inicial', ENTRADA: 'Entrada', SALIDA: 'Salida', AJUSTE: 'Ajuste', RESERVA: 'Reserva', LIBERACION_RESERVA: 'Liberación de reserva', TRANSFERENCIA_ENTRADA: 'Transferencia · entrada', TRANSFERENCIA_SALIDA: 'Transferencia · salida', VENTA_LIBRE: 'Venta libre' } as Record<string, string>)[tipo] ?? tipo; }
  ubicacionNombre(item: Kardex): string { return item.ubicacionTipo === 'MOTO' ? this.vehiculoVisible(item.vehiculoId || item.ubicacionId) : item.ubicacionTipo === 'ALMACEN_PRINCIPAL' ? 'Almacén principal' : 'Ubicación no identificada'; }
  vehiculoVisible(id?: string): string {
    const v = this.vehiculos().find(item => item.id === id);
    if (!v) return 'Vehículo sin identificar';
    const tipo = String(v.tipo || '').replaceAll('_', ' ').trim();
    const placa = String(v.placa || '').trim();
    return [tipo, placa].filter(Boolean).join(' ') || this.service.nombreVehiculoVisible(id);
  }
  private ubicacionReferencia(tipo?: string, id?: string): string {
    if (tipo === 'ALMACEN_PRINCIPAL') return 'Almacén principal';
    if (tipo === 'MOTO') return this.vehiculoVisible(id);
    return tipo ? tipo.replaceAll('_', ' ') : 'Ubicación no identificada';
  }
  referenciaVisible(item: Kardex): string {
    if (item.transferenciaId && (item.origenTipo || item.destinoTipo)) return `${this.ubicacionReferencia(item.origenTipo, item.origenId)} → ${this.ubicacionReferencia(item.destinoTipo, item.destinoId)}`;
    const pedidoId = item.pedidoId || (item.referenciaTipo === 'PEDIDO' ? item.referenciaId : undefined);
    const pedido = this.service.pedidos().find(p => p.id === pedidoId);
    if (pedido) return this.service.etiquetaPedido(pedido);
    if (item.referenciaTipo === 'VENTA_LIBRE' || item.tipoMovimiento === 'VENTA_LIBRE') return 'Venta libre';
    return item.referenciaTipo ? item.referenciaTipo.replaceAll('_', ' ') : 'Movimiento sin referencia';
  }
  responsableVisible(item: Kardex): string {
    const id = item.responsableId?.trim();
    if (id === 'SISTEMA') return 'Sistema';
    if (!id) return 'Responsable no registrado';
    const actual = this.service.currentUser();
    if (actual?.id === id && actual.nombre?.trim()) return actual.nombre;
    const usuario = this.service.users().find(u => u.id === id);
    if (usuario?.nombre?.trim()) return usuario.nombre;
    const repartidor = this.service.repartidores().find(r => r.usuarioId === id || r.id === id);
    return repartidor?.nombreUsuario?.trim() || 'Responsable no registrado';
  }
  detalleIds(item: Kardex): string {
    const ids = [['pedidoId', item.pedidoId], ['entregaId', item.entregaId], ['transferenciaId', item.transferenciaId], ['ubicacionId', item.ubicacionId], ['origenId', item.origenId], ['destinoId', item.destinoId], ['responsableId', item.responsableId], ['referenciaId', item.referenciaId]].filter(([, value]) => !!value) as [string, string][];
    if (!ids.length) return '';
    return `IDs: ${ids.map(([key, value]) => `${key}=${value}`).join(' · ')}`;
  }
  saldo(value?: number, legado?: number): number | string { return value === undefined ? (legado ?? '—') : value; }
}
