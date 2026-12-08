import { Component, Input, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { OlitrackService, ReservacionPedido } from '../../core/services/olitrack.service';

@Component({
  selector: 'app-reservacion-pedido', standalone: true, imports: [FormsModule],
  template: `
    <section class="mb-5 rounded-2xl border border-violet-200 bg-white p-4 shadow-sm">
      <div class="flex flex-wrap items-center justify-between gap-3">
        @if (!compact) {
        <div><h2 class="font-black text-slate-900">Pedir por reservación</h2><p class="text-sm text-slate-500">Programa una fecha y hora. No se envía a despacho ahora.</p></div>
        }
        <button type="button" (click)="toggle()" class="rounded-xl bg-violet-700 px-4 py-2 text-sm font-bold text-white">{{ abierto() ? 'Cerrar reservaciones' : 'Pedir por reservación' }}</button>
      </div>
      @if (abierto()) {
        <div class="mt-4 grid gap-4 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
          <div class="space-y-3">
            @if (modo !== 'CLIENTE' && !clienteInicialId) {
              <label class="block text-sm font-semibold">Cliente
                <select [ngModel]="clienteId" (ngModelChange)="seleccionarCliente($event)" name="clienteReservacion" class="mt-1 w-full rounded-lg border border-slate-300 p-2"><option value="">Seleccionar cliente…</option>@for (cliente of service.clientes(); track cliente.id) {<option [value]="cliente.id">{{ service.nombreClienteVisible(cliente.id) }}</option>}</select>
              </label>
            }
            <label class="block text-sm font-semibold">Dirección de entrega<input [ngModel]="direccionEntrega" (ngModelChange)="actualizarDireccion($event)" name="direccionReservacion" required class="mt-1 w-full rounded-lg border border-slate-300 p-2" /></label>
            <label class="block text-sm font-semibold">Distrito de entrega<select [(ngModel)]="distritoEntrega" name="distritoReservacion" required class="mt-1 w-full rounded-lg border border-slate-300 p-2"><option value="">Seleccionar distrito</option>@for (distrito of distritosDisponibles(); track distrito) {<option [value]="distrito">{{ distrito }}</option>}</select></label>
            <label class="block text-sm font-semibold">Método de pago<select [(ngModel)]="metodoPago" name="metodoPagoReservacion" class="mt-1 w-full rounded-lg border border-slate-300 p-2"><option value="EFECTIVO">Efectivo</option><option value="YAPE">Yape</option><option value="PLIN">Plin</option></select></label>
            <div class="grid grid-cols-2 gap-3">
              <label class="text-sm font-semibold">Fecha de entrega<input type="date" [(ngModel)]="fecha" [min]="hoy" name="fechaReservacion" class="mt-1 w-full rounded-lg border border-slate-300 p-2" /></label>
              <label class="text-sm font-semibold">Hora de entrega<input type="time" [(ngModel)]="hora" [min]="fecha === hoy ? horaMinima : null" name="horaReservacion" class="mt-1 w-full rounded-lg border border-slate-300 p-2" /></label>
            </div>
            <p class="text-xs text-slate-500">Hora local de Ayacucho (America/Lima). Solo se permiten horarios futuros y de atención.</p>
            <div class="grid gap-2 sm:grid-cols-2">
              @for (producto of productosActivos(); track producto.id) {
                <article class="flex min-w-0 gap-3 rounded-xl border p-3"
                  [class.border-violet-500]="cantidad(producto.id) > 0"
                  [class.bg-violet-50]="cantidad(producto.id) > 0"
                  [class.border-slate-200]="cantidad(producto.id) === 0">
                  @if (producto.imagenUrl) {
                    <img [src]="producto.imagenUrl" [alt]="producto.nombre" class="h-14 w-14 shrink-0 rounded-lg object-cover" />
                  } @else {
                    <div class="grid h-14 w-14 shrink-0 place-items-center rounded-lg bg-slate-100 text-xs text-slate-500">Sin foto</div>
                  }
                  <div class="min-w-0">
                    <h4 class="break-words text-sm font-bold text-slate-800">{{ producto.nombre }}</h4>
                    <p class="text-xs text-slate-500">{{ producto.pesoUnitarioKg ? producto.pesoUnitarioKg + ' kg' : producto.unidadMedida }}</p>
                    <p class="text-sm font-black text-blue-700">S/. {{ producto.precioUnitario.toFixed(2) }}</p>
                    <div class="mt-2 flex items-center gap-1">
                      <button type="button" (click)="fijarCantidad(producto.id, cantidad(producto.id) - 1)"
                        [disabled]="!cantidad(producto.id)" [attr.aria-label]="'Quitar una unidad de ' + producto.nombre"
                        class="h-9 w-8 rounded-lg border border-slate-300 font-bold disabled:opacity-40">−</button>
                      <input type="number" min="0" step="1" [ngModel]="cantidad(producto.id)"
                        (ngModelChange)="fijarCantidad(producto.id, $event)" [name]="'reservacion-' + producto.id"
                        [attr.aria-label]="'Cantidad para reservar de ' + producto.nombre"
                        class="h-9 w-12 min-w-0 rounded-lg border border-slate-300 text-center text-base" />
                      <button type="button" (click)="fijarCantidad(producto.id, cantidad(producto.id) + 1)"
                        [attr.aria-label]="'Añadir una unidad de ' + producto.nombre"
                        class="h-9 w-8 rounded-lg border border-slate-300 font-bold">+</button>
                    </div>
                  </div>
                </article>
              } @empty {
                <p class="text-sm text-slate-500">No hay productos activos disponibles.</p>
              }
            </div>
            @if (error()) {<p role="alert" class="rounded-lg bg-red-50 p-3 text-sm text-red-700">{{ error() }}</p>}
            <button type="button" (click)="guardar()" [disabled]="guardando()" class="rounded-xl bg-violet-700 px-4 py-2.5 text-sm font-bold text-white disabled:opacity-50">{{ guardando() ? 'Guardando…' : 'Guardar reservación' }}</button>
          </div>
          <div><h3 class="mb-2 font-bold text-slate-800">Reservaciones registradas</h3><button type="button" (click)="cargar()" class="mb-2 text-sm font-semibold text-violet-700">Actualizar</button>
            <div class="max-h-[28rem] space-y-2 overflow-y-auto">@for (reserva of reservas(); track reserva.id) {<article class="rounded-xl border border-slate-200 p-3 text-sm"><div class="flex justify-between gap-2"><b>{{ reserva.fechaEntrega }} · {{ reserva.horaEntrega }}</b><span class="rounded-full bg-violet-100 px-2 py-0.5 text-xs font-bold text-violet-800">{{ reserva.estado }}</span></div>@if (modo !== 'CLIENTE') {<p class="text-xs text-slate-500">{{ service.nombreClienteVisible(reserva.clienteId) }}</p>}
              @if (reserva.numeroPedido) {<p class="mt-1 text-xs font-bold text-emerald-700">Pedido {{ reserva.numeroPedido }}</p>}
              @if (reserva.motivoPendiente) {<p role="status" class="mt-1 rounded-lg bg-amber-50 p-2 text-xs text-amber-900">{{ reserva.motivoPendiente }}</p>}
              @if (reserva.estado !== 'CANCELADA') {<button type="button" (click)="cancelar(reserva)" class="mt-2 text-xs font-semibold text-red-700">Cancelar reservación</button>}
              <ul class="mt-2 list-inside list-disc text-slate-600">@for (linea of reserva.productos; track linea.productoId) {<li>{{ linea.nombreProducto }} · {{ linea.cantidad }}</li>}</ul></article>} @empty {<p class="rounded-xl bg-slate-50 p-4 text-sm text-slate-500">No hay reservaciones registradas.</p>}</div>
          </div>
        </div>
      }
    </section>`
})
export class ReservacionPedidoComponent {
  @Input() modo: 'CLIENTE' | 'GESTION' = 'CLIENTE';
  @Input() compact = false;
  @Input() usarCarrito = false;
  @Input() clienteInicialId?: string;
  readonly service = inject(OlitrackService);
  readonly abierto = signal(false); readonly reservas = signal<ReservacionPedido[]>([]);
  readonly seleccion = signal<Record<string, number>>({}); readonly error = signal(''); readonly guardando = signal(false);
  readonly productosActivos = computed(() => this.service.productos().filter(producto => producto.activo));
  get hoy(): string { return this.fechaLima(new Date()); }
  get horaMinima(): string {
    const ahora = new Date();
    const siguienteMinuto = new Date(ahora.getTime() + 60_000);
    return this.fechaLima(siguienteMinuto) === this.hoy
      ? new Intl.DateTimeFormat('en-GB', { timeZone: 'America/Lima', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(siguienteMinuto)
      : '23:59';
  }
  fecha = ''; hora = ''; clienteId = ''; metodoPago = 'EFECTIVO'; direccionEntrega = ''; distritoEntrega = ''; private claveOperacion = this.nuevaClave();
  private fechaLima(date: Date): string {
    const parts = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima', year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(date);
    const part = (type: string) => parts.find(item => item.type === type)?.value ?? '';
    return `${part('year')}-${part('month')}-${part('day')}`;
  }
  async toggle(): Promise<void> {
    this.abierto.update(v => !v);
    if (this.abierto()) {
      this.clienteId = this.clienteInicialId ?? this.clienteId;
      this.seleccion.set(this.usarCarrito ? Object.fromEntries(this.service.cart().map(item => [item.producto.id, item.cantidad])) : {});
      try { await this.service.reloadZonas(); } catch { /* The district list can be refreshed after a transient failure. */ }
      if (this.modo === 'GESTION' && !this.service.clientes().length) await this.service.reloadClientes();
      if (!this.service.productos().length) await this.service.reloadProductos(this.modo === 'GESTION');
      if (this.modo === 'CLIENTE') {
        this.direccionEntrega = this.service.clienteProfile()?.direccion ?? '';
      } else if (this.clienteId) {
        this.direccionEntrega = this.service.clientes().find(cliente => cliente.id === this.clienteId)?.direccion ?? '';
      }
      this.distritoEntrega = this.distritoEnDireccion(this.direccionEntrega);
      await this.cargar();
    }
  }
  async cargar(): Promise<void> { try { this.reservas.set(await this.service.listarReservacionesPedido(this.modo === 'CLIENTE')); } catch { this.error.set('No se pudieron cargar las reservaciones.'); } }
  cantidad(id: string): number { return this.seleccion()[id] ?? 0; }

  fijarCantidad(id: string, value: unknown): void {
    const cantidad = Number(value);
    this.seleccion.update(actual => {
      const siguiente = { ...actual };
      if (Number.isSafeInteger(cantidad) && cantidad > 0) siguiente[id] = cantidad;
      else delete siguiente[id];
      return siguiente;
    });
  }

  async guardar(): Promise<void> {
    this.error.set('');
    if (this.modo === 'GESTION' && !this.clienteId) { this.error.set('Selecciona un cliente.'); return; }
    if (!this.direccionEntrega.trim()) { this.error.set('Ingresa la dirección de entrega.'); return; }
    if (!this.distritoEntrega) { this.error.set('Selecciona el distrito de la dirección de entrega.'); return; }
    if (!this.fecha || !this.hora) { this.error.set('Selecciona la fecha y hora de entrega.'); return; }
    const configuracion = this.service.companyConfig();
    const instante = new Date(`${this.fecha}T${this.hora}:00-05:00`);
    if (!Number.isFinite(instante.getTime()) || instante.getTime() <= Date.now()) { this.error.set('La fecha y hora deben ser futuras en Ayacucho.'); return; }
    if (configuracion.validarHorarioAtencion && !this.dentroHorario(configuracion, this.fecha, this.hora)) {
      this.error.set('La fecha u hora elegidas están fuera del horario de atención.'); return;
    }
    const productos = this.productosActivos()
      .filter(producto => this.cantidad(producto.id) > 0)
      .map(producto => ({ productoId: producto.id, cantidad: this.cantidad(producto.id) }));
    if (!productos.length || productos.some(p => !Number.isInteger(p.cantidad) || p.cantidad <= 0)) { this.error.set('Selecciona productos con cantidades enteras mayores que cero.'); return; }
    this.guardando.set(true);
    try {
      await this.service.crearReservacionPedido({ idempotencyKey: this.claveOperacion, fechaEntrega: this.fecha, horaEntrega: this.hora, metodoPago: this.metodoPago, direccionEntrega: this.direccionEntrega.trim(), distritoEntrega: this.distritoEntrega, productos }, this.modo === 'GESTION' ? this.clienteId : undefined);
      this.claveOperacion = this.nuevaClave(); this.seleccion.set({}); this.fecha = ''; this.hora = ''; await this.cargar();
    } catch (e: any) { this.error.set(this.service.mensajeError(e, 'No se pudo registrar la reservación.')); }
    finally { this.guardando.set(false); }
  }
  async cancelar(reserva: ReservacionPedido): Promise<void> {
    try { await this.service.cancelarReservacionPedido(reserva.id); await this.cargar(); }
    catch (e: any) { this.error.set(this.service.mensajeError(e, 'No se pudo cancelar la reservaci?n o su pedido asociado.')); }
  }
  seleccionarCliente(id: string): void {
    this.clienteId = id;
    this.direccionEntrega = this.service.clientes().find(cliente => cliente.id === id)?.direccion ?? '';
    this.distritoEntrega = this.distritoEnDireccion(this.direccionEntrega);
  }
  actualizarDireccion(value: string): void { this.direccionEntrega = value; this.distritoEntrega = this.distritoEnDireccion(value); }
  distritosDisponibles(): string[] { return [...new Set(this.service.zonas().filter(z => z.activa && z.distrito?.trim()).map(z => z.distrito.trim()))]; }
  private distritoEnDireccion(value: string): string {
    const parts = new Set(value.split(/[,;]/).map(part => this.normalizar(part)));
    return this.distritosDisponibles().find(district => parts.has(this.normalizar(district))) ?? '';
  }
  private normalizar(value: string): string { return value.normalize('NFD').replace(/[\u0300-\u036f]/g, '').trim().toLowerCase(); }
  private dentroHorario(config: { validarHorarioAtencion?: boolean; horarioApertura?: string; horarioCierre?: string; diasAtencion?: string }, fecha: string, hora: string): boolean {
    const weekday = new Intl.DateTimeFormat('es-PE', { timeZone: 'America/Lima', weekday: 'long' }).format(new Date(`${fecha}T12:00:00-05:00`));
    const normalizar = (value: string) => value.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
    const dias: string[] = normalizar(config.diasAtencion ?? '').match(/lunes|martes|miercoles|jueves|viernes|sabado|domingo/g) ?? [];
    const diaActual = normalizar(weekday);
    let atendido = dias.includes(diaActual);
    if (!atendido && /\b(a|hasta)\b/.test(normalizar(config.diasAtencion ?? '')) && dias.length === 2) {
      const orden = ['lunes', 'martes', 'miercoles', 'jueves', 'viernes', 'sabado', 'domingo'];
      const desde = orden.indexOf(dias[0]), hasta = orden.indexOf(dias[1]), actual = orden.indexOf(diaActual);
      atendido = desde >= 0 && hasta >= 0 && actual >= 0 && (desde <= hasta ? actual >= desde && actual <= hasta : actual >= desde || actual <= hasta);
    }
    const apertura = config.horarioApertura ?? '00:00', cierre = config.horarioCierre ?? '23:59';
    const dentroHora = apertura <= cierre ? hora >= apertura && hora <= cierre : hora >= apertura || hora <= cierre;
    return atendido && dentroHora;
  }
  private nuevaClave(): string { return globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random()}`; }
}
