import {
  Injectable,
  computed,
  inject,
  signal
} from '@angular/core';

import {
  HttpClient,
  HttpErrorResponse,
  HttpParams
} from '@angular/common/http';

import { firstValueFrom } from 'rxjs';

import { AuthService } from './auth.service';
import type { ProductoRequest } from '../models/producto.models';
export type { ProductoRequest } from '../models/producto.models';

export interface ClienteVentaLibre {
  id: string;
  nombre: string;
  distanciaKm?: number | null;
}

export interface ReservacionPedido {
  id: string; clienteId: string; fechaEntrega: string; horaEntrega: string; zonaHoraria: string;
  direccionEntrega?: string; distritoEntrega?: string;
  estado: string; totalReferencial: number; creadoEn: string; metodoPago?: string;
  pedidoId?: string; numeroPedido?: string; codigoMotivoPendiente?: string; motivoPendiente?: string;
  productos: Array<{ productoId: string; nombreProducto: string; cantidad: number; precioUnitario: number; subtotal: number }>;
}
export interface ReservacionPedidoRequest {
  idempotencyKey: string; fechaEntrega: string; horaEntrega: string; metodoPago?: string;
  direccionEntrega?: string; distritoEntrega?: string;
  productos: Array<{ productoId: string; cantidad: number }>;
}

import {
  Usuario, Rol, RegistroRequest, Cliente, Repartidor, Producto, Inventario, Kardex, Pedido,
  MovimientoRequest,
  PedidoCrearRequest, EstadoPedido, MetodoPago, EstadoRepartidor, Incidencia, TipoIncidencia,
  EstadoIncidencia, Consulta, Notificacion, CartItem, ToastMessage, ClienteActualizarRequest,
  DireccionCrearRequest, DashboardResponse, Productividad, Zona, ZonaRequest, ConfiguracionEmpresa,
  AuditLog, Promocion, PromocionRequest, Faq, FaqRequest, AlertasResponse, ResetLinkResponse,
  UsuarioActualizarRequest, ClienteCrearRequest
} from '../models/olitrack.models';

import { environment } from '../../../environments/environment';
import type { AccionesIncidencia } from '../models/incidencia.models';
import type { AlertaOperativa, ComparacionEta, DeclaracionTurno, EventoPedido, Seguimiento, Turno } from '../models/operaciones.models';

@Injectable({
  providedIn: 'root'
})
export class OlitrackService {

  // ============================================================
  // DEPENDENCIAS
  // ============================================================

  private readonly http = inject(HttpClient);
  private readonly authService = inject(AuthService);
  private readonly base = environment.apiUrl;

  imagenProductoUrl(url?: string): string {
    if (!url) {
      return '';
    }

    if (url.startsWith('/api/') && /^https?:\/\//i.test(this.base)) {
      return new URL(url, this.base).toString();
    }

    return url;
  }

  etiquetaPedido(pedido: Pick<Pedido, 'numeroComercial' | 'creadoEn'>): string {
    if (pedido.numeroComercial?.trim()) return pedido.numeroComercial;
    const fecha = new Date(pedido.creadoEn);
    return Number.isNaN(fecha.getTime())
      ? 'Pedido histórico'
      : `Pedido del ${new Intl.DateTimeFormat('es-PE', { dateStyle: 'medium' }).format(fecha)}`;
  }

  nombreUsuarioVisible(usuarioId?: string): string {
    if (!usuarioId) return 'Responsable no disponible';
    return this.users().find(usuario => usuario.id === usuarioId)?.nombre || 'Responsable no disponible';
  }

  nombreClienteVisible(clienteId?: string): string {
    if (!clienteId) return 'Cliente no disponible';
    const cliente = this.clientes().find(item => item.id === clienteId);
    const nombreUsuario = cliente?.usuarioId
      ? this.users().find(usuario => usuario.id === cliente.usuarioId)?.nombre
      : undefined;
    return nombreUsuario || cliente?.nombreNegocio || 'Cliente no disponible';
  }

  nombreRepartidorVisible(repartidorId?: string): string {
    if (!repartidorId) return 'Sin repartidor asignado';
    const repartidor = this.repartidores().find(item => item.id === repartidorId);
    const nombreUsuario = repartidor?.usuarioId
      ? this.users().find(usuario => usuario.id === repartidor.usuarioId)?.nombre
      : undefined;
    return nombreUsuario || repartidor?.nombreUsuario || 'Repartidor sin nombre';
  }

  nombreVehiculoVisible(vehiculoId?: string): string {
    if (!vehiculoId) return 'Vehículo sin identificar';
    const vehiculo = this.vehiculos().find(item => item.id === vehiculoId);
    if (!vehiculo) return 'Vehículo sin identificar';
    const nombre = String(vehiculo.nombre || vehiculo.nombreVehiculo || '').trim();
    const identificacion = [vehiculo.placa, [vehiculo.marca, vehiculo.modelo].filter(Boolean).join(' ')]
      .filter(Boolean).join(' · ');
    return nombre || identificacion || 'Vehículo sin identificar';
  }

  nombreProductoVisible(productoId?: string): string {
    if (!productoId) return 'Producto no disponible';
    return this.productos().find(producto => producto.id === productoId)?.nombre || 'Producto no disponible';
  }

  // ============================================================
  // HELPERS HTTP
  // ============================================================

  private get<T>(
    path: string,
    params?: HttpParams
  ): Promise<T> {
    return firstValueFrom(
      this.http.get<T>(
        `${this.base}${path}`,
        { params }
      )
    );
  }

  private post<T>(
    path: string,
    body: unknown = {}
  ): Promise<T> {
    return firstValueFrom(
      this.http.post<T>(
        `${this.base}${path}`,
        body
      )
    );
  }

  private put<T>(
    path: string,
    body: unknown = {}
  ): Promise<T> {
    return firstValueFrom(
      this.http.put<T>(
        `${this.base}${path}`,
        body
      )
    );
  }

  private patch<T>(
    path: string,
    body: unknown = {}
  ): Promise<T> {
    return firstValueFrom(
      this.http.patch<T>(
        `${this.base}${path}`,
        body
      )
    );
  }

  private remove<T>(
    path: string
  ): Promise<T> {
    return firstValueFrom(
      this.http.delete<T>(
        `${this.base}${path}`
      )
    );
  }

  // ============================================================
  // MANEJO DE ERRORES
  // ============================================================

  /**
   * Extrae un mensaje legible de un error HTTP.
   */
  mensajeError(
    error: unknown,
    fallback = 'Ocurrió un error inesperado.'
  ): string {

    if (error instanceof HttpErrorResponse) {

      if (error.status === 0) {
        return 'No hay conexión con el servidor.';
      }

      const body: unknown = error.error;

      if (
        typeof body === 'string' &&
        body.trim()
      ) {
        return body;
      }

      if (typeof body === 'object' && body !== null) {
        const response = body as {
          message?: unknown;
          mensaje?: unknown;
          errores?: unknown;
        };
        const mensaje = [
          response.mensaje,
          response.message
        ].find(
          value => typeof value === 'string' && value.trim()
        );
        const errores = Array.isArray(response.errores)
          ? response.errores.flatMap((item: unknown) => {
              if (typeof item !== 'object' || item === null) {
                return [];
              }

              const detalle = item as {
                campo?: unknown;
                mensaje?: unknown;
              };
              const campo = typeof detalle.campo === 'string'
                ? detalle.campo
                : '';
              const mensajeCampo = typeof detalle.mensaje === 'string'
                ? detalle.mensaje
                : '';
              const texto = [campo, mensajeCampo]
                .filter(Boolean)
                .join(': ');

              return texto ? [texto] : [];
            })
          : [];

        if (errores.length > 0) {
          return [
            typeof mensaje === 'string' ? mensaje : '',
            errores.join('; ')
          ].filter(Boolean).join(': ');
        }

        if (typeof mensaje === 'string') {
          return mensaje;
        }
      }

      return fallback;
    }

    if (error instanceof Error && error.message) {
      return error.message;
    }

    return fallback;
  }

  // ============================================================
  // ESTADO GLOBAL
  // ============================================================

  readonly companyConfig =
    signal<ConfiguracionEmpresa>({
      nombre: 'OLI FRESH ICE',
      ruc: '',
      direccionCentral: 'Ayacucho, Perú',
      telefono: '',
      correo: '',
      horarioApertura: '08:00',
      horarioCierre: '19:00',
      diasAtencion: 'Lunes a sábado',
      validarHorarioAtencion: true,
      latitudCentral: -13.181655,
      longitudCentral: -74.210656,
      metodosPagoHabilitados: [
        'EFECTIVO',
        'YAPE',
        'PLIN'
      ],
      tiempoEstimadoEntregaMinutos: 30,
      umbralRetrasoMinutos: 15,
      umbralSinAsignarMinutos: 10
    });

  readonly companyConfigDisplay =
    this.companyConfig.asReadonly();

  readonly users =
    signal<Usuario[]>([]);

  readonly productos =
    signal<Producto[]>([]);

  readonly inventarios =
    signal<Inventario[]>([]);

  readonly repartidores =
    signal<Repartidor[]>([]);

  readonly clientes =
    signal<Cliente[]>([]);

  readonly pedidos =
    signal<Pedido[]>([]);

  readonly alertas =
    signal<AlertasResponse | null>(null);

  readonly incidencias =
    signal<Incidencia[]>([]);

  readonly consultas =
    signal<Consulta[]>([]);

  readonly notificaciones =
    signal<Notificacion[]>([]);

  readonly zonas =
    signal<Zona[]>([]);

  readonly promociones =
    signal<Promocion[]>([]);

  readonly faqs =
    signal<Faq[]>([]);

  readonly auditoria =
    signal<AuditLog[]>([]);

  readonly dashboard =
    signal<DashboardResponse | null>(null);

  readonly productividad =
    signal<Productividad[]>([]);
  readonly ingresosDiariosRepartidor = signal<any[]>([]);
  /** Flota ya consultada por los paneles; evita resolver vehículos con una solicitud por fila. */
  readonly vehiculos = signal<any[]>([]);

  readonly clienteProfile =
    signal<Cliente | null>(null);

  readonly repartidorProfile =
    signal<Repartidor | null>(null);

  readonly currentUser =
    computed(
      () => this.authService.usuarioActualSignal()
    );

  readonly currentRole =
    computed<Rol | null>(
      () =>
        this.authService.usuarioActualSignal()?.rol ??
        null
    );

  // ============================================================
  // CARRITO
  // ============================================================

  readonly cart =
    signal<CartItem[]>([]);

  readonly cartSubtotal =
    computed(() =>
      this.cart().reduce(
        (sum, item) =>
          sum +
          item.producto.precioUnitario *
          item.cantidad,
        0
      )
    );

  readonly cartTotal =
    computed(() => this.cartSubtotal());

  readonly cartCount =
    computed(() =>
      this.cart().reduce(
        (sum, item) =>
          sum + item.cantidad,
        0
      )
    );

  addToCart(
    producto: Producto,
    cantidad = 1
  ): void {

    if (!Number.isInteger(cantidad) || cantidad <= 0) {
      return;
    }

    const existente = this.cart().find(
      item => item.producto.id === producto.id
    );
    this.cart.update(prev => {

      if (existente) {

        return prev.map(item =>
          item.producto.id === producto.id
            ? {
                ...item,
                cantidad:
                  item.cantidad + cantidad
              }
            : item
        );
      }

      return [
        ...prev,
        {
          producto,
          cantidad
        }
      ];
    });

    this.triggerToast(
      'SUCCESS',
      'Producto agregado',
      `${cantidad}x ${producto.nombre}`
    );
  }

  updateCartQuantity(
    productoId: string,
    cantidad: number
  ): void {

    if (cantidad <= 0) {
      this.removeFromCart(productoId);
      return;
    }

    this.cart.update(prev =>
      prev.map(item =>
        item.producto.id === productoId
          ? {
              ...item,
              cantidad
            }
          : item
      )
    );
  }

  removeFromCart(
    productoId: string
  ): void {

    this.cart.update(prev =>
      prev.filter(
        item =>
          item.producto.id !== productoId
      )
    );
  }

  clearCart(): void {
    this.cart.set([]);
  }

  // ============================================================
  // TOASTS
  // ============================================================

  readonly toasts =
    signal<ToastMessage[]>([]);

  triggerToast(
    tipo: ToastMessage['tipo'],
    titulo: string,
    mensaje: string
  ): void {

    const nuevo: ToastMessage = {
      id:
        `TST-${Date.now()}-${Math.random()
          .toString(36)
          .slice(2, 7)}`,

      tipo,
      titulo,
      mensaje,

      tiempo:
        new Date().toLocaleTimeString(
          'es-PE',
          {
            hour: '2-digit',
            minute: '2-digit'
          }
        )
    };

    this.toasts.update(lista => [
      nuevo,
      ...lista.slice(0, 4)
    ]);

    setTimeout(
      () =>
        this.dismissToast(nuevo.id),

      tipo === 'ERROR'
        ? 8000
        : 5000
    );
  }

  dismissToast(
    id: string
  ): void {

    this.toasts.update(lista =>
      lista.filter(
        toast =>
          toast.id !== id
      )
    );
  }

  // ============================================================
  // CONFIGURACIÓN
  // ============================================================

  async reloadConfiguracion(): Promise<void> {

    const config = await this.get<ConfiguracionEmpresa>(
      '/configuracion'
    );

    this.companyConfig.set(this.normalizarMetodosPago(config));
  }

  async actualizarConfiguracion(
    datos: ConfiguracionEmpresa
  ): Promise<void> {

    const config = await this.put<ConfiguracionEmpresa>(
      '/configuracion',
      {
        ...datos,
        metodosPagoHabilitados: this.metodosPagoPermitidos(
          datos.metodosPagoHabilitados
        )
      }
    );

    this.companyConfig.set(this.normalizarMetodosPago(config));

    this.triggerToast(
      'SUCCESS',
      'Configuración actualizada',
      'Los cambios fueron guardados correctamente.'
    );
  }

  private normalizarMetodosPago(
    config: ConfiguracionEmpresa
  ): ConfiguracionEmpresa {
    return {
      ...config,
      metodosPagoHabilitados: this.metodosPagoPermitidos(
        config.metodosPagoHabilitados
      )
    };
  }

  private metodosPagoPermitidos(
    metodos: MetodoPago[] | null | undefined
  ): MetodoPago[] {
    return (metodos ?? []).filter(
      metodo =>
        metodo === 'EFECTIVO' ||
        metodo === 'YAPE' ||
        metodo === 'PLIN'
    );
  }

  // ============================================================
  // USUARIOS
  // ============================================================

  async reloadUsuarios(): Promise<void> {

    this.users.set(
      await this.get<Usuario[]>(
        '/usuarios'
      )
    );
  }

  async crearUsuario(
    request: RegistroRequest
  ): Promise<Usuario> {

    const usuario =
      await this.post<Usuario>(
        '/usuarios',
        request
      );

    await this.reloadUsuarios();

    this.triggerToast(
      'SUCCESS',
      'Usuario creado',
      `${usuario.nombre} fue registrado correctamente.`
    );

    return usuario;
  }

  async actualizarUsuario(
    usuarioId: string,
    request: UsuarioActualizarRequest
  ): Promise<Usuario> {
    const usuario = await this.put<Usuario>(
      `/usuarios/${usuarioId}`,
      request
    );

    await this.reloadUsuarios();

    this.triggerToast(
      'SUCCESS',
      'Usuario actualizado',
      `${usuario.nombre} fue actualizado correctamente.`
    );

    return usuario;
  }

  async desactivarUsuario(
    usuarioId: string
  ): Promise<void> {

    await this.remove(
      `/usuarios/${usuarioId}`
    );

    await this.reloadUsuarios();

    this.triggerToast(
      'INFO',
      'Usuario desactivado',
      'El usuario ya no podrá iniciar sesión.'
    );
  }

  async reactivarUsuario(
    usuarioId: string
  ): Promise<void> {
    await this.patch(
      `/usuarios/${usuarioId}/reactivar`,
      {}
    );
    await this.reloadUsuarios();
    this.triggerToast(
      'SUCCESS',
      'Usuario reactivado',
      'El usuario ya puede iniciar sesión nuevamente.'
    );
  }

  async cambiarRolUsuario(
    usuarioId: string,
    rol: Rol
  ): Promise<void> {

    await this.patch<Usuario>(
      `/usuarios/${usuarioId}/rol`,
      { rol }
    );

    await this.reloadUsuarios();

    this.triggerToast(
      'SUCCESS',
      'Rol actualizado',
      `El usuario ahora tiene el rol ${rol}.`
    );
  }

  async generarEnlaceReset(
    usuarioId: string
  ): Promise<string> {

    const respuesta =
      await this.post<ResetLinkResponse>(
        `/usuarios/${usuarioId}/restablecer-password`
      );

    return respuesta.link;
  }

  // ============================================================
  // PRODUCTOS
  // ============================================================

  async reloadProductos(
    admin = false
  ): Promise<void> {

    this.productos.set(
      await this.get<Producto[]>(
        admin
          ? '/productos/admin'
          : '/productos'
      )
    );
  }

  async crearReservacionPedido(request: ReservacionPedidoRequest, clienteId?: string): Promise<ReservacionPedido> {
    const path = clienteId
      ? `/reservaciones-pedido/cliente/${encodeURIComponent(clienteId)}`
      : '/reservaciones-pedido';
    return this.post<ReservacionPedido>(path, request);
  }
  async listarReservacionesPedido(cliente = false): Promise<ReservacionPedido[]> {
    return this.get<ReservacionPedido[]>(cliente ? '/reservaciones-pedido/mias' : '/reservaciones-pedido');
  }
  async cancelarReservacionPedido(id: string): Promise<ReservacionPedido> {
    return this.patch<ReservacionPedido>(`/reservaciones-pedido/${encodeURIComponent(id)}/cancelar`, {});
  }

  async crearProducto(
    request: ProductoRequest
  ): Promise<Producto> {

    const producto =
      await this.post<Producto>(
        '/productos',
        request
      );

    await this.reloadProductos(true);

    this.triggerToast(
      'SUCCESS',
      'Producto creado',
      `${producto.nombre} fue registrado correctamente.`
    );

    return producto;
  }

  async actualizarProducto(
    id: string,
    request: ProductoRequest
  ): Promise<Producto> {

    const producto =
      await this.put<Producto>(
        `/productos/${id}`,
        request
      );

    await this.reloadProductos(true);

    this.triggerToast(
      'SUCCESS',
      'Producto actualizado',
      `${producto.nombre} fue actualizado correctamente.`
    );

    return producto;
  }

  async subirImagenProducto(
    id: string,
    archivo: File
  ): Promise<Producto> {
    const formData = new FormData();
    formData.append('archivo', archivo);

    const producto = await this.post<Producto>(
      `/productos/${id}/imagen`,
      formData
    );

    await this.reloadProductos(true);
    this.triggerToast(
      'SUCCESS',
      'Imagen actualizada',
      `La imagen de ${producto.nombre} fue guardada correctamente.`
    );
    return producto;
  }

  async eliminarImagenProducto(id: string): Promise<Producto> {
    const producto = await this.remove<Producto>(
      `/productos/${id}/imagen`
    );

    await this.reloadProductos(true);
    this.triggerToast(
      'INFO',
      'Imagen eliminada',
      `Se quitó la imagen de ${producto.nombre}.`
    );
    return producto;
  }

  async desactivarProducto(
    id: string
  ): Promise<void> {

    await this.remove(
      `/productos/${id}`
    );

    await this.reloadProductos(true);

    this.triggerToast(
      'INFO',
      'Producto desactivado',
      'El producto dejó de estar disponible en el catálogo.'
    );
  }

  async reactivarProducto(
    id: string
  ): Promise<void> {

    await this.patch(
      `/productos/${id}/reactivar`
    );

    await this.reloadProductos(true);

    this.triggerToast(
      'SUCCESS',
      'Producto reactivado',
      'El producto vuelve a estar disponible en el catálogo.'
    );
  }

  // ============================================================
  // INVENTARIO
  // ============================================================

  async reloadInventarios(): Promise<void> {

    this.inventarios.set(
      await this.get<Inventario[]>(
        '/inventario'
      )
    );
  }

  async crearInventario(
    request: {
      productoId: string;
      stockActual: number;
      stockMinimo: number;
      stockMaximo: number;
    }
  ): Promise<Inventario> {
    const inventario = await this.post<Inventario>(
      '/inventario',
      request
    );
    this.inventarios.update(prev => [
      ...prev.filter(item => item.productoId !== inventario.productoId),
      inventario
    ]);
    return inventario;
  }

  async registrarMovimientoInventario(
    inventarioId: string,
    movimiento: MovimientoRequest
  ): Promise<void> {
    await this.patch(
      `/inventario/${inventarioId}/movimiento`,
      movimiento
    );
    await Promise.all([
      this.reloadInventarios(),
      this.reloadProductos(true)
    ]);
  }

  async registrarEntradaInventarioSupervisor(
    inventarioId: string,
    request: { cantidad: number; motivo: string; operacionId: string }
  ): Promise<void> {
    await this.post(`/inventario/${encodeURIComponent(inventarioId)}/entrada-supervisor`, request);
  }

  obtenerKardex(
    productoId: string
  ): Promise<Kardex[]> {

    return this.get<Kardex[]>(
      `/inventario/producto/${productoId}/kardex`
    );
  }

  // ============================================================
  // CLIENTES
  // ============================================================

  async reloadClientes(): Promise<void> {

    this.clientes.set(
      await this.get<Cliente[]>(
        '/clientes'
      )
    );
  }

  async listarVehiculos(): Promise<any[]> {
    const vehiculos = await this.get<any[]>('/vehiculos');
    this.vehiculos.set(vehiculos ?? []);
    return vehiculos ?? [];
  }

  async consultarKardex(filtros: { desde?: string; hasta?: string; productoId?: string; ubicacionTipo?: string; ubicacionId?: string; tipoMovimiento?: string }): Promise<Kardex[]> {
    let params = new HttpParams();
    for (const [key, value] of Object.entries(filtros)) if (value) params = params.set(key, value);
    return this.get<Kardex[]>('/inventario/kardex', params);
  }

  async obtenerHistorialVehiculo(vehiculoId: string): Promise<any[]> {
    return this.get<any[]>(`/vehiculos/${encodeURIComponent(vehiculoId)}/historial`);
  }

  async stockVehiculo(vehiculoId: string): Promise<any[]> {
    return this.get<any[]>(`/vehiculos/${encodeURIComponent(vehiculoId)}/stock`);
  }

  async crearVehiculo(request: {
    placa: string;
    marca?: string;
    modelo?: string;
    tipo?: string;
    color?: string;
    anio?: number;
    capacidadMaximaKg?: number;
    descripcion?: string;
    repartidorId?: string;
    estadoOperativo?: string;
  }): Promise<any> {
    return this.post<any>('/vehiculos', request);
  }

  async actualizarVehiculo(vehiculoId: string, request: Record<string, unknown>): Promise<any> {
    return this.put<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}`, request);
  }

  async desactivarVehiculo(vehiculoId: string): Promise<void> {
    await this.remove<void>(`/vehiculos/${encodeURIComponent(vehiculoId)}`);
  }

  async cambiarEstadoVehiculo(vehiculoId: string, estadoOperativo: string, motivo?: string): Promise<any> {
    return this.patch<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}/estado`, { estadoOperativo, motivo });
  }

  async asignarRepartidorVehiculo(vehiculoId: string, repartidorId: string, motivo?: string): Promise<any> {
    return this.put<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}/repartidor`, { repartidorId, motivo });
  }

  async desasignarRepartidorVehiculo(vehiculoId: string, motivo: string): Promise<any> {
    return this.post<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}/repartidor/desasignar`, { motivo });
  }

  async subirFotoVehiculo(vehiculoId: string, archivo: File): Promise<any> {
    const formData = new FormData(); formData.append('archivo', archivo);
    return this.post<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}/foto`, formData);
  }

  async eliminarFotoVehiculo(vehiculoId: string): Promise<any> {
    return this.remove<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}/foto`);
  }

  async cargarStockVehiculo(
    vehiculoId: string,
    request: {
      operacionId: string;
      productos?: { productoId: string; cantidad: number }[];
      productoId?: string;
      cantidad?: number;
      motivo?: string;
    }
  ): Promise<any> {
    return this.post<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}/stock/carga`, request);
  }

  async devolverStockVehiculo(vehiculoId: string, request: { operacionId: string; productos: { productoId: string; cantidad: number }[]; motivo?: string }): Promise<any> {
    return this.post<any>(`/vehiculos/${encodeURIComponent(vehiculoId)}/stock/devolucion`, request);
  }

  clientesVentaLibre(buscar: string, usarGps: boolean): Promise<ClienteVentaLibre[]> {
    const parametros = new URLSearchParams({ buscar, usarGps: String(usarGps) });
    return this.get<ClienteVentaLibre[]>(`/ventas-libres/clientes-elegibles?${parametros}`);
  }

  async crearVentaLibre(request: {
    operacionId?: string;
    productoId: string;
    cantidad: number;
    clienteId?: string;
    referenciaComprador?: string;
    metodoPago: 'EFECTIVO' | 'YAPE' | 'PLIN' | 'TRANSFERENCIA';
    ubicacionVenta?: {
      latitud: number;
      longitud: number;
    };
  }): Promise<any> {
    return this.post<any>('/ventas-libres', request);
  }

  async misVentasLibres(): Promise<any[]> {
    return this.get<any[]>('/ventas-libres/mis-ventas');
  }

  async listarVentasLibres(): Promise<any[]> {
    return this.get<any[]>('/ventas-libres');
  }

  obtenerFotoNegocio(clienteId: string): Promise<Blob> {
    return firstValueFrom(
      this.http.get(
        `${this.base}/clientes/${encodeURIComponent(clienteId)}/foto-negocio`,
        { responseType: 'blob' }
      )
    );
  }


// ============================================================
// CREAR PERFIL DE CLIENTE
// ============================================================

async crearClientePerfil(request: ClienteCrearRequest): Promise<Cliente> {


  try {

    const cliente =
      await this.post<Cliente>(
        '/clientes',
        request
      );

    this.clienteProfile.set(
      cliente
    );


    return cliente;

  } catch (error) {

    console.error(
      '[OlitrackService] Error creando perfil de cliente:',
      error
    );

    throw error;
  }
}

async crearClientePerfilConFoto(
  request: ClienteCrearRequest,
  foto: File
): Promise<Cliente> {
  const formData = new FormData();
  formData.append(
    'datos',
    new Blob([JSON.stringify(request)], { type: 'application/json' })
  );
  formData.append('foto', foto, foto.name);

  try {
    const cliente = await firstValueFrom(
      this.http.post<Cliente>(`${this.base}/clientes`, formData)
    );
    this.clienteProfile.set(cliente);
    return cliente;
  } catch (error) {
    console.error(
      '[OlitrackService] Error creando perfil con foto del negocio:',
      error
    );
    throw error;
  }
}



async reloadClienteProfile(): Promise<void> {

  try {


    const perfil =
      await this.get<Cliente>(
        '/clientes/me'
      );

    this.clienteProfile.set(
      perfil
    );


  } catch (error) {

    console.error(
      '[OlitrackService] No se pudo cargar el perfil del cliente:',
      error
    );

    this.clienteProfile.set(
      null
    );

    throw error;
  }
}



  async updateClienteProfile(
    patch: ClienteActualizarRequest
  ): Promise<void> {

    this.clienteProfile.set(
      await this.put<Cliente>(
        '/clientes/me',
        patch
      )
    );

    this.triggerToast(
      'SUCCESS',
      'Datos actualizados',
      'Cambios guardados correctamente.'
    );
  }

  async agregarDireccion(
    request: DireccionCrearRequest
  ): Promise<void> {

    this.clienteProfile.set(
      await this.post<Cliente>(
        '/clientes/me/direcciones',
        request
      )
    );

    this.triggerToast(
      'SUCCESS',
      'Dirección agregada',
      request.alias
    );
  }

  async eliminarDireccion(
    direccionId: string
  ): Promise<void> {

    this.clienteProfile.set(
      await this.remove<Cliente>(
        `/clientes/me/direcciones/${direccionId}`
      )
    );
  }

  // ============================================================
  // REPARTIDORES
  // ============================================================

  async reloadRepartidores(): Promise<void> {

    this.repartidores.set(
      await this.get<Repartidor[]>(
        '/repartidores'
      )
    );
  }

  async obtenerUbicacionRepartidor(repartidorId: string): Promise<{ latitud: number; longitud: number }> {
    return this.get<{ latitud: number; longitud: number }>(`/repartidores/${encodeURIComponent(repartidorId)}/ubicacion`);
  }

  async obtenerSeguimientoRepartidor(repartidorId: string): Promise<{ id: string; nombreUsuario?: string; estado: string; activo: boolean; ubicacionActual?: { latitud: number; longitud: number } }> {
    return this.get(`/repartidores/${encodeURIComponent(repartidorId)}/seguimiento`);
  }

  async reloadRepartidoresDisponibles(): Promise<void> {

    this.repartidores.set(
      await this.get<Repartidor[]>(
        '/repartidores/asignables'
      )
    );
  }

  async reloadRepartidorProfile(): Promise<void> {

    this.repartidorProfile.set(
      await this.get<Repartidor>(
        '/repartidores/me'
      )
    );
  }

  async iniciarSesionRepartidor(): Promise<void> {
    this.repartidorProfile.set(
      await this.post<Repartidor>(
        '/repartidores/me/iniciar-sesion',
        {}
      )
    );
  }

  async crearPerfilRepartidor(
    usuarioId: string
  ): Promise<Repartidor> {
    const repartidor = await this.post<Repartidor>(
      '/repartidores',
      { usuarioId }
    );
    await this.reloadRepartidores();
    return repartidor;
  }

  async updateDriverLocation(
    repartidorId: string,
    latitud: number,
    longitud: number
  ): Promise<void> {

    const actualizado =
      await this.put<Repartidor>(
        `/repartidores/${repartidorId}/ubicacion`,
        {
          latitud,
          longitud
        }
      );

    this.repartidores.update(lista =>
      lista.map(repartidor =>
        repartidor.id === repartidorId
          ? actualizado
          : repartidor
      )
    );

    if (
      this.repartidorProfile()?.id ===
      repartidorId
    ) {
      this.repartidorProfile.set(
        actualizado
      );
    }
  }

  async cambiarMiEstadoRepartidor(
    estado: EstadoRepartidor
  ): Promise<void> {

    this.repartidorProfile.set(
      await this.patch<Repartidor>(
        '/repartidores/me/estado',
        { estado }
      )
    );
  }

  // ============================================================
  // PEDIDOS
  // ============================================================

  private reemplazarPedido(
    actualizado: Pedido
  ): Pedido {

    this.pedidos.update(lista =>
      lista.map(pedido =>
        pedido.id === actualizado.id
          ? actualizado
          : pedido
      )
    );

    return actualizado;
  }

  private async patchPedido(
    pedidoId: string,
    sufijo: string,
    body: unknown = {}
  ): Promise<Pedido> {

    const actualizado =
      await this.patch<Pedido>(
        `/pedidos/${pedidoId}${sufijo}`,
        body
      );

    return this.reemplazarPedido(
      actualizado
    );
  }

  async reloadPedidosAdmin(
    estado?: EstadoPedido,
    desde?: string,
    hasta?: string
  ): Promise<void> {

    let params =
      new HttpParams();

    if (estado) {
      params =
        params.set(
          'estado',
          estado
        );
    }

    if (desde) {
      params =
        params.set(
          'desde',
          desde
        );
    }

    if (hasta) {
      params =
        params.set(
          'hasta',
          hasta
        );
    }

    this.pedidos.set(
      await this.get<Pedido[]>(
        '/pedidos',
        params
      )
    );
  }

  async crearPedidoRapido(
    clienteId: string,
    data: {
      direccionEntrega: string;
      distritoEntrega?: string;
      ubicacionEntrega?: {
        latitud: number;
        longitud: number;
      };
      observaciones?: string;
      metodoPago: 'EFECTIVO' | 'YAPE' | 'PLIN' | 'TRANSFERENCIA';
      productos: Array<{
        productoId: string;
        cantidad: number;
      }>;
    }
  ): Promise<Pedido> {
    const pedido = await this.post<Pedido>(
      `/pedidos/rapido/${encodeURIComponent(clienteId)}`,
      data
    );
    this.pedidos.update(prev => [pedido, ...prev]);
    this.triggerToast(
      'SUCCESS',
      'Pedido rápido creado',
      `Pedido registrado para el cliente seleccionado. Total: S/. ${pedido.total.toFixed(2)}`
    );
    return pedido;
  }

  async reloadMisPedidos(): Promise<void> {

    this.pedidos.set(
      await this.get<Pedido[]>(
        '/pedidos/mis-pedidos'
      )
    );
  }

  async reloadMisEntregas(): Promise<void> {

    this.pedidos.set(
      await this.get<Pedido[]>(
        '/pedidos/mis-entregas'
      )
    );
  }

  async reloadAlertas(): Promise<void> {

    this.alertas.set(
      await this.get<AlertasResponse>(
        '/pedidos/alertas'
      )
    );
  }

  async createOrder(
    data: {
      direccionEntrega: string;
      distritoEntrega?: string;
      ubicacionEntrega?: {
        latitud: number;
        longitud: number;
      };
      observaciones?: string;
      metodoPago: MetodoPago;
    }
  ): Promise<Pedido> {

    if (this.cart().length === 0) {
      throw new Error(
        'El carrito está vacío.'
      );
    }

    if (this.cart().some(item => !Number.isInteger(item.cantidad) || item.cantidad <= 0)) {
      throw new Error('La cantidad debe ser un entero mayor que cero.');
    }

    const request: PedidoCrearRequest = {
      direccionEntrega:
        data.direccionEntrega,

      distritoEntrega:
        data.distritoEntrega,

      ubicacionEntrega:
        data.ubicacionEntrega,

      observaciones:
        data.observaciones,

      metodoPago:
        data.metodoPago,

      productos:
        this.cart().map(item => ({
          productoId:
            item.producto.id,

          cantidad:
            item.cantidad
        }))
    };

    const nuevoPedido =
      await this.post<Pedido>(
        '/pedidos',
        request
      );

    this.clearCart();

    this.pedidos.update(prev => [
      nuevoPedido,
      ...prev
    ]);

    this.triggerToast(
      'SUCCESS',
      '¡Pedido confirmado!',
      `Total: S/. ${nuevoPedido.total.toFixed(2)}`
    );

    if (!nuevoPedido.repartidorId) {
      this.triggerToast(
        'WARNING',
        'Pedido creado sin repartidor',
        request.ubicacionEntrega
          ? 'No hay un repartidor disponible con GPS. El pedido queda pendiente para asignarse al actualizar una ubicación o desde supervisión.'
          : 'El pedido no tiene coordenadas de entrega y no se pudo calcular la cercanía. Revisa la ubicación guardada del cliente o asígnalo desde supervisión.'
      );
    }

    return nuevoPedido;
  }

  async editarPedido(
    pedidoId: string,
    direccionEntrega: string,
    observaciones?: string
  ): Promise<void> {

    const actualizado =
      await this.put<Pedido>(
        `/pedidos/${pedidoId}`,
        {
          direccionEntrega,
          observaciones
        }
      );

    this.reemplazarPedido(
      actualizado
    );
  }

  async cancelarPedido(
    pedidoId: string
  ): Promise<void> {

    await this.patchPedido(
      pedidoId,
      '/cancelar'
    );

    this.triggerToast(
      'INFO',
      'Pedido cancelado',
      ''
    );
  }

  async subirEvidencia(
    pedidoId: string,
    archivo: File
  ): Promise<void> {

    const formData =
      new FormData();

    formData.append(
      'archivo',
      archivo
    );

    const actualizado =
      await this.post<Pedido>(
        `/pedidos/${pedidoId}/evidencia`,
        formData
      );

    this.reemplazarPedido(
      actualizado
    );
  }

  async descargarEvidencia(pedidoId: string): Promise<Blob> {
    return firstValueFrom(
      this.http.get(
        `${this.base}/pedidos/${pedidoId}/evidencia/archivo`,
        { responseType: 'blob' }
      )
    );
  }

  async calificarPedido(
    pedidoId: string,
    estrellas: number,
    comentario?: string
  ): Promise<void> {

    const actualizado =
      await this.post<Pedido>(
        `/pedidos/${pedidoId}/calificacion`,
        {
          estrellas,
          comentario
        }
      );

    this.reemplazarPedido(
      actualizado
    );

    this.triggerToast(
      'SUCCESS',
      '¡Gracias por tu calificación!',
      ''
    );
  }

  async changeOrderStatus(
    pedidoId: string,
    nuevoEstado: EstadoPedido,
    comentario?: string,
    entregaEsperadaId?: string
  ): Promise<void> {

    await this.patchPedido(
      pedidoId,
      '/estado',
      {
        estado: nuevoEstado,
        comentario,
        entregaEsperadaId
      }
    );

    this.triggerToast(
      'INFO',
      'Estado de pedido',
      `Actualizado a ${nuevoEstado}`
    );
  }

  async validarPedido(
    pedidoId: string
  ): Promise<void> {

    await this.patchPedido(
      pedidoId,
      '/validar'
    );
  }

  async rechazarPedido(
    pedidoId: string,
    observaciones: string
  ): Promise<void> {

    await this.patchPedido(
      pedidoId,
      '/rechazar',
      {
        observaciones
      }
    );
  }

  async asignarRepartidorAutomatico(
    pedidoId: string
  ): Promise<void> {

    await this.patchPedido(
      pedidoId,
      '/repartidor/auto'
    );

    this.triggerToast(
      'SUCCESS',
      'Repartidor asignado',
      'Se asignó automáticamente el repartidor disponible.'
    );
  }

  async registrarLlegada(
    pedidoId: string
  ): Promise<void> {

    await this.patchPedido(
      pedidoId,
      '/llegada'
    );
  }

  async iniciarEntregaParcial(pedidoId: string, entregaId: string): Promise<void> {
    await this.patchPedido(pedidoId, `/entregas/${encodeURIComponent(entregaId)}/en-camino`);
  }

  async registrarLlegadaParcial(pedidoId: string, entregaId: string): Promise<void> {
    await this.patchPedido(pedidoId, `/entregas/${encodeURIComponent(entregaId)}/llegada`);
  }

  async confirmarEntregaParcial(pedidoId: string, entregaId: string): Promise<void> {
    await this.patchPedido(pedidoId, `/entregas/${encodeURIComponent(entregaId)}/confirmar`);
  }

  async registrarEntregaParcialFallida(pedidoId: string, entregaId: string, motivo: string, tipo?: TipoIncidencia, idempotencyKey?: string): Promise<void> {
    await this.patchPedido(pedidoId, `/entregas/${encodeURIComponent(entregaId)}/fallida`, { motivo, tipo, idempotencyKey });
  }

  async resolverEntregaParcial(pedidoId: string, entregaId: string, request: {
    idempotencyKey: string; accion: import('../models/pedido.models').AccionResolucionEntrega;
    motivo: string; confirmacionFisica: boolean; transferenciaFisica?: boolean; nuevoRepartidorId?: string;
  }): Promise<Pedido> {
    return this.patchPedido(pedidoId, `/entregas-parciales/${encodeURIComponent(entregaId)}/resolver`, request);
  }

  async registrarEntregaFallida(
    pedidoId: string,
    motivo: string,
    tipo?: TipoIncidencia,
    idempotencyKey?: string
  ): Promise<void> {

    await this.patchPedido(
      pedidoId,
      '/entrega-fallida',
      {
        motivo,
        tipo,
        idempotencyKey
      }
    );
  }

  // ============================================================
  // INCIDENCIAS
  // ============================================================

  async reloadIncidencias(): Promise<void> {

    this.incidencias.set(
      await this.get<Incidencia[]>(
        '/incidencias'
      )
    );
  }

  async registrarIncidencia(
    pedidoId: string,
    tipo: TipoIncidencia,
    descripcion: string,
    idempotencyKey?: string
  ): Promise<void> {

    await this.post(
      '/incidencias',
      {
        pedidoId,
        tipo,
        descripcion,
        idempotencyKey
      }
    );

    this.triggerToast(
      'SUCCESS',
      'Incidencia registrada',
      'El administrador la revisará pronto.'
    );
  }

  async reportarAveriaVehiculo(request: { tipo: string; descripcion: string; gravedad: string; puedeContinuarTrabajando: boolean; observaciones?: string; latitud?: number; longitud?: number }): Promise<any> {
    return this.post<any>('/incidencias/vehiculo', request);
  }

  async gestionarMantenimientoIncidencia(incidenciaId:string, request:{diagnostico:string;solucion?:string;observaciones?:string;costoReparacion?:number;finalizar:boolean}):Promise<any>{
    return this.patch<any>(`/incidencias/${encodeURIComponent(incidenciaId)}/mantenimiento`,request);
  }

  async cambiarEstadoIncidencia(
    id: string,
    estadoActual: EstadoIncidencia,
    estado: EstadoIncidencia,
    motivo: string,
    operacionId: string
  ): Promise<Incidencia> {
    const actualizada = await this.patch<Incidencia>(
      `/incidencias/${id}/estado`,
      {
        estadoActual,
        estado,
        motivo,
        operacionId
      }
    );
    await this.reloadIncidencias();
    return actualizada;
  }

  async obtenerIncidencia(id: string): Promise<Incidencia> {
    return this.get<Incidencia>(`/incidencias/${encodeURIComponent(id)}`);
  }

  async obtenerAccionesIncidencia(id: string): Promise<AccionesIncidencia> {
    return this.get<AccionesIncidencia>(`/incidencias/${encodeURIComponent(id)}/acciones`);
  }

  accionesIncidenciasPendientes(): Promise<AccionesIncidencia[]> {
    return this.get('/incidencias/acciones-pendientes');
  }

  seguimientoOperativo(): Promise<Seguimiento> {
    return this.get('/operaciones/cola');
  }

  historialOperativo(id: string): Promise<EventoPedido[]> {
    return this.get(`/operaciones/pedidos/${encodeURIComponent(id)}/historial`);
  }

  pedidoParaSincronizar(id: string): Promise<Pedido> {
    return this.get(`/pedidos/${encodeURIComponent(id)}/mi-intento`);
  }

  turnoOperativo(fecha: string, repartidorId: string, vehiculoId: string, datos?: DeclaracionTurno): Promise<Turno> {
    const query = new URLSearchParams({ fecha, repartidorId, vehiculoId });
    const path = `/operaciones/turno?${query}`;
    return datos ? this.put(path, datos) : this.get(path);
  }

  vehiculosTurno(fecha: string, repartidorId: string): Promise<string[]> {
    const query = new URLSearchParams({ fecha, repartidorId });
    return this.get(`/operaciones/turno/vehiculos?${query}`);
  }

  alertasOperativas(): Promise<AlertaOperativa[]> {
    return this.get('/operaciones/alertas');
  }

  calidadEta(desde: string, hasta: string): Promise<ComparacionEta[]> {
    return this.get('/operaciones/calidad-eta', new HttpParams({ fromObject: { desde, hasta } }));
  }

  // ============================================================
  // CONSULTAS
  // ============================================================

  async reloadConsultas(): Promise<void> {

    this.consultas.set(
      await this.get<Consulta[]>(
        '/consultas'
      )
    );
  }

  async marcarConsultaAtendida(
    id: string
  ): Promise<void> {

    await this.patch(
      `/consultas/${id}/atendida`
    );

    await this.reloadConsultas();
  }

  // ============================================================
  // NOTIFICACIONES
  // ============================================================

  async reloadMisNotificaciones(): Promise<void> {

    this.notificaciones.set(
      await this.get<Notificacion[]>(
        '/notificaciones/mias'
      )
    );
  }

  async marcarNotificacionLeida(
    id: string
  ): Promise<void> {

    await this.patch(
      `/notificaciones/${id}/leida`
    );

    this.notificaciones.update(
      lista =>
        lista.map(notificacion =>
          notificacion.id === id
            ? {
                ...notificacion,
                leida: true
              }
            : notificacion
        )
    );
  }

  // ============================================================
  // REPORTES
  // ============================================================

  async reloadDashboard(): Promise<void> {

    this.dashboard.set(
      await this.get<DashboardResponse>(
        '/reportes/dashboard'
      )
    );
  }

  async reloadProductividad(): Promise<void> {

    this.productividad.set(
      await this.get<Productividad[]>(
        '/reportes/productividad'
      )
    );
  }

  async reloadIngresosDiariosRepartidor(): Promise<void> {
    this.ingresosDiariosRepartidor.set(await this.get<any[]>('/reportes/ingresos-diarios-repartidor'));
  }

  urlExportarPedidosCsv(): string {
    return `${this.base}/reportes/pedidos/exportar`;
  }

  urlExportarBackup(): string {
    return `${this.base}/backup/exportar`;
  }

  // ============================================================
  // ZONAS
  // ============================================================

  async reloadZonas(): Promise<void> {

    this.zonas.set(
      await this.get<Zona[]>(
        '/zonas'
      )
    );
  }

  async crearZona(
    request: ZonaRequest
  ): Promise<void> {

    await this.post(
      '/zonas',
      request
    );

    await this.reloadZonas();
  }

  async actualizarZona(
    id: string,
    request: ZonaRequest
  ): Promise<void> {

    await this.put(
      `/zonas/${id}`,
      request
    );

    await this.reloadZonas();
  }

  async cambiarActivaZona(
    id: string,
    activa: boolean
  ): Promise<void> {

    if (activa) {

      await this.patch(
        `/zonas/${id}/reactivar`
      );

    } else {

      await this.remove(
        `/zonas/${id}`
      );
    }

    await this.reloadZonas();
  }

  // ============================================================
  // PROMOCIONES
  // ============================================================

  async reloadPromociones(
    vigentesSolo = false
  ): Promise<void> {

    this.promociones.set(
      await this.get<Promocion[]>(
        vigentesSolo
          ? '/promociones'
          : '/promociones/todas'
      )
    );
  }

  async crearPromocion(
    request: PromocionRequest
  ): Promise<void> {

    await this.post(
      '/promociones',
      request
    );

    await this.reloadPromociones();
  }

  // ============================================================
  // FAQ
  // ============================================================

  async reloadFaqs(
    soloActivas = false
  ): Promise<void> {

    this.faqs.set(
      await this.get<Faq[]>(
        soloActivas
          ? '/faqs'
          : '/faqs/todas'
      )
    );
  }

  async crearFaq(
    request: FaqRequest
  ): Promise<void> {

    await this.post(
      '/faqs',
      request
    );

    await this.reloadFaqs();
  }


  async reloadAuditoria(
    entidad?: string
  ): Promise<void> {

    const params =
      entidad
        ? new HttpParams().set(
            'entidad',
            entidad
          )
        : undefined;

    this.auditoria.set(
      await this.get<AuditLog[]>(
        '/auditoria',
        params
      )
    );
  }
}
