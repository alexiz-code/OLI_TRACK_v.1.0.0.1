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
      <header><h2 class="text-xl font-black text-slate-900">Kardex de inventario</h2><p class="mt-1 text-sm text-slate-500">Movimientos del almacén principal y de cada moto, con saldos físicos, reservados y disponibles.</p></header>
      <div class="grid gap-3 sm:grid-cols-2 xl:grid-cols-5">
        <label class="text-xs font-semibold text-slate-700">Desde<input type="date" [(ngModel)]="desde" class="mt-1 w-full rounded-lg border p-2 text-sm" /></label>
        <label class="text-xs font-semibold text-slate-700">Hasta<input type="date" [(ngModel)]="hasta" class="mt-1 w-full rounded-lg border p-2 text-sm" /></label>
        <label class="text-xs font-semibold text-slate-700">Producto<select [(ngModel)]="productoId" class="mt-1 w-full rounded-lg border bg-white p-2 text-sm"><option value="">Todos</option>@for (producto of service.productos(); track producto.id) {<option [value]="producto.id">{{producto.nombre}}</option>}</select></label>
        <label class="text-xs font-semibold text-slate-700">Ubicación<select [(ngModel)]="ubicacion" class="mt-1 w-full rounded-lg border bg-white p-2 text-sm"><option value="">Todas</option><option value="ALMACEN_PRINCIPAL">Almacén principal</option>@for (vehiculo of vehiculos(); track vehiculo.id) {<option [value]="'MOTO:' + vehiculo.id">Moto · {{vehiculo.placa}}</option>}</select></label>
        <label class="text-xs font-semibold text-slate-700">Tipo de movimiento<select [(ngModel)]="tipoMovimiento" class="mt-1 w-full rounded-lg border bg-white p-2 text-sm"><option value="">Todos</option>@for (tipo of tipos; track tipo) {<option [value]="tipo">{{etiqueta(tipo)}}</option>}</select></label>
      </div>
      <div class="flex flex-wrap items-center gap-2"><button type="button" (click)="buscar()" [disabled]="cargando()" class="rounded-lg bg-blue-700 px-4 py-2 text-sm font-bold text-white disabled:opacity-50">{{cargando() ? 'Consultando…' : 'Consultar'}}</button><button type="button" (click)="limpiar()" class="rounded-lg border px-4 py-2 text-sm font-semibold">Limpiar filtros</button><p class="text-xs text-slate-500" role="status">{{filas().length}} movimientos</p></div>
      @if (error()) {<p role="alert" class="rounded-lg bg-red-50 p-3 text-sm text-red-700">{{error()}}</p>}
      <div class="overflow-x-auto rounded-xl border border-slate-200">
        <table class="w-full min-w-[1050px] text-left text-xs">
          <thead class="bg-slate-50 text-slate-600"><tr><th class="p-3">Fecha</th><th class="p-3">Producto</th><th class="p-3">Ubicación</th><th class="p-3">Movimiento</th><th class="p-3">Cantidad</th><th class="p-3">Físico</th><th class="p-3">Reservado</th><th class="p-3">Disponible</th><th class="p-3">Referencia / transferencia</th><th class="p-3">Responsable / motivo</th></tr></thead>
          <tbody>@for (fila of filas(); track fila.id) {<tr class="border-t align-top"><td class="whitespace-nowrap p-3">{{fila.creadoEn | date:'dd/MM/yyyy HH:mm':'-0500'}}</td><td class="p-3 font-semibold">{{service.nombreProductoVisible(fila.productoId)}}</td><td class="p-3">{{ubicacionNombre(fila)}}</td><td class="p-3">{{etiqueta(fila.tipoMovimiento)}}</td><td class="p-3 font-bold">{{fila.cantidad}}</td><td class="whitespace-nowrap p-3">{{saldo(fila.stockFisicoAnterior, fila.stockAnterior)}} → {{saldo(fila.stockFisicoNuevo, fila.stockNuevo)}}</td><td class="whitespace-nowrap p-3">{{saldo(fila.reservadoAnterior)}} → {{saldo(fila.reservadoNuevo)}}</td><td class="whitespace-nowrap p-3">{{saldo(fila.disponibleAnterior)}} → {{saldo(fila.disponibleNuevo)}}</td><td class="p-3"><span>{{fila.referenciaTipo || '—'}} {{fila.referenciaId || fila.pedidoId || ''}}</span>@if (fila.transferenciaId) {<span class="mt-1 block text-blue-700">Transferencia {{fila.transferenciaId}}</span>}</td><td class="max-w-64 p-3"><span>{{fila.responsableId ? service.nombreUsuarioVisible(fila.responsableId) : 'Sistema'}}</span><span class="mt-1 block text-slate-500">{{fila.motivo || '—'}}</span></td></tr>} @empty {<tr><td colspan="10" class="p-8 text-center text-slate-500">No hay movimientos que coincidan con los filtros.</td></tr>}</tbody>
        </table>
      </div>
      <p class="text-[11px] text-slate-500">Los registros históricos sin saldo desglosado conservan el stock anterior y posterior originales. Los saldos iniciales se registran al comenzar a observar una ubicación, sin inventar movimientos previos.</p>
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
    try { this.vehiculos.set(await this.service.listarVehiculos()); } catch { this.error.set('No se pudieron cargar las ubicaciones de las motos.'); }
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
  ubicacionNombre(item: Kardex): string { return item.ubicacionTipo === 'MOTO' ? `Moto · ${this.vehiculos().find(v => v.id === (item.vehiculoId || item.ubicacionId))?.placa || item.vehiculoId || item.ubicacionId || '—'}` : item.ubicacionTipo === 'ALMACEN_PRINCIPAL' ? 'Almacén principal' : 'Ubicación histórica'; }
  saldo(value?: number, legado?: number): number | string { return value === undefined ? (legado ?? '—') : value; }
}
