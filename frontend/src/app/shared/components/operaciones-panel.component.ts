import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AlertaOperativa, ComparacionEta, Seguimiento, Turno } from '../../core/models/operaciones.models';
import { OlitrackService } from '../../core/services/olitrack.service';
import { PedidoHistorialComponent } from './pedido-historial.component';

@Component({
  selector: 'app-operaciones-panel',
  imports: [DatePipe, DecimalPipe, FormsModule, PedidoHistorialComponent],
  template: `
    <section class="space-y-3 rounded-2xl border bg-white p-4" [attr.aria-busy]="ocupado()">
      @if (modo() === 'cola') {
        <header class="flex flex-wrap items-center justify-between gap-2">
          <h2 class="font-bold">Cola por repartidor</h2>
          <button type="button" (click)="actualizar()" class="rounded-lg border px-3 py-2 text-xs font-bold">Actualizar cola</button>
        </header>
        @if (seguimiento(); as info) {
          <div class="grid gap-3 md:grid-cols-2">
            @for (cola of info.colas; track cola.repartidorId) {
              <article class="min-w-0 rounded-xl border p-3">
                <h3 class="font-semibold">{{ service.nombreRepartidorVisible(cola.repartidorId) }}</h3>
                <p class="text-xs text-slate-600">{{ service.nombreVehiculoVisible(cola.vehiculoId) }}</p>
                <ul class="mt-2 space-y-1 text-sm">
                  @for (parada of cola.paradas; track parada.entregaId || parada.pedidoId) {
                    <li>
                      <b>{{ parada.activa ? 'En curso' : 'Cola ' + parada.orden }}</b> · {{ parada.numero || 'Pedido histórico' }}
                      @if (parada.entregaId) { <span> · Entrega parcial</span> }
                      <app-pedido-historial [pedidoId]="parada.pedidoId" />
                    </li>
                  } @empty { <li>Sin entregas activas ni en cola.</li> }
                </ul>
              </article>
            }
          </div>
          <h3 class="font-bold">Pedidos detenidos o sin asignar</h3>
          <ul class="space-y-2 text-sm">
            @for (pedido of info.pendientes; track pedido.pedidoId) {
              <li class="rounded-xl bg-amber-50 p-3">
                <b>{{ pedido.numero || 'Pedido histórico' }}</b> · {{ pedido.estado || 'Estado de asignación no registrado' }}
                <p>{{ pedido.detalle || pedido.codigo || 'Motivo no registrado' }}</p>
                <app-pedido-historial [pedidoId]="pedido.pedidoId" />
              </li>
            } @empty { <li>No hay pedidos detenidos.</li> }
          </ul>
        }
      } @else if (modo() === 'turno') {
        <h2 class="font-bold">Conciliación de turno</h2>
        <form (ngSubmit)="actualizar()" class="flex flex-wrap items-end gap-3 text-sm">
          <label>Fecha de turno <input name="fecha" type="date" [(ngModel)]="fecha" (ngModelChange)="filtrosTurnoCambiaron()" required class="rounded border p-2"></label>
          <label>Repartidor <select name="repartidor" [(ngModel)]="repartidor" (ngModelChange)="cambiarRepartidor($event)" required class="rounded border p-2">
            <option value="">Seleccionar</option>
            @for (r of service.repartidores(); track r.id) {<option [value]="r.id">{{ service.nombreRepartidorVisible(r.id) }}</option>}
          </select></label>
          <label>Vehículo <select name="vehiculo" [(ngModel)]="vehiculo" (ngModelChange)="consultarTurno()" required class="rounded border p-2">
            <option value="">Seleccionar</option>
            @for (vehiculoId of vehiculosTurno(); track vehiculoId) {<option [value]="vehiculoId">{{ nombreVehiculoTurno(vehiculoId) }}</option>}
          </select></label>
          @if (cargandoVehiculosTurno()) { <span role="status" class="text-xs text-slate-500">Buscando vehículos usados en ese turno…</span> }
          <button [disabled]="ocupado() || !fecha || !repartidor || !vehiculo" class="rounded-lg border px-3 py-2 font-bold">Consultar turno</button>
        </form>
        @if (resultadoTurno(); as turno) {
          <p class="text-sm"><b>Efectivo esperado:</b> S/ {{ turno.efectivoEsperado | number:'1.2-2' }}
            @if (turno.cobrosPorVerificar) { · {{ turno.cobrosPorVerificar }} cobro(s) sin importe verificable }
          </p>
          <form (ngSubmit)="registrarTurno()" class="space-y-3">
            <div class="overflow-x-auto"><table class="w-full min-w-[700px] text-left text-xs">
              <thead><tr class="bg-slate-50"><th class="p-2">Producto</th><th>Inicial</th><th>Cargado</th><th>Entregado</th><th>Devuelto</th><th>Otros</th><th>Esperado</th><th>Declarado</th><th>Diferencia</th></tr></thead>
              <tbody>@for (l of turno.stock; track l.productoId) {
                <tr class="border-b">
                  <td class="p-2">{{ service.nombreProductoVisible(l.productoId) }}</td><td>{{ l.inicial }}</td>
                  <td>{{ l.cargado }}</td><td>{{ l.entregado }}</td><td>{{ l.devuelto }}</td><td>{{ l.otrosCambios }}</td>
                  <td>{{ l.esperado }}</td>
                  <td>@if (turno.revisadoEn) { {{ l.declarado ?? 'Sin declaración' }} } @else {
                    <input type="number" [attr.aria-label]="'Stock declarado ' + service.nombreProductoVisible(l.productoId)"
                      [name]="'stock-' + l.productoId" min="0" step="1" [ngModel]="stockDeclarado[l.productoId] ?? null"
                      (ngModelChange)="cambiarStockDeclarado(l.productoId, $event)" class="w-20 rounded border p-2">
                  }</td>
                  <td>{{ diferenciaStock(l.productoId, l.esperado, l.diferencia) ?? '—' }}</td>
                </tr>
              } @empty { <tr><td colspan="9" class="p-2">Sin movimientos de stock verificables.</td></tr> }</tbody>
            </table></div>
            @if (turno.revisadoEn) {
              <p class="text-sm"><b>S/ {{ turno.efectivoDeclarado | number:'1.2-2' }} declarados</b> · {{ diferenciaEfectivo(turno.diferencia ?? 0) }}</p>
              <p class="text-sm">Cierre registrado {{ turno.revisadoEn | date:'short':'-0500' }} · {{ turno.observacion }}</p>
            } @else {
              <div class="flex flex-wrap items-start gap-3 text-sm">
                <label>Efectivo declarado (S/) <input name="efectivo" type="number" min="0" step="0.01" required [(ngModel)]="efectivo" class="w-32 rounded border p-2"></label>
                <label>Observación <textarea name="observacion" required [(ngModel)]="observacion" class="block w-full rounded border p-2"></textarea></label>
              </div>
              @if (efectivo != null) {<p class="text-sm">Diferencia: S/ {{ efectivo - turno.efectivoEsperado | number:'1.2-2' }}</p>}
              <button [disabled]="ocupado() || efectivo == null || !observacion.trim()" class="rounded-lg bg-blue-700 px-3 py-2 font-bold text-white">Registrar cierre</button>
            }
          </form>
        }
      } @else if (modo() === 'alertas') {
        <header class="flex flex-wrap items-center justify-between gap-2">
          <h2 class="font-bold">Alertas operativas</h2>
          <button type="button" (click)="actualizar()" class="rounded-lg border px-3 py-2 text-xs font-bold">Actualizar alertas operativas</button>
        </header>
        @for (alerta of alertas(); track alerta.id) {
          <article class="rounded-lg bg-amber-50 p-3 text-sm">
            <b>{{ alerta.mensaje }}</b> · Desde {{ alerta.desde | date:'dd/MM HH:mm':'-0500' }}
            @if (alerta.referencia) { <p class="break-all text-xs">Referencia: {{ alerta.referencia }}</p> }
          </article>
        } @empty { @if (!ocupado()) {<p class="text-sm">No hay alertas operativas activas registradas.</p>} }
      } @else {
        <h2 class="font-bold">Calidad de estimación de entrega · Ayacucho</h2>
        <p class="text-sm">Estimación base. La diferencia incluye espera y atención; no mide tráfico.</p>
        <form (ngSubmit)="actualizar()" class="flex flex-wrap items-end gap-3 text-sm">
          <label>Desde <input name="desde" type="date" [(ngModel)]="desde" required class="rounded border p-2"></label>
          <label>Hasta <input name="hasta" type="date" [(ngModel)]="fecha" required class="rounded border p-2"></label>
          <button [disabled]="ocupado()" class="rounded-lg border px-3 py-2 font-bold">Consultar estimaciones</button>
        </form>
        @if (calidad(); as datos) {
          <div class="overflow-x-auto"><table class="w-full min-w-[560px] text-left text-xs">
            <thead><tr class="bg-slate-50"><th class="p-2">Zona de entrega</th><th>Hora local de Ayacucho</th><th>Entregas con datos</th><th>Estimación base (min)</th><th>Real: asignación a confirmación (min)</th><th>Diferencia: real frente a estimado</th></tr></thead>
            <tbody>@for (fila of datos; track fila.zona + fila.franja) {
              <tr class="border-b"><td class="p-2">{{ fila.zona }}</td><td>{{ fila.franja }}</td><td>{{ fila.entregas }}</td>
              <td>{{ fila.estimado | number:'1.1-1' }}</td><td>{{ fila.real | number:'1.1-1' }}</td><td>{{ diferenciaLegible(fila.diferencia) }}</td></tr>
            } @empty { <tr><td colspan="6" class="p-2">No hay entregas con ambas marcas para el período.</td></tr> }</tbody>
          </table></div>
        }
      }
      @if (ocupado()) { <p role="status" class="text-sm">Cargando…</p> }
      @if (error()) { <p role="alert" class="text-sm text-red-700">{{ error() }}</p> }
    </section>
  `
})
export class OperacionesPanelComponent {
  readonly modo = input.required<'cola' | 'turno' | 'alertas' | 'calidad'>();
  readonly service = inject(OlitrackService);
  readonly seguimiento = signal<Seguimiento | null>(null);
  readonly resultadoTurno = signal<Turno | null>(null);
  readonly calidad = signal<ComparacionEta[] | null>(null);
  readonly alertas = signal<AlertaOperativa[]>([]);
  readonly vehiculosTurno = signal<string[]>([]);
  readonly cargandoVehiculosTurno = signal(false);
  readonly ocupado = signal(false);
  readonly error = signal('');
  fecha = new Intl.DateTimeFormat('sv-SE', { timeZone: 'America/Lima' }).format(new Date());
  desde = this.fecha.slice(0, 7) + '-01';
  repartidor = '';
  vehiculo = '';
  efectivo: number | null = null;
  observacion = '';
  stockDeclarado: Record<string, number | null> = {};
  private secuenciaVehiculosTurno = 0;
  private secuenciaConsultaTurno = 0;

  ngOnInit(): void {
    if (this.modo() === 'turno' || this.modo() === 'cola') {
      void Promise.all([this.service.reloadRepartidores(), this.service.listarVehiculos(), this.service.reloadProductos()])
        .catch(e => this.error.set(this.service.mensajeError(e)));
    }
    if (this.modo() !== 'turno') void this.actualizar();
  }

  cambiarRepartidor(_id: string): void {
    void this.filtrosTurnoCambiaron();
  }

  nombreVehiculoTurno(id: string): string {
    const conocido = this.service.vehiculos().some(v => v.id === id);
    return conocido ? this.service.nombreVehiculoVisible(id) : `Vehículo sin identificar · ${id}`;
  }

  async filtrosTurnoCambiaron(): Promise<void> {
    const secuencia = ++this.secuenciaVehiculosTurno;
    ++this.secuenciaConsultaTurno;
    this.resultadoTurno.set(null);
    this.vehiculo = '';
    this.vehiculosTurno.set([]);
    this.efectivo = null;
    this.observacion = '';
    this.stockDeclarado = {};
    this.ocupado.set(false);
    this.cargandoVehiculosTurno.set(false);
    const fecha = this.fecha;
    const repartidor = this.repartidor;
    if (!fecha || !repartidor) return;

    this.cargandoVehiculosTurno.set(true);
    this.ocupado.set(true);
    this.error.set('');
    try {
      const ids = await this.service.vehiculosTurno(fecha, repartidor);
      if (secuencia !== this.secuenciaVehiculosTurno || fecha !== this.fecha || repartidor !== this.repartidor) return;
      this.vehiculosTurno.set(ids);
      if (ids.length === 1) {
        this.vehiculo = ids[0];
        this.ocupado.set(false);
        await this.consultarTurno();
      }
    } catch (e) {
      if (secuencia === this.secuenciaVehiculosTurno) this.error.set(this.service.mensajeError(e, 'No se pudieron buscar los vehículos usados en ese turno.'));
    } finally {
      if (secuencia === this.secuenciaVehiculosTurno) {
        this.cargandoVehiculosTurno.set(false);
        this.ocupado.set(false);
      }
    }
  }

  async consultarTurno(): Promise<void> {
    const fecha = this.fecha;
    const repartidor = this.repartidor;
    const vehiculo = this.vehiculo;
    if (!fecha || !repartidor || !vehiculo || !this.vehiculosTurno().includes(vehiculo)) {
      this.resultadoTurno.set(null);
      return;
    }
    const secuencia = ++this.secuenciaConsultaTurno;
    this.ocupado.set(true);
    this.error.set('');
    try {
      const turno = await this.service.turnoOperativo(fecha, repartidor, vehiculo);
      if (secuencia !== this.secuenciaConsultaTurno || fecha !== this.fecha || repartidor !== this.repartidor || vehiculo !== this.vehiculo) return;
      this.efectivo = null;
      this.observacion = '';
      this.stockDeclarado = {};
      this.resultadoTurno.set(turno);
    } catch (e) {
      if (secuencia === this.secuenciaConsultaTurno) this.error.set(this.service.mensajeError(e, 'No se pudo consultar el turno.'));
    } finally {
      if (secuencia === this.secuenciaConsultaTurno) this.ocupado.set(false);
    }
  }

  private async consultar(fn: () => Promise<void>): Promise<void> {
    if (this.ocupado()) return;
    this.ocupado.set(true);
    this.error.set('');
    try { await fn(); } catch (e) { this.error.set(this.service.mensajeError(e)); }
    finally { this.ocupado.set(false); }
  }

  actualizar(): Promise<void> {
    if (this.modo() === 'turno') return this.consultarTurno();
    return this.consultar(async () => {
      switch (this.modo()) {
        case 'cola': this.seguimiento.set(await this.service.seguimientoOperativo()); break;
        case 'alertas': this.alertas.set(await this.service.alertasOperativas()); break;
        case 'calidad': this.calidad.set(await this.service.calidadEta(this.desde, this.fecha)); break;
        case 'turno': break;
      }
    });
  }

  diferenciaLegible(diferencia: number): string {
    const minutos = new Intl.NumberFormat('es-PE', { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(Math.abs(diferencia));
    if (diferencia < -0.05) return `${minutos} min antes`;
    if (diferencia > 0.05) return `${minutos} min después`;
    return `${minutos} min (sin diferencia)`;
  }

  diferenciaEfectivo(diferencia: number): string {
    const monto = new Intl.NumberFormat('es-PE', { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(Math.abs(diferencia));
    if (diferencia < -0.005) return `Faltante S/ ${monto}`;
    if (diferencia > 0.005) return `Sobrante S/ ${monto}`;
    return 'Efectivo conciliado';
  }

  diferenciaStock(productoId: string, esperado: number, guardada?: number): number | null {
    const declarado = this.stockDeclarado[productoId];
    return guardada ?? (declarado == null ? null : declarado - esperado);
  }

  cambiarStockDeclarado(productoId: string, valor: number | null): void {
    this.stockDeclarado = { ...this.stockDeclarado, [productoId]: valor };
  }

  async registrarTurno(): Promise<void> {
    const turno = this.resultadoTurno();
    if (!turno || this.efectivo == null || !this.observacion.trim() || turno.revisadoEn) return;
    const efectivo = this.efectivo;
    const stock = Object.fromEntries(Object.entries(this.stockDeclarado)
      .filter((x): x is [string, number] => x[1] != null));
    await this.consultar(async () => {
      const resultado = await this.service.turnoOperativo(turno.fecha, turno.repartidorId, turno.vehiculoId,
        { efectivo, stock, observacion: this.observacion.trim() });
      if (this.resultadoTurno() === turno) this.resultadoTurno.set(resultado);
    });
  }
}
