import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';

import { OlitrackService } from '../../core/services/olitrack.service';
import { NavbarComponent } from '../../shared/components/navbar/navbar.component';
import { AyacuchoMapComponent } from '../../shared/components/map/ayacucho-map.component';
import { IncidenciasChartsComponent } from '../../shared/components/incidencias-charts.component';
import { OperacionesPanelComponent } from '../../shared/components/operaciones-panel.component';
import { PedidoEvidenciaComponent } from '../../shared/components/pedido-evidencia.component';
import { PedidoAsignacionModalComponent } from '../../shared/components/pedido-asignacion-modal.component';
import { KardexConsultaComponent } from '../../shared/components/kardex-consulta.component';
import { StockVehiculoModalComponent } from '../../shared/components/stock-vehiculo-modal.component';
import { AdminVehiclesComponent } from '../admin/admin-vehicles.component';
import { EntregaParcialResolucionComponent } from '../../shared/components/entrega-parcial-resolucion.component';
import { ReservacionPedidoComponent } from '../../shared/components/reservacion-pedido.component';
import { agruparIngresos, AgrupacionIngresos } from '../shared/reporte-periodo';
import { Producto } from '../../core/models/producto.models';

import {
  EstadoPedido,
  Pedido,
  Cliente
} from '../../core/models/olitrack.models';

type Vista =
  | 'BANDEJA'
  | 'ALERTAS'
  | 'MAPA'
  | 'FLOTA'
  | 'CATALOGO'
  | 'KARDEX'
  | 'SEGUIMIENTO'
  | 'REPORTES';

@Component({
  selector: 'app-supervisor-operations',
  standalone: true,
  imports: [
    FormsModule,
    DatePipe,
    DecimalPipe,
    NavbarComponent,
    AyacuchoMapComponent,
    IncidenciasChartsComponent,
    OperacionesPanelComponent,
    PedidoEvidenciaComponent,
    PedidoAsignacionModalComponent,
    KardexConsultaComponent,
    StockVehiculoModalComponent,
    AdminVehiclesComponent,
    EntregaParcialResolucionComponent,
    ReservacionPedidoComponent
  ],
  templateUrl: './supervisor-operations.component.html'
})
export class SupervisorOperationsComponent implements OnInit {

  formatNumber(value: number | null | undefined, decimals = 0): string {
    if (value === null || value === undefined || !Number.isFinite(value)) return '—';
    return value.toFixed(decimals);
  }

  // ============================================================
  // SERVICIO
  // ============================================================

  readonly service = inject(OlitrackService);
  readonly ventasLibres = signal<any[]>([]);
  readonly clienteBandejaId = signal('');
  readonly productoParaMovimiento = signal<Producto | null>(null);
  readonly movimientoCantidad = signal(1);
  readonly movimientoMotivo = signal('');
  readonly movimientoOperacionId = signal('');
  readonly guardandoMovimiento = signal(false);
  readonly transferenciaGuardada = signal(false);
  readonly errorRecargaMovimiento = signal(false);
  readonly cargandoCatalogo = signal(false);
  readonly filtroIncidenciaDesde = signal('');
  readonly filtroIncidenciaHasta = signal('');
  readonly filtroIncidenciaRepartidor = signal('');
  readonly filtroIncidenciaMotivo = signal('TODOS');
  readonly filtroIngresos = signal<'HOY' | '7_DIAS' | 'MES' | 'RANGO'>('HOY');
  readonly agrupacionIngresos = signal<AgrupacionIngresos>('DIA');
  readonly fechaInicioIngresos = signal('');
  readonly fechaFinIngresos = signal('');
  readonly hoyLima = computed(() => new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(new Date()));
  readonly ingresosPeriodo = computed(() => {
    const hoy = this.hoyLima();
    const inicio = new Date(`${hoy}T12:00:00-05:00`);
    inicio.setDate(inicio.getDate() - 6);
    const desde7 = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(inicio);
    const filas = this.service.ingresosDiariosRepartidor().filter(fila => {
      if (this.filtroIngresos() === 'HOY') return fila.fecha === hoy;
      if (this.filtroIngresos() === '7_DIAS') return fila.fecha >= desde7 && fila.fecha <= hoy;
      if (this.filtroIngresos() === 'MES') return fila.fecha.startsWith(hoy.slice(0, 7));
      return (!this.fechaInicioIngresos() || fila.fecha >= this.fechaInicioIngresos())
        && (!this.fechaFinIngresos() || fila.fecha <= this.fechaFinIngresos());
    });
    return agruparIngresos(filas, this.agrupacionIngresos());
  });
  readonly resumenIngresosPeriodo = computed(() => {
    const resumen = new Map<string, any>();
    for (const fila of this.ingresosPeriodo()) {
      const item = resumen.get(fila.fecha) ?? { fecha: fila.fecha, pedidosEntregados: 0, entregasParciales: 0, pedidos: 0, ventasLibres: 0, total: 0 };
      item.pedidosEntregados += fila.pedidosEntregados;
      item.entregasParciales += fila.entregasParciales;
      item.pedidos += fila.ingresosPedidos;
      item.ventasLibres += fila.ingresosVentasLibres;
      item.total += fila.ingresosTotales;
      resumen.set(fila.fecha, item);
    }
    return [...resumen.values()].sort((a, b) => b.fecha.localeCompare(a.fecha));
  });
  readonly incidenciasOperativas = computed(() => {
    const incidencias = this.service.incidencias() as any[];
    const filas = incidencias.map(incidencia => this.filaIncidencia(incidencia));
    for (const pedido of this.service.pedidos()) {
      for (const entrega of pedido.entregasParciales ?? []) {
        if (entrega.estado !== 'FALLIDA') continue;
        if (incidencias.some(item => item.pedidoId === pedido.id && item.repartidorId === entrega.repartidorId)) continue;
        const ultimo = entrega.historialEstados?.at(-1);
        filas.push(this.filaIncidencia({
          id: `fallida-${entrega.id}`, pedidoId: pedido.id, repartidorId: entrega.repartidorId,
          vehiculoId: entrega.vehiculoId, tipo: 'OTRO', descripcion: ultimo?.comentario ?? 'Entrega fallida sin incidencia asociada',
          estado: 'ABIERTA', creadoEn: ultimo?.fecha ?? new Date().toISOString(), resultado: 'Pendiente de resolución'
        }));
      }
    }
    return filas.filter(fila => {
      const fecha = this.fechaLima(fila.creadoEn);
      return (!this.filtroIncidenciaDesde() || fecha >= this.filtroIncidenciaDesde())
        && (!this.filtroIncidenciaHasta() || fecha <= this.filtroIncidenciaHasta())
        && (!this.filtroIncidenciaRepartidor() || fila.repartidorId === this.filtroIncidenciaRepartidor())
        && (this.filtroIncidenciaMotivo() === 'TODOS' || fila.tipo === this.filtroIncidenciaMotivo());
    }).sort((a, b) => new Date(b.creadoEn).getTime() - new Date(a.creadoEn).getTime());
  });


  // ============================================================
  // VISTA
  // ============================================================

  readonly vista = signal<Vista>('BANDEJA');


  // ============================================================
  // ESTADOS DE PEDIDO
  // ============================================================

  readonly estadosPedido: EstadoPedido[] = [
    'PENDIENTE',
    'CONFIRMADO',
    'EN_PREPARACION',
    'EN_CAMINO',
    'ENTREGADO',
    'ENTREGA_FALLIDA',
    'CANCELADO'
  ];
  readonly motivosIncidencia = ['DIRECCION_INCORRECTA', 'CLIENTE_AUSENTE', 'RECHAZO_CLIENTE', 'MECANICA', 'PRODUCTO_DANADO', 'TRAFICO', 'OPERATIVO', 'RETRASO', 'OTRO'];


  // ============================================================
  // FILTRO
  // ============================================================

  filtroEstado?: EstadoPedido;


  // ============================================================
  // RECHAZO
  // ============================================================

  readonly pedidoRechazo =
    signal<Pedido | null>(null);

  readonly selectedClienteId = signal<string | undefined>(undefined);
  readonly selectedRepartidorId = signal<string | undefined>(undefined);
  readonly vehiculoParaStock = signal<any | null>(null);
  readonly modoTransferencia = signal<'CARGA'|'DEVOLUCION'>('CARGA');
  readonly clienteParaAsignar = signal<Cliente | null>(null);

  observacionesRechazo = '';


  // ============================================================
  // REASIGNACIÓN
  // ============================================================

  readonly pedidoEnProceso = signal<string | null>(null);


  // ============================================================
  // INICIO
  // ============================================================

  async ngOnInit(): Promise<void> {

    await this.irA('BANDEJA');

  }


  // ============================================================
  // CLASE DE NAVEGACIÓN
  // ============================================================

  clase(v: Vista): string {

    return this.vista() === v
      ? 'bg-blue-600 text-white font-bold'
      : 'bg-slate-100 text-slate-700';

  }


  // ============================================================
  // ALERTAS
  // ============================================================

  get pedidosRetrasados(): Pedido[] {

    return this.service.alertas()?.retrasados ?? [];

  }


  get pedidosSinAsignar(): Pedido[] {

    return this.service.alertas()?.sinAsignar ?? [];

  }


  totalAlertas(): number {

    return (
      this.pedidosRetrasados.length +
      this.pedidosSinAsignar.length
    );

  }


  // ============================================================
  // CAMBIAR DE VISTA
  // ============================================================

  async irA(v: Vista): Promise<void> {

    this.vista.set(v);


    if (v === 'BANDEJA') {

      await Promise.all([this.cargarBandeja(), this.service.reloadClientes(), this.service.reloadRepartidores(), this.service.reloadProductos(true)]);

    } else if (v === 'ALERTAS') {

      await this.service.reloadAlertas();

    } else if (v === 'MAPA') {

      await Promise.all([
        this.service.reloadRepartidores(),
        this.service.reloadClientes(),
        this.service.reloadProductos(),
        this.service.reloadConfiguracion(),
        this.service.reloadPedidosAdmin()
      ]);

    } else if (v === 'FLOTA') {
      await Promise.all([this.service.reloadRepartidores(), this.service.reloadProductos(true), this.service.reloadPedidosAdmin()]);

    } else if (v === 'CATALOGO') {
      await this.actualizarCatalogo();

    } else if (v === 'SEGUIMIENTO') {
      await Promise.all([this.service.reloadRepartidores(), this.service.listarVehiculos(), this.service.reloadPedidosAdmin()]);
    } else if (v === 'KARDEX') {
      await Promise.all([this.service.reloadRepartidores(), this.service.listarVehiculos(), this.service.reloadProductos(), this.service.reloadPedidosAdmin()]);
    } else if (v === 'REPORTES') {

      await Promise.all([
        this.service.reloadDashboard(),
        this.service.reloadIngresosDiariosRepartidor(),
        this.service.reloadProductividad(),
        this.service.reloadIncidencias(),
        this.service.reloadRepartidores(),
        this.service.reloadProductos(),
        this.service.reloadPedidosAdmin(),
        this.service.listarVehiculos(),
        this.service.listarVentasLibres().then(ventas => this.ventasLibres.set(ventas))
      ]);

    }

  }

  productoDeVenta(productoId: string): string {
    return this.service.nombreProductoVisible(productoId);
  }

  repartidorDeVenta(repartidorId: string): string {
    return this.service.nombreRepartidorVisible(repartidorId);
  }

  placaEntrega(repartidorId: string): string {
    const repartidor = this.service.repartidores().find(item => item.id === repartidorId);
    const vehiculo = this.service.vehiculos().find(item => item.id === repartidor?.vehiculoId)
      ?? this.service.vehiculos().find(item => item.repartidorId === repartidorId);
    return vehiculo ? this.service.nombreVehiculoVisible(vehiculo.id)
      : repartidor?.placaVehiculo || 'Vehículo sin identificar';
  }

  stockActualProducto(producto: Producto): number {
    return this.service.inventarios().find(item => item.productoId === producto.id)?.stockActual
      ?? producto.stockDisponible ?? 0;
  }

  abrirCreacionPedidoBandeja(): void {
    const cliente = this.service.clientes().find(item => item.id === this.clienteBandejaId());
    if (cliente?.activo) this.abrirAsignacionPedido(cliente);
    else this.service.triggerToast('WARNING', 'Selecciona un cliente', 'Elige un cliente activo antes de crear el pedido.');
  }

  async actualizarCatalogo(): Promise<void> {
    this.cargandoCatalogo.set(true);
    try {
      await Promise.all([this.service.reloadProductos(true), this.service.reloadInventarios()]);
    } catch (error) {
      this.service.triggerToast('ERROR', 'No se pudo actualizar el catálogo', this.service.mensajeError(error, 'Inténtalo nuevamente.'));
    } finally {
      this.cargandoCatalogo.set(false);
    }
  }

  abrirMovimientoPlanta(producto: Producto): void {
    this.productoParaMovimiento.set(producto);
    this.movimientoCantidad.set(1);
    this.movimientoMotivo.set('');
    this.movimientoOperacionId.set(crypto.randomUUID());
    this.transferenciaGuardada.set(false);
    this.errorRecargaMovimiento.set(false);
  }

  cerrarMovimientoPlanta(): void {
    if (!this.guardandoMovimiento()) this.productoParaMovimiento.set(null);
  }

  async guardarMovimientoPlanta(): Promise<void> {
    const producto = this.productoParaMovimiento();
    const cantidad = Math.floor(Number(this.movimientoCantidad()));
    const motivo = this.movimientoMotivo().trim();
    if (!producto || !Number.isInteger(cantidad) || cantidad < 1 || !motivo || this.guardandoMovimiento()) return;
    this.guardandoMovimiento.set(true);
    try {
      if (!this.transferenciaGuardada()) {
        const inventario = this.service.inventarios().find(item => item.productoId === producto.id);
        if (!inventario) throw new Error('Este producto no tiene un saldo de almacén inicializado. Solicita al administrador que lo inicialice.');
        await this.service.registrarEntradaInventarioSupervisor(inventario.id, {
          cantidad, motivo, operacionId: this.movimientoOperacionId()
        });
        this.transferenciaGuardada.set(true);
      }
      try {
        await Promise.all([this.service.reloadInventarios(), this.service.reloadProductos(true)]);
        this.service.triggerToast('SUCCESS', 'Stock registrado', `Se ingresaron ${cantidad} unidades de ${producto.nombre} al almacén principal.`);
        this.productoParaMovimiento.set(null);
      } catch (error) {
        this.errorRecargaMovimiento.set(true);
        this.service.triggerToast('WARNING', 'Entrada registrada', 'El movimiento ya quedó guardado. Actualiza la vista; no vuelvas a registrar la misma entrada.');
      }
    } catch (error) {
      this.service.triggerToast('ERROR', 'No se pudo registrar stock', this.service.mensajeError(error, 'Revisa el motivo, la cantidad y los permisos.'));
    } finally {
      this.guardandoMovimiento.set(false);
    }
  }

  async actualizarDespuesDeMovimiento(): Promise<void> {
    if (!this.transferenciaGuardada()) return;
    this.guardandoMovimiento.set(true);
    try {
      await Promise.all([this.service.reloadInventarios(), this.service.reloadProductos(true)]);
      this.errorRecargaMovimiento.set(false);
      this.productoParaMovimiento.set(null);
    } catch (error) {
      this.service.triggerToast('ERROR', 'No se pudo actualizar la vista', this.service.mensajeError(error, 'El movimiento sí está registrado; puedes volver a actualizar sin duplicarlo.'));
    } finally {
      this.guardandoMovimiento.set(false);
    }
  }

  nombreMotoIncidencia(incidencia: any): string {
    const repartidor = this.service.repartidores().find(item => item.id === incidencia.repartidorId);
    const vehiculo = this.service.vehiculos().find(item => item.id === incidencia.vehiculoId)
      ?? this.service.vehiculos().find(item => item.id === repartidor?.vehiculoId);
    return vehiculo ? this.service.nombreVehiculoVisible(vehiculo.id) : repartidor?.placaVehiculo ?? 'Vehículo sin identificar';
  }

  numeroPedidoIncidencia(incidencia: any): string {
    const pedido = this.service.pedidos().find(item => item.id === incidencia.pedidoId);
    return pedido ? this.service.etiquetaPedido(pedido) : incidencia.pedidoId || 'Sin pedido';
  }

  resultadoIncidencia(incidencia: any): string {
    const pedido = this.service.pedidos().find(item => item.id === incidencia.pedidoId);
    if (pedido?.estado === 'CANCELADO') return 'Pedido cancelado';
    if (pedido?.modalidadReparto === 'MULTIPLE') {
      const intentoCerrado = pedido.entregasParciales?.some(item => item.repartidorId === incidencia.repartidorId && ['RESUELTA', 'CANCELADA'].includes(item.estado));
      const reasignada = pedido.entregasParciales?.some(item => item.repartidorId !== incidencia.repartidorId && ['ASIGNADA', 'PREPARADA', 'EN_CAMINO', 'ENTREGADA'].includes(item.estado));
      if (intentoCerrado) return reasignada ? 'Intento cerrado · saldo reasignado' : 'Intento cerrado · saldo pendiente';
    }
    return incidencia.resultado ?? (incidencia.estado === 'CERRADA' ? 'Incidencia cerrada' : 'En revisión');
  }

  private filaIncidencia(incidencia: any): any {
    return { ...incidencia, resultado: this.resultadoIncidencia(incidencia) };
  }

  private fechaLima(valor: string): string {
    return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(new Date(valor));
  }

  seleccionarCliente(cliente: Cliente): void {
    this.selectedClienteId.set(cliente.id);
  }

  repartidorSeleccionado() { return this.service.repartidores().find(item => item.id === this.selectedRepartidorId()) ?? null; }

  async abrirTransferenciaStock(modo: 'CARGA'|'DEVOLUCION' = 'CARGA'): Promise<void> {
    const repartidor=this.service.repartidores().find(item=>item.id===this.selectedRepartidorId());
    if(!repartidor) return;
    try {
      const vehiculo=(await this.service.listarVehiculos()).find(item=>item.repartidorId===repartidor.id);
      if(!vehiculo?.placa) { this.service.triggerToast('WARNING','Vehículo no asignado','El repartidor no tiene un vehículo con placa asignado.'); return; }
      this.modoTransferencia.set(modo); this.vehiculoParaStock.set(vehiculo);
    } catch { this.service.triggerToast('ERROR','Error de inventario','No se pudo consultar el vehículo asignado.'); }
  }

  abrirAsignacionPedido(cliente: Cliente): void {
    if (cliente.activo) this.clienteParaAsignar.set(cliente);
  }

  usuarioDeCliente(cliente: Cliente): string {
    return cliente.nombreNegocio || this.service.users().find(usuario => usuario.id === cliente.usuarioId)?.nombre || 'Cliente';
  }


  // ============================================================
  // CARGAR BANDEJA
  // ============================================================

  async cargarBandeja(): Promise<void> {
    await Promise.all([
      this.service.reloadPedidosAdmin(this.filtroEstado),
      this.service.listarVehiculos()
    ]);

  }


  // ============================================================
  // VALIDAR PEDIDO
  // ============================================================

  async validar(
    pedidoId: string
  ): Promise<void> {

    if (this.pedidoEnProceso() === pedidoId) {
      return;
    }

    this.pedidoEnProceso.set(pedidoId);
    try {
      await this.service.validarPedido(pedidoId);
      await this.cargarBandeja();
    } catch (error) {
      this.service.triggerToast(
        'ERROR',
        'No se pudo validar el pedido',
        this.service.mensajeError(
          error,
          'El pedido pudo cambiar de estado. Actualiza la bandeja e inténtalo de nuevo.'
        )
      );
      await this.cargarBandeja();
    } finally {
      this.pedidoEnProceso.set(null);
    }

  }


  // ============================================================
  // ABRIR RECHAZO
  // ============================================================

  abrirRechazo(
    p: Pedido
  ): void {

    this.observacionesRechazo = '';

    this.pedidoRechazo.set(p);

  }


  // ============================================================
  // CONFIRMAR RECHAZO
  // ============================================================

  async confirmarRechazo(): Promise<void> {

    const p = this.pedidoRechazo();

    if (
      !p ||
      !this.observacionesRechazo.trim() ||
      this.pedidoEnProceso() === p.id
    ) {
      return;
    }

    this.pedidoEnProceso.set(p.id);

    try {
      await this.service.rechazarPedido(
        p.id,
        this.observacionesRechazo.trim()
      );
      this.pedidoRechazo.set(null);
      this.observacionesRechazo = '';
      await this.cargarBandeja();
    } catch (error) {
      this.service.triggerToast(
        'ERROR',
        'No se pudo rechazar el pedido',
        this.service.mensajeError(
          error,
          'El pedido pudo cambiar de estado. Actualiza la bandeja e inténtalo de nuevo.'
        )
      );
      await this.cargarBandeja();
    } finally {
      this.pedidoEnProceso.set(null);
    }

  }


  // ============================================================
  // ASIGNACIÓN AUTOMÁTICA
  // ============================================================

  async asignarAutomatico(
    pedidoId: string
  ): Promise<void> {

    if (this.pedidoEnProceso() === pedidoId) {
      return;
    }
    this.pedidoEnProceso.set(pedidoId);

    try {
      await this.service.asignarRepartidorAutomatico(pedidoId);
      await this.cargarBandeja();
    } catch (error) {
      this.service.triggerToast(
        'WARNING',
        'No se pudo asignar el repartidor',
        this.service.mensajeError(
          error,
          'Verifica que haya un repartidor disponible con ubicación GPS.'
        )
      );
    } finally {
      this.pedidoEnProceso.set(null);
    }

  }


  // ============================================================
  // ABRIR REASIGNACIÓN
  // ============================================================

}
