package com.example.backend.service;

import com.example.backend.dto.UbicacionDTO;
import com.example.backend.dto.VentaLibreDTO;
import com.example.backend.exception.ApiException;
import com.example.backend.exception.OperacionInvalidaException;
import com.example.backend.exception.RecursoNoEncontradoException;
import com.example.backend.model.Cliente;
import com.example.backend.model.Producto;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Vehiculo;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.model.Ubicacion;
import com.example.backend.model.VentaLibre;
import com.example.backend.repository.ClienteRepository;
import com.example.backend.repository.ProductoRepository;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.VehiculoRepository;
import com.example.backend.repository.VentaLibreRepository;
import com.example.backend.security.SecurityContextUtils;
import com.example.backend.security.UsuarioAutenticado;
import com.example.backend.util.GpsElegibilidad;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;


@Service
public class VentaLibreService {
    private final VentaLibreRepository ventaRepository;
    private final RepartidorRepository repartidorRepository;
    private final VehiculoRepository vehiculoRepository;
    private final ProductoRepository productoRepository;
    private final ClienteRepository clienteRepository;

    @Value("${app.pedidos.gps-max-age-minutes:10}")
    private long gpsMaxAgeMinutes;

    public VentaLibreService(VentaLibreRepository ventaRepository,
                             RepartidorRepository repartidorRepository,
                             VehiculoRepository vehiculoRepository,
                             ProductoRepository productoRepository,
                             ClienteRepository clienteRepository) {
        this.ventaRepository = ventaRepository;
        this.repartidorRepository = repartidorRepository;
        this.vehiculoRepository = vehiculoRepository;
        this.productoRepository = productoRepository;
        this.clienteRepository = clienteRepository;
    }

    public Mono<VentaLibreDTO.Response> crear(VentaLibreDTO.CrearRequest request) {
        if (request.getMetodoPago() == null) {
            return Mono.error(new OperacionInvalidaException("La forma de pago es obligatoria."));
        }
        return SecurityContextUtils.usuarioActual()
                .flatMap(actual -> crearParaUsuario(actual, request));
    }

    private Mono<VentaLibreDTO.Response> crearParaUsuario(
            UsuarioAutenticado actual,
            VentaLibreDTO.CrearRequest request
    ) {
        String operacionId = "venta-libre-" + request.getOperacionId();
        return ventaRepository.findById(operacionId)
                .map(venta -> map(ventaRepository.verificarReintento(venta, actual.getUid())))
                .switchIfEmpty(Mono.defer(() -> crearNuevaVenta(actual, request)));
    }

    private Mono<VentaLibreDTO.Response> crearNuevaVenta(UsuarioAutenticado actual, VentaLibreDTO.CrearRequest request) {
        return repartidorRepository.findByUsuarioId(actual.getUid())
                .filter(Repartidor::isActivo)
                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de(
                        "Perfil de repartidor", actual.getUid())))
                .flatMap(repartidor -> vehiculoRepository.findByField("repartidorId", repartidor.getId())
                        .next()
                        .switchIfEmpty(Mono.error(new OperacionInvalidaException(
                                "No tienes un vehículo asignado.")))
                        .flatMap(vehiculo -> productoRepository.findById(request.getProductoId())
                                .switchIfEmpty(Mono.error(RecursoNoEncontradoException.de(
                                        "Producto", request.getProductoId())))
                                .flatMap(producto -> crearVenta(
                                        actual, repartidor, vehiculo, producto, request))));
    }

    private Mono<VentaLibreDTO.Response> crearVenta(UsuarioAutenticado actual,
                                                     Repartidor repartidor,
                                                     Vehiculo vehiculo,
                                                     Producto producto,
                                                     VentaLibreDTO.CrearRequest request) {
        if (!vehiculo.isActivo() || !EstadoOperativoVehiculo.permiteAsignacion(vehiculo.getEstadoOperativo())) {
            return Mono.error(new OperacionInvalidaException("El vehiculo esta inactivo, en revision o en mantenimiento y no puede vender."));
        }
        if (!producto.isActivo()) {
            return Mono.error(new OperacionInvalidaException("El producto no está activo."));
        }
        String operacionId = "venta-libre-" + request.getOperacionId();
        VentaLibre venta = new VentaLibre();
        venta.setReferenciaComprador(
                request.getReferenciaComprador() == null
                        ? "Tienda no registrada"
                        : request.getReferenciaComprador().trim()
        );
        venta.setClienteId(request.getClienteId());
        venta.setRepartidorId(repartidor.getId());
        venta.setProductoId(producto.getId());
        venta.setCantidad(request.getCantidad());
        venta.setPrecioUnitario(producto.getPrecioUnitario());
        venta.setTotal(producto.getPrecioUnitario()
                .multiply(java.math.BigDecimal.valueOf(request.getCantidad())));
        venta.setMetodoPago(request.getMetodoPago());
        venta.setUsuarioResponsableId(actual.getUid());
        if (request.getUbicacionVenta() != null) {
            venta.setUbicacionVenta(new Ubicacion(
                    request.getUbicacionVenta().getLatitud(),
                    request.getUbicacionVenta().getLongitud()
            ));
        }
        return ventaRepository.registrarVenta(
                        operacionId,
                        venta,
                        vehiculo.getId(),
                        producto.getId(),
                        request.getCantidad()
                )
                .onErrorMap(error -> error instanceof IllegalStateException
                                || error instanceof IllegalArgumentException,
                        error -> new OperacionInvalidaException(error.getMessage()))
                .map(this::map);
    }

    public Flux<VentaLibreDTO.ClienteElegible> clientesElegibles(String buscar, boolean usarGps) {
        String termino = normalizar(buscar);
        return SecurityContextUtils.usuarioActual()
                .flatMap(actual -> repartidorRepository.findByUsuarioId(actual.getUid()).filter(Repartidor::isActivo))
                .switchIfEmpty(Mono.error(new ApiException(HttpStatus.FORBIDDEN, "No hay un perfil de repartidor activo.")))
                .flatMapMany(repartidor -> {
                    Ubicacion gps = repartidor.getUbicacionActual();
                    boolean calcularDistancia = usarGps && GpsElegibilidad.ubicacionReciente(gps, gpsMaxAgeMinutes);
                    return clienteRepository.findByField("activo", true)
                            .filter(cliente -> nombreVisible(cliente).contains(termino))
                            .map(cliente -> {
                                Double distancia = calcularDistancia && GpsElegibilidad.coordenadasValidas(cliente.getUbicacion())
                                        ? distanciaKm(gps, cliente.getUbicacion()) : null;
                                return new VentaLibreDTO.ClienteElegible(cliente.getId(),
                                        Objects.toString(cliente.getNombreNegocio(), "Cliente"), distancia);
                            })
                            .sort(Comparator.comparing(VentaLibreDTO.ClienteElegible::distanciaKm,
                                            Comparator.nullsLast(Comparator.naturalOrder()))
                                    .thenComparing(VentaLibreDTO.ClienteElegible::nombre, String.CASE_INSENSITIVE_ORDER)
                                    .thenComparing(VentaLibreDTO.ClienteElegible::id))
                            .take(20);
                });
    }

    private static String nombreVisible(Cliente cliente) {
        return normalizar(Objects.toString(cliente.getNombreNegocio(), "Cliente"));
    }

    private static String normalizar(String texto) {
        return Normalizer.normalize(texto, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .strip().toLowerCase(Locale.ROOT);
    }

    private static double distanciaKm(Ubicacion origen, Ubicacion destino) {
        double latitudOrigen = Math.toRadians(origen.getLatitud());
        double latitudDestino = Math.toRadians(destino.getLatitud());
        double senoLatitud = Math.sin((latitudDestino - latitudOrigen) / 2);
        double senoLongitud = Math.sin(Math.toRadians(destino.getLongitud() - origen.getLongitud()) / 2);
        double a = senoLatitud * senoLatitud
                + Math.cos(latitudOrigen) * Math.cos(latitudDestino) * senoLongitud * senoLongitud;
        return 12_742 * Math.asin(Math.sqrt(Math.min(1, a)));
    }

    public Flux<VentaLibreDTO.Response> misVentas() {
        return SecurityContextUtils.usuarioActual()
                .flatMapMany(actual -> repartidorRepository.findByUsuarioId(actual.getUid())
                        .flatMapMany(repartidor -> ventaRepository.findByField("repartidorId", repartidor.getId())
                                .map(this::map)));
    }

    public Flux<VentaLibreDTO.Response> listarTodas() {
        return ventaRepository.findAll().map(this::map);
    }

    private VentaLibreDTO.Response map(VentaLibre venta) {
        VentaLibreDTO.Response response = new VentaLibreDTO.Response();
        response.setId(venta.getId());
        response.setOperacionId(venta.getOperacionId());
        response.setClienteId(venta.getClienteId());
        response.setReferenciaComprador(venta.getReferenciaComprador());
        response.setVehiculoId(venta.getVehiculoId());
        response.setRepartidorId(venta.getRepartidorId());
        response.setProductoId(venta.getProductoId());
        response.setCantidad(venta.getCantidad());
        response.setPrecioUnitario(venta.getPrecioUnitario());
        response.setTotal(venta.getTotal());
        response.setMetodoPago(venta.getMetodoPago());
        if (venta.getUbicacionVenta() != null) {
            response.setUbicacionVenta(new UbicacionDTO(
                    venta.getUbicacionVenta().getLatitud(),
                    venta.getUbicacionVenta().getLongitud()
            ));
        }
        response.setEstado(venta.getEstado());
        response.setCreadoEn(venta.getCreadoEn());
        return response;
    }
}
