import {
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  ElementRef,
  afterNextRender,
  effect,
  inject,
  input,
  output,
  signal,
  viewChild
} from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';

import type * as Leaflet from 'leaflet';
import { ComparacionRepartidoresResponse, RutaResponse } from '../../../core/models/rutas.models';
import { RutasService } from '../../../core/services/rutas.service';
import { ReservacionPedidoComponent } from '../reservacion-pedido.component';

import {
  Cliente,
  Pedido,
  Repartidor,
  Usuario,
  Ubicacion
} from '../../../core/models/olitrack.models';
import { CentroMapa } from './ayacucho-map.models';

const DEFAULT_CENTER: Leaflet.LatLngTuple = [-13.181655, -74.210656];

/**
 * Evita inyección de HTML en los popups de Leaflet.
 */
const esc = (value: unknown): string =>
  String(value ?? '').replace(
    /[&<>"']/g,
    ch =>
      ({
        '&': '&amp;',
        '<': '&lt;',
        '>': '&gt;',
        '"': '&quot;',
        "'": '&#39;'
      })[ch]!
  );

interface RutaPedidoEnSeguimiento {
  pedidoId: string;
  entregaParcial: boolean;
  ruta: RutaResponse | null;
  origenSolicitado?: { latitud: number; longitud: number };
  destinoSolicitado?: { latitud: number; longitud: number };
  origenDeseado?: { latitud: number; longitud: number };
  destinoDeseado?: { latitud: number; longitud: number };
  solicitadoEn: number;
  gpsDeseadoEn?: number;
  gpsSolicitadoEn?: number;
  enCurso: boolean;
  solicitudId: number;
  generacion: number;
  pendiente: boolean;
  error?: string;
}

@Component({
  selector: 'app-ayacucho-map',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [DecimalPipe, FormsModule, ReservacionPedidoComponent],
  templateUrl: './ayacucho-map.component.html'
})
export class AyacuchoMapComponent {

  private readonly destroyRef = inject(DestroyRef);
  private readonly rutasService = inject(RutasService);

  // ===========================================================
  // INPUTS / OUTPUTS
  // ===========================================================

  readonly repartidores = input<Repartidor[]>([]);

  readonly clientes = input<Cliente[]>([]);

  readonly usuarios = input<Usuario[]>([]);

  readonly pedidos = input<Pedido[]>([]);

  readonly companyConfig = input.required<CentroMapa>();

  readonly selectedClienteId = input<string>();

  readonly selectedRepartidorId = input<string>();

  readonly canAsignarPedido = input(false);

  readonly routingEnabled = input(false);

  readonly height = input('520px');

  readonly showClientes = input(true);

  readonly showRepartidores = input(true);

  readonly showAlmacen = input(true);

  readonly mostrarControlPosicion = input(false);
  readonly centrarMiPosicion = output<void>();

  readonly showLegend = input(true);

  readonly privateClientMode = input(false);

  readonly ownBusinessLocation = input<{ latitud: number; longitud: number } | null>(null);

  readonly pedidosActivosPrivados = computed(() => this.pedidos().filter(p =>
    ['CONFIRMADO', 'EN_PREPARACION', 'EN_CAMINO', 'ENTREGA_FALLIDA'].includes(p.estado) &&
    (!!p.repartidorId || (p.entregasParciales ?? []).some(e => !['ENTREGADA', 'CANCELADA', 'RESUELTA', 'FALLIDA'].includes(e.estado)))));

  readonly esperandoAsignacion = computed(() => {
    const active = this.pedidos().filter(p => ['PENDIENTE', 'CONFIRMADO', 'EN_PREPARACION', 'EN_CAMINO', 'ENTREGA_FALLIDA'].includes(p.estado));
    return this.privateClientMode() && active.length > 0 && active.every(p => !p.repartidorId
      && !(p.entregasParciales ?? []).some(e => !['ENTREGADA', 'CANCELADA', 'RESUELTA', 'FALLIDA'].includes(e.estado)));
  });

  readonly esperandoGps = computed(() => this.privateClientMode() && this.pedidosActivosPrivados().some(p =>
    p.modalidadReparto === 'MULTIPLE'
      ? (p.entregasParciales ?? []).some(e => !['ENTREGADA', 'CANCELADA', 'RESUELTA', 'FALLIDA'].includes(e.estado) && !e.ubicacionRepartidor)
      : !this.repartidores().some(r => r.id === p.repartidorId && !!r.ubicacionActual)));

  readonly selectCliente = output<Cliente>();

  readonly selectRepartidor = output<Repartidor>();

  readonly asignarPedido = output<Cliente>();

  readonly busquedaCliente = signal('');

  readonly clientesFiltrados = computed(() => {
    const termino = this.normalizar(this.busquedaCliente());
    if (!termino) return this.clientes();
    return this.clientes().filter(cliente =>
      this.normalizar(cliente.nombreNegocio).includes(termino)
      || this.normalizar(this.nombreCliente(cliente)).includes(termino)
      || this.normalizar(this.telefonoCliente(cliente)).includes(termino)
      || this.normalizar(cliente.direccion).includes(termino)
      || this.normalizar(cliente.referencia).includes(termino)
      || this.normalizar(cliente.id).includes(termino)
    );
  });

  readonly clienteSeleccionadoDelMapa = computed(() =>
    this.clientes().find(cliente => cliente.id === this.selectedClienteId())
      ?? this.clientes().find(cliente => cliente.id === this.clienteRutaId())
      ?? null
  );

  nombreCliente(cliente: Cliente): string {
    return this.usuarios().find(usuario => usuario.id === cliente.usuarioId)?.nombre ?? cliente.nombreNegocio ?? 'Cliente';
  }

  telefonoCliente(cliente: Cliente): string {
    return this.usuarios().find(usuario => usuario.id === cliente.usuarioId)?.telefono ?? '';
  }

  readonly rutaActual = signal<RutaResponse | null>(null);

  readonly comparacionRepartidores = signal<ComparacionRepartidoresResponse | null>(null);

  readonly cargandoRuta = signal(false);

  readonly errorRuta = signal<string | null>(null);

  readonly errorRutasActivas = signal<string | null>(null);

  readonly cargandoRutasActivas = signal(false);

  readonly clienteRutaId = signal<string | undefined>(undefined);

  readonly repartidorRutaId = signal<string | undefined>(undefined);

  readonly repartidoresConUbicacion = computed(() => this.repartidores()
    .filter(repartidor => repartidor.ubicacionActual &&
      this.isValidCoordinate(
        repartidor.ubicacionActual.latitud,
        repartidor.ubicacionActual.longitud
      )));

  // ===========================================================
  // ESTADO INTERNO
  // ===========================================================

  private readonly mapContainer =
    viewChild.required<ElementRef<HTMLDivElement>>('mapContainer');

  private leaflet?: typeof import('leaflet');

  private map?: Leaflet.Map;

  private markersLayer?: Leaflet.LayerGroup;

  private activeRoutesLayer?: Leaflet.LayerGroup;

  private selectedRouteLayer?: Leaflet.LayerGroup;

  private readonly rutasPedidos = new Map<string, RutaPedidoEnSeguimiento>();

  private readonly maxSolicitudesRutaActiva = 3;

  private solicitudesRutaActiva = 0;

  private routeQueueTimer?: ReturnType<typeof setTimeout>;

  private generacionSolicitudManual = 0;

  private generacionSolicitudComparacion = 0;

  private lastRoutedPosition?: { latitud: number; longitud: number };

  private lastRouteRequestAt = 0;

  private routeRepartidorId = signal<string | null>(null);

  private synchronizedClienteId?: string;

  private synchronizedRepartidorId?: string;

  private readonly mapReady = signal(false);

  // ===========================================================
  // CONSTRUCTOR
  // ===========================================================

  constructor() {

    /*
     * Leaflet necesita acceder al DOM y a window.
     * Por eso el mapa se inicializa después de renderizar
     * el componente en el navegador.
     */
    afterNextRender(() => void this.initMap());

    /*
     * Cada vez que cambien los signals utilizados por
     * renderMarkers(), se vuelven a dibujar los marcadores.
     */
    effect(() => {

      if (this.mapReady()) {
        this.renderMarkers();
      }

    });

    // Al llegar la configuración remota, actualiza el centro sin hacerlo
    // en cada actualización de ubicación de clientes o repartidores.
    effect(() => {
      if (!this.mapReady()) return;
      const cfg = this.companyConfig();
      const lat = cfg?.latitudCentral;
      const lng = cfg?.longitudCentral;
      if (this.isValidCoordinate(lat, lng)) {
        this.map?.setView([lat!, lng!], this.map?.getZoom() ?? 14, {
          animate: false
        });
      }
    });

    effect(() => {
      const selectedId = this.selectedClienteId();
      if (selectedId !== this.synchronizedClienteId) {
        this.synchronizedClienteId = selectedId;
        this.clienteRutaId.set(selectedId);
      }
    });

    effect(() => {
      const selectedId = this.selectedRepartidorId();
      if (selectedId !== this.synchronizedRepartidorId) {
        this.synchronizedRepartidorId = selectedId;
        this.repartidorRutaId.set(selectedId);
      }
    });

    effect(() => {
      const route = this.rutaActual();
      const driverId = this.routeRepartidorId();
      const drivers = this.repartidores();
      if (
        !route ||
        !driverId ||
        !this.routingEnabled() ||
        !this.mapReady() ||
        this.cargandoRuta()
      ) {
        return;
      }

      const position = drivers.find(item => item.id === driverId)?.ubicacionActual;
      const previous = this.lastRoutedPosition;
      if (!position || !previous || !this.isValidCoordinate(position.latitud, position.longitud)) {
        return;
      }

      if (
        this.distanceMeters(previous.latitud, previous.longitud, position.latitud, position.longitud) >= 50 &&
        Date.now() - this.lastRouteRequestAt >= 30_000
      ) {
        void this.calcularRuta();
      }
    });

    /*
     * Limpieza al destruir el componente.
     */
    this.destroyRef.onDestroy(() => {

      if (this.routeQueueTimer) clearTimeout(this.routeQueueTimer);
      this.generacionSolicitudManual++;
      for (const route of this.rutasPedidos.values()) {
        route.generacion++;
      }
      this.map?.remove();

      this.map = undefined;

    });
  }

  // ===========================================================
  // INICIALIZACIÓN DEL MAPA
  // ===========================================================


private async initMap(): Promise<void> {
  try {
    const leafletModule = await import('leaflet');

    const L = (
      (leafletModule as any).default ?? leafletModule
    ) as typeof import('leaflet');

    if (typeof L.map !== 'function') {
      console.error(
        '[OLITRACK] Leaflet no se inicializó correctamente.',
        leafletModule
      );
      return;
    }

    this.leaflet = L;

    const cfg = this.companyConfig();

    const center: Leaflet.LatLngTuple = [
      cfg?.latitudCentral ?? DEFAULT_CENTER[0],
      cfg?.longitudCentral ?? DEFAULT_CENTER[1]
    ];

    const el = this.mapContainer().nativeElement;

    this.map = L.map(el, {
      center,
      zoom: 14,
      zoomControl: true
    });

    if (this.mostrarControlPosicion()) {
      const control = new L.Control({ position: 'topleft' });
      control.onAdd = () => {
        const contenedor = L.DomUtil.create('div', 'leaflet-bar');
        L.DomEvent.disableClickPropagation(contenedor);
        L.DomEvent.disableScrollPropagation(contenedor);
        const boton = L.DomUtil.create('button', 'bg-white px-2 py-1.5 text-xs font-bold text-slate-800 hover:bg-slate-100', contenedor);
        boton.type = 'button';
        boton.textContent = 'Centrar mi posición';
        L.DomEvent.on(boton, 'click', () => this.centrarMiPosicion.emit());
        return contenedor;
      };
      control.addTo(this.map);
    }

    L.tileLayer(
      'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
      {
        attribution:
          '&copy; OpenStreetMap contributors • Ayacucho, Perú',
        maxZoom: 19
      }
    ).addTo(this.map);

    this.markersLayer = L.layerGroup().addTo(this.map);
    this.activeRoutesLayer = L.layerGroup().addTo(this.map);
    this.selectedRouteLayer = L.layerGroup().addTo(this.map);

    const observer = new ResizeObserver(() => {
      this.map?.invalidateSize();
    });

    observer.observe(el);

    this.destroyRef.onDestroy(() => {
      observer.disconnect();
    });

    this.mapReady.set(true);

    // Fuerza una actualización del tamaño después de inicializar.
    requestAnimationFrame(() => {
      this.map?.invalidateSize();
    });


  } catch (error) {
    console.error(
      '[OLITRACK] Error al inicializar el mapa:',
      error
    );
  }
}


  // ===========================================================
  // MARCADORES
  // ===========================================================

  private divIcon(
    etiqueta: string,
    size: number,
    classes: string
  ): Leaflet.DivIcon {

    const L = this.leaflet;
    if (!L) throw new Error('Leaflet aún no está inicializado.');

    return L.divIcon({
      className: 'custom-leaflet-icon',

      html: `
        <div
          class="flex items-center justify-center
                 w-full h-full
                 border-2 border-white
                 rounded-full text-white ${classes}"
        >
          <span class="text-xs font-black tracking-wide">${esc(etiqueta)}</span>
        </div>
      `,

      iconSize: [size, size],

      iconAnchor: [size / 2, size]
    });
  }

  // ===========================================================
  // MARCADORES
  // ===========================================================

  private renderMarkers(): void {

    const layer = this.markersLayer;
    const L = this.leaflet;

    if (!layer || !this.map || !L) {
      return;
    }

    layer.clearLayers();

    // =========================================================
    // PLANTA CENTRAL
    // =========================================================

    const cfg = this.companyConfig();

    if (
      this.showAlmacen() &&
      this.isValidCoordinate(cfg?.latitudCentral, cfg?.longitudCentral)
    ) {

      L.marker(
        [
          cfg!.latitudCentral!,
          cfg!.longitudCentral!
        ],
        {
          icon: this.divIcon(
            'P',
            40,
            'bg-blue-600 shadow-xl'
          )
        }
      )
        .addTo(layer)
        .bindPopup(`
          <div class="p-1 text-xs">

            <p class="font-bold text-blue-700">
              ${esc(this.privateClientMode() ? 'Planta Central' : cfg.nombre)}
            </p>

            <p class="text-slate-600">
              ${esc(cfg.direccionCentral)}
            </p>

          </div>
        `);
    }

    // =========================================================
    // REPARTIDORES
    // =========================================================

    if (this.showRepartidores()) {

      const selectedId = this.selectedRepartidorId();

      const idsPermitidos = this.privateClientMode()
        ? new Set(this.pedidos().filter(p => !!p.repartidorId && ['CONFIRMADO', 'EN_PREPARACION', 'EN_CAMINO', 'ENTREGA_FALLIDA'].includes(p.estado)).map(p => p.repartidorId!))
        : null;
      for (const rep of this.repartidores().filter(item => !idsPermitidos || idsPermitidos.has(item.id))) {

        const pos = rep.ubicacionActual;

        if (!pos || !this.isValidCoordinate(pos.latitud, pos.longitud)) {
          continue;
        }

        const isSelected =
          rep.id === selectedId;

        const isEnRuta =
          rep.estado === 'EN_RUTA';
        const vehiculoBloqueado = ['PENDIENTE_REVISION', 'MANTENIMIENTO', 'INACTIVO'].includes(rep.estadoVehiculo ?? '');

        const classes = [
          vehiculoBloqueado
            ? 'bg-red-600'
            : isEnRuta
            ? 'bg-amber-500'
            : 'bg-emerald-600',

          'shadow-lg',

          isSelected
            ? 'ring-4 ring-blue-500 scale-125'
            : ''
        ].join(' ');

        L.marker(
          [
            pos.latitud,
            pos.longitud
          ],
          {
            icon: this.divIcon(
              'R',
              36,
              classes
            )
          }
        )
          .addTo(layer)

          .bindPopup(`
            <div class="p-1.5 text-xs min-w-[160px]">

              <div
                class="flex items-center justify-between
                       border-b pb-1 mb-1"
              >

                <span class="font-bold">
                ${this.privateClientMode() ? 'Mi repartidor' : `Vehículo: ${esc(rep.placaVehiculo ?? 'Sin vehículo')}`}
                </span>

                <span
                  class="px-1.5 py-0.5
                         rounded text-[10px]
                         font-bold
                         ${
                           vehiculoBloqueado
                             ? 'bg-red-100 text-red-800'
                             : isEnRuta
                             ? 'bg-amber-100 text-amber-800'
                             : 'bg-emerald-100 text-emerald-800'
                         }"
                >
                  ${esc(rep.estado)}
                </span>

                ${vehiculoBloqueado ? `<span class="mt-1 block rounded bg-red-50 px-1.5 py-0.5 text-[10px] font-bold text-red-700">Vehículo ${esc(rep.estadoVehiculo)}</span>` : ''}

              </div>

            </div>
          `)

          .on(
            'click',
            () => this.seleccionarRepartidor(rep)
          );
      }
    }

    // =========================================================
    // CLIENTES
    // =========================================================

    if (this.privateClientMode()) {
      const location = this.ownBusinessLocation();
      if (location && this.isValidCoordinate(location.latitud, location.longitud)) {
        L.marker([location.latitud, location.longitud], { icon: this.divIcon('N', 34, 'bg-violet-600 shadow-lg') })
          .addTo(layer).bindPopup('<strong>Mi negocio / dirección de entrega</strong>');
      }
    } else if (this.showClientes()) {

      const selectedId =
        this.selectedClienteId();

      for (const cli of this.clientes()) {

        if (!cli.ubicacion || !this.isValidCoordinate(
          cli.ubicacion.latitud,
          cli.ubicacion.longitud
        )) {
          continue;
        }

        const isSelected =
          cli.id === selectedId;

        const recencia = this.recenciaPedido(cli.ultimoPedidoEn);
        const classes = [
          recencia.color,
          'shadow-md',

          isSelected
            ? 'ring-4 ring-blue-400 scale-125'
            : ''
        ].join(' ');

        L.marker(
          [
            cli.ubicacion.latitud,
            cli.ubicacion.longitud
          ],
          {
            icon: this.divIcon(
              'C',
              32,
              classes
            )
          }
        )
          .addTo(layer)

          .bindPopup(`
            <div class="p-1.5 text-xs min-w-[180px]">

              <span class="font-bold">
                ${esc(cli.nombreNegocio)}
              </span>

              <p class="text-slate-600 text-[11px] mt-0.5">
                ${esc(cli.direccion)}
              </p>

              <p class="text-[11px] font-semibold mt-1 ${recencia.textColor}">
                ${esc(recencia.label)}
              </p>

            </div>
          `)

          .on(
            'click',
            () => this.seleccionarCliente(cli)
          );
      }
    }

    this.renderRutas();
  }

  private recenciaPedido(fecha?: string | null): {
    color: string;
    textColor: string;
    label: string;
  } {
    if (!fecha || !Number.isFinite(new Date(fecha).getTime())) {
      return {
        color: 'bg-slate-500',
        textColor: 'text-slate-600',
        label: 'Sin pedidos registrados'
      };
    }

    const dias = Math.max(
      0,
      Math.floor((Date.now() - new Date(fecha).getTime()) / 86_400_000)
    );
    if (dias <= 3) {
      return {
        color: 'bg-emerald-600',
        textColor: 'text-emerald-700',
        label: dias === 0 ? 'Pedido hoy' : `Último pedido hace ${dias} día(s)`
      };
    }
    if (dias <= 6) {
      return {
        color: 'bg-orange-500',
        textColor: 'text-orange-700',
        label: `Último pedido hace ${dias} días`
      };
    }
    return {
      color: 'bg-red-600',
      textColor: 'text-red-700',
      label: `Último pedido hace ${dias} días`
    };
  }

  tienePedidosAsignados(): boolean {
    return this.pedidos().some(pedido => !!pedido.repartidorId);
  }

  private renderRutas(): void {
    const pedidosPermitidos = this.privateClientMode()
      ? this.pedidos().filter(p => ['CONFIRMADO', 'EN_PREPARACION', 'EN_CAMINO', 'ENTREGA_FALLIDA'].includes(p.estado))
      : this.pedidos();
    const entregasParciales = pedidosPermitidos.flatMap(pedido =>
      pedido.modalidadReparto === 'MULTIPLE'
        ? (pedido.entregasParciales ?? [])
          .filter(entrega => ['ASIGNADA', 'PREPARADA', 'EN_CAMINO'].includes(entrega.estado))
          .map(entrega => ({ pedido, entrega }))
        : []
    );
    const pedidosIndividuales = pedidosPermitidos.filter(pedido =>
      pedido.modalidadReparto !== 'MULTIPLE' && !!pedido.repartidorId &&
      ['PENDIENTE', 'CONFIRMADO', 'EN_PREPARACION', 'EN_CAMINO'].includes(pedido.estado)
    );
    const tasks: Array<{ pedido: typeof pedidosIndividuales[number]; key: string; partialId?: string; origin?: Ubicacion }> = [];
    for (const { pedido, entrega } of entregasParciales) {
      tasks.push({ pedido, key: `entrega:${entrega.id}`, partialId: entrega.id, origin: entrega.ubicacionRepartidor });
    }
    const todosLosPedidosActivos = pedidosIndividuales;
    const gruposPorRepartidor = new Map<string, typeof todosLosPedidosActivos>();
    for (const pedido of todosLosPedidosActivos) {
      const grupo = gruposPorRepartidor.get(pedido.repartidorId!) ?? [];
      grupo.push(pedido);
      gruposPorRepartidor.set(pedido.repartidorId!, grupo);
    }
    const pedidosActivos = [...gruposPorRepartidor.values()].map(grupo => {
      const ordenados = [...grupo].sort((a, b) =>
        (a.ordenEntrega ?? Number.MAX_SAFE_INTEGER) -
          (b.ordenEntrega ?? Number.MAX_SAFE_INTEGER) ||
        new Date(a.creadoEn).getTime() - new Date(b.creadoEn).getTime()
      );
      return ordenados.find(pedido => pedido.estado === 'EN_CAMINO') ?? ordenados[0];
    });
    tasks.push(...pedidosActivos.map(pedido => ({ pedido, key: pedido.id })));
    const idsActivos = new Set(tasks.map(task => task.key));

    for (const [routeKey, state] of this.rutasPedidos) {
      if (!idsActivos.has(routeKey)) {
        state.generacion++;
        this.rutasPedidos.delete(routeKey);
      }
    }

    for (const task of tasks) {
      const { pedido, key } = task;
      const repartidor = task.partialId ? null : this.repartidores().find(item => item.id === pedido.repartidorId);
      const origen = task.origin ?? repartidor?.ubicacionActual;
      const destino = pedido.ubicacionEntrega;
      let state = this.rutasPedidos.get(key);

      if (!state) {
        state = {
          pedidoId: task.partialId ?? pedido.id,
          entregaParcial: !!task.partialId,
          ruta: null,
          solicitadoEn: 0,
          enCurso: false,
          solicitudId: 0,
          generacion: 0,
          pendiente: false
        };
        this.rutasPedidos.set(key, state);
      }

      if (
        !origen || !destino ||
        !this.isValidCoordinate(origen.latitud, origen.longitud) ||
        !this.isValidCoordinate(destino.latitud, destino.longitud)
      ) {
        state.generacion++;
        state.ruta = null;
        state.pendiente = false;
        state.error = !origen
          ? 'Ruta no disponible: falta una ubicación GPS reciente del repartidor.'
          : !destino
            ? 'Ruta no disponible: el pedido no tiene ubicación de entrega.'
            : 'Ruta vial no disponible: las coordenadas GPS no son válidas.';
        continue;
      }

      const currentOrigin = { latitud: origen.latitud, longitud: origen.longitud };
      const currentDestination = { latitud: destino.latitud, longitud: destino.longitud };
      const originChanged = !state.origenSolicitado ||
        this.distanceMeters(
          state.origenSolicitado.latitud,
          state.origenSolicitado.longitud,
          currentOrigin.latitud,
          currentOrigin.longitud
        ) >= 50;
      const destinationChanged = !state.destinoSolicitado ||
        this.distanceMeters(
          state.destinoSolicitado.latitud,
          state.destinoSolicitado.longitud,
          currentDestination.latitud,
          currentDestination.longitud
        ) >= 5;

      const gpsEn = origen.actualizadoEn ? new Date(origen.actualizadoEn).getTime() : 0;
      const gpsRecuperado = state.solicitadoEn - (state.gpsSolicitadoEn ?? 0) > 10 * 60_000
        && gpsEn >= state.solicitadoEn;

      if (originChanged || destinationChanged || gpsRecuperado) {
        state.origenDeseado = currentOrigin;
        state.destinoDeseado = currentDestination;
        state.gpsDeseadoEn = gpsEn;
        state.pendiente = true;
        if (destinationChanged) state.ruta = null;
        state.error = undefined;
        if (state.enCurso) state.generacion++;
      }
    }

    this.dibujarRutasActivas();
    this.procesarColaRutas();
  }

  private procesarColaRutas(): void {
    let siguienteDisponibleEn: number | null = null;
    for (const state of this.rutasPedidos.values()) {
      if (this.solicitudesRutaActiva >= this.maxSolicitudesRutaActiva) break;
      if (!state.pendiente || state.enCurso) continue;

      const disponibleEn = state.solicitadoEn && state.ruta
        ? state.solicitadoEn + 30_000
        : Date.now();
      if (disponibleEn > Date.now()) {
        siguienteDisponibleEn = siguienteDisponibleEn === null
          ? disponibleEn
          : Math.min(siguienteDisponibleEn, disponibleEn);
        continue;
      }

      state.pendiente = false;
      state.enCurso = true;
      state.solicitadoEn = Date.now();
      state.origenSolicitado = state.origenDeseado;
      state.gpsSolicitadoEn = state.gpsDeseadoEn;
      state.destinoSolicitado = state.destinoDeseado;
      const solicitudId = ++state.generacion;
      state.solicitudId = solicitudId;
      this.solicitudesRutaActiva++;

      const solicitudRuta = state.entregaParcial
        ? this.rutasService.calcularEntregaParcial(state.pedidoId)
        : this.rutasService.calcularPedido(state.pedidoId);
      void solicitudRuta
        .then(route => {
          if (
            state.generacion !== solicitudId ||
            ![...this.rutasPedidos.values()].includes(state)
          ) {
            return;
          }
          if (route.estado !== 'OK' || route.geometria.length < 2) {
            state.error = 'Ruta vial no disponible.';
            return;
          }
          state.ruta = route;
          state.error = undefined;
        })
        .catch(error => {
          if (
            state.generacion !== solicitudId ||
            ![...this.rutasPedidos.values()].includes(state)
          ) {
            return;
          }
          state.error = this.mensajeError(error);
        })
        .finally(() => {
          this.solicitudesRutaActiva = Math.max(0, this.solicitudesRutaActiva - 1);
          if (state.solicitudId === solicitudId) state.enCurso = false;
          this.dibujarRutasActivas();
          this.procesarColaRutas();
        });
    }

    if (siguienteDisponibleEn !== null && !this.routeQueueTimer) {
      this.routeQueueTimer = setTimeout(() => {
        this.routeQueueTimer = undefined;
        this.procesarColaRutas();
      }, Math.max(0, siguienteDisponibleEn - Date.now()));
    }
  }

  private dibujarRutasActivas(): void {
    const layer = this.activeRoutesLayer;
    const L = this.leaflet;
    if (!layer || !L || !this.map) return;

    layer.clearLayers();
    let firstError: string | null = null;
    let loading = false;

    for (const state of this.rutasPedidos.values()) {
      loading ||= state.enCurso || state.pendiente;
      firstError ??= state.error ?? null;
      if (!state.ruta || state.ruta.geometria.length < 2) continue;

      const points: Leaflet.LatLngTuple[] = state.ruta.geometria.map(point => [
        point.latitud,
        point.longitud
      ]);
      L.polyline(points, {
        color: '#2563eb',
        weight: 4,
        opacity: 0.85
      })
        .addTo(layer)
        .bindPopup(
          `Pedido asignado · ` +
          `${state.ruta.distanciaKm.toFixed(2)} km · ` +
          `${Math.round(state.ruta.duracionMinutos)} min`
        );
    }

    this.errorRutasActivas.set(firstError);
    this.cargandoRutasActivas.set(loading);
  }

  private distanceMeters(
    latitude1: number,
    longitude1: number,
    latitude2: number,
    longitude2: number
  ): number {
    const radians = (degrees: number) => degrees * Math.PI / 180;
    const deltaLatitude = radians(latitude2 - latitude1);
    const deltaLongitude = radians(longitude2 - longitude1);
    const a = Math.sin(deltaLatitude / 2) ** 2 +
      Math.cos(radians(latitude1)) * Math.cos(radians(latitude2)) *
      Math.sin(deltaLongitude / 2) ** 2;
    return 6_371_000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }

  refrescarRutasActivas(): void {
    for (const state of this.rutasPedidos.values()) {
      state.origenSolicitado = undefined;
      state.destinoSolicitado = undefined;
      state.ruta = null;
      state.error = undefined;
      state.pendiente = true;
      if (state.enCurso) state.generacion++;
    }
    this.dibujarRutasActivas();
    this.procesarColaRutas();
  }

  private drawSelectedRoute(route: RutaResponse | null): void {
    const layer = this.selectedRouteLayer;
    const L = this.leaflet;
    if (!layer || !L || !this.map) return;

    layer.clearLayers();
    if (!route || route.geometria.length < 2) return;

    const points: Leaflet.LatLngTuple[] = route.geometria.map(point => [
      point.latitud,
      point.longitud
    ]);
    const line = L.polyline(points, {
      color: '#7c3aed',
      weight: 6,
      opacity: 0.9
    }).addTo(layer);
    line.bindPopup(
      `Ruta por calles: ${route.distanciaKm.toFixed(2)} km · ` +
      `${Math.round(route.duracionMinutos)} min`
    );
    this.map.fitBounds(line.getBounds(), {
      padding: [24, 24],
      maxZoom: 16
    });
  }

  private isValidCoordinate(
    latitud: number | null | undefined,
    longitud: number | null | undefined
  ): boolean {
    return Number.isFinite(latitud) &&
      Number.isFinite(longitud) &&
      latitud! >= -90 && latitud! <= 90 &&
      longitud! >= -180 && longitud! <= 180;
  }

  private seleccionarCliente(cliente: Cliente): void {
    this.clienteRutaId.set(cliente.id);
    this.limpiarRuta();
    this.centrarCliente(cliente);
    this.selectCliente.emit(cliente);
  }

  pedidosDelCliente(cliente: Cliente): number {
    return this.pedidos().filter(pedido => pedido.clienteId === cliente.id
      && ['PENDIENTE', 'CONFIRMADO', 'EN_PREPARACION'].includes(pedido.estado)).length;
  }

  private centrarCliente(cliente: Cliente): void {
    if (!cliente.ubicacion || !this.isValidCoordinate(cliente.ubicacion.latitud, cliente.ubicacion.longitud)) return;
    this.map?.setView([cliente.ubicacion.latitud, cliente.ubicacion.longitud], 16, { animate: true });
  }

  seleccionarClienteBuscado(cliente: Cliente): void {
    this.busquedaCliente.set('');
    this.seleccionarCliente(cliente);
    this.centrarCliente(cliente);
  }

  asignarPedidoCliente(cliente: Cliente): void {
    this.asignarPedido.emit(cliente);
  }

  private normalizar(value: unknown): string {
    return String(value ?? '')
      .normalize('NFD')
      .replace(/[\u0300-\u036f]/g, '')
      .toLowerCase()
      .trim();
  }

  private seleccionarRepartidor(repartidor: Repartidor): void {
    this.repartidorRutaId.set(repartidor.id);
    this.limpiarRuta();
    this.selectRepartidor.emit(repartidor);
  }

  seleccionarClienteRuta(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLSelectElement)) return;

    this.clienteRutaId.set(target.value);
    const cliente = this.clientes().find(item => item.id === target.value);
    if (cliente) this.selectCliente.emit(cliente);
    this.limpiarRuta();
  }

  seleccionarRepartidorRuta(event: Event): void {
    const target = event.target;
    if (!(target instanceof HTMLSelectElement)) return;

    this.repartidorRutaId.set(target.value);
    const repartidor = this.repartidores().find(item => item.id === target.value);
    if (repartidor) this.selectRepartidor.emit(repartidor);
    this.limpiarRuta();
  }

  clienteSeleccionadoParaRuta(): Cliente | undefined {
    const id = this.clienteRutaId() ?? this.selectedClienteId();
    return this.clientes().find(cliente => cliente.id === id);
  }

  repartidorSeleccionadoParaRuta(): Repartidor | undefined {
    const id = this.repartidorRutaId() ?? this.selectedRepartidorId();
    return this.repartidores().find(repartidor => repartidor.id === id);
  }

  async calcularRuta(): Promise<void> {
    if (this.cargandoRuta()) return;

    const cliente = this.clienteSeleccionadoParaRuta();
    if (!cliente?.ubicacion || !this.isValidCoordinate(
      cliente.ubicacion.latitud,
      cliente.ubicacion.longitud
    )) {
      this.errorRuta.set('Selecciona un cliente con coordenadas válidas.');
      return;
    }

    const repartidor = this.repartidorSeleccionadoParaRuta();
    const config = this.companyConfig();
    const origen = this.toUbicacion(
      repartidor?.ubicacionActual?.latitud ?? config.latitudCentral,
      repartidor?.ubicacionActual?.longitud ?? config.longitudCentral
    );
    if (!origen) {
      this.errorRuta.set('No hay coordenadas válidas para el origen seleccionado.');
      return;
    }

    const requestId = ++this.generacionSolicitudManual;
    const originRequested = origen;
    this.cargandoRuta.set(true);
    this.errorRuta.set(null);
    this.comparacionRepartidores.set(null);
    this.lastRouteRequestAt = Date.now();

    try {
      const route = await this.rutasService.calcular(originRequested, cliente.ubicacion, repartidor?.id);
      if (requestId !== this.generacionSolicitudManual) return;
      if (route.estado !== 'OK' || route.geometria.length < 2) {
        throw new Error('OSRM devolvió una ruta vacía.');
      }

      this.lastRoutedPosition = repartidor?.ubicacionActual
        ? { ...repartidor.ubicacionActual }
        : undefined;
      this.routeRepartidorId.set(repartidor?.id ?? null);
      this.rutaActual.set(route);
      this.drawSelectedRoute(route);
    } catch (error) {
      if (requestId === this.generacionSolicitudManual) {
        this.rutaActual.set(null);
        this.drawSelectedRoute(null);
        this.errorRuta.set(this.mensajeError(error));
      }
    } finally {
      if (requestId === this.generacionSolicitudManual) {
        this.cargandoRuta.set(false);
      }
    }
  }

  async buscarRepartidorCercano(): Promise<void> {
    if (this.cargandoRuta()) return;

    const cliente = this.clienteSeleccionadoParaRuta();
    if (!cliente?.ubicacion || !this.isValidCoordinate(
      cliente.ubicacion.latitud,
      cliente.ubicacion.longitud
    )) {
      this.errorRuta.set('Selecciona un cliente con coordenadas válidas.');
      return;
    }

    const requestId = ++this.generacionSolicitudComparacion;
    this.cargandoRuta.set(true);
    this.errorRuta.set(null);
    this.comparacionRepartidores.set(null);

    try {
      const result = await this.rutasService.compararRepartidores(cliente.ubicacion);
      if (requestId !== this.generacionSolicitudComparacion) return;
      this.comparacionRepartidores.set(result);
      if (!result.repartidorRecomendadoId) {
        this.errorRuta.set(this.diagnosticoComparacion(result));
      }
    } catch (error) {
      if (requestId === this.generacionSolicitudComparacion) {
        this.errorRuta.set(this.mensajeError(error));
      }
    } finally {
      if (requestId === this.generacionSolicitudComparacion) {
        this.cargandoRuta.set(false);
      }
    }
  }

  nombreRepartidor(repartidorId: string): string {
    const repartidor = this.repartidores().find(item => item.id === repartidorId);
    return repartidor?.nombreUsuario || 'Repartidor no disponible';
  }

  etiquetaEstimacion(tipo?: string): string {
    if (tipo === 'CON_TRAFICO_HISTORICO') return 'Con tráfico histórico';
    if (tipo === 'CON_TRAFICO_EN_VIVO') return 'Con tráfico en vivo';
    return 'Estimación base';
  }

  private diagnosticoComparacion(result: ComparacionRepartidoresResponse): string {
    if (result.repartidores.some(item => item.estado === 'DESTINO_FUERA_COBERTURA')) {
      return 'El destino está fuera de la cobertura vial disponible para uno o más repartidores.';
    }
    if (result.repartidores.some(item => item.estado === 'SIN_RUTA')) {
      return 'Hay repartidores elegibles, pero OSRM no encontró una ruta vial para este destino.';
    }
    const candidatos = this.repartidores().filter(item => item.activo && ['DISPONIBLE', 'EN_RUTA'].includes(item.estado));
    const conCoordenadas = candidatos.filter(item => this.isValidCoordinate(item.ubicacionActual?.latitud, item.ubicacionActual?.longitud));
    const gpsReciente = conCoordenadas.filter(item => {
      const timestamp = item.ubicacionActual?.actualizadoEn;
      return !!timestamp && Date.now() - new Date(timestamp).getTime() <= 10 * 60 * 1000;
    });
    const vehiculoOperativo = gpsReciente.filter(item => ['DISPONIBLE', 'EN_REPARTO'].includes(String(item.estadoVehiculo ?? '').toUpperCase()));
    const causas: string[] = [];
    if (candidatos.length === 0 || conCoordenadas.length === 0) causas.push('no hay GPS disponible');
    else if (gpsReciente.length === 0) causas.push('GPS desactualizado (>10 min)');
    if (gpsReciente.length > 0 && vehiculoOperativo.length === 0) causas.push('moto inactiva o no operativa');
    if (gpsReciente.length > 0 && vehiculoOperativo.length > 0) causas.push('sin ruta OSRM disponible');
    return `No se incluyeron repartidores en la comparación: ${causas.join('; ') || 'sin candidatos operativos'}.`;
  }

  private mensajeError(error: unknown): string {
    if (error instanceof HttpErrorResponse) {
      const detalle = error.error?.message ?? error.error?.mensaje;
      if (typeof detalle === 'string' && /gps|ubicaci[oó]n/i.test(detalle)) {
        return 'Ruta no disponible: falta una ubicación GPS reciente del repartidor.';
      }
    }
    if (error instanceof HttpErrorResponse) {
      const detail = String(error.error?.message ?? error.error?.mensaje ?? '').toLowerCase();
      if (detail.includes('cobertura vial')) return 'El destino está fuera de la cobertura vial disponible.';
      if (detail.includes('ruta vial conectada')) return 'No se encontró una ruta vial entre el origen y el destino.';
      if ([502, 503, 504].includes(error.status)) return 'El servicio de rutas no está disponible temporalmente.';
    }
    if (error instanceof HttpErrorResponse && [404, 502, 504].includes(error.status)) {
      return 'Ruta vial no disponible. El destino podría estar fuera de la cobertura vial.';
    }
    return 'No se pudo calcular la ruta por calles. Revisa la conexión y los permisos.';
  }

  private limpiarRuta(): void {
    this.generacionSolicitudManual++;
    this.generacionSolicitudComparacion++;
    this.cargandoRuta.set(false);
    this.rutaActual.set(null);
    this.comparacionRepartidores.set(null);
    this.errorRuta.set(null);
    this.routeRepartidorId.set(null);
    this.lastRoutedPosition = undefined;
    this.drawSelectedRoute(null);
  }

  private toUbicacion(
    latitud: number | null | undefined,
    longitud: number | null | undefined
  ): { latitud: number; longitud: number } | null {
    return this.isValidCoordinate(latitud, longitud)
      ? { latitud: latitud!, longitud: longitud! }
      : null;
  }

  // ===========================================================
  // ACCIONES
  // ===========================================================

  recenterCentral(): void {

    const cfg = this.companyConfig();

    if (
      this.map &&
      this.isValidCoordinate(cfg?.latitudCentral, cfg?.longitudCentral)
    ) {

      this.map.setView(
        [
          cfg!.latitudCentral!,
          cfg!.longitudCentral!
        ],
        14
      );
    }
  }

  centrarPosicion(posicion: { latitud: number; longitud: number }): void {
    if (!this.map || !this.isValidCoordinate(posicion.latitud, posicion.longitud)) return;
    this.map.setView([posicion.latitud, posicion.longitud], Math.max(17, this.map.getZoom()), { animate: false });
  }

  fitAllPoints(): void {

    if (!this.map) {
      return;
    }

    const L = this.leaflet;
    if (!L) return;

    const pts: Leaflet.LatLngTuple[] = [];

    const cfg = this.companyConfig();

    // Planta central
    if (
      this.showAlmacen() &&
      this.isValidCoordinate(cfg?.latitudCentral, cfg?.longitudCentral)
    ) {

      pts.push([
        cfg!.latitudCentral!,
        cfg!.longitudCentral!
      ]);
    }

    // Repartidores
    for (const r of this.repartidores()) {

      if (
        this.showRepartidores() &&
        r.ubicacionActual &&
        this.isValidCoordinate(r.ubicacionActual.latitud, r.ubicacionActual.longitud)
      ) {

        pts.push([
          r.ubicacionActual.latitud,
          r.ubicacionActual.longitud
        ]);

      }
    }

    // Clientes
    for (const c of this.clientes()) {

      if (
        this.showClientes() &&
        c.ubicacion &&
        this.isValidCoordinate(c.ubicacion.latitud, c.ubicacion.longitud)
      ) {

        pts.push([
          c.ubicacion.latitud,
          c.ubicacion.longitud
        ]);

      }
    }

    // Ajustar mapa
    if (pts.length > 0) {

      this.map.fitBounds(
        L.latLngBounds(pts),
        {
          padding: [50, 50]
        }
      );
    }
  }
}
