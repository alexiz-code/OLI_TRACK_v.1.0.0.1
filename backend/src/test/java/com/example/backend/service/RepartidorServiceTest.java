package com.example.backend.service;

import com.example.backend.mapper.EntityMapper;
import com.example.backend.dto.RepartidorDTO;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.Pedido;
import com.example.backend.model.Cliente;
import com.example.backend.model.Rol;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Usuario;
import com.example.backend.repository.ClienteRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.UsuarioRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RepartidorServiceTest {

    private RepartidorRepository repartidorRepository;
    private PedidoRepository pedidoRepository;
    private UsuarioRepository usuarioRepository;
    private ClienteRepository clienteRepository;
    private EntityMapper mapper;
    private RepartidorService repartidorService;

    @BeforeEach
    void setUp() {
        repartidorRepository = mock(RepartidorRepository.class);
        pedidoRepository = mock(PedidoRepository.class);
        usuarioRepository = mock(UsuarioRepository.class);
        clienteRepository = mock(ClienteRepository.class);
        mapper = mock(EntityMapper.class);
        repartidorService = new RepartidorService(
                repartidorRepository,
                usuarioRepository,
                clienteRepository,
                pedidoRepository,
                mapper
        );
        when(repartidorRepository.actualizarEstado(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(EstadoRepartidor.class)
        )).thenReturn(reactor.core.publisher.Mono.empty());
        when(repartidorRepository.sincronizarEstadoVehiculo(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()
        )).thenReturn(reactor.core.publisher.Mono.empty());
    }

    @Test
    void devuelveADisponibleAlRepartidorEnRutaQueNoTienePedidosActivos() {
        Repartidor repartidor = repartidor("r1", EstadoRepartidor.EN_RUTA);
        when(repartidorRepository.findAll()).thenReturn(Flux.just(repartidor));
        when(pedidoRepository.findAll()).thenReturn(Flux.empty());

        repartidorService.sincronizarEstados().block();

        verify(repartidorRepository).actualizarEstado("r1", EstadoRepartidor.DISPONIBLE);
    }

    @Test
    void conservaEnRutaAlRepartidorConUnPedidoActivoAsignado() {
        Repartidor repartidor = repartidor("r1", EstadoRepartidor.DISPONIBLE);
        Pedido pedido = new Pedido();
        pedido.setRepartidorId("r1");
        pedido.setEstado(EstadoPedido.CONFIRMADO);
        when(repartidorRepository.findAll()).thenReturn(Flux.just(repartidor));
        when(pedidoRepository.findAll()).thenReturn(Flux.just(pedido));

        repartidorService.sincronizarEstados().block();

        verify(repartidorRepository).actualizarEstado("r1", EstadoRepartidor.EN_RUTA);
    }

    @Test
    void iniciaDisponibleAlRepartidorSinEntregasActivas() {
        Repartidor repartidor = repartidor("r1", EstadoRepartidor.DESCONECTADO);
        RepartidorDTO.Response response = new RepartidorDTO.Response();
        response.setEstado(EstadoRepartidor.DISPONIBLE);
        when(repartidorRepository.findByUsuarioId("u1"))
                .thenReturn(reactor.core.publisher.Mono.just(repartidor));
        when(pedidoRepository.findByRepartidorId("r1")).thenReturn(Flux.empty());
        when(mapper.toDTO(repartidor)).thenReturn(response);

        repartidorService.prepararInicioSesion("u1").block();

        verify(repartidorRepository).actualizarEstado("r1", EstadoRepartidor.DISPONIBLE);
    }

    @Test
    void mantieneEnRutaAlIniciarSesionSiTieneEntregaActiva() {
        Repartidor repartidor = repartidor("r1", EstadoRepartidor.DESCONECTADO);
        Pedido pedido = new Pedido();
        pedido.setRepartidorId("r1");
        pedido.setEstado(EstadoPedido.CONFIRMADO);
        RepartidorDTO.Response response = new RepartidorDTO.Response();
        response.setEstado(EstadoRepartidor.EN_RUTA);
        when(repartidorRepository.findByUsuarioId("u1"))
                .thenReturn(reactor.core.publisher.Mono.just(repartidor));
        when(pedidoRepository.findByRepartidorId("r1")).thenReturn(Flux.just(pedido));
        when(mapper.toDTO(repartidor)).thenReturn(response);

        repartidorService.prepararInicioSesion("u1").block();

        verify(repartidorRepository).actualizarEstado("r1", EstadoRepartidor.EN_RUTA);
    }

    @Test
    void listaParaAsignacionManualDisponiblesYDesconectadosSinPedidosActivos() {
        Repartidor disponible = repartidor("r1", EstadoRepartidor.DISPONIBLE);
        Repartidor desconectado = repartidor("r2", EstadoRepartidor.DESCONECTADO);
        Repartidor ocupado = repartidor("r3", EstadoRepartidor.EN_RUTA);
        Pedido pedidoActivo = new Pedido();
        pedidoActivo.setRepartidorId("r3");
        pedidoActivo.setEstado(EstadoPedido.CONFIRMADO);
        doReturn(Flux.just(disponible, desconectado, ocupado))
                .when(repartidorRepository).findAll();
        when(pedidoRepository.findAll()).thenReturn(Flux.just(pedidoActivo));
        when(usuarioRepository.findById("ur1")).thenReturn(reactor.core.publisher.Mono.just(usuario("ur1")));
        when(usuarioRepository.findById("ur2")).thenReturn(reactor.core.publisher.Mono.just(usuario("ur2")));
        when(mapper.toDTO(any(Repartidor.class))).thenAnswer(invocation -> {
            Repartidor repartidor = invocation.getArgument(0);
            return response(repartidor.getId(), repartidor.getEstado());
        });

        List<RepartidorDTO.Response> asignables =
                repartidorService.listarAsignablesManualmente().collectList().block();

        assertEquals(List.of("r1", "r2"), asignables.stream().map(RepartidorDTO.Response::getId).toList());
    }

    @Test
    void listarDisponiblesExcluyeCandidatosQueFallanLaPoliticaRealDeElegibilidad() {
        Repartidor elegible = repartidor("r1", EstadoRepartidor.DISPONIBLE);
        elegible.setVehiculoId("v1");
        Repartidor sinVehiculoElegible = repartidor("r2", EstadoRepartidor.DISPONIBLE);
        sinVehiculoElegible.setVehiculoId("v2");
        when(repartidorRepository.findAll()).thenReturn(Flux.just(elegible, sinVehiculoElegible));
        when(pedidoRepository.findAll()).thenReturn(Flux.empty());
        when(pedidoRepository.findByRepartidorId("r1")).thenReturn(Flux.empty());
        when(pedidoRepository.findByRepartidorId("r2")).thenReturn(Flux.empty());
        when(repartidorRepository.esElegibleParaAsignacion("r1"))
                .thenReturn(reactor.core.publisher.Mono.just(true));
        when(repartidorRepository.esElegibleParaAsignacion("r2"))
                .thenReturn(reactor.core.publisher.Mono.just(false));
        when(usuarioRepository.findById("ur1"))
                .thenReturn(reactor.core.publisher.Mono.just(usuario("ur1")));
        when(mapper.toDTO(elegible)).thenReturn(response("r1", EstadoRepartidor.DISPONIBLE));

        List<RepartidorDTO.Response> disponibles = repartidorService.listarDisponibles().collectList().block();

        assertEquals(List.of("r1"), disponibles.stream().map(RepartidorDTO.Response::getId).toList());
        verify(repartidorRepository).esElegibleParaAsignacion("r1");
        verify(repartidorRepository).esElegibleParaAsignacion("r2");
    }

    @Test
    void seguimientoGpsDeClienteRechazaRepartidorAjeno() {
        Repartidor driver = repartidor("r1", EstadoRepartidor.EN_RUTA);
        when(repartidorRepository.findById("r1")).thenReturn(reactor.core.publisher.Mono.just(driver));
        Cliente cliente = new Cliente(); cliente.setId("c1"); cliente.setUsuarioId("client-uid");
        when(clienteRepository.findByUsuarioId("client-uid")).thenReturn(reactor.core.publisher.Mono.just(cliente));
        Pedido ajeno = new Pedido(); ajeno.setRepartidorId("otro-repartidor"); ajeno.setEstado(EstadoPedido.EN_CAMINO);
        when(pedidoRepository.findByClienteId("c1")).thenReturn(Flux.just(ajeno));

        assertThrows(com.example.backend.exception.ApiException.class,
                () -> repartidorService.obtenerSeguimiento("r1", "client-uid", Rol.CLIENTE).block());
    }

    @Test
    void seguimientoGpsPropioSoloDevuelveNombreYLugarSinDatosDeContactoNiIdsRelacionados() {
        Repartidor driver = repartidor("r1", EstadoRepartidor.EN_RUTA);
        when(repartidorRepository.findById("r1")).thenReturn(reactor.core.publisher.Mono.just(driver));
        Cliente cliente = new Cliente(); cliente.setId("c1"); cliente.setUsuarioId("client-uid");
        when(clienteRepository.findByUsuarioId("client-uid")).thenReturn(reactor.core.publisher.Mono.just(cliente));
        Pedido propio = new Pedido(); propio.setRepartidorId("r1"); propio.setEstado(EstadoPedido.EN_CAMINO);
        when(pedidoRepository.findByClienteId("c1")).thenReturn(Flux.just(propio));
        Usuario usuario = usuario("ur1"); usuario.setNombre("Repartidor autorizado");
        when(usuarioRepository.findById("ur1")).thenReturn(reactor.core.publisher.Mono.just(usuario));
        RepartidorDTO.Response mapped = response("r1", EstadoRepartidor.EN_RUTA);
        mapped.setEmailUsuario("private@example.com"); mapped.setTelefonoUsuario("999"); mapped.setUsuarioId("u1");
        when(mapper.toDTO(driver)).thenReturn(mapped);

        RepartidorDTO.Response result = repartidorService.obtenerSeguimiento("r1", "client-uid", Rol.CLIENTE).block();

        assertEquals("Repartidor autorizado", result.getNombreUsuario());
        assertNull(result.getUsuarioId()); assertNull(result.getEmailUsuario()); assertNull(result.getTelefonoUsuario());
    }

    private Repartidor repartidor(String id, EstadoRepartidor estado) {
        Repartidor repartidor = new Repartidor();
        repartidor.setId(id);
        repartidor.setUsuarioId("u" + id);
        repartidor.setActivo(true);
        repartidor.setEstado(estado);
        return repartidor;
    }

    private Usuario usuario(String id) {
        Usuario usuario = new Usuario();
        usuario.setId(id);
        usuario.setNombre(id);
        usuario.setEmail(id + "@example.com");
        return usuario;
    }

    private RepartidorDTO.Response response(String id, EstadoRepartidor estado) {
        RepartidorDTO.Response response = new RepartidorDTO.Response();
        response.setId(id);
        response.setEstado(estado);
        return response;
    }
}
