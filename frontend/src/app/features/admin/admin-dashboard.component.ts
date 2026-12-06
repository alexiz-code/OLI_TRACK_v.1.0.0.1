import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  afterNextRender,
  computed,
  inject,
  signal
} from '@angular/core';

import {
  DatePipe,
  DecimalPipe
} from '@angular/common';

import {
  FormsModule
} from '@angular/forms';

import {  NavbarComponent} from '../../shared/components/navbar/navbar.component';
import {  AyacuchoMapComponent} from '../../shared/components/map/ayacucho-map.component';
import {  IncidenciasChartsComponent} from '../../shared/components/incidencias-charts.component';
import { OperacionesPanelComponent } from '../../shared/components/operaciones-panel.component';
import { PedidoEvidenciaComponent } from '../../shared/components/pedido-evidencia.component';
import { PedidoAsignacionModalComponent } from '../../shared/components/pedido-asignacion-modal.component';
import { KardexConsultaComponent } from '../../shared/components/kardex-consulta.component';
import { StockVehiculoModalComponent } from '../../shared/components/stock-vehiculo-modal.component';
import { AdminVehiclesComponent } from './admin-vehicles.component';
import { EntregaParcialResolucionComponent } from '../../shared/components/entrega-parcial-resolucion.component';
import { ReservacionPedidoComponent } from '../../shared/components/reservacion-pedido.component';
import { agruparIngresos, AgrupacionIngresos } from '../shared/reporte-periodo';
import {  OlitrackService, ProductoRequest} from '../../core/services/olitrack.service';
import {  Cliente, MovimientoRequest, Pedido, Producto, Repartidor, Rol, Usuario} from '../../core/models/olitrack.models';


type Tab =
  | 'MAPA_GPS'
  | 'PEDIDOS'
  | 'USUARIOS'
  | 'CATALOGO'
  | 'VEHICULOS'
  | 'KARDEX'
  | 'REPORTES';

interface ProductoForm {
  nombre: string;
  descripcion: string;
  categoria: string;
  precioUnitario: number;
  unidadMedida: string;
  pesoUnitarioKg: number | null;
  imagenUrl: string;
  stockInicial: number;
}

interface UsuarioForm {
  nombre: string;
  email: string;
  password: string;
  telefono: string;
  rol: Rol;
}

interface UsuarioEdicionForm {
  nombre: string;
  telefono: string;
}

// ============================================================
// VALORES INICIALES
// ============================================================

const USUARIO_VACIO = (): UsuarioForm => ({
  nombre: '',
  email: '',
  password: '',
  telefono: '',
  rol: 'SUPERVISOR'
});

const PRODUCTO_VACIO = (): ProductoForm => ({
  nombre: '',
  descripcion: '',
  categoria: '',
  precioUnitario: 0,
  unidadMedida: '',
  pesoUnitarioKg: null,
  imagenUrl: '',
  stockInicial: 0
});

// ============================================================
// CLASES VISUALES
// ============================================================

const ESTADO_CLASES: Record<string, string> = {
  PENDIENTE: 'bg-amber-100 text-amber-700',
  CONFIRMADO: 'bg-sky-100 text-sky-700',
  EN_PREPARACION: 'bg-orange-100 text-orange-700',
  EN_CAMINO: 'bg-blue-100 text-blue-700',
  ENTREGADO: 'bg-emerald-100 text-emerald-700',
  ENTREGA_FALLIDA: 'bg-red-100 text-red-700',
  CANCELADO: 'bg-red-100 text-red-700'
};

const TOAST_CLASES: Record<string, string> = {
  SUCCESS: 'border-l-emerald-500',
  INFO: 'border-l-blue-500',
  WARNING: 'border-l-amber-500',
  ERROR: 'border-l-red-500'
};

const CAMPO =
  'w-full px-3 py-2.5 rounded-xl border border-slate-300 bg-white focus:ring-2 focus:ring-blue-500 focus:border-blue-500 outline-none transition';

// ============================================================
// COMPONENTE
// ============================================================

@Component({
  selector: 'app-admin-dashboard',

  changeDetection: ChangeDetectionStrategy.OnPush,

  imports: [
    FormsModule,
    DecimalPipe,
    DatePipe,
    NavbarComponent,
    AyacuchoMapComponent,
    PedidoAsignacionModalComponent,
    KardexConsultaComponent,
    StockVehiculoModalComponent,
    AdminVehiclesComponent,
    EntregaParcialResolucionComponent,
    IncidenciasChartsComponent,
    OperacionesPanelComponent,
    PedidoEvidenciaComponent,
    ReservacionPedidoComponent
  ],

  templateUrl: './admin-dashboard.component.html'
})
export class AdminDashboardComponent {

  // ============================================================
  // DEPENDENCIAS
  // ============================================================

  readonly service = inject(OlitrackService);

  private readonly destroyRef = inject(DestroyRef);

  // ============================================================
  // ESTILOS
  // ============================================================

  readonly campo = CAMPO;

  // ============================================================
  // TABS
  // ============================================================

  readonly tabs = [
    {
      id: 'MAPA_GPS' as Tab,
      label: 'Mapa GPS'
    },
    {
      id: 'PEDIDOS' as Tab,
      label: 'Pedidos'
    },
    {
      id: 'USUARIOS' as Tab,
      label: 'Usuarios'
    },
    {
      id: 'CATALOGO' as Tab,
      label: 'Catálogo'
    },
    {
      id: 'VEHICULOS' as Tab,
      label: 'Vehículos'
    },
    {
      id: 'KARDEX' as Tab,
      label: 'Kardex'
    },
    {
      id: 'REPORTES' as Tab,
      label: 'Reportes'
    }
  ];

  readonly roles: {
    value: Rol;
    label: string;
  }[] = [
    {
      value: 'ADMINISTRADOR',
      label: 'Administrador'
    },
    {
      value: 'SUPERVISOR',
      label: 'Supervisor'
    },
    {
      value: 'REPARTIDOR',
      label: 'Repartidor'
    }
  ];

  readonly tab = signal<Tab>('MAPA_GPS');

  readonly cargando = signal(false);

  readonly guardando = signal(false);
  readonly ventasLibres = signal<any[]>([]);

  readonly usuariosPorCargo = computed(() =>
    this.roles.map(rol => ({
      ...rol,
      usuarios: this.service.users().filter(usuario => usuario.rol === rol.value)
    }))
  );

  // ============================================================
  // SELECCIÓN DEL MAPA
  // ============================================================

  readonly selectedClienteId =
    signal<string | undefined>(undefined);

  readonly clienteParaAsignar = signal<Cliente | null>(null);

  readonly selectedRepartidorId =
    signal<string | undefined>(undefined);
  readonly vehiculoParaStock = signal<any | null>(null);
  readonly filtroIngresos = signal<'HOY' | '7_DIAS' | 'MES' | 'RANGO'>('HOY');
  readonly agrupacionIngresos = signal<AgrupacionIngresos>('DIA');
  readonly fechaInicioIngresos = signal('');
  readonly fechaFinIngresos = signal('');
  readonly ingresosFechaHoy = computed(() => new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(new Date()));
  readonly filasIngresosPeriodo = computed(() => {
    const filas = this.service.ingresosDiariosRepartidor();
    const hoy = this.ingresosFechaHoy();
    const inicio7 = new Date(`${hoy}T12:00:00-05:00`);
    inicio7.setDate(inicio7.getDate() - 6);
    const fecha7 = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(inicio7);
    const mes = hoy.slice(0, 7);
    return filas.filter(fila => {
      if (this.filtroIngresos() === 'HOY') return fila.fecha === hoy;
      if (this.filtroIngresos() === '7_DIAS') return fila.fecha >= fecha7 && fila.fecha <= hoy;
      if (this.filtroIngresos() === 'MES') return fila.fecha.startsWith(mes);
      return (!this.fechaInicioIngresos() || fila.fecha >= this.fechaInicioIngresos())
        && (!this.fechaFinIngresos() || fila.fecha <= this.fechaFinIngresos());
    });
  });
  readonly resumenIngresosPeriodo = computed(() => {
    const grupos = agruparIngresos(this.filasIngresosPeriodo(), this.agrupacionIngresos());
    const periodos = new Map<string, any>();
    for (const fila of grupos) {
      const item = periodos.get(fila.fecha) ?? { fecha: fila.fecha, pedidosEntregados: 0, entregasParciales: 0, pedidos: 0, ventasLibres: 0, total: 0 };
      item.pedidosEntregados += fila.pedidosEntregados;
      item.entregasParciales += fila.entregasParciales;
      item.pedidos += fila.ingresosPedidos;
      item.ventasLibres += fila.ingresosVentasLibres;
      item.total += fila.ingresosTotales;
      periodos.set(fila.fecha, item);
    }
    return [...periodos.values()].sort((a, b) => b.fecha.localeCompare(a.fecha));
  });
  readonly ingresosPorRepartidorPeriodo = computed(() => agruparIngresos(this.filasIngresosPeriodo(), this.agrupacionIngresos()));
  readonly totalIngresosPeriodo = computed(() => this.filasIngresosPeriodo()
    .reduce((total, fila) => total + (fila.ingresosTotales ?? 0), 0));
  readonly totalIngresosHoy = computed(() => this.service.ingresosDiariosRepartidor()
    .filter(fila => fila.fecha === this.ingresosFechaHoy())
    .reduce((total, fila) => total + (fila.ingresosTotales ?? 0), 0));
  readonly modoTransferencia = signal<'CARGA' | 'DEVOLUCION'>('CARGA');

  readonly selectedCliente =
    computed(() =>
      this.service
        .clientes()
        .find(
          cliente =>
            cliente.id === this.selectedClienteId()
        ) ?? null
    );

  readonly selectedRepartidor =
    computed(() =>
      this.service
        .repartidores()
        .find(
          repartidor =>
            repartidor.id === this.selectedRepartidorId()
        ) ?? null
    );

  // ============================================================
  // MODAL USUARIO
  // ============================================================

  readonly mostrarModalUsuario =
    signal(false);

  readonly usuarioEditando =
    signal<Usuario | null>(null);

  usuarioEdicionForm: UsuarioEdicionForm = {
    nombre: '',
    telefono: ''
  };

  usuarioForm: UsuarioForm =
    USUARIO_VACIO();

  // ============================================================
  // MODAL PRODUCTO
  // ============================================================

  readonly mostrarModalProducto =
    signal(false);

  readonly productoEditando =
    signal<Producto | null>(null);

  readonly productoImagenPreview = signal<string | null>(null);
  productoImagenSeleccionada: File | null = null;
  eliminarImagenSeleccionada = false;

  productoForm: ProductoForm =
    PRODUCTO_VACIO();

  readonly productoParaMovimiento = signal<Producto | null>(null);
  readonly guardandoMovimiento = signal(false);
  movimientoForm: MovimientoRequest = {
    tipo: 'ENTRADA',
    cantidad: 1,
    motivo: ''
  };

  // ============================================================
  // COMPUTED
  // ============================================================

  readonly repartidoresEnRuta =
    computed(() =>
      this.service
        .repartidores()
        .filter(
          repartidor =>
            repartidor.estado === 'EN_RUTA'
        )
        .length
    );

  readonly pedidosPendientes =
    computed(() =>
      this.service
        .pedidos()
        .filter(
          pedido =>
            pedido.estado === 'PENDIENTE'
        )
        .length
    );

  readonly pedidosEnCamino =
    computed(() =>
      this.service
        .pedidos()
        .filter(
          pedido =>
            pedido.estado === 'EN_CAMINO'
        )
        .length
    );

  readonly pedidosConfirmados = computed(() =>
    this.service.pedidos().filter(pedido => pedido.estado === 'CONFIRMADO').length
  );

  readonly pedidosEnPreparacion = computed(() =>
    this.service.pedidos().filter(pedido => pedido.estado === 'EN_PREPARACION').length
  );

  readonly pedidosCancelados = computed(() =>
    this.service.pedidos().filter(pedido => pedido.estado === 'CANCELADO').length
  );

  readonly pedidosEntregados =
    computed(() =>
      this.service
        .pedidos()
        .filter(
          pedido =>
            pedido.estado === 'ENTREGADO'
        )
        .length
    );

  readonly pedidosFallidos =
    computed(() =>
      this.service.pedidos().filter(pedido => pedido.estado === 'ENTREGA_FALLIDA').length
    );

  readonly productosActivos =
    computed(() =>
      this.service
        .productos()
        .filter(
          producto =>
            producto.activo
        )
        .length
    );

  readonly productosInactivos =
    computed(() =>
      this.service
        .productos()
        .filter(
          producto =>
            !producto.activo
        )
        .length
    );

  readonly stockTotal =
    computed(() =>
      this.service
        .productos()
        .reduce(
          (total, producto) =>
            total + this.stockActualProducto(producto),
          0
        )
    );

  // ============================================================
  // CONSTRUCTOR
  // ============================================================

  constructor() {

    this.destroyRef.onDestroy(() => this.limpiarVistaPreviaImagen());

    /*
     * La carga inicial se ejecuta solamente en navegador.
     * Esto evita provocar solicitudes HTTP durante SSR.
     */
    afterNextRender(() => {

      void this.cargarDatos();

      const timer =
        setInterval(() => {

          if (
            this.tab() === 'MAPA_GPS' &&
            !document.hidden
          ) {

            this.service
              .reloadRepartidores()
              .catch(() => undefined);

          }

        }, 15000);

      this.destroyRef.onDestroy(
        () => clearInterval(timer)
      );

    });

  }

  // ============================================================
  // CARGA DE DATOS
  // ============================================================

  async cargarDatos(): Promise<void> {

    this.cargando.set(true);

    try {

      const resultados =
        await Promise.allSettled([

          this.service.reloadUsuarios(),

          this.service.reloadProductos(true),

          this.service.reloadInventarios(),

          this.service.reloadClientes(),

          this.service.reloadRepartidores(),
          this.service.listarVehiculos(),

          this.service.reloadPedidosAdmin(),

          this.service.reloadDashboard(),
          this.service.reloadIngresosDiariosRepartidor(),

          this.service.reloadIncidencias(),

          this.service.listarVentasLibres().then(ventas => this.ventasLibres.set(ventas)),

          this.service.reloadConfiguracion()

        ]);

      const errores =
        resultados.filter(
          resultado =>
            resultado.status === 'rejected'
        );

      if (errores.length > 0) {

        console.error(
          '[AdminDashboard] Errores al cargar datos:',
          errores
        );

        this.service.triggerToast(
          'WARNING',
          'Carga parcial',
          `Se cargaron los datos disponibles, pero ${errores.length} solicitud(es) presentaron problemas.`
        );
      }

    } catch (error) {

      console.error(
        '[AdminDashboard] Error cargando datos:',
        error
      );

      this.service.triggerToast(
        'ERROR',
        'Error de carga',
        this.service.mensajeError(
          error,
          'No se pudieron cargar los datos del panel.'
        )
      );

    } finally {

      this.cargando.set(false);

    }
  }

  async recargarTodo(): Promise<void> {

    await this.cargarDatos();

  }

  // ============================================================
  // HELPERS
  // ============================================================

  estadoClase(
    estado: string
  ): string {

    return (
      ESTADO_CLASES[estado] ??
      'bg-slate-100 text-slate-700'
    );

  }

  toastClase(
    tipo: string
  ): string {

    return (
      TOAST_CLASES[tipo] ??
      'border-l-slate-500'
    );

  }

  stockClase(
    stock: number | undefined
  ): string {

    const valor =
      stock ?? 0;

    if (valor <= 0) {
      return 'text-red-600';
    }

    if (valor <= 10) {
      return 'text-amber-600';
    }

    return 'text-emerald-600';

  }

  nombreCliente(
    clienteId: string
  ): string {
    return this.service.nombreClienteVisible(clienteId);

  }

  nombreUsuarioRepartidor(
    repartidor: Repartidor
  ): string {
    return this.service.nombreRepartidorVisible(repartidor.id);

  }

  // ============================================================
  // MAPA
  // ============================================================

  /*
   * IMPORTANTE:
   *
   * AyacuchoMapComponent emite:
   *
   *   Cliente
   *   Repartidor
   *
   * y NO:
   *
   *   string
   *
   * Por eso recibimos el objeto completo y usamos .id.
   */

  seleccionarCliente(
    cliente: Cliente
  ): void {

    this.selectedClienteId.set(
      cliente.id
    );

    this.selectedRepartidorId.set(
      undefined
    );

  }

  abrirAsignacionPedido(cliente: Cliente): void {
    if (cliente.activo) this.clienteParaAsignar.set(cliente);
  }

  async abrirTransferenciaStock(modo: 'CARGA' | 'DEVOLUCION' = 'CARGA'): Promise<void> {
    const repartidor = this.selectedRepartidor();
    if (!repartidor) return;
    try {
      const vehiculos = await this.service.listarVehiculos();
      const vehiculo = vehiculos.find(item => item.repartidorId === repartidor.id);
      if (!vehiculo || !vehiculo.placa) {
        this.service.triggerToast('WARNING', 'Vehículo no asignado', 'El repartidor no tiene un vehículo con placa asignado. No se puede transferir stock.');
        return;
      }
      this.modoTransferencia.set(modo);
      this.vehiculoParaStock.set(vehiculo);
    } catch (error) {
      this.service.triggerToast('ERROR', 'Error de inventario', 'No se pudo consultar el vehículo asignado.');
    }
  }

  usuarioDeCliente(cliente: Cliente): Usuario | undefined {
    return this.service.users().find(usuario => usuario.id === cliente.usuarioId);
  }

  productoDeVenta(productoId: string): string {
    return this.service.nombreProductoVisible(productoId);
  }

  repartidorDeVenta(repartidorId: string): string {
    if (repartidorId === 'SIN_DESGLOSE') return 'Sin desglose';
    return this.service.nombreRepartidorVisible(repartidorId);
  }

  placaDeEntrega(repartidorId: string): string {
    const repartidor = this.service.repartidores().find(item => item.id === repartidorId);
    const vehiculo = this.service.vehiculos().find(item => item.id === repartidor?.vehiculoId)
      ?? this.service.vehiculos().find(item => item.repartidorId === repartidorId);
    return vehiculo ? this.service.nombreVehiculoVisible(vehiculo.id)
      : repartidor?.placaVehiculo || 'Vehículo sin identificar';
  }

  seleccionarRepartidor(
    repartidor: Repartidor
  ): void {

    this.selectedRepartidorId.set(
      repartidor.id
    );

    this.selectedClienteId.set(
      undefined
    );

  }

  cambiarRolNuevoUsuario(rol: Rol): void {
    this.usuarioForm.rol = rol;
  }

  placaDeUsuario(usuarioId: string): string {
    return this.service.repartidores().find(
      repartidor => repartidor.usuarioId === usuarioId
    )?.placaVehiculo ?? '—';
  }

  tienePerfilRepartidor(usuarioId: string): boolean {
    return this.service.repartidores().some(
      repartidor => repartidor.usuarioId === usuarioId
    );
  }

  abrirEdicionUsuario(usuario: Usuario): void {
    this.usuarioEdicionForm = {
      nombre: usuario.nombre,
      telefono: usuario.telefono ?? ''
    };
    this.usuarioEditando.set(usuario);
  }

  cerrarEdicionUsuario(): void {
    if (this.guardando()) {
      return;
    }

    this.usuarioEditando.set(null);
    this.usuarioEdicionForm = { nombre: '', telefono: '' };
  }

  async guardarEdicionUsuario(): Promise<void> {
    const usuario = this.usuarioEditando();
    const nombre = this.usuarioEdicionForm.nombre.trim();
    const telefono = this.usuarioEdicionForm.telefono.trim();

    if (!usuario) {
      return;
    }

    if (!nombre) {
      this.service.triggerToast(
        'WARNING',
        'Nombre requerido',
        'Ingrese el nombre del usuario.'
      );
      return;
    }

    if (telefono && !/^\+?[0-9]{6,15}$/.test(telefono)) {
      this.service.triggerToast(
        'WARNING',
        'Teléfono inválido',
        'Use entre 6 y 15 dígitos; puede incluir + al inicio.'
      );
      return;
    }

    this.guardando.set(true);
    try {
      await this.service.actualizarUsuario(usuario.id, {
        nombre,
        telefono: telefono || undefined
      });
      this.usuarioEditando.set(null);
      this.usuarioEdicionForm = { nombre: '', telefono: '' };
    } catch (error) {
      console.error('[AdminDashboard] Error actualizando usuario:', error);
      this.service.triggerToast(
        'ERROR',
        'No se pudo actualizar el usuario',
        this.service.mensajeError(error, 'Verifique los datos e intente nuevamente.')
      );
    } finally {
      this.guardando.set(false);
    }
  }

  async crearPerfilRepartidor(usuario: Usuario): Promise<void> {

    try {
      await this.service.crearPerfilRepartidor(usuario.id);
      this.service.triggerToast(
        'SUCCESS',
        'Perfil de repartidor creado',
        `${usuario.nombre} ya puede acceder a sus entregas.`
      );
    } catch (error) {
      this.service.triggerToast(
        'ERROR',
        'No se pudo crear el perfil',
        this.service.mensajeError(error, 'Verifica la placa e intenta nuevamente.')
      );
    }
  }

  // ============================================================
  // USUARIOS
  // ============================================================

  abrirModalUsuario(): void {

    this.usuarioForm =
      USUARIO_VACIO();

    this.mostrarModalUsuario.set(
      true
    );

  }

  async confirmarDesactivarUsuario(usuario: Usuario): Promise<void> {
    const actual = this.service.currentUser();
    if (actual?.id === usuario.id) {
      this.service.triggerToast(
        'WARNING',
        'Acción no permitida',
        'No puedes desactivar tu propia cuenta activa.'
      );
      return;
    }
    if (!window.confirm(
      `¿Eliminar o desactivar a ${usuario.nombre}?\nCorreo: ${usuario.email}\nRol: ${usuario.rol}`
    )) {
      return;
    }
    try {
      await this.service.desactivarUsuario(usuario.id);
    } catch (error) {
      this.service.triggerToast(
        'ERROR',
        'No se pudo desactivar el usuario',
        this.service.mensajeError(error, 'Intenta nuevamente.')
      );
    }
  }

  async reactivarUsuario(usuario: Usuario): Promise<void> {
    try {
      await this.service.reactivarUsuario(usuario.id);
    } catch (error) {
      this.service.triggerToast(
        'ERROR',
        'No se pudo reactivar el usuario',
        this.service.mensajeError(error, 'Intenta nuevamente.')
      );
    }
  }

  cerrarModalUsuario(): void {

    if (this.guardando()) {
      return;
    }

    this.mostrarModalUsuario.set(
      false
    );

    this.usuarioForm =
      USUARIO_VACIO();

  }

  async guardarUsuario(): Promise<void> {

    const f =
      this.usuarioForm;

    if (!f.nombre.trim()) {

      this.service.triggerToast(
        'WARNING',
        'Nombre requerido',
        'Ingrese el nombre del usuario.'
      );

      return;
    }

    if (!f.email.trim()) {

      this.service.triggerToast(
        'WARNING',
        'Correo requerido',
        'Ingrese el correo electrónico.'
      );

      return;
    }

    if (!f.password.trim()) {

      this.service.triggerToast(
        'WARNING',
        'Contraseña requerida',
        'Ingrese una contraseña.'
      );

      return;
    }

    if (f.password.length < 6) {

      this.service.triggerToast(
        'WARNING',
        'Contraseña inválida',
        'La contraseña debe tener al menos 6 caracteres.'
      );

      return;
    }

    if (!f.rol) {

      this.service.triggerToast(
        'WARNING',
        'Rol requerido',
        'Seleccione el rol del usuario.'
      );

      return;
    }

    this.guardando.set(true);

    try {

      const usuario = await this.service.crearUsuario({

        nombre:
          f.nombre.trim(),

        email:
          f.email.trim(),

        password:
          f.password,

        telefono:
          f.telefono.trim() ||
          undefined,

        rol:
          f.rol

      });

      if (f.rol === 'REPARTIDOR') {
        try {
          await this.service.crearPerfilRepartidor(usuario.id);
        } catch (error) {
          this.service.triggerToast(
            'WARNING',
            'Usuario creado; falta su perfil',
            `La cuenta se creó, pero no se pudo crear el perfil de repartidor: ${this.service.mensajeError(error, 'verifica la placa')}. Usa "Crear perfil repartidor" en la fila del usuario para completarlo.`
          );
        }
      }

      this.mostrarModalUsuario.set(
        false
      );

      this.usuarioForm =
        USUARIO_VACIO();

    } catch (error) {

      console.error(
        '[AdminDashboard] Error creando usuario:',
        error
      );

      this.service.triggerToast(
        'ERROR',
        'No se pudo crear el usuario',
        this.service.mensajeError(
          error,
          'Verifique los datos e intente nuevamente.'
        )
      );

    } finally {

      this.guardando.set(false);

    }

  }

  async cambiarRol(
    usuario: Usuario,
    evento: Rol
  ): Promise<void> {

    const nuevoRol =
      evento;

    if (
      !nuevoRol ||
      nuevoRol === usuario.rol
    ) {

      return;

    }

    try {

      await this.service.cambiarRolUsuario(
        usuario.id,
        nuevoRol
      );

    } catch (error) {

      console.error(
        '[AdminDashboard] Error cambiando rol:',
        error
      );

      this.service.triggerToast(
        'ERROR',
        'No se pudo cambiar el rol',
        this.service.mensajeError(
          error,
          'No se pudo actualizar el rol del usuario.'
        )
      );

      await this.service.reloadUsuarios();

    }

  }

  async restablecerPassword(
    usuario: Usuario
  ): Promise<void> {

    try {

      const link =
        await this.service.generarEnlaceReset(
          usuario.id
        );

      if (navigator.clipboard) {

        await navigator.clipboard.writeText(
          link
        );

        this.service.triggerToast(
          'SUCCESS',
          'Enlace generado',
          'El enlace de restablecimiento fue copiado al portapapeles.'
        );

        return;

      }

      window.prompt(
        'Enlace de restablecimiento:',
        link
      );

    } catch (error) {

      console.error(
        '[AdminDashboard] Error generando enlace:',
        error
      );

      this.service.triggerToast(
        'ERROR',
        'No se pudo generar el enlace',
        this.service.mensajeError(
          error,
          'No se pudo generar el enlace de restablecimiento.'
        )
      );

    }

  }

  // ============================================================
  // PRODUCTOS
  // ============================================================

  stockActualProducto(producto: Producto | null): number {
    if (!producto) return 0;
    return this.service.inventarios().find(
      inventario => inventario.productoId === producto.id
    )?.stockActual ?? producto.stockDisponible ?? 0;
  }

  tieneInventario(producto: Producto | null): boolean {
    return !!producto && this.service.inventarios().some(
      inventario => inventario.productoId === producto.id
    );
  }

  abrirMovimientoInventario(producto: Producto): void {
    this.movimientoForm = { tipo: 'ENTRADA', cantidad: 1, motivo: '', operacionId: crypto.randomUUID() };
    this.productoParaMovimiento.set(producto);
  }

  cerrarMovimientoInventario(): void {
    if (!this.guardandoMovimiento()) this.productoParaMovimiento.set(null);
  }

  async guardarMovimientoInventario(): Promise<void> {
    const producto = this.productoParaMovimiento();
    let inventario = this.service.inventarios().find(
      registro => registro.productoId === producto?.id
    );
    const cantidad = Number(this.movimientoForm.cantidad);
    if (!producto) return;
    if (!Number.isInteger(cantidad) || cantidad <= 0) {
      this.service.triggerToast('WARNING', 'Cantidad inválida', 'Ingrese un número entero mayor que cero.');
      return;
    }
    if (!inventario && this.movimientoForm.tipo === 'SALIDA') {
      this.service.triggerToast(
        'WARNING',
        'Inventario sin stock',
        'No se puede registrar una salida porque este producto todavía no tiene inventario.'
      );
      return;
    }

    this.guardandoMovimiento.set(true);
    try {
      if (!inventario) {
        inventario = await this.service.crearInventario({
          productoId: producto.id,
          stockActual: 0,
          stockMinimo: 0,
          stockMaximo: 0
        });
      }
      await this.service.registrarMovimientoInventario(inventario.id, {
        tipo: this.movimientoForm.tipo,
        cantidad,
        motivo: this.movimientoForm.motivo?.trim() || undefined,
        operacionId: this.movimientoForm.operacionId
      });
      this.productoParaMovimiento.set(null);
      this.service.triggerToast('SUCCESS', 'Inventario actualizado', `Stock de ${producto.nombre} actualizado.`);
    } catch (error) {
      this.service.triggerToast(
        'ERROR',
        'No se pudo actualizar el inventario',
        this.service.mensajeError(error, 'Verifique el stock disponible e intente nuevamente.')
      );
    } finally {
      this.guardandoMovimiento.set(false);
    }
  }

  abrirNuevoProducto(): void {

    this.limpiarImagenProductoSeleccionada();
    this.productoEditando.set(
      null
    );

    this.productoForm =
      PRODUCTO_VACIO();

    this.mostrarModalProducto.set(
      true
    );

  }

  editarProducto(
    producto: Producto
  ): void {

    this.limpiarImagenProductoSeleccionada();
    this.eliminarImagenSeleccionada = false;
    this.productoEditando.set(
      producto
    );

    this.productoForm = {

      nombre:
        producto.nombre,

      descripcion:
        producto.descripcion ?? '',

      categoria:
        producto.categoria,

      precioUnitario:
        producto.precioUnitario,

      unidadMedida:
        producto.unidadMedida,

      pesoUnitarioKg: producto.pesoUnitarioKg ?? null,

      imagenUrl:
        producto.imagenUrl ?? '',

      stockInicial: 0

    };

    this.mostrarModalProducto.set(
      true
    );

  }

  cerrarModalProducto(): void {

    if (this.guardando()) {
      return;
    }

    this.limpiarImagenProductoSeleccionada();
    this.eliminarImagenSeleccionada = false;
    this.mostrarModalProducto.set(
      false
    );

    this.productoEditando.set(
      null
    );

    this.productoForm =
      PRODUCTO_VACIO();

  }

  seleccionarImagenProducto(event: Event): void {
    const input = event.target as HTMLInputElement;
    const archivo = input.files?.[0] ?? null;
    if (!archivo) {
      return;
    }

    const tiposPermitidos = ['image/jpeg', 'image/png', 'image/webp'];
    if (!tiposPermitidos.includes(archivo.type)) {
      this.service.triggerToast(
        'WARNING',
        'Formato no permitido',
        'Selecciona una imagen JPG, PNG o WEBP.'
      );
      input.value = '';
      return;
    }

    if (archivo.size === 0 || archivo.size > 5 * 1024 * 1024) {
      this.service.triggerToast(
        'WARNING',
        'Tamaño de imagen inválido',
        'La imagen debe tener contenido y no superar 5 MB.'
      );
      input.value = '';
      return;
    }

    this.limpiarVistaPreviaImagen();
    this.productoImagenSeleccionada = archivo;
    this.productoImagenPreview.set(URL.createObjectURL(archivo));
    this.eliminarImagenSeleccionada = false;
  }

  marcarQuitarImagenProducto(): void {
    this.limpiarImagenProductoSeleccionada();
    this.eliminarImagenSeleccionada = true;
  }

  private limpiarImagenProductoSeleccionada(): void {
    this.productoImagenSeleccionada = null;
    this.limpiarVistaPreviaImagen();
  }

  private limpiarVistaPreviaImagen(): void {
    const preview = this.productoImagenPreview();
    if (preview) {
      URL.revokeObjectURL(preview);
      this.productoImagenPreview.set(null);
    }
  }

  async guardarProducto(): Promise<void> {

    const f =
      this.productoForm;

    if (!f.nombre.trim()) {

      this.service.triggerToast(
        'WARNING',
        'Nombre requerido',
        'Ingrese el nombre del producto.'
      );

      return;
    }

    if (!f.categoria.trim()) {

      this.service.triggerToast(
        'WARNING',
        'Categoría requerida',
        'Ingrese la categoría del producto.'
      );

      return;
    }

    if (!f.unidadMedida.trim()) {

      this.service.triggerToast(
        'WARNING',
        'Unidad requerida',
        'Ingrese la unidad de medida.'
      );

      return;
    }

    const precio =
      Number(
        f.precioUnitario
      );

    if (
      !Number.isFinite(precio) ||
      precio < 0
    ) {

      this.service.triggerToast(
        'WARNING',
        'Precio inválido',
        'Ingrese un precio válido.'
      );

      return;
    }

    const stockInicial = Number(f.stockInicial);
    if (
      !this.productoEditando() &&
      (!Number.isInteger(stockInicial) || stockInicial < 0)
    ) {
      this.service.triggerToast(
        'WARNING',
        'Stock inicial inválido',
        'Ingrese una cantidad entera igual o mayor que cero.'
      );
      return;
    }

    const request: ProductoRequest = {

      nombre:
        f.nombre.trim(),

      descripcion:
        f.descripcion.trim() ||
        undefined,

      categoria:
        f.categoria.trim(),

      precioUnitario:
        precio,

      unidadMedida:
        f.unidadMedida.trim(),

      pesoUnitarioKg: f.pesoUnitarioKg && f.pesoUnitarioKg > 0 ? Number(f.pesoUnitarioKg) : undefined,

      imagenUrl:
        (!this.eliminarImagenSeleccionada
          ? f.imagenUrl.trim()
          : '') ||
        undefined,

      ...(!this.productoEditando() ? { stockInicial } : {})

    };

    this.guardando.set(true);

    try {

      const actual =
        this.productoEditando();

      if (actual) {

        await this.service.actualizarProducto(
          actual.id,
          request
        );

      } else {

        const creado = await this.service.crearProducto(
          request
        );
        this.productoEditando.set(creado);
      }

      const producto = this.productoEditando();
      if (producto && this.productoImagenSeleccionada) {
        await this.service.subirImagenProducto(
          producto.id,
          this.productoImagenSeleccionada
        );
      } else if (producto && this.eliminarImagenSeleccionada) {
        await this.service.eliminarImagenProducto(producto.id);
      }

      this.limpiarImagenProductoSeleccionada();
      this.eliminarImagenSeleccionada = false;
      this.mostrarModalProducto.set(
        false
      );

      this.productoEditando.set(
        null
      );

      this.productoForm =
        PRODUCTO_VACIO();

    } catch (error) {

      console.error(
        '[AdminDashboard] Error guardando producto:',
        error
      );

      this.service.triggerToast(
        'ERROR',
        'No se pudo guardar el producto',
        this.service.mensajeError(
          error,
          'Verifique los datos e intente nuevamente.'
        )
      );

    } finally {

      this.guardando.set(false);

    }

  }

  async desactivarProducto(
    producto: Producto
  ): Promise<void> {

    const confirmado =
      window.confirm(
        `¿Deseas desactivar el producto "${producto.nombre}"?`
      );

    if (!confirmado) {
      return;
    }

    try {

      await this.service.desactivarProducto(
        producto.id
      );

    } catch (error) {

      console.error(
        '[AdminDashboard] Error desactivando producto:',
        error
      );

      this.service.triggerToast(
        'ERROR',
        'No se pudo desactivar',
        this.service.mensajeError(
          error,
          'No se pudo desactivar el producto.'
        )
      );

    }

  }

  async reactivarProducto(
    producto: Producto
  ): Promise<void> {

    try {

      await this.service.reactivarProducto(
        producto.id
      );

    } catch (error) {

      console.error(
        '[AdminDashboard] Error reactivando producto:',
        error
      );

      this.service.triggerToast(
        'ERROR',
        'No se pudo reactivar',
        this.service.mensajeError(
          error,
          'No se pudo reactivar el producto.'
        )
      );

    }

  }

}
