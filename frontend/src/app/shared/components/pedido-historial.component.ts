import { DatePipe } from '@angular/common';
import { Component, inject, input, signal } from '@angular/core';
import { EventoPedido } from '../../core/models/operaciones.models';
import { OlitrackService } from '../../core/services/olitrack.service';

@Component({
  selector: 'app-pedido-historial',
  imports: [DatePipe],
  template: `
    <details class="mt-2 max-w-xl whitespace-normal" #panel (toggle)="panel.open && cargar()">
      <summary class="cursor-pointer rounded-lg border px-3 py-2 text-xs font-bold">Historial del pedido</summary>
      @if (cargando()) { <p class="p-2 text-xs">Cargando historial…</p> }
      @if (error()) { <p class="p-2 text-xs text-red-700" role="alert">{{ error() }}</p> }
      @if (eventos(); as lista) {
        <ol class="mt-2 max-h-96 space-y-2 overflow-auto border-l-2 border-blue-200 pl-3 text-xs">
          @for (evento of lista; track $index) {
            <li class="rounded-lg bg-slate-50 p-2 break-words">
              <b>{{ evento.tipo }}</b> · {{ (evento.fecha | date:'dd/MM/yyyy HH:mm':'-0500') || 'Fecha no registrada' }}
              <p>{{ responsable(evento.responsable) }} · {{ evento.motivo || 'Sin motivo registrado' }}</p>
              @if (evento.referencia) {<p class="text-slate-500 break-all">Referencia: {{ evento.referencia }}</p>}
            </li>
          } @empty { <li>No hay eventos registrados.</li> }
        </ol>
      }
    </details>
  `
})
export class PedidoHistorialComponent {
  readonly pedidoId = input.required<string>();
  private readonly service = inject(OlitrackService);
  readonly eventos = signal<EventoPedido[] | null>(null);
  readonly cargando = signal(false);
  readonly error = signal('');

  async cargar(): Promise<void> {
    if (this.cargando()) return;
    this.cargando.set(true);
    this.error.set('');
    try {
      this.eventos.set(await this.service.historialOperativo(this.pedidoId()));
    } catch (e) {
      this.error.set(this.service.mensajeError(e, 'No se pudo cargar el historial.'));
    } finally {
      this.cargando.set(false);
    }
  }

  responsable(id?: string): string {
    if (!id) return 'Responsable no registrado';
    if (id === 'SISTEMA') return 'Sistema';
    const user = this.service.users().find(u => u.id === id);
    const driver = this.service.repartidores().find(r => r.id === id);
    return user?.nombre || driver?.nombreUsuario || 'Responsable sin nombre';
  }
}
