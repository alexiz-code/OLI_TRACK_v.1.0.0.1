import { Component, computed, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AccionResolucionEntrega, EntregaParcial, Pedido } from '../../core/models/pedido.models';
import { OlitrackService } from '../../core/services/olitrack.service';

@Component({
  selector: 'app-entrega-parcial-resolucion',
  standalone: true,
  imports: [FormsModule],
  template: `
    <button type="button" (click)="abrir()" class="mt-2 rounded-lg border border-amber-300 bg-amber-50 px-2.5 py-1.5 text-xs font-bold text-amber-900">
      Resolver entrega fallida
    </button>
    @if (abierta()) {
      <div class="fixed inset-0 z-[1300] grid place-items-center bg-slate-950/60 p-3" (click)="cerrar()">
        <section role="dialog" aria-modal="true" class="max-h-[92dvh] w-full max-w-xl space-y-3 overflow-y-auto rounded-2xl bg-white p-5 shadow-2xl" (click)="$event.stopPropagation()">
          <h3 class="text-lg font-black">Resolver entrega · pedido {{ service.etiquetaPedido(pedido()) }}</h3>
          <div class="rounded-xl border border-amber-200 bg-amber-50 p-3 text-sm">
            <p><b>Entrega fallida:</b> {{ entrega().id }}</p>
            <p><b>Repartidor / moto:</b> {{ service.nombreRepartidorVisible(entrega().repartidorId) }} · {{ service.nombreVehiculoVisible(entrega().vehiculoId) }}</p>
            <p><b>Reserva protegida:</b> {{ entrega().reservaId }} · {{ entrega().reservaEstado || 'estado no disponible' }}</p>
            @for (linea of entrega().productos; track linea.productoId) {
              <p>{{ service.nombreProductoVisible(linea.productoId) }}: {{ linea.cantidadEntregada }}/{{ linea.cantidadAsignada }} entregadas · {{ linea.cantidadAsignada - linea.cantidadEntregada }} pendientes</p>
            }
          </div>
          <label class="block text-sm font-semibold">Acción
            <select [(ngModel)]="accion" class="mt-1 w-full rounded-xl border p-2">
              <option value="REINTENTAR_MISMA_MOTO">Reintentar con la misma moto</option>
              <option value="REASIGNAR_OTRA_MOTO">Reasignar usando stock propio de la moto destino</option>
              <option value="DEVOLVER_A_PLANTA">Devolver físicamente a planta</option>
              <option value="REGISTRAR_PERDIDA_O_DANO">Registrar pérdida o daño físico</option>
            </select>
          </label>
          @if (accion === 'REASIGNAR_OTRA_MOTO') {
            <label class="block text-sm font-semibold">Origen del stock destino
              <select [(ngModel)]="modoReasignacion" class="mt-1 w-full rounded-xl border p-2">
                <option value="STOCK_PROPIO">Usar stock propio ya cargado en la moto destino</option>
                <option value="TRASLADO_FISICO">Trasladar físicamente las unidades desde la moto origen</option>
              </select>
            </label>
            @if (modoReasignacion === 'STOCK_PROPIO') {
              <p class="rounded-lg border border-sky-200 bg-sky-50 p-3 text-sm text-sky-900">La moto destino debe tener esas unidades físicamente cargadas y disponibles. Se reservan allí; la reserva y mercancía de origen quedan protegidas hasta registrar su devolución o pérdida.</p>
            } @else {
              <p class="rounded-lg border border-amber-200 bg-amber-50 p-3 text-sm text-amber-900">Confirma solo después de trasladar físicamente las cantidades desde la moto origen. La operación descontará la carga y reserva del origen, sumará carga y reserva al destino y dejará dos movimientos auditables. No se genera un movimiento de Kardex de planta.</p>
            }
            <label class="block text-sm font-semibold">Repartidor destino
              <select [(ngModel)]="nuevoRepartidorId" class="mt-1 w-full rounded-xl border p-2">
                <option value="">Selecciona repartidor disponible</option>
                @for (r of repartidoresDisponibles(); track r.id) {
                  <option [value]="r.id">{{ service.nombreRepartidorVisible(r.id) }} · {{ service.nombreVehiculoVisible(r.vehiculoId) }}</option>
                }
              </select>
            </label>
          }
          <label class="block text-sm font-semibold">Motivo y referencia física
            <textarea [(ngModel)]="motivo" maxlength="500" rows="3" class="mt-1 w-full rounded-xl border p-2" placeholder="Describe qué ocurrió y quién verificó el producto"></textarea>
          </label>
          <label class="flex gap-2 rounded-xl border p-3 text-sm">
            <input type="checkbox" [(ngModel)]="confirmacionFisica" class="mt-1" />
            <span>Confirmo que verifiqué físicamente las cantidades indicadas y que esta acción coincide con su ubicación/estado real. No registraré devoluciones o pérdidas sin verificación.</span>
          </label>
          @if (error()) { <p role="alert" class="rounded-lg bg-red-50 p-2 text-sm text-red-700">{{ error() }}</p> }
          <div class="flex justify-end gap-2">
            <button type="button" (click)="cerrar()" [disabled]="guardando()" class="rounded-lg border px-3 py-2">Cancelar</button>
            <button type="button" (click)="resolver()" [disabled]="guardando() || !confirmacionFisica || !motivo.trim() || (accion === 'REASIGNAR_OTRA_MOTO' && !nuevoRepartidorId)" class="rounded-lg bg-amber-700 px-3 py-2 font-bold text-white disabled:opacity-50">{{ guardando() ? 'Registrando…' : 'Confirmar resolución' }}</button>
          </div>
        </section>
      </div>
    }
  `
})
export class EntregaParcialResolucionComponent {
  readonly service = inject(OlitrackService);
  readonly pedido = input.required<Pedido>();
  readonly entrega = input.required<EntregaParcial>();
  readonly abierta = signal(false);
  readonly guardando = signal(false);
  readonly error = signal('');
  readonly repartidoresDisponibles = computed(() => {
    const estadosOcupados = new Set(['ASIGNADA', 'PREPARADA', 'EN_CAMINO', 'FALLIDA', 'PENDIENTE_RESOLUCION']);
    const ocupados = new Set(this.service.pedidos()
      .filter(pedido => !['ENTREGADO', 'CANCELADO'].includes(pedido.estado))
      .flatMap(pedido => pedido.entregasParciales ?? [])
      .filter(entrega => estadosOcupados.has(entrega.estado))
      .map(entrega => entrega.repartidorId));

    return this.service.repartidores().filter(repartidor =>
      repartidor.activo
      && repartidor.estado === 'DISPONIBLE'
      && !!repartidor.vehiculoId
      && repartidor.id !== this.entrega().repartidorId
      && !ocupados.has(repartidor.id)
    );
  });
  accion: AccionResolucionEntrega = 'REINTENTAR_MISMA_MOTO';
  nuevoRepartidorId = '';
  modoReasignacion: 'STOCK_PROPIO' | 'TRASLADO_FISICO' = 'STOCK_PROPIO';
  motivo = '';
  confirmacionFisica = false;

  abrir(): void { this.accion = 'REINTENTAR_MISMA_MOTO'; this.nuevoRepartidorId = ''; this.modoReasignacion = 'STOCK_PROPIO'; this.motivo = ''; this.confirmacionFisica = false; this.error.set(''); this.abierta.set(true); }
  cerrar(): void { if (!this.guardando()) this.abierta.set(false); }

  async resolver(): Promise<void> {
    if (!this.confirmacionFisica || !this.motivo.trim()) return;
    this.guardando.set(true); this.error.set('');
    try {
      await this.service.resolverEntregaParcial(this.pedido().id, this.entrega().id, {
        idempotencyKey: crypto.randomUUID(), accion: this.accion, motivo: this.motivo.trim(),
        confirmacionFisica: this.confirmacionFisica,
        transferenciaFisica: this.accion === 'REASIGNAR_OTRA_MOTO' && this.modoReasignacion === 'TRASLADO_FISICO',
        ...(this.accion === 'REASIGNAR_OTRA_MOTO' ? { nuevoRepartidorId: this.nuevoRepartidorId } : {})
      });
      await Promise.all([this.service.reloadPedidosAdmin(), this.service.reloadRepartidores()]);
      this.service.triggerToast('SUCCESS', 'Resolución registrada', 'La reserva, el inventario y el historial se actualizaron de forma atómica.');
      this.abierta.set(false);
    } catch (e) {
      this.error.set(this.service.mensajeError(e, 'No se pudo resolver la entrega. Actualiza el pedido e inténtalo de nuevo.'));
    } finally { this.guardando.set(false); }
  }
}
