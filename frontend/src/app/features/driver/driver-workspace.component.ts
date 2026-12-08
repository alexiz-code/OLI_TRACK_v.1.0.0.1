import {
  Component,
  OnDestroy,
  OnInit,
  computed,
  inject,
  signal
} from '@angular/core';

import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';

import { OlitrackService, type ClienteVentaLibre } from '../../core/services/olitrack.service';
import { BorradoresRepartoService } from './borradores-reparto.service';

import { NavbarComponent } from '../../shared/components/navbar/navbar.component';

import { AyacuchoMapComponent } from '../../shared/components/map/ayacucho-map.component';

import {
  Cliente,
  Pedido,
  TipoIncidencia,
  EstadoRepartidor,
  Ubicacion
} from '../../core/models/olitrack.models';

@Component({
  selector: 'app-driver-workspace',
  standalone: true,
  providers: [BorradoresRepartoService],

  imports: [
    CommonModule,
    FormsModule,
    NavbarComponent,
    AyacuchoMapComponent
  ],

  templateUrl: './driver-workspace.component.html'
})
export class DriverWorkspaceComponent implements OnInit, OnDestroy {
  readonly borradores = inject(BorradoresRepartoService);
  private readonly alReconectar = () => void this.sincronizarBorradores();

  readonly service =
    inject(OlitrackService);

  readonly tieneEntregasActivas = computed(() =>
    this.service.pedidos().some(pedido =>
      pedido.modalidadReparto === 'MULTIPLE'
        ? (pedido.entregasParciales ?? []).some(entrega => !['ENTREGADA', 'CANCELADA', 'RESUELTA', 'FALLIDA'].includes(entrega.estado))
        : pedido.estado !== 'ENTREGADO' && pedido.estado !== 'CANCELADO'
    )
  );

  readonly pedidosEnCola = computed(() =>
    [...this.service.pedidos()].sort((a, b) =>
      (a.ordenEntrega ?? Number.MAX_SAFE_INTEGER) -
        (b.ordenEntrega ?? Number.MAX_SAFE_INTEGER) ||
      new Date(a.creadoEn).getTime() - new Date(b.creadoEn).getTime()
    )
  );

  readonly entregaActual = computed<Pedido | null>(() =>
    this.pedidosEnCola().find(pedido => this.estadoEntrega(pedido) === 'EN_CAMINO') ??
    this.pedidosEnCola().find(pedido => !['ENTREGADO', 'CANCELADO', 'RESUELTA', 'FALLIDA'].includes(this.estadoEntrega(pedido))) ?? null
  );

  readonly proximasEntregas = computed(() =>
    this.pedidosEnCola().filter(pedido => pedido.id !== this.entregaActual()?.id)
  );

  entregaParcial(pedido: Pedido) {
    const repartidorId = this.service.repartidorProfile()?.id;
    return pedido.entregasParciales?.find(entrega => !repartidorId || entrega.repartidorId === repartidorId);
  }

  estadoEntrega(pedido: Pedido): string {
    return this.entregaParcial(pedido)?.estado ?? pedido.estado;
  }

  llegadaPedido(pedido: Pedido): string | undefined {
    return this.entregaParcial(pedido)?.llegadaEn ?? pedido.llegadaEn;
  }

  readonly guardandoEstado = signal(false);
  readonly errorConfirmacionPedidoId = signal('');
  readonly errorConfirmacionEntrega = signal('');


  readonly miRepartidorComoLista =
    computed(() => {

      const perfil =
        this.service.repartidorProfile();

      return perfil
        ? [perfil]
        : [];

    });


  readonly pedidoFallido =
    signal<Pedido | null>(null);

  readonly pedidoIncidencia =
    signal<Pedido | null>(null);

  readonly perfilRepartidorFaltante = signal(false);
  readonly vehiculoAsignado = signal<any | null>(null);
  readonly cargandoVehiculo = signal(true);
  readonly errorVehiculo = signal('');
  readonly cargandoEntregas = signal(true);
  readonly errorEntregas = signal('');
  readonly tieneVehiculoAsignado = computed(() => !!this.vehiculoAsignado()?.id);
  readonly stockVehiculo = signal<any[]>([]);
  readonly misVentas = signal<any[]>([]);
  readonly mostrarVentaLibre = signal(false);
  readonly mostrarAveriaVehiculo = signal(false);
  readonly guardandoAveriaVehiculo = signal(false);
  tipoAveriaVehiculo = 'MECANICA';
  gravedadAveriaVehiculo = 'MEDIA';
  puedeContinuarAveria = true;
  descripcionAveriaVehiculo = '';
  observacionesAveriaVehiculo = '';
  readonly guardandoVenta = signal(false);
  readonly productoVentaId = signal('');
  readonly cantidadVenta = signal(1);
  readonly referenciaComprador = signal('');
  readonly venderACliente = signal(false);
  readonly clienteVenta = signal<ClienteVentaLibre | null>(null);
  readonly sugerenciaVenta = signal<ClienteVentaLibre | null>(null);
  readonly clientesVenta = signal<ClienteVentaLibre[]>([]);
  readonly cargandoClientesVenta = signal(false);
  readonly errorClientesVenta = signal('');
  buscarClienteVenta = '';
  private consultaClientesVenta = 0;
  readonly centrandoPosicion = signal(false);
  readonly mensajePosicion = signal('');
  readonly metodoPagoVenta = signal<'EFECTIVO' | 'YAPE' | 'PLIN' | 'TRANSFERENCIA'>('EFECTIVO');
  readonly errorVenta = signal('');
  readonly operacionVentaId = signal('');
  readonly fotoNegocioVisible = signal<{ clienteId: string; url: string } | null>(null);
  readonly cargandoFotoNegocioId = signal<string | null>(null);
  private fotoNegocioObjectUrl: string | null = null;
  private stockRefreshTimer?: ReturnType<typeof setInterval>;
  private notificationsRefreshTimer?: ReturnType<typeof setInterval>;
  readonly sonidoNotificacionesActivo = signal(false);
  private notificacionesInicializadas = false;
  private notificacionesVistas = new Set<string>();
  private contextoAudio?: AudioContext;

  readonly tiposIncidencia: {
    value: TipoIncidencia;
    label: string;
  }[] = [
    { value: 'MECANICA', label: 'Falla mecánica' },
    { value: 'TRAFICO', label: 'Tráfico' },
    { value: 'OPERATIVO', label: 'Problema operativo' },
    { value: 'RETRASO', label: 'Retraso' },
    { value: 'PRODUCTO_DANADO', label: 'Producto dañado' },
    { value: 'DIRECCION_INCORRECTA', label: 'Dirección incorrecta' },
    { value: 'CLIENTE_AUSENTE', label: 'Cliente ausente' },
    { value: 'RECHAZO_CLIENTE', label: 'Rechazo del cliente' },
    { value: 'OTRO', label: 'Otro' }
  ];

  motivoFallido = '';
  tipoIncidencia: TipoIncidencia = 'MECANICA';
  descripcionIncidencia = '';
  resolucionIncidencia: 'REASIGNAR' | 'CANCELAR' | '' = '';
  guardandoIncidencia = false;
  private idempotencyKeyIncidencia = '';

  resultadoIncidencia(): string {
    if (['DIRECCION_INCORRECTA', 'CLIENTE_AUSENTE', 'RECHAZO_CLIENTE'].includes(this.tipoIncidencia))
      return 'Se cancelará el pedido completo, se detendrán las reasignaciones y se conservará lo ya entregado.';
    if (['MECANICA', 'PRODUCTO_DANADO'].includes(this.tipoIncidencia))
      return this.tipoIncidencia === 'PRODUCTO_DANADO'
        ? 'Se registrará como dañada toda la cantidad aún no entregada de esta moto, se liberará su reserva y se buscará otra moto para completar el pedido.'
        : 'Se cerrará este intento, la mercancía apta volverá a estar disponible en esta moto y se buscará otra moto para la cantidad pendiente.';
    if (this.tipoIncidencia === 'OTRO' || this.tipoIncidencia === 'OPERATIVO') {
      if (!this.resolucionIncidencia) return 'Indica si corresponde reasignar la cantidad pendiente o cancelar todo el pedido.';
      return this.resolucionIncidencia === 'CANCELAR'
        ? 'Se cancelará el pedido completo y se conservará lo ya entregado.'
        : 'Se cerrará este intento, se liberará la reserva sin alterar el stock físico y se buscará otra moto para la cantidad pendiente.';
    }
    return 'La incidencia quedará registrada para revisión; el pedido no se cancelará automáticamente.';
  }


  async ngOnInit(): Promise<void> {
    if (typeof window !== 'undefined') {
      this.borradores.cargar();
      window.addEventListener('online', this.alReconectar);
    }
    await Promise.all([this.service.reloadClientes(), this.service.reloadConfiguracion()]);

    try {
      await this.service.iniciarSesionRepartidor();
    } catch (error) {
      if (error instanceof HttpErrorResponse && error.status === 404) {
        this.perfilRepartidorFaltante.set(true);
        return;
      }
      console.error('Error al cargar el perfil del repartidor:', error);
      this.service.triggerToast('ERROR', 'No se pudo cargar el perfil',
        this.service.mensajeError(error, 'Intenta recargar la página.'));
      return;
    }

    await this.actualizarNotificaciones(false);
    this.notificationsRefreshTimer = setInterval(() => void this.actualizarNotificaciones(true), 7000);

    this.cargandoEntregas.set(true);
    this.errorEntregas.set('');
    try {
      await this.service.reloadMisEntregas();
    } catch (error) {
      console.error('Error al cargar las entregas:', error);
      this.errorEntregas.set(this.service.mensajeError(error, 'No se pudieron cargar tus entregas.'));
      this.service.triggerToast('ERROR', 'No se pudieron cargar las entregas',
        this.service.mensajeError(error, 'Intenta recargar la página.'));
    } finally {
      this.cargandoEntregas.set(false);
    }

    await this.cargarDatosComerciales();
    void this.sincronizarBorradores();
    this.stockRefreshTimer = setInterval(() => {
      this.service.reloadMisEntregas().catch(() => undefined);
      void this.cargarDatosComerciales();
    }, 20000);
    await this.actualizarMiPosicion(false);
  }

  async cargarDatosComerciales(): Promise<void> {
    this.cargandoVehiculo.set(true);
    this.errorVehiculo.set('');

    const productosPromise = this.service.reloadProductos();
    const ventasPromise = this.service.misVentasLibres().then(ventas => this.misVentas.set(ventas));
    const datosComercialesPromise = Promise.allSettled([productosPromise, ventasPromise]);
    let vehiculo: any | null = null;

    try {
      await this.service.reloadRepartidorProfile();
      const perfil = this.service.repartidorProfile();
      const vehiculos = await this.service.listarVehiculos();
      vehiculo = vehiculos.find(item => item.repartidorId === perfil?.id)
        ?? vehiculos.find(item => item.id === perfil?.vehiculoId)
        ?? vehiculos.find(item => perfil?.placaVehiculo
          && String(item.placa ?? '').trim().toLowerCase() === String(perfil.placaVehiculo).trim().toLowerCase())
        ?? null;
      this.vehiculoAsignado.set(vehiculo);
    } catch (error) {
      console.error('No se pudo consultar el vehículo asignado:', error);
      this.vehiculoAsignado.set(null);
      this.errorVehiculo.set(this.service.mensajeError(error,
        'No se pudo verificar tu vehículo. Intenta recargar la página.'));
      this.service.triggerToast('ERROR', 'No se pudo cargar tu vehículo', this.errorVehiculo());
    } finally {
      this.cargandoVehiculo.set(false);
    }

    if (vehiculo) {
      try {
        this.stockVehiculo.set(await this.service.stockVehiculo(vehiculo.id));
      } catch (error) {
        console.error('No se pudo cargar el stock del vehículo:', error);
        this.service.triggerToast('ERROR', 'No se pudo cargar el stock',
          this.service.mensajeError(error, 'Intenta recargar la página.'));
      }
    } else {
      this.stockVehiculo.set([]);
    }

    const [productos, ventas] = await datosComercialesPromise;
    if (productos.status === 'rejected' || ventas.status === 'rejected') {
      const error = productos.status === 'rejected' ? productos.reason : (ventas as PromiseRejectedResult).reason;
      console.error('No se pudieron cargar los datos comerciales:', error);
      this.service.triggerToast('ERROR', 'No se pudo cargar el inventario y las ventas',
        this.service.mensajeError(error, 'Intenta recargar la página.'));
    }
  }

  productoPorId(productoId: string): string {
    return this.service.nombreProductoVisible(productoId);
  }

  disponibleProducto(productoId: string): number {
    return Number(this.stockVehiculo().find(stock => stock.productoId === productoId)?.disponible ?? 0);
  }

  tieneStockDisponible(): boolean {
    return this.stockVehiculo().some(item => Number(item.disponible) > 0);
  }

  precioProducto(productoId: string): number {
    return Number(this.service.productos().find(producto => producto.id === productoId)?.precioUnitario ?? 0);
  }

  abrirVentaLibre(): void {
    const primeroDisponible = this.stockVehiculo().find(item => item.disponible > 0);
    this.productoVentaId.set(primeroDisponible?.productoId ?? '');
    this.cantidadVenta.set(1);
    this.referenciaComprador.set('');
    this.cambiarDestinoVenta(false);
    this.errorVenta.set('');
    this.operacionVentaId.set(globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(36).slice(2)}`);
    this.mostrarVentaLibre.set(true);
  }

  cambiarDestinoVenta(registrado: boolean): void {
    ++this.consultaClientesVenta;
    this.venderACliente.set(registrado);
    this.clienteVenta.set(null);
    this.sugerenciaVenta.set(null);
    this.clientesVenta.set([]);
    this.errorClientesVenta.set('');
    this.cargandoClientesVenta.set(false);
    this.buscarClienteVenta = '';
    if (registrado) void this.consultarClientesVenta(true);
  }

  async consultarClientesVenta(sugerir = false): Promise<void> {
    const consulta = ++this.consultaClientesVenta;
    this.errorClientesVenta.set('');
    this.cargandoClientesVenta.set(true);
    try {
      const permiso = await navigator.permissions?.query({ name: 'geolocation' }).catch(() => undefined);
      const clientes = await this.service.clientesVentaLibre(
        sugerir ? '' : this.buscarClienteVenta.trim(), permiso?.state !== 'denied');
      if (consulta !== this.consultaClientesVenta) return;
      this.clientesVenta.set(clientes);
      if (sugerir) this.sugerenciaVenta.set(clientes.find(cliente => cliente.distanciaKm != null) ?? null);
    } catch (error) {
      if (consulta === this.consultaClientesVenta) {
        this.errorClientesVenta.set(this.service.mensajeError(error, 'No se pudieron consultar los clientes.'));
      }
    } finally {
      if (consulta === this.consultaClientesVenta) this.cargandoClientesVenta.set(false);
    }
  }

  async confirmarVentaLibre(): Promise<void> {
    if (this.guardandoVenta() || (this.venderACliente() && !this.clienteVenta())) return;
    const productoId = this.productoVentaId();
    const cantidad = Math.floor(Number(this.cantidadVenta()) || 0);
    if (!productoId || cantidad < 1 || cantidad > this.disponibleProducto(productoId)) {
      this.errorVenta.set('Selecciona un producto y una cantidad dentro de tu stock disponible.');
      return;
    }
    this.guardandoVenta.set(true);
    this.errorVenta.set('');
    try {
      await this.service.crearVentaLibre({
        productoId,
        cantidad,
        operacionId: this.operacionVentaId(),
        clienteId: this.venderACliente() ? this.clienteVenta()?.id : undefined,
        referenciaComprador: this.venderACliente() ? undefined : this.referenciaComprador().trim() || undefined,
        metodoPago: this.metodoPagoVenta()
      });
      this.mostrarVentaLibre.set(false);
      await this.cargarDatosComerciales();
      this.service.triggerToast('SUCCESS', 'Venta libre registrada', 'Se actualizó el stock disponible del vehículo.');
    } catch (error) {
      this.errorVenta.set(this.service.mensajeError(error, 'No se pudo registrar la venta.'));
    } finally {
      this.guardandoVenta.set(false);
    }
  }

  ngOnDestroy(): void {
    if (typeof window !== 'undefined') window.removeEventListener('online', this.alReconectar);
    if (this.stockRefreshTimer) clearInterval(this.stockRefreshTimer);
    if (this.notificationsRefreshTimer) clearInterval(this.notificationsRefreshTimer);
    void this.contextoAudio?.close();
    this.limpiarFotoNegocioVisible();
  }

  async activarSonidoNotificaciones(): Promise<void> {
    try {
      this.contextoAudio ??= new AudioContext();
      await this.contextoAudio.resume();
      this.sonidoNotificacionesActivo.set(this.contextoAudio.state === 'running');
    } catch {
      this.sonidoNotificacionesActivo.set(false);
    }
  }

  async actualizarNotificaciones(sonar: boolean): Promise<void> {
    try {
      await this.service.reloadMisNotificaciones();
      const actual = this.service.notificaciones();
      if (!this.notificacionesInicializadas) {
        this.notificacionesVistas = new Set(actual.map(item => item.id));
        this.notificacionesInicializadas = true;
        return;
      }
      const nuevas = actual.filter(item => !this.notificacionesVistas.has(item.id));
      actual.forEach(item => this.notificacionesVistas.add(item.id));
      if (sonar && this.sonidoNotificacionesActivo()
          && nuevas.some(item => item.tipo === 'ASIGNACION_PEDIDO')) this.reproducirAviso();
    } catch (error) {
      console.warn('No se pudieron actualizar las notificaciones del repartidor.', error);
    }
  }

  private reproducirAviso(): void {
    const audio = this.contextoAudio;
    if (!audio || audio.state !== 'running') return;
    const oscilador = audio.createOscillator();
    const volumen = audio.createGain();
    oscilador.type = 'sine';
    oscilador.frequency.value = 880;
    volumen.gain.setValueAtTime(0.0001, audio.currentTime);
    volumen.gain.exponentialRampToValueAtTime(0.12, audio.currentTime + 0.015);
    volumen.gain.exponentialRampToValueAtTime(0.0001, audio.currentTime + 0.18);
    oscilador.connect(volumen);
    volumen.connect(audio.destination);
    oscilador.start();
    oscilador.stop(audio.currentTime + 0.19);
  }



  clienteParaPedido(pedido: Pedido): Cliente | undefined {
    return this.service.clientes().find(cliente => cliente.id === pedido.clienteId);
  }

  async alternarFotoNegocio(cliente: Cliente): Promise<void> {
    if (this.fotoNegocioVisible()?.clienteId === cliente.id) {
      this.limpiarFotoNegocioVisible();
      return;
    }
    if (this.cargandoFotoNegocioId()) return;

    this.cargandoFotoNegocioId.set(cliente.id);
    try {
      const foto = await this.service.obtenerFotoNegocio(cliente.id);
      this.limpiarFotoNegocioVisible();
      this.fotoNegocioObjectUrl = URL.createObjectURL(foto);
      this.fotoNegocioVisible.set({
        clienteId: cliente.id,
        url: this.fotoNegocioObjectUrl
      });
    } catch (error) {
      console.error('No se pudo cargar la foto del negocio:', error);
      this.service.triggerToast(
        'ERROR',
        'No se pudo cargar la foto del negocio',
        this.service.mensajeError(error, 'Intenta nuevamente más tarde.')
      );
    } finally {
      this.cargandoFotoNegocioId.set(null);
    }
  }

  private limpiarFotoNegocioVisible(): void {
    if (this.fotoNegocioObjectUrl) {
      URL.revokeObjectURL(this.fotoNegocioObjectUrl);
      this.fotoNegocioObjectUrl = null;
    }
    this.fotoNegocioVisible.set(null);
  }

  async cambiarMiEstado(
    estado: EstadoRepartidor
  ): Promise<void> {

    this.guardandoEstado.set(true);

    try {
      await this.service.cambiarMiEstadoRepartidor(estado);
      await this.service.reloadRepartidorProfile();
    } catch (error) {
      console.error('Error al cambiar el estado del repartidor:', error);
      this.service.triggerToast(
        'ERROR',
        'No se pudo cambiar tu disponibilidad',
        this.service.mensajeError(
          error,
          'Verifica si tienes entregas activas e inténtalo de nuevo.'
        )
      );
      try {
        await this.service.reloadRepartidorProfile();
      } catch (reloadError) {
        console.error('No se pudo restaurar el estado del repartidor:', reloadError);
      }
    } finally {
      this.guardandoEstado.set(false);
    }

  }


  async marcarLlegada(
    pedidoId: string
  ): Promise<void> {
    const pedido = this.service.pedidos().find(item => item.id === pedidoId);
    const entrega = pedido && this.entregaParcial(pedido);
    if (pedido?.modalidadReparto === 'MULTIPLE' && entrega) {
      await this.service.registrarLlegadaParcial(pedidoId, entrega.id);
    } else {
      await this.service.registrarLlegada(pedidoId);
    }

    await this.service.reloadMisEntregas();

  }


  async cambiarEstado(
    pedidoId: string,
    estado: 'ENTREGADO' | 'EN_CAMINO'
  ): Promise<void> {

    if (estado === 'ENTREGADO') {
      this.errorConfirmacionPedidoId.set('');
      this.errorConfirmacionEntrega.set('');
    }
    const pedido = this.service.pedidos().find(item => item.id === pedidoId);
    const entrega = pedido && this.entregaParcial(pedido);
    if (estado === 'ENTREGADO' && pedido && typeof navigator !== 'undefined' && !navigator.onLine) {
      this.mostrarErrorConfirmacionSinConexion(pedidoId);
      return;
    }
    try {
    if (pedido?.modalidadReparto === 'MULTIPLE' && entrega) {
      if (estado === 'EN_CAMINO') await this.service.iniciarEntregaParcial(pedidoId, entrega.id);
      else await this.service.confirmarEntregaParcial(pedidoId, entrega.id);
    } else {
      await this.service.changeOrderStatus(pedidoId, estado);
    }
    } catch (error) {
      if (estado === 'ENTREGADO' && pedido && error instanceof HttpErrorResponse && error.status === 0) {
        this.mostrarErrorConfirmacionSinConexion(pedidoId);
        return;
      }
      this.service.triggerToast('ERROR', 'No se pudo cambiar la entrega', this.service.mensajeError(error));
      return;
    }

    await this.service.reloadMisEntregas();
    if (estado === 'ENTREGADO') {
      this.errorConfirmacionPedidoId.set('');
      this.errorConfirmacionEntrega.set('');
    }

    if (estado === 'EN_CAMINO') {
      this.service.triggerToast('SUCCESS', 'Entrega reanudada', 'El pedido volvió a estar en camino.');
      return;
    }

    await this.actualizarMiPosicion(false);

    const siguiente = this.entregaActual();
    if (siguiente) {
      this.service.triggerToast(
        'SUCCESS',
        'Entrega confirmada',
        `Siguiente parada: ${this.service.etiquetaPedido(siguiente)} · ${siguiente.direccionEntrega}`
      );
    } else {
      this.service.triggerToast('SUCCESS', 'Entrega confirmada', 'Todas las entregas asignadas han sido completadas.');
    }

  }


  abrirEntregaFallida(
    pedido: Pedido
  ): void {

    this.motivoFallido = '';

    this.pedidoFallido.set(
      pedido
    );

  }


  async confirmarEntregaFallida(): Promise<void> {

    const pedido =
      this.pedidoFallido();

    const motivo =
      this.motivoFallido.trim();

    if (
      !pedido ||
      !motivo
    ) {
      return;
    }

    const entrega = this.entregaParcial(pedido);
    if (pedido.modalidadReparto === 'MULTIPLE' && entrega) {
      await this.service.registrarEntregaParcialFallida(pedido.id, entrega.id, motivo);
    } else {
      await this.service.registrarEntregaFallida(pedido.id, motivo);
    }

    this.pedidoFallido.set(null);

    this.motivoFallido = '';

    await this.service.reloadMisEntregas();

  }


  async centrarMiPosicion(mapa: AyacuchoMapComponent): Promise<void> {
    if (this.centrandoPosicion()) return;
    this.mensajePosicion.set('');
    const posicion = this.service.repartidorProfile()?.ubicacionActual;
    const edad = posicion?.actualizadoEn ? Date.now() - new Date(posicion.actualizadoEn).getTime() : Infinity;
    if (posicion && Math.abs(posicion.latitud) <= 90 && Math.abs(posicion.longitud) <= 180
      && edad >= -60_000 && edad <= 10 * 60_000) {
      mapa.centrarPosicion(posicion);
      return;
    }

    this.centrandoPosicion.set(true);
    try {
      const nueva = await this.actualizarMiPosicion(false, true);
      if (nueva) mapa.centrarPosicion(nueva);
      else this.mensajePosicion.set('No se pudo obtener tu ubicación. Revisa el permiso de GPS.');
    } finally {
      this.centrandoPosicion.set(false);
    }
  }

  async actualizarMiPosicion(notificar = true, soloCentrar = false): Promise<Ubicacion | undefined> {

    const perfil = this.service.repartidorProfile();
    if (!perfil) {
      return undefined;
    }

    if (!navigator.geolocation) {
      if (soloCentrar) return undefined;
      this.service.triggerToast(
        'WARNING',
        'GPS no disponible',
        'Este navegador no soporta geolocalización; no se podrá calcular el repartidor más cercano.'
      );
      return undefined;
    }

    try {
      const posicion = await new Promise<GeolocationPosition>((resolve, reject) =>
        navigator.geolocation.getCurrentPosition(resolve, reject, {
          enableHighAccuracy: true,
          timeout: 15000,
          maximumAge: 0
        })
      );

      await this.service.updateDriverLocation(
        perfil.id,
        posicion.coords.latitude,
        posicion.coords.longitude
      );
      if (!soloCentrar) {
        await this.service.reloadRepartidorProfile();
        await this.service.reloadMisEntregas();
      }

      if (notificar) {
        this.service.triggerToast(
          'INFO',
          'GPS actualizado',
          'Tu ubicación quedó disponible para asignarte pedidos cercanos.'
        );
      }
      return { latitud: posicion.coords.latitude, longitud: posicion.coords.longitude };
    } catch (error) {
      if (soloCentrar) return undefined;
      console.error('No se pudo actualizar la ubicación GPS:', error);
      this.service.triggerToast(
        'WARNING',
        'Ubicación no disponible',
        'Permite el acceso al GPS del navegador para que el sistema pueda asignarte automáticamente el repartidor más cercano.'
      );
      return undefined;
    }
  }


  abrirReporteIncidencia(pedidoId: string): void {
    const pedido = this.service.pedidos().find(item => item.id === pedidoId);
    if (!pedido) {
      this.service.triggerToast(
        'ERROR',
        'No se encontró el pedido',
        'Actualiza tus entregas e inténtalo nuevamente.'
      );
      return;
    }

    this.tipoIncidencia = 'MECANICA';
    this.descripcionIncidencia = '';
    this.resolucionIncidencia = '';
    this.idempotencyKeyIncidencia = globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random()}`;
    this.pedidoIncidencia.set(pedido);
  }

  async confirmarReporteIncidencia(): Promise<void> {
    const pedido = this.pedidoIncidencia();
    const descripcion = this.descripcionIncidencia.trim();
    if (!pedido || !descripcion || this.guardandoIncidencia) {
      return;
    }

    const cancellation = ['DIRECCION_INCORRECTA', 'CLIENTE_AUSENTE', 'RECHAZO_CLIENTE'].includes(this.tipoIncidencia)
      || ((this.tipoIncidencia === 'OTRO' || this.tipoIncidencia === 'OPERATIVO') && this.resolucionIncidencia === 'CANCELAR');
    const retry = ['MECANICA', 'PRODUCTO_DANADO'].includes(this.tipoIncidencia)
      || ((this.tipoIncidencia === 'OTRO' || this.tipoIncidencia === 'OPERATIVO') && this.resolucionIncidencia === 'REASIGNAR');
    if ((this.tipoIncidencia === 'OTRO' || this.tipoIncidencia === 'OPERATIVO') && !this.resolucionIncidencia) return;
    if (typeof navigator !== 'undefined' && !navigator.onLine) {
      this.guardarIncidencia();
      return;
    }

    try {
      this.guardandoIncidencia = true;
      await this.service.registrarIncidencia(
        pedido.id,
        this.tipoIncidencia,
        descripcion,
        this.idempotencyKeyIncidencia
      );
      const detalle = this.entregaParcial(pedido);
      if (cancellation) await this.service.changeOrderStatus(pedido.id, 'CANCELADO', descripcion);
      else if (retry && detalle) await this.service.registrarEntregaParcialFallida(pedido.id, detalle.id, descripcion, this.tipoIncidencia, this.idempotencyKeyIncidencia);
      else if (retry) await this.service.registrarEntregaFallida(pedido.id, descripcion, this.tipoIncidencia, this.idempotencyKeyIncidencia);
      await this.service.reloadMisEntregas();
      this.pedidoIncidencia.set(null);
      this.descripcionIncidencia = '';
    } catch (error) {
      if (error instanceof HttpErrorResponse && error.status === 0) {
        this.guardarIncidencia();
        return;
      }
      console.error('Error al reportar la incidencia:', error);
      this.service.triggerToast(
        'ERROR',
        'No se pudo reportar la incidencia',
        this.service.mensajeError(
          error,
          'Verifica que el pedido esté asignado a tu cuenta y vuelve a intentarlo.'
        )
      );
    } finally {
      this.guardandoIncidencia = false;
    }
  }

  private mostrarErrorConfirmacionSinConexion(pedidoId: string): void {
    this.errorConfirmacionPedidoId.set(pedidoId);
    this.errorConfirmacionEntrega.set(
      'No se confirmó la entrega. El backend no la confirmó y no se registró el cobro. Revisa la conexión y vuelve a intentarlo.'
    );
  }

  guardarIncidencia(): void {
    const pedido = this.pedidoIncidencia();
    const descripcion = this.descripcionIncidencia.trim();
    const categoria = this.tipoIncidencia;
    const ambigua = categoria === 'OTRO' || categoria === 'OPERATIVO';
    if (!pedido || !descripcion || (ambigua && !this.resolucionIncidencia)) return;
    const efecto = ambigua ? this.resolucionIncidencia || 'REGISTRAR'
      : ['DIRECCION_INCORRECTA', 'CLIENTE_AUSENTE', 'RECHAZO_CLIENTE'].includes(categoria) ? 'CANCELAR'
        : ['MECANICA', 'PRODUCTO_DANADO'].includes(categoria) ? 'REASIGNAR' : 'REGISTRAR';
    try {
      this.borradores.guardar(pedido, this.entregaParcial(pedido),
        { tipo: 'INCIDENCIA', categoria, descripcion, efecto }, this.idempotencyKeyIncidencia);
      this.pedidoIncidencia.set(null);
    } catch (error) {
      this.service.triggerToast('ERROR', 'No se pudo guardar el borrador', String(error));
    }
  }

  async sincronizarBorradores(): Promise<void> {
    try {
      if (!this.borradores.borradores().some(b => b.estado === 'PENDIENTE')) return;
      await this.borradores.sincronizar();
      if (typeof navigator !== 'undefined' && navigator.onLine) await this.service.reloadMisEntregas();
    } catch (error) {
      this.service.triggerToast('ERROR', 'No se pudieron sincronizar los borradores', this.service.mensajeError(error));
    }
  }

  async enviarAveriaVehiculo(): Promise<void> {
    if (!this.vehiculoAsignado() || !this.descripcionAveriaVehiculo.trim()) return;
    this.guardandoAveriaVehiculo.set(true);
    try {
      const gps = this.service.repartidorProfile()?.ubicacionActual;
      await this.service.reportarAveriaVehiculo({
        tipo: this.tipoAveriaVehiculo,
        descripcion: this.descripcionAveriaVehiculo.trim(),
        gravedad: this.gravedadAveriaVehiculo,
        puedeContinuarTrabajando: this.puedeContinuarAveria,
        observaciones: this.observacionesAveriaVehiculo.trim() || undefined,
        latitud: gps?.latitud,
        longitud: gps?.longitud
      });
      this.mostrarAveriaVehiculo.set(false);
      this.descripcionAveriaVehiculo = '';
      this.observacionesAveriaVehiculo = '';
      await Promise.all([this.service.reloadIncidencias(), this.cargarDatosComerciales()]);
      this.service.triggerToast('SUCCESS', 'Avería reportada', this.puedeContinuarAveria ? 'El administrador y el supervisor fueron notificados.' : 'El vehículo quedó pendiente de revisión y no recibirá nuevas asignaciones.');
    } catch (error) {
      this.service.triggerToast('ERROR', 'No se pudo reportar la avería', this.service.mensajeError(error));
    } finally {
      this.guardandoAveriaVehiculo.set(false);
    }
  }

}
