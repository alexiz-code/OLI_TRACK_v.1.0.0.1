import { HttpErrorResponse } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { EntregaParcial, Pedido, TipoIncidencia } from '../../core/models/olitrack.models';
import { OlitrackService } from '../../core/services/olitrack.service';

type Accion = { tipo: 'CONFIRMAR' } | {
  tipo: 'INCIDENCIA';
  categoria: TipoIncidencia;
  descripcion: string;
  efecto: 'CANCELAR' | 'REASIGNAR' | 'REGISTRAR';
};

interface Borrador {
  id: string;
  pedidoId: string;
  numero: string;
  entregaId?: string;
  asignadoEn?: string;
  repartidorId: string;
  accion: Accion;
  estado: 'PENDIENTE' | 'ENVIADO' | 'REVISION';
  detalle?: string;
}

@Injectable()
export class BorradoresRepartoService {
  private readonly api = inject(OlitrackService);
  private readonly storageKey = computed(() => {
    const usuario = this.api.currentUser();
    return usuario?.id ? 'olitrack-borradores-v1:' + usuario.id : '';
  });
  readonly borradores = signal<Borrador[]>([]);
  readonly sincronizando = signal(false);

  cargar(): void {
    if (!this.storageKey() || typeof localStorage === 'undefined') return;
    try {
      this.borradores.set(JSON.parse(localStorage.getItem(this.storageKey()) ?? '[]'));
    } catch {
      this.borradores.set([]);
    }
  }

  guardar(pedido: Pedido, entrega: EntregaParcial | undefined | null, accion: Accion, id?: string): void {
    const repartidorId = this.api.repartidorProfile()?.id;
    const asignadoEn = entrega?.asignadoEn || pedido.asignadoEn;
    if (!repartidorId || !this.storageKey() || (!entrega?.id && !asignadoEn))
      throw new Error('El intento de entrega no tiene una referencia verificable. Actualiza tus entregas antes de guardar.');
    this.cargar();
    id ??= accion.tipo === 'CONFIRMAR'
      ? ['confirmar', pedido.id, entrega?.id || asignadoEn].join(':')
      : globalThis.crypto.randomUUID();
    if (this.borradores().some(b => b.id === id)) return;
    const nuevo: Borrador = {
      id, pedidoId: pedido.id, numero: this.api.etiquetaPedido(pedido), entregaId: entrega?.id,
      asignadoEn, repartidorId, accion, estado: 'PENDIENTE',
    };
    this.persistir([...this.borradores(), nuevo], this.storageKey());
  }

  quitar(id: string): void {
    this.cargar();
    this.persistir(this.borradores().filter(b => b.id !== id), this.storageKey());
  }

  private persistir(datos: Borrador[], clave: string): void {
    if (!clave || clave !== this.storageKey()) throw new Error('La sesión cambió.');
    localStorage.setItem(clave, JSON.stringify(datos));
    this.borradores.set(datos);
  }

  async sincronizar(): Promise<void> {
    const clave = this.storageKey();
    if (!clave || this.sincronizando() || typeof navigator === 'undefined' || !navigator.onLine) return;
    this.sincronizando.set(true);
    try {
      const vaciar = async () => {
        this.cargar();
        for (const borrador of this.borradores().filter(d => d.estado === 'PENDIENTE')) {
          if (this.storageKey() !== clave) return;
          let resultado = borrador;
          try {
            await this.enviar(borrador);
            resultado = { ...borrador, estado: 'ENVIADO', detalle: undefined };
          } catch (error) {
            if (error instanceof HttpErrorResponse && (error.status === 0 || error.status >= 500 || error.status === 401)) break;
            resultado = { ...borrador, estado: 'REVISION',
              detalle: this.api.mensajeError(error, 'La entrega cambió o dejó de estar disponible. Revisa el pedido antes de reenviar.') };
          }
          this.cargar();
          this.persistir(this.borradores().map(d => d.id === resultado.id ? resultado : d), clave);
        }
      };
      if (navigator.locks) await navigator.locks.request(clave, vaciar);
      else await vaciar();
    } finally {
      this.sincronizando.set(false);
    }
  }

  private async enviar(b: Borrador): Promise<void> {
    const pedido = await this.api.pedidoParaSincronizar(b.pedidoId);
    const parte = b.entregaId ? pedido.entregasParciales?.find(e => e.id === b.entregaId) : undefined;
    const mismoIntento = b.entregaId
      ? parte?.repartidorId === b.repartidorId && (!b.asignadoEn || parte?.asignadoEn === b.asignadoEn)
      : pedido.repartidorId === b.repartidorId && b.asignadoEn === pedido.asignadoEn;
    const estado = b.entregaId ? parte?.estado : pedido.estado;
    if (b.accion.tipo === 'CONFIRMAR' && mismoIntento && (estado === 'ENTREGADO' || estado === 'ENTREGADA')) return;
    if (b.accion.tipo === 'INCIDENCIA') {
      const registrada = await this.api.obtenerIncidencia(b.id).catch(error => {
        if (error instanceof HttpErrorResponse && error.status === 404) return null;
        throw error;
      });
      if (registrada && (registrada.pedidoId !== pedido.id || registrada.entregaParcialId !== b.entregaId
          && (registrada.entregaParcialId || b.entregaId))) throw new Error('La incidencia guardada pertenece a otro intento.');
      if (registrada && (b.accion.efecto === 'REGISTRAR'
          || (b.accion.efecto === 'REASIGNAR' && (parte?.incidencias?.includes(b.id) && parte.estado === 'RESUELTA'))
          || (b.accion.efecto === 'CANCELAR' && pedido.estado === 'CANCELADO'))) return;
      if (!mismoIntento || estado !== 'EN_CAMINO') throw new Error('El intento cambió desde que guardaste el borrador.');
      if (!registrada) await this.api.registrarIncidencia(b.pedidoId, b.accion.categoria, b.accion.descripcion, b.id);
      if (b.accion.efecto === 'CANCELAR') await this.api.changeOrderStatus(b.pedidoId, 'CANCELADO', b.accion.descripcion, b.entregaId);
      if (b.accion.efecto === 'REASIGNAR') {
        if (parte) await this.api.registrarEntregaParcialFallida(b.pedidoId, parte.id, b.accion.descripcion, b.accion.categoria, b.id);
        else await this.api.registrarEntregaFallida(b.pedidoId, b.accion.descripcion, b.accion.categoria, b.id);
      }
      return;
    }
    if (!mismoIntento || estado !== 'EN_CAMINO') throw new Error('La entrega ya no está activa o cambió de asignación.');
    if (parte) await this.api.confirmarEntregaParcial(b.pedidoId, parte.id);
    else await this.api.changeOrderStatus(b.pedidoId, 'ENTREGADO');
  }
}
