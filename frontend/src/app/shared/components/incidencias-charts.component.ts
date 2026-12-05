import { DatePipe } from '@angular/common';
import { Component, computed, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { OlitrackService } from '../../core/services/olitrack.service';
import {
  AccionesIncidencia,
  AccionIncidencia,
  Incidencia,
  Repartidor,
  TipoIncidencia,
  Usuario
} from '../../core/models/olitrack.models';

interface IncidenciaSerie {
  tipo: TipoIncidencia;
  etiqueta: string;
  color: string;
  cantidad: number;
}

const TIPOS_INCIDENCIA: {
  tipo: TipoIncidencia;
  etiqueta: string;
  color: string;
}[] = [
  { tipo: 'RETRASO', etiqueta: 'Retraso', color: '#f97316' },
  { tipo: 'PRODUCTO_DANADO', etiqueta: 'Producto dañado', color: '#ef4444' },
  { tipo: 'DIRECCION_INCORRECTA', etiqueta: 'Dirección incorrecta', color: '#8b5cf6' },
  { tipo: 'CLIENTE_AUSENTE', etiqueta: 'Cliente ausente', color: '#0ea5e9' },
  { tipo: 'MECANICA', etiqueta: 'Falla mecánica', color: '#dc2626' },
  { tipo: 'TRAFICO', etiqueta: 'Tráfico', color: '#eab308' },
  { tipo: 'OPERATIVO', etiqueta: 'Problema operativo', color: '#14b8a6' },
  { tipo: 'OTRO', etiqueta: 'Otros', color: '#64748b' }
];

@Component({
  selector: 'app-incidencias-charts',
  standalone: true,
  template: `
    <section class="space-y-4">
      @if (modoBandeja()) {
        <article class="space-y-3 rounded-2xl border bg-white p-4">
          <header class="flex flex-wrap items-center justify-between gap-2">
            <h2 class="font-bold">Bandeja de incidencias</h2>
            <button type="button" (click)="actualizarBandeja()" class="rounded-lg border px-3 py-2 text-xs font-bold">Actualizar incidencias</button>
          </header>
          <p class="text-sm">{{ conteo('ABIERTA') }} abiertas · {{ conteo('EN_REVISION') }} en revisión · {{ conteo('CERRADA') }} cerradas</p>
          <div class="flex flex-wrap gap-3 text-xs">
            <label>Estado <select aria-label="Estado" [(ngModel)]="estadoBandeja" class="rounded border p-2">
              <option value="PENDIENTES">Pendientes</option><option value="ABIERTA">Abiertas</option>
              <option value="EN_REVISION">En revisión</option><option value="CERRADA">Cerradas</option><option value="">Todos</option>
            </select></label>
            <label>Tipo <select aria-label="Tipo" [(ngModel)]="tipoBandeja" class="rounded border p-2"><option value="">Todos</option>
              @for (item of tiposBandeja; track item.tipo) {<option [value]="item.tipo">{{ item.etiqueta }}</option>}
            </select></label>
            <label>Repartidor <select aria-label="Repartidor" [(ngModel)]="repartidorBandeja" class="rounded border p-2"><option value="">Todos</option>
              @for (r of repartidores(); track r.id) {<option [value]="r.id">{{ nombreRepartidor(r.id) }}</option>}
            </select></label>
            <label>Desde <input type="date" [(ngModel)]="desdeBandeja" class="rounded border p-2"></label>
            <label>Hasta <input type="date" [(ngModel)]="hastaBandeja" class="rounded border p-2"></label>
          </div>
          @if (errorBandeja()) {<p class="text-sm text-red-700" role="alert">{{ errorBandeja() }}</p>}
          <div class="overflow-x-auto">
            <table class="w-full min-w-[670px] text-left text-xs">
              <thead><tr class="bg-slate-50"><th class="p-2">Caso</th><th class="p-2">Pedido / entrega</th><th class="p-2">Antigüedad</th><th class="p-2">Estado</th><th class="p-2">Acción</th></tr></thead>
              <tbody>
                @for (caso of casosBandeja(); track caso.id) {
                  <tr class="border-b">
                    <td class="p-2"><b>{{ etiquetaTipo(caso.tipo) }}</b><p>{{ nombreRepartidor(caso.repartidorId) }}</p></td>
                    <td class="p-2">{{ numeroPedidoCaso(caso.pedidoId) }}
                      @if (caso.entregaParcialId) { <p class="break-all text-slate-600">Entrega {{ caso.entregaParcialId }}</p> }
                    </td>
                    <td class="p-2">{{ antiguedad(caso.creadoEn) }}</td><td class="p-2">{{ caso.estado }}</td>
                    <td class="p-2"><p>{{ accionBandeja(caso) }}</p>
                      <button type="button" (click)="abrirCaso(caso)" class="mt-1 rounded-lg border px-3 py-2 font-bold">Ver caso</button>
                    </td>
                  </tr>
                } @empty { <tr><td colspan="5" class="p-3">No hay incidencias para estos filtros.</td></tr> }
              </tbody>
            </table>
          </div>
        </article>
      } @else {
      <article class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm">
        <h2 class="font-bold text-slate-800">Incidencias generales</h2>
        <p class="mt-1 text-xs text-slate-500">
          Distribución de todas las incidencias registradas por tipo.
        </p>

        <div class="mt-5 flex flex-col items-center gap-5 sm:flex-row sm:items-center">
          <div
            class="h-40 w-40 shrink-0 rounded-full"
            [style.background]="gradiente(general())"
            role="img"
            [attr.aria-label]="'Gráfico circular de ' + total(general()) + ' incidencias generales'"
          ></div>

          <div class="grid w-full grid-cols-1 gap-2 sm:grid-cols-2">
            @for (serie of general(); track serie.tipo) {
              <div class="flex items-center justify-between gap-3 text-xs">
                <span class="flex min-w-0 items-center gap-2 text-slate-600">
                  <span class="h-2.5 w-2.5 shrink-0 rounded-full" [style.background]="serie.color"></span>
                  <span class="truncate">{{ serie.etiqueta }}</span>
                </span>
                <button
                  type="button"
                  (click)="verDetalle(null, serie.tipo)"
                  [attr.aria-label]="'Ver ' + serie.cantidad + ' incidencias de tipo ' + serie.etiqueta"
                  class="rounded-md px-2 py-1 font-bold text-blue-700 hover:bg-blue-50 disabled:text-slate-400"
                  [disabled]="serie.cantidad === 0"
                >
                  {{ serie.cantidad }} · Ver
                </button>
              </div>
            }
            <p class="text-xs text-slate-500 sm:col-span-2">
              Total: <strong class="text-slate-800">{{ total(general()) }}</strong>
            </p>
          </div>
        </div>
      </article>

      <div>
        <h2 class="mb-3 font-bold text-slate-800">Incidencias por repartidor</h2>
        @if (porRepartidor().length > 0) {
          <div class="grid grid-cols-1 gap-4 xl:grid-cols-2">
            @for (repartidor of porRepartidor(); track repartidor.id) {
              <article class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm">
                <div class="flex items-center justify-between gap-3">
                  <h3 class="truncate text-sm font-bold text-slate-800">
                    {{ nombreRepartidor(repartidor.id) }}
                  </h3>
                  <span class="shrink-0 rounded-full bg-slate-100 px-2.5 py-1 text-xs font-bold text-slate-700">
                    {{ total(repartidor.series) }} incidencias
                  </span>
                </div>

                <div class="mt-4 flex items-center gap-4">
                  <div
                    class="h-24 w-24 shrink-0 rounded-full"
                    [style.background]="gradiente(repartidor.series)"
                    role="img"
                    [attr.aria-label]="'Gráfico circular de ' + total(repartidor.series) + ' incidencias para ' + nombreRepartidor(repartidor.id)"
                  ></div>
                  <div class="grid min-w-0 flex-1 grid-cols-1 gap-1.5 sm:grid-cols-2">
                    @for (serie of repartidor.series; track serie.tipo) {
                      <div class="flex items-center justify-between gap-2 text-[11px]">
                        <span class="flex min-w-0 items-center gap-1.5 text-slate-600">
                          <span class="h-2 w-2 shrink-0 rounded-full" [style.background]="serie.color"></span>
                          <span class="truncate">{{ serie.etiqueta }}</span>
                        </span>
                        <button
                          type="button"
                          (click)="verDetalle(repartidor.id, serie.tipo)"
                          [attr.aria-label]="'Ver ' + serie.cantidad + ' incidencias de tipo ' + serie.etiqueta + ' para ' + nombreRepartidor(repartidor.id)"
                          class="rounded-md px-2 py-1 font-bold text-blue-700 hover:bg-blue-50 disabled:text-slate-400"
                          [disabled]="serie.cantidad === 0"
                        >
                          {{ serie.cantidad }} · Ver
                        </button>
                      </div>
                    }
                  </div>
                </div>
              </article>
            }
          </div>
        } @else {
          <p class="rounded-xl border border-slate-200 bg-white p-4 text-sm text-slate-500">
            No hay repartidores registrados para mostrar.
          </p>
        }
      </div>

      @if (detalleSeleccionado(); as seleccion) {
        <article class="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm">
          <header class="flex flex-wrap items-center justify-between gap-3 border-b border-slate-100 p-4">
            <div>
              <h2 class="font-bold text-slate-800">
                Detalle de incidencias
                @if (seleccion.tipo) {
                  · {{ etiquetaTipo(seleccion.tipo) }}
                }
              </h2>
              <p class="mt-1 text-xs text-slate-500">
                {{ seleccion.repartidorId
                  ? nombreRepartidor(seleccion.repartidorId)
                  : 'Todos los repartidores' }}
                · {{ incidenciasFiltradas().length }} registro(s)
              </p>
            </div>
            <button
              type="button"
              (click)="detalleSeleccionado.set(null)"
              class="rounded-lg px-3 py-1.5 text-xs font-bold text-slate-600 hover:bg-slate-100"
            >
              Cerrar detalle
            </button>
          </header>

          <div class="overflow-x-auto">
            <table class="min-w-full text-left text-xs">
              <thead class="bg-slate-50 text-slate-500">
                <tr>
                  <th class="px-4 py-3">Fecha</th>
                  <th class="px-4 py-3">Repartidor</th>
                  <th class="px-4 py-3">Pedido</th>
                  <th class="px-4 py-3">Tipo</th>
                  <th class="px-4 py-3">Descripción</th>
                  <th class="px-4 py-3">Estado</th>
                  <th class="px-4 py-3">Acción</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-slate-100">
                @for (incidencia of incidenciasFiltradas(); track incidencia.id) {
                  <tr class="align-top hover:bg-slate-50">
                    <td class="whitespace-nowrap px-4 py-3 text-slate-600">
                      {{ incidencia.creadoEn | date:'dd/MM/yyyy HH:mm' }}
                    </td>
                    <td class="px-4 py-3 font-semibold text-slate-700">
                      {{ nombreRepartidor(incidencia.repartidorId) }}
                    </td>
                    <td class="whitespace-nowrap px-4 py-3 font-mono text-slate-600">
                      {{ incidencia.pedidoId ? 'Pedido asociado' : 'Sin pedido asociado' }}
                    </td>
                    <td class="whitespace-nowrap px-4 py-3 text-slate-700">
                      {{ etiquetaTipo(incidencia.tipo) }}
                    </td>
                    <td class="min-w-56 px-4 py-3 text-slate-600">
                      {{ incidencia.descripcion }}
                    </td>
                    <td class="whitespace-nowrap px-4 py-3 text-slate-600">
                      {{ incidencia.estado.replace('_', ' ') }}
                    </td>
                    <td class="whitespace-nowrap px-4 py-3"><button type="button" (click)="abrirCaso(incidencia)" class="rounded-lg border border-blue-200 px-3 py-1.5 font-bold text-blue-800 hover:bg-blue-50">Ver caso</button></td>
                  </tr>
                } @empty {
                  <tr>
                    <td colspan="7" class="px-4 py-8 text-center text-slate-500">
                      No hay incidencias para este filtro.
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        </article>
      }
      }
      @if (casoSeleccionado(); as caso) {
        <div class="fixed inset-0 z-[1200] grid place-items-center bg-slate-950/60 p-3" (click)="cerrarCaso()">
          <section role="dialog" aria-modal="true" aria-labelledby="incidencia-caso-titulo" class="max-h-[92dvh] w-full max-w-3xl space-y-4 overflow-y-auto rounded-2xl bg-white p-4 shadow-2xl sm:p-6" (click)="$event.stopPropagation()">
            <header class="flex items-start justify-between gap-3"><div><h2 id="incidencia-caso-titulo" class="text-lg font-black text-slate-900">Caso de incidencia</h2><p class="text-xs text-slate-500">{{ caso.id || 'ID no disponible' }} · {{ etiquetaTipo(caso.tipo) }}</p></div><button type="button" (click)="cerrarCaso()" class="rounded-lg border px-3 py-2 text-sm font-bold">Cerrar</button></header>
            @if (cargandoCaso()) {<p role="status" class="rounded-lg bg-slate-50 p-3 text-sm">Cargando acciones y contexto del caso…</p>}
            @if (errorCaso()) {<p role="alert" class="rounded-lg bg-red-50 p-3 text-sm text-red-800">{{ errorCaso() }}</p>}
            <div class="grid gap-3 sm:grid-cols-2"><p class="rounded-lg bg-slate-50 p-3 text-sm"><b>Estado:</b> {{ caso.estado || 'No disponible' }}</p><p class="rounded-lg bg-slate-50 p-3 text-sm"><b>Fecha:</b> {{ caso.creadoEn ? (caso.creadoEn | date:'dd/MM/yyyy HH:mm') : 'No disponible' }}</p><p class="rounded-lg bg-slate-50 p-3 text-sm"><b>Repartidor:</b> {{ caso.repartidorId ? nombreRepartidor(caso.repartidorId) : 'No disponible' }}</p><p class="rounded-lg bg-slate-50 p-3 text-sm"><b>Vehículo:</b> {{ vehiculoCaso(caso) }}</p><p class="rounded-lg bg-slate-50 p-3 text-sm"><b>Pedido:</b> {{ numeroPedidoCaso(caso.pedidoId) }}</p><p class="rounded-lg bg-slate-50 p-3 text-sm"><b>Estado operativo:</b> {{ estadoOperativoCaso(caso) }}</p><p class="rounded-lg bg-slate-50 p-3 text-sm sm:col-span-2"><b>Entrega asociada:</b> {{ estadoEntregaCaso(caso) }}</p></div>
            <section><h3 class="text-sm font-black">Descripción completa</h3><p class="mt-1 whitespace-pre-wrap break-words rounded-lg border p-3 text-sm">{{ caso.descripcion || 'No disponible en este reporte histórico.' }}</p></section>
            <section><h3 class="text-sm font-black">Datos adicionales</h3><div class="mt-2 grid gap-2 text-sm sm:grid-cols-2"><p><b>Gravedad:</b> {{ caso.gravedad || 'No disponible' }}</p><p><b>Puede continuar:</b> {{ caso.puedeContinuarTrabajando === undefined ? 'No disponible' : (caso.puedeContinuarTrabajando ? 'Sí' : 'No') }}</p><p class="sm:col-span-2"><b>Observaciones:</b> {{ caso.observaciones || 'No disponible' }}</p><p><b>Diagnóstico:</b> {{ caso.diagnostico || 'No disponible' }}</p><p><b>Solución:</b> {{ caso.solucion || 'No disponible' }}</p></div></section>
            <section><h3 class="text-sm font-black">Evidencias</h3>@if (caso.evidencias?.length) {<ul class="mt-2 space-y-1">@for (evidencia of caso.evidencias; track evidencia) {<li><a [href]="evidencia" target="_blank" rel="noopener noreferrer" class="break-all text-sm font-semibold text-blue-700 underline">Abrir evidencia</a></li>}</ul>} @else {<p class="mt-1 text-sm text-slate-500">No hay evidencias disponibles.</p>}</section>
            <section><h3 class="text-sm font-black">Historial de cambios</h3>@if (caso.historialCambios?.length) {<ol class="mt-2 space-y-2">@for (cambio of caso.historialCambios; track cambio.operacionId || $index) {<li class="rounded-lg border p-3 text-sm"><b>{{ cambio.estado || 'Estado no disponible' }}</b> · {{ cambio.fecha ? (cambio.fecha | date:'dd/MM/yyyy HH:mm') : 'Fecha no disponible' }}<p><b>Responsable:</b> {{ responsableHistorial(cambio.responsableId, caso.repartidorId) }}</p><p><b>Motivo:</b> {{ cambio.motivo || 'No disponible en este reporte histórico.' }}</p></li>}</ol>} @else {<p class="mt-1 text-sm text-slate-500">El historial no está disponible para este reporte histórico.</p>}</section>
            <section class="space-y-2 border-t pt-4"><h3 class="text-sm font-black">Acciones disponibles</h3>@if (!accionesCaso()) {<p class="text-sm text-slate-500">No se pudieron consultar las acciones del caso.</p>} @else {@for (accion of accionesCaso()!.acciones; track accion.estadoDestino) {<div class="flex flex-col gap-2 rounded-lg border p-3 sm:flex-row sm:items-center sm:justify-between"><div><b class="text-sm">{{ accion.etiqueta }}</b>@if (!accion.disponible) {<p class="text-xs text-amber-800">{{ accion.motivoBloqueo || 'Acción no disponible para el estado actual.' }}</p>}</div><button type="button" [disabled]="!accion.disponible || guardandoAccion()" (click)="seleccionarAccion(accion)" class="min-h-10 rounded-lg bg-blue-700 px-3 py-2 text-sm font-bold text-white disabled:bg-slate-300">{{ accion.disponible ? 'Elegir acción' : 'Bloqueada' }}</button></div>}}
              @if (accionPendiente(); as accion) {<label class="block text-sm font-semibold">Motivo obligatorio<textarea [(ngModel)]="motivoAccion" rows="3" class="mt-1 w-full rounded-lg border p-3" placeholder="Describe por qué se cambia el estado"></textarea></label><div class="flex justify-end gap-2"><button type="button" (click)="accionPendiente.set(null)" [disabled]="guardandoAccion()" class="rounded-lg border px-3 py-2">Cancelar</button><button type="button" (click)="confirmarAccion(accion)" [disabled]="guardandoAccion() || !motivoAccion.trim()" class="rounded-lg bg-emerald-700 px-4 py-2 font-bold text-white disabled:opacity-50">{{ guardandoAccion() ? 'Guardando…' : 'Confirmar cambio' }}</button></div>}
            </section>
          </section>
        </div>
      }
    </section>
  `,
  imports: [DatePipe, FormsModule]
})
export class IncidenciasChartsComponent {
  readonly service = inject(OlitrackService);
  readonly incidencias = input<Incidencia[]>([]);
  readonly repartidores = input<Repartidor[]>([]);
  readonly usuarios = input<Usuario[]>([]);
  readonly pedidos = input<any[]>([]);
  readonly vehiculos = input<any[]>([]);
  readonly modoBandeja = input(false);
  readonly tiposBandeja = [...TIPOS_INCIDENCIA, { tipo: 'RECHAZO_CLIENTE', etiqueta: 'Rechazo del cliente' }];
  readonly errorBandeja = signal('');
  readonly accionesBandeja = signal<Record<string, AccionesIncidencia>>({});
  estadoBandeja = 'PENDIENTES';
  tipoBandeja = '';
  repartidorBandeja = '';
  desdeBandeja = '';
  hastaBandeja = '';
  readonly casoSeleccionado = signal<Incidencia | null>(null);
  readonly accionesCaso = signal<AccionesIncidencia | null>(null);
  readonly cargandoCaso = signal(false);
  readonly guardandoAccion = signal(false);
  readonly errorCaso = signal('');
  readonly accionPendiente = signal<AccionIncidencia | null>(null);
  motivoAccion = '';
  private operacionAccion = '';

  ngOnInit(): void {
    if (this.modoBandeja()) void this.actualizarBandeja();
  }

  async actualizarBandeja(): Promise<void> {
    this.errorBandeja.set('');
    try {
      await this.service.reloadIncidencias();
      await this.actualizarAccionesBandeja();
    } catch (error) {
      this.errorBandeja.set(this.service.mensajeError(error, 'No se pudo actualizar la bandeja.'));
    }
  }

  private async actualizarAccionesBandeja(): Promise<void> {
    const acciones = await this.service.accionesIncidenciasPendientes();
    this.accionesBandeja.set(Object.fromEntries(acciones.map(a => [a.incidenciaId, a])));
  }

  conteo(estado: string): number {
    return this.incidencias().filter(c => c.estado === estado).length;
  }

  casosBandeja(): Incidencia[] {
    return this.incidencias().filter(c => {
      if (this.estadoBandeja === 'PENDIENTES' && c.estado === 'CERRADA') return false;
      if (this.estadoBandeja && this.estadoBandeja !== 'PENDIENTES' && c.estado !== this.estadoBandeja) return false;
      if (this.tipoBandeja && c.tipo !== this.tipoBandeja) return false;
      if (this.repartidorBandeja && c.repartidorId !== this.repartidorBandeja) return false;
      if (!this.desdeBandeja && !this.hastaBandeja) return true;
      const fecha = new Date(c.creadoEn);
      if (Number.isNaN(fecha.getTime())) return false;
      const dia = new Intl.DateTimeFormat('sv-SE', { timeZone: 'America/Lima' }).format(fecha);
      return (!this.desdeBandeja || dia >= this.desdeBandeja) && (!this.hastaBandeja || dia <= this.hastaBandeja);
    }).sort((a, b) => (b.creadoEn || '').localeCompare(a.creadoEn || ''));
  }

  antiguedad(fecha?: string): string {
    const minutos = Math.floor((Date.now() - Date.parse(fecha ?? '')) / 60000);
    if (!Number.isFinite(minutos) || minutos < 0) return 'No disponible';
    if (minutos < 60) return `${minutos} min`;
    if (minutos < 1440) return `${Math.floor(minutos / 60)} h`;
    return `${Math.floor(minutos / 1440)} días`;
  }

  accionBandeja(caso: Incidencia): string {
    if (caso.estado === 'ABIERTA') return 'Pasar a revisión';
    if (caso.estado === 'CERRADA') return 'El caso ya está cerrado.';
    const cierre = this.accionesBandeja()[caso.id]?.acciones.find(a => a.estadoDestino === 'CERRADA');
    return cierre?.disponible ? cierre.etiqueta : cierre?.motivoBloqueo || 'Consulta la disponibilidad en el caso.';
  }
  readonly detalleSeleccionado = signal<{
    repartidorId: string | null;
    tipo: TipoIncidencia | null;
  } | null>(null);

  readonly general = computed(() => this.resumir(this.incidencias()));

  readonly porRepartidor = computed(() => {
    const ids = new Set([
      ...this.repartidores().map(repartidor => repartidor.id),
      ...this.incidencias().map(incidencia => incidencia.repartidorId)
    ]);

    return [...ids].map(id => ({
      id,
      series: this.resumir(
        this.incidencias().filter(incidencia => incidencia.repartidorId === id)
      )
    }));
  });

  readonly incidenciasFiltradas = computed(() => {
    const filtro = this.detalleSeleccionado();
    if (!filtro) {
      return [];
    }

    return this.incidencias()
      .filter(incidencia =>
        !filtro.repartidorId ||
        incidencia.repartidorId === filtro.repartidorId
      )
      .filter(incidencia =>
        !filtro.tipo || incidencia.tipo === filtro.tipo
      )
      .sort((a, b) =>
        new Date(b.creadoEn).getTime() - new Date(a.creadoEn).getTime()
      );
  });

  verDetalle(
    repartidorId: string | null,
    tipo: TipoIncidencia
  ): void {
    this.detalleSeleccionado.set({ repartidorId, tipo });
  }

  async abrirCaso(incidencia: Incidencia): Promise<void> {
    this.casoSeleccionado.set(incidencia);
    this.errorCaso.set('');
    this.accionPendiente.set(null);
    this.cargandoCaso.set(true);
    try {
      const [detalle, acciones] = await Promise.all([
        this.service.obtenerIncidencia(incidencia.id),
        this.service.obtenerAccionesIncidencia(incidencia.id)
      ]);
      this.casoSeleccionado.set(detalle);
      this.accionesCaso.set(acciones);
    } catch (error) {
      this.errorCaso.set(this.service.mensajeError(error, 'No se pudo cargar el caso.'));
      this.accionesCaso.set(null);
    } finally {
      this.cargandoCaso.set(false);
    }
  }

  cerrarCaso(): void {
    if (this.guardandoAccion()) return;
    this.casoSeleccionado.set(null);
    this.accionesCaso.set(null);
    this.accionPendiente.set(null);
  }

  seleccionarAccion(accion: AccionIncidencia): void {
    if (!accion.disponible) return;
    this.motivoAccion = '';
    this.operacionAccion = globalThis.crypto.randomUUID();
    this.accionPendiente.set(accion);
  }

  async confirmarAccion(accion: AccionIncidencia): Promise<void> {
    const caso = this.casoSeleccionado();
    const estadoActual = this.accionesCaso()?.estadoActual;
    const motivo = this.motivoAccion.trim();
    if (!caso || !estadoActual || !motivo || this.guardandoAccion()) return;
    this.guardandoAccion.set(true);
    this.errorCaso.set('');
    try {
      await this.service.cambiarEstadoIncidencia(caso.id, estadoActual, accion.estadoDestino, motivo,
        this.operacionAccion);
      this.accionPendiente.set(null);
      this.motivoAccion = '';
      await this.abrirCaso(caso);
      if (this.modoBandeja()) await this.actualizarAccionesBandeja();
    } catch (error) {
      if ((error as { status?: number }).status === 409) await this.abrirCaso(caso);
      this.errorCaso.set(this.service.mensajeError(error, 'No se pudo confirmar la acción.'));
    } finally {
      this.guardandoAccion.set(false);
    }
  }

  numeroPedidoCaso(pedidoId?: string): string {
    if (!pedidoId) return 'No disponible';
    const pedido = this.pedidos().find(item => item.id === pedidoId);
    return pedido ? `#${pedido.numeroComercial || pedido.id}` : 'No disponible';
  }

  vehiculoCaso(caso: Incidencia): string {
    const pedido = this.pedidos().find(item => item.id === caso.pedidoId);
    const entrega = pedido?.entregasParciales?.find((item: any) => item.id === caso.entregaParcialId);
    const vehiculoId = caso.vehiculoId || entrega?.vehiculoId
      || this.repartidores().find(item => item.id === caso.repartidorId)?.vehiculoId;
    if (!vehiculoId) return 'No disponible';
    const vehicle = this.vehiculos().find(item => item.id === vehiculoId);
    return vehicle ? `${vehicle.nombre || vehicle.placa || 'Vehículo sin identificar'}${vehicle.placa ? ` · ${vehicle.placa}` : ''}` : 'No disponible';
  }

  estadoOperativoCaso(caso: Incidencia): string {
    const pedido = this.pedidos().find(item => item.id === caso.pedidoId);
    if (pedido) return `Pedido ${pedido.estado || 'No disponible'}`;
    const vehicle = this.vehiculos().find(item => item.id === caso.vehiculoId);
    return vehicle?.estadoOperativo || 'No disponible';
  }

  estadoEntregaCaso(caso: Incidencia): string {
    if (!caso.entregaParcialId) return 'No disponible';
    if (caso.estadoEntrega) return `${caso.estadoEntrega} · ${caso.entregaParcialId}`;
    for (const pedido of this.pedidos()) {
      const entrega = pedido.entregasParciales?.find((item: any) => item.id === caso.entregaParcialId);
      if (entrega) return `${entrega.estado || 'Estado no disponible'} · ${entrega.id}`;
    }
    return 'Entrega asociada no disponible';
  }

  responsableHistorial(id?: string, repartidorId?: string): string {
    if (!id) return 'No disponible';
    if (id === repartidorId) return this.nombreRepartidor(id);
    return this.usuarios().find(user => user.id === id)?.nombre
      || this.repartidores().find(r => r.id === id)?.nombreUsuario || 'Responsable no disponible';
  }

  etiquetaTipo(tipo: TipoIncidencia): string {
    return TIPOS_INCIDENCIA.find(item => item.tipo === tipo)?.etiqueta ?? tipo;
  }

  total(series: IncidenciaSerie[]): number {
    return series.reduce((suma, item) => suma + item.cantidad, 0);
  }

  gradiente(series: IncidenciaSerie[]): string {
    const total = this.total(series);
    if (total === 0) {
      return 'conic-gradient(#e2e8f0 0% 100%)';
    }

    let acumulado = 0;
    const partes = series
      .filter(item => item.cantidad > 0)
      .map(item => {
        const inicio = acumulado;
        acumulado += (item.cantidad / total) * 100;
        return `${item.color} ${inicio}% ${acumulado}%`;
      });

    return `conic-gradient(${partes.join(', ')})`;
  }

  nombreRepartidor(repartidorId: string): string {
    const repartidor = this.repartidores().find(item => item.id === repartidorId);
    const usuario = this.usuarios().find(item => item.id === repartidor?.usuarioId);
    return usuario?.nombre ?? repartidor?.nombreUsuario ?? 'Repartidor no disponible';
  }

  private resumir(incidencias: Incidencia[]): IncidenciaSerie[] {
    return TIPOS_INCIDENCIA.map(tipo => ({
      ...tipo,
      cantidad: incidencias.filter(incidencia => incidencia.tipo === tipo.tipo).length
    }));
  }
}
