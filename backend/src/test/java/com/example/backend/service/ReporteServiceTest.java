package com.example.backend.service;

import com.example.backend.dto.ReporteDTO;
import com.example.backend.model.ConfiguracionEmpresa;
import com.example.backend.model.EstadoPedido;
import com.example.backend.model.HistorialEstado;
import com.example.backend.model.Pedido;
import com.example.backend.model.ModalidadReparto;
import com.example.backend.model.VentaLibre;
import com.example.backend.model.EntregaParcial;
import com.example.backend.model.EstadoEntregaParcial;
import com.example.backend.model.LineaEntregaParcial;
import com.example.backend.model.DetallePedido;
import com.example.backend.model.MetodoPago;
import com.example.backend.repository.DetallePedidoRepository;
import com.example.backend.repository.EntregaParcialRepository;
import com.example.backend.repository.IncidenciaRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.repository.ProductoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

class ReporteServiceTest {

    private PedidoRepository pedidoRepository;
    private IncidenciaRepository incidenciaRepository;
    private ConfiguracionService configuracionService;
    private ReporteService reporteService;
    private com.example.backend.repository.VentaLibreRepository ventaLibreRepository;
    private DetallePedidoRepository detallePedidoRepository;
    private EntregaParcialRepository entregaParcialRepository;

    @BeforeEach
    void setUp() {
        pedidoRepository = org.mockito.Mockito.mock(PedidoRepository.class);
        incidenciaRepository = org.mockito.Mockito.mock(IncidenciaRepository.class);
        configuracionService = org.mockito.Mockito.mock(ConfiguracionService.class);
        ventaLibreRepository = org.mockito.Mockito.mock(com.example.backend.repository.VentaLibreRepository.class);
        detallePedidoRepository = org.mockito.Mockito.mock(DetallePedidoRepository.class);
        entregaParcialRepository = org.mockito.Mockito.mock(EntregaParcialRepository.class);
        reporteService = new ReporteService(
                pedidoRepository,
                detallePedidoRepository,
                org.mockito.Mockito.mock(ProductoRepository.class),
                incidenciaRepository,
                configuracionService,
                ventaLibreRepository
        );
        org.springframework.test.util.ReflectionTestUtils.setField(reporteService, "entregaParcialRepository", entregaParcialRepository);
    }

    @Test
    void agrupaIngresosBrutosDiariosPorRepartidorSinContarOtrosMovimientos() {
        Pedido entregado = pedido("pedido-1", "09:00:00Z", "10:22:00Z", "10:20:00Z", "10:00:00Z");
        entregado.setTotal(new BigDecimal("45.50"));
        VentaLibre venta = new VentaLibre();
        venta.setId("venta-1"); venta.setRepartidorId("r1"); venta.setEstado("CONFIRMADA");
        venta.setTotal(new BigDecimal("12.00")); venta.setCreadoEn(fecha("11:00:00Z"));
        when(pedidoRepository.findAll()).thenReturn(Flux.just(entregado));
        when(ventaLibreRepository.findAll()).thenReturn(Flux.just(venta));

        StepVerifier.create(reporteService.ingresosDiariosPorRepartidor())
                .assertNext(filas -> {
                    assertEquals(1, filas.size());
                    assertEquals("2026-10-19", filas.get(0).getFecha());
                    assertEquals("r1", filas.get(0).getRepartidorId());
                    assertEquals(1, filas.get(0).getPedidosEntregados());
                    assertEquals(new BigDecimal("45.50"), filas.get(0).getIngresosPedidos());
                    assertEquals(1, filas.get(0).getVentasLibres());
                    assertEquals(new BigDecimal("12.00"), filas.get(0).getIngresosVentasLibres());
                    assertEquals(new BigDecimal("57.50"), filas.get(0).getIngresosTotales());
                }).verifyComplete();
    }

    @Test
    void calculaTiempoPromedioDesdeSalidaHastaLlegadaYExcluyePedidosSinSalida() {
        List<Pedido> pedidos = List.of(
                pedido("p1", "09:00:00Z", "10:22:00Z", "10:20:00Z", "10:00:00Z"),
                pedido("p2", "10:50:00Z", "11:40:00Z", null, "11:00:00Z"),
                pedido("p3", "12:00:00Z", "12:30:00Z", null, null)
        );
        when(pedidoRepository.findAll()).thenReturn(Flux.fromIterable(pedidos));
        when(configuracionService.obtener()).thenReturn(Mono.just(configuracion(30)));

        StepVerifier.create(reporteService.generarDashboard())
                .assertNext(reporte -> {
                    assertEquals(3, reporte.getPedidosEntregados());
                    assertEquals(30.0, reporte.getTiempoPromedioMinutos());
                    assertEquals(2, reporte.getPedidosConDemora());
                })
                .verifyComplete();
    }

    @Test
    void productividadUsaElMismoTiempoDeRutaYExcluyePedidosSinSalida() {
        List<Pedido> pedidos = List.of(
                pedido("p1", "09:00:00Z", "10:22:00Z", "10:20:00Z", "10:00:00Z"),
                pedido("p2", "10:50:00Z", "11:40:00Z", null, "11:00:00Z"),
                pedido("p3", "12:00:00Z", "12:30:00Z", null, null)
        );
        when(pedidoRepository.findAll()).thenReturn(Flux.fromIterable(pedidos));
        when(incidenciaRepository.findAll()).thenReturn(Flux.empty());

        StepVerifier.create(reporteService.productividad())
                .assertNext(productividad -> {
                    ReporteDTO.ProductividadDTO repartidor = productividad.get(0);
                    assertEquals("r1", repartidor.getRepartidorId());
                    assertEquals(3, repartidor.getPedidosEntregados());
                    assertEquals(30.0, repartidor.getTiempoPromedioMinutos());
                })
                .verifyComplete();
    }

    @Test
    void pedidoConVariasEntregasParcialesCuentaUnaSolaVentaYUnSoloIngreso() {
        Pedido multiple = pedido("pedido-multiple", "09:00:00Z", "10:00:00Z", "09:55:00Z", "09:20:00Z");
        multiple.setModalidadReparto(ModalidadReparto.MULTIPLE);
        multiple.setTotal(new BigDecimal("80.00"));
        when(pedidoRepository.findAll()).thenReturn(Flux.just(multiple));
        when(ventaLibreRepository.findAll()).thenReturn(Flux.empty());
        when(configuracionService.obtener()).thenReturn(Mono.just(configuracion(30)));

        StepVerifier.create(reporteService.generarDashboard())
                .assertNext(reporte -> {
                    assertEquals(1, reporte.getPedidosTotales());
                    assertEquals(1, reporte.getPedidosEntregados());
                    assertEquals(new BigDecimal("80.00"), reporte.getIngresosTotales());
                }).verifyComplete();
        StepVerifier.create(reporteService.ventasPorDia())
                .assertNext(filas -> {
                    assertEquals(1, filas.size());
                    assertEquals(1, filas.get(0).getPedidos());
                    assertEquals(1, filas.get(0).getEntregados());
                    assertEquals(new BigDecimal("80.00"), filas.get(0).getIngresos());
                }).verifyComplete();
    }

    @Test
    void pedidoMultipleAbiertoConEntregaMonetizableYOtraLineaIncompletaSumaSoloLaParteVerificable() {
        Pedido pedido = pedido("open-multiple", "09:00:00Z", null, null, null);
        pedido.setEstado(EstadoPedido.EN_CAMINO);
        pedido.setModalidadReparto(ModalidadReparto.MULTIPLE);
        pedido.setTotal(new BigDecimal("50.00"));
        EntregaParcial parcial = entrega("open-part", pedido.getId(), "driver-a", "2026-10-20T02:00:00Z",
                new LineaEntregaParcial("known", 2, 2), new LineaEntregaParcial("missing", 1, 1));
        when(pedidoRepository.findAll()).thenReturn(Flux.just(pedido));
        when(ventaLibreRepository.findAll()).thenReturn(Flux.empty());
        when(detallePedidoRepository.findAll()).thenReturn(Flux.just(detalle(pedido.getId(), "known", 5, "50.00")));
        when(entregaParcialRepository.findAll()).thenReturn(Flux.just(parcial));

        StepVerifier.create(reporteService.ingresosDiariosPorRepartidor())
                .assertNext(filas -> {
                    assertEquals(1, filas.size());
                    assertEquals("2026-10-19", filas.get(0).getFecha());
                    assertEquals("driver-a", filas.get(0).getRepartidorId());
                    assertEquals(new BigDecimal("20.00"), filas.get(0).getIngresosPedidos());
                    assertEquals(0, filas.get(0).getPedidosEntregados());
                    assertEquals(1, filas.get(0).getEntregasParciales());
                }).verifyComplete();
    }

    @Test
    void pedidoMultipleHistoricoConDatosIncompletosConciliaTotalEnSinDesglose() {
        Pedido pedido = pedido("closed-multiple", "09:00:00Z", null, null, null);
        pedido.setEntregadoEn(Date.from(Instant.parse("2026-10-20T02:00:00Z")));
        pedido.setEstado(EstadoPedido.ENTREGADO);
        pedido.setModalidadReparto(ModalidadReparto.MULTIPLE);
        pedido.setTotal(new BigDecimal("50.00"));
        EntregaParcial parcial = entrega("closed-part", pedido.getId(), "driver-a", "2026-10-19T04:00:00Z",
                new LineaEntregaParcial("known", 2, 2), new LineaEntregaParcial("missing", 1, 1));
        when(pedidoRepository.findAll()).thenReturn(Flux.just(pedido));
        when(ventaLibreRepository.findAll()).thenReturn(Flux.empty());
        when(detallePedidoRepository.findAll()).thenReturn(Flux.just(detalle(pedido.getId(), "known", 5, "50.00")));
        when(entregaParcialRepository.findAll()).thenReturn(Flux.just(parcial));

        StepVerifier.create(reporteService.ingresosDiariosPorRepartidor())
                .assertNext(filas -> {
                    assertEquals(2, filas.size());
                    ReporteDTO.IngresoDiarioRepartidorDTO atribuida = filas.stream()
                            .filter(fila -> "driver-a".equals(fila.getRepartidorId())).findFirst().orElseThrow();
                    ReporteDTO.IngresoDiarioRepartidorDTO sinDesglose = filas.stream()
                            .filter(fila -> "SIN_DESGLOSE".equals(fila.getRepartidorId())).findFirst().orElseThrow();
                    assertEquals("2026-10-18", atribuida.getFecha());
                    assertEquals("2026-10-19", sinDesglose.getFecha());
                    assertEquals(new BigDecimal("20.00"), atribuida.getIngresosPedidos());
                    assertEquals(new BigDecimal("30.00"), sinDesglose.getIngresosPedidos());
                    assertEquals(1, atribuida.getPedidosEntregados() + sinDesglose.getPedidosEntregados());
                    assertEquals(new BigDecimal("50.00"), filas.stream().map(ReporteDTO.IngresoDiarioRepartidorDTO::getIngresosPedidos)
                            .reduce(BigDecimal.ZERO, BigDecimal::add));
                }).verifyComplete();
    }

    @Test
    void pedidoDivididoEnCambioDeSemanaYMesCuentaCierreUnaVezYCadaEntregaEnSuFecha() {
        Pedido pedido = pedido("split-cross-boundary", "09:00:00Z", "10:00:00Z", null, null);
        pedido.setCreadoEn(Date.from(Instant.parse("2026-10-30T12:00:00Z")));
        pedido.setEntregadoEn(Date.from(Instant.parse("2026-11-02T12:00:00Z")));
        pedido.setEstado(EstadoPedido.ENTREGADO);
        pedido.setModalidadReparto(ModalidadReparto.MULTIPLE);
        pedido.setTotal(new BigDecimal("500.00"));
        pedido.setMetodoPago(MetodoPago.YAPE);
        EntregaParcial domingo = entrega("part-sun", pedido.getId(), "moto-20", "2026-11-01T12:00:00Z",
                new LineaEntregaParcial("bolsa", 20, 20));
        EntregaParcial lunes = entrega("part-mon", pedido.getId(), "moto-30", "2026-11-02T12:00:00Z",
                new LineaEntregaParcial("bolsa", 30, 30));
        when(pedidoRepository.findAll()).thenReturn(Flux.just(pedido));
        when(ventaLibreRepository.findAll()).thenReturn(Flux.empty());
        when(detallePedidoRepository.findAll()).thenReturn(Flux.just(detalle(pedido.getId(), "bolsa", 50, "500.00")));
        when(entregaParcialRepository.findAll()).thenReturn(Flux.just(domingo, lunes));

        StepVerifier.create(reporteService.ingresosDiariosPorRepartidor())
                .assertNext(filas -> {
                    var domingoFila = filas.stream().filter(f -> "2026-11-01".equals(f.getFecha())).findFirst().orElseThrow();
                    var lunesFila = filas.stream().filter(f -> "2026-11-02".equals(f.getFecha()) && "moto-30".equals(f.getRepartidorId())).findFirst().orElseThrow();
                    var cierre = filas.stream().filter(f -> "2026-11-02".equals(f.getFecha()) && "SIN_DESGLOSE".equals(f.getRepartidorId())).findFirst().orElseThrow();
                    assertEquals(0, domingoFila.getPedidosEntregados());
                    assertEquals(1, domingoFila.getEntregasParciales());
                    assertEquals(new BigDecimal("200.00"), domingoFila.getIngresosPedidos());
                    assertEquals(0, lunesFila.getPedidosEntregados());
                    assertEquals(1, lunesFila.getEntregasParciales());
                    assertEquals(new BigDecimal("300.00"), lunesFila.getIngresosPedidos());
                    assertEquals(1, cierre.getPedidosEntregados());
                    assertEquals(1, domingoFila.getCobrosYape());
                    assertEquals(new BigDecimal("200.00"), domingoFila.getIngresosYape());
                    assertEquals(1, lunesFila.getCobrosYape());
                    assertEquals(new BigDecimal("300.00"), lunesFila.getIngresosYape());
                    assertEquals(2, filas.stream().mapToLong(ReporteDTO.IngresoDiarioRepartidorDTO::getEntregasParciales).sum());
                    assertEquals(new BigDecimal("500.00"), filas.stream().map(ReporteDTO.IngresoDiarioRepartidorDTO::getIngresosTotales)
                            .reduce(BigDecimal.ZERO, BigDecimal::add));
                }).verifyComplete();
    }

    @Test
    void separaCobrosPorMetodoYNoCuentaPartesCanceladasNiIngresosNoCobrados() {
        Pedido pedidoDividido = pedido("split-cancelled", "09:00:00Z", null, null, null);
        pedidoDividido.setEstado(EstadoPedido.CANCELADO);
        pedidoDividido.setModalidadReparto(ModalidadReparto.MULTIPLE);
        pedidoDividido.setMetodoPago(MetodoPago.YAPE);
        pedidoDividido.setTotal(new BigDecimal("20.00"));
        EntregaParcial entregada = entrega("split-delivered", pedidoDividido.getId(), "driver-a", "2026-10-20T02:00:00Z",
                new LineaEntregaParcial("unit", 2, 2));
        EntregaParcial cancelada = entrega("split-cancelled-part", pedidoDividido.getId(), "driver-b", "2026-10-20T03:00:00Z",
                new LineaEntregaParcial("unit", 8, 0));
        cancelada.setEstado(EstadoEntregaParcial.CANCELADA);

        Pedido plin = pedido("plin-order", "09:00:00Z", "10:00:00Z", null, null);
        plin.setMetodoPago(MetodoPago.PLIN);
        plin.setTotal(new BigDecimal("15.00"));
        plin.setRepartidorId("driver-b");

        VentaLibre efectivo = new VentaLibre();
        efectivo.setId("cash-sale"); efectivo.setEstado("CONFIRMADA"); efectivo.setMetodoPago(MetodoPago.EFECTIVO);
        efectivo.setRepartidorId("driver-a"); efectivo.setTotal(new BigDecimal("8.00"));
        efectivo.setCreadoEn(fecha("11:00:00Z"));

        when(pedidoRepository.findAll()).thenReturn(Flux.just(pedidoDividido, plin));
        when(ventaLibreRepository.findAll()).thenReturn(Flux.just(efectivo));
        when(detallePedidoRepository.findAll()).thenReturn(Flux.just(detalle(pedidoDividido.getId(), "unit", 10, "20.00")));
        when(entregaParcialRepository.findAll()).thenReturn(Flux.just(entregada, cancelada));

        StepVerifier.create(reporteService.ingresosDiariosPorRepartidor())
                .assertNext(filas -> {
                    var driverA = filas.stream().filter(f -> "driver-a".equals(f.getRepartidorId())).findFirst().orElseThrow();
                    var driverB = filas.stream().filter(f -> "driver-b".equals(f.getRepartidorId())).findFirst().orElseThrow();
                    assertEquals(new BigDecimal("12.00"), driverA.getIngresosTotales());
                    assertEquals(1, driverA.getCobrosEfectivo());
                    assertEquals(new BigDecimal("8.00"), driverA.getIngresosEfectivo());
                    assertEquals(1, driverA.getCobrosYape());
                    assertEquals(new BigDecimal("4.00"), driverA.getIngresosYape());
                    assertEquals(new BigDecimal("15.00"), driverB.getIngresosTotales());
                    assertEquals(1, driverB.getCobrosPlin());
                    assertEquals(new BigDecimal("15.00"), driverB.getIngresosPlin());
                    assertEquals(0, driverB.getCobrosYape());
                    assertEquals(new BigDecimal("27.00"), filas.stream().map(ReporteDTO.IngresoDiarioRepartidorDTO::getIngresosTotales)
                            .reduce(BigDecimal.ZERO, BigDecimal::add));
                }).verifyComplete();
    }

    private DetallePedido detalle(String pedidoId, String productoId, int cantidad, String subtotal) {
        DetallePedido detalle = new DetallePedido();
        detalle.setPedidoId(pedidoId); detalle.setProductoId(productoId); detalle.setCantidad(cantidad);
        detalle.setSubtotal(new BigDecimal(subtotal));
        return detalle;
    }

    private EntregaParcial entrega(String id, String pedidoId, String driverId, String entregadoEn,
                                   LineaEntregaParcial... lineas) {
        EntregaParcial entrega = new EntregaParcial();
        entrega.setId(id); entrega.setPedidoId(pedidoId); entrega.setRepartidorId(driverId);
        entrega.setEstado(EstadoEntregaParcial.ENTREGADA); entrega.setEntregadoEn(Date.from(Instant.parse(entregadoEn)));
        entrega.setProductos(List.of(lineas));
        return entrega;
    }

    private Pedido pedido(
            String id,
            String creadoEn,
            String entregadoEn,
            String llegadaEn,
            String salidaEn
    ) {
        Pedido pedido = new Pedido();
        pedido.setId(id);
        pedido.setRepartidorId("r1");
        pedido.setEstado(EstadoPedido.ENTREGADO);
        pedido.setCreadoEn(fecha(creadoEn));
        pedido.setEntregadoEn(entregadoEn == null ? null : fecha(entregadoEn));
        pedido.setLlegadaEn(llegadaEn == null ? null : fecha(llegadaEn));
        pedido.setHistorialEstados(salidaEn == null
                ? List.of()
                : List.of(new HistorialEstado(EstadoPedido.EN_CAMINO, fecha(salidaEn), "r1", null)));
        return pedido;
    }

    private ConfiguracionEmpresa configuracion(int umbral) {
        ConfiguracionEmpresa configuracion = new ConfiguracionEmpresa();
        configuracion.setUmbralRetrasoMinutos(umbral);
        return configuracion;
    }

    private Date fecha(String hora) {
        return Date.from(Instant.parse("2026-10-19T" + hora));
    }
}
