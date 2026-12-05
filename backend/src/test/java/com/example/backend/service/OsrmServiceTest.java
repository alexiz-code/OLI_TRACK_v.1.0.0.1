package com.example.backend.service;

import com.example.backend.config.OsrmProperties;
import com.example.backend.dto.UbicacionDTO;
import com.example.backend.exception.ApiException;
import com.example.backend.exception.OsrmOperationalException;
import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Ubicacion;
import com.example.backend.repository.RepartidorRepository;
import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.IdToken;
import com.google.auth.oauth2.IdTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.time.Duration;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import com.sun.net.httpserver.HttpServer;
import com.example.backend.model.Vehiculo;
import com.example.backend.repository.VehiculoRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OsrmServiceTest {

    @Test
    void traduceTiposDeVehiculoASusPerfilesValhallaSinAdmitirTiposDesconocidos() {
        assertEquals("motorcycle", OsrmService.perfilVehiculo("MOTO"));
        assertEquals("motorcycle", OsrmService.perfilVehiculo("MOTOCAR"));
        assertEquals("auto", OsrmService.perfilVehiculo("CAMIONETA"));
        assertEquals("auto", OsrmService.perfilVehiculo("CARRO"));
        for (String type : List.of("SEDAN", "SEDÁN", "HATCHBACK", "STATION_WAGON", "STATION WAGON",
                "SUV", "COUPE", "COUPÉ", "MULTIPROPOSITO", "MULTIPROPÓSITO")) {
            assertEquals("auto", OsrmService.perfilVehiculo(type), type);
        }
        org.junit.jupiter.api.Assertions.assertNull(OsrmService.perfilVehiculo("OTRO"));
        org.junit.jupiter.api.Assertions.assertNull(OsrmService.perfilVehiculo(null));
    }

    @Test
    void usaPreferenciaDeAutopistasConfiguradaYConservaElDefault() {
        OsrmProperties properties = new OsrmProperties();
        assertEquals(0.5, properties.getValhallaUseHighways());
        properties.setValhallaUseHighways(0.2);
        assertEquals(0.2, properties.getValhallaUseHighways());
        try (var validatorFactory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = validatorFactory.getValidator();
            properties.setValhallaUseHighways(-0.01);
            org.junit.jupiter.api.Assertions.assertTrue(validator.validate(properties).stream()
                    .anyMatch(error -> error.getPropertyPath().toString().equals("valhallaUseHighways")));
            properties.setValhallaUseHighways(1.01);
            org.junit.jupiter.api.Assertions.assertTrue(validator.validate(properties).stream()
                    .anyMatch(error -> error.getPropertyPath().toString().equals("valhallaUseHighways")));
        }
    }

    @Test
    void convierteRespuestaValhallaEnContratoLeafletConEstimacionBase() {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> requestPath = new AtomicReference<>();
        String shape = encodePolyline6(new double[][]{{-13.16, -74.22}, {-13.15, -74.21}});
        String body = "{\"trip\":{\"summary\":{\"length\":2.5,\"time\":600},"
                + "\"legs\":[{\"shape\":\"" + shape + "\"}]}}";
        ExchangeFunction exchange = request -> {
            method.set(request.method().name());
            requestPath.set(request.url().getPath());
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE).body(body).build());
        };
        WebClient webClient = WebClient.builder().baseUrl("http://localhost:8002")
                .exchangeFunction(exchange).build();
        OsrmProperties properties = new OsrmProperties();
        properties.setEngine("VALHALLA");
        OsrmService service = new OsrmService(webClient, properties, mock(RepartidorRepository.class), null);

        StepVerifier.create(service.calcularRuta(new UbicacionDTO(-13.16, -74.22), new UbicacionDTO(-13.15, -74.21)))
                .assertNext(route -> {
                    assertEquals(2.5, route.distanciaKm());
                    assertEquals(10.0, route.duracionMinutos());
                    assertEquals(2, route.geometria().size());
                    assertEquals(-13.16, route.geometria().get(0).latitud(), 0.000001);
                    assertEquals(-74.21, route.geometria().get(1).longitud(), 0.000001);
                    assertEquals("ESTIMACION_BASE", route.tipoEstimacion());
                }).verifyComplete();
        assertEquals("POST", method.get());
        assertEquals("/route", requestPath.get());
    }

    private static String encodePolyline6(double[][] points) {
        StringBuilder encoded = new StringBuilder();
        long previousLatitude = 0, previousLongitude = 0;
        for (double[] point : points) {
            long latitude = Math.round(point[0] * 1_000_000);
            long longitude = Math.round(point[1] * 1_000_000);
            appendPolylineValue(encoded, latitude - previousLatitude);
            appendPolylineValue(encoded, longitude - previousLongitude);
            previousLatitude = latitude;
            previousLongitude = longitude;
        }
        return encoded.toString();
    }

    private static void appendPolylineValue(StringBuilder output, long value) {
        long encoded = value < 0 ? ~(value << 1) : value << 1;
        while (encoded >= 0x20) {
            output.append((char) ((0x20 | (encoded & 0x1f)) + 63));
            encoded >>= 5;
        }
        output.append((char) (encoded + 63));
    }

    @Test
    void convierteGeometriaGeoJsonYUnidadesDeRuta() {
        AtomicReference<String> requestPath = new AtomicReference<>();
        OsrmService service = service(HttpStatus.OK, """
                {
                  "code":"Ok",
                  "routes":[{"distance":2500,"duration":600,
                    "geometry":{"coordinates":[[-74.22,-13.16],[-74.215,-13.155],[-74.21,-13.15]]}}]
                }
                """, mock(RepartidorRepository.class), requestPath);

        StepVerifier.create(service.calcularRuta(
                        new UbicacionDTO(-13.16, -74.22),
                        new UbicacionDTO(-13.15, -74.21)
                ))
                .assertNext(route -> {
                    assertEquals(2.5, route.distanciaKm());
                    assertEquals(10.0, route.duracionMinutos());
                    assertEquals(3, route.geometria().size());
                    assertEquals(-13.16, route.geometria().get(0).latitud());
                    assertEquals(-74.22, route.geometria().get(0).longitud());
                    assertEquals(-13.155, route.geometria().get(1).latitud());
                    assertEquals(-74.215, route.geometria().get(1).longitud());
                })
                .verifyComplete();

        org.junit.jupiter.api.Assertions.assertTrue(requestPath.get().contains("overview=full"));
        org.junit.jupiter.api.Assertions.assertTrue(requestPath.get().contains("geometries=geojson"));
    }

    @Test
    void comparaPorTiempoOSRMSinAsignarRepartidores() {
        RepartidorRepository repository = mock(RepartidorRepository.class);
        Repartidor lento = repartidor("lento", -13.16, -74.22);
        Repartidor rapido = repartidor("rapido", -13.17, -74.23);
        when(repository.findAll())
                .thenReturn(reactor.core.publisher.Flux.just(lento, rapido));
        OsrmService service = service(HttpStatus.OK, """
                {"code":"Ok","durations":[[900],[300]],"distances":[[4000],[1200]]}
                """, repository, new AtomicReference<>());

        StepVerifier.create(service.compararRepartidores(new UbicacionDTO(-13.15, -74.21)))
                .assertNext(result -> {
                    assertEquals("rapido", result.repartidorRecomendadoId());
                    assertEquals("rapido", result.repartidores().get(0).repartidorId());
                    assertEquals(5.0, result.repartidores().get(0).duracionMinutos());
                    assertEquals("lento", result.repartidores().get(1).repartidorId());
                })
                .verifyComplete();
    }

    @Test
    void calculaDuracionVialDeUnaSecuenciaDeParadas() {
        AtomicReference<String> requestPath = new AtomicReference<>();
        OsrmService service = service(HttpStatus.OK,
                "{\"code\":\"Ok\",\"routes\":[{\"duration\":1800,\"distance\":12000}]}",
                mock(RepartidorRepository.class), requestPath);

        StepVerifier.create(service.calcularDuracionSecuencial(List.of(
                        new UbicacionDTO(-13.16, -74.22),
                        new UbicacionDTO(-13.17, -74.23),
                        new UbicacionDTO(-13.18, -74.24)
                )))
                .assertNext(minutos -> assertEquals(30.0, minutos))
                .verifyComplete();

        assertEquals(true, requestPath.get().contains("-74.22,-13.16;-74.23,-13.17;-74.24,-13.18"));
        assertEquals(true, requestPath.get().contains("overview=false"));
    }

    @Test
    void calculaSecuenciaValhallaConPerfilYOrdenDelVehiculoAunqueOsrmEsteFueraDeServicio() throws Exception {
        AtomicReference<String> payload = new AtomicReference<>();
        String shape = encodePolyline6(new double[][]{{-13.16, -74.22}, {-13.17, -74.23}, {-13.18, -74.24}});
        HttpServer valhalla = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        valhalla.createContext("/route", exchange -> {
            payload.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = ("{\"trip\":{\"summary\":{\"length\":5.0,\"time\":900},"
                    + "\"legs\":[{\"shape\":\"" + shape + "\"}]}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        valhalla.start();
        try {
            OsrmProperties properties = new OsrmProperties();
            properties.setEngine("VALHALLA");
            properties.setBaseUrl("http://127.0.0.1:1"); // OSRM deliberadamente no disponible.
            properties.setValhallaBaseUrl("http://127.0.0.1:" + valhalla.getAddress().getPort());
            properties.setValhallaUseHighways(0.2);
            VehiculoRepository vehicles = mock(VehiculoRepository.class);
            Vehiculo moto = new Vehiculo();
            moto.setId("moto-1");
            moto.setTipo("MOTO");
            when(vehicles.findById("moto-1")).thenReturn(Mono.just(moto));
            Repartidor driver = new Repartidor();
            driver.setId("driver-1");
            driver.setVehiculoId("moto-1");
            OsrmService service = new OsrmService(WebClient.builder().baseUrl("http://127.0.0.1:1").build(),
                    properties, mock(RepartidorRepository.class), null, vehicles,
                    WebClient.builder().baseUrl(properties.getValhallaBaseUrl()).build());

            StepVerifier.create(service.calcularDuracionSecuencial(List.of(
                            new UbicacionDTO(-13.16, -74.22), // GPS vigente del repartidor
                            new UbicacionDTO(-13.17, -74.23), // primera entrega de la cola
                            new UbicacionDTO(-13.18, -74.24)  // nuevo destino
                    ), driver))
                    .assertNext(minutes -> assertEquals(15.0, minutes))
                    .verifyComplete();

            org.junit.jupiter.api.Assertions.assertTrue(payload.get().contains("\"costing\":\"motorcycle\""));
            org.junit.jupiter.api.Assertions.assertTrue(payload.get()
                    .contains("\"motorcycle\":{\"use_highways\":0.2}"), payload.get());
            int first = payload.get().indexOf("-13.16");
            int queued = payload.get().indexOf("-13.17");
            int destination = payload.get().indexOf("-13.18");
            org.junit.jupiter.api.Assertions.assertTrue(first >= 0 && first < queued && queued < destination,
                    "Valhalla debe recibir el GPS, las paradas en orden y el destino nuevo");

            moto.setTipo("CAMIONETA");
            StepVerifier.create(service.calcularDuracionSecuencial(List.of(
                            new UbicacionDTO(-13.16, -74.22), new UbicacionDTO(-13.17, -74.23)), driver))
                    .assertNext(minutes -> assertEquals(15.0, minutes))
                    .verifyComplete();
            org.junit.jupiter.api.Assertions.assertTrue(payload.get().contains("\"costing\":\"auto\""),
                    "Una camioneta debe usar costing auto en la secuencia Valhalla");
            org.junit.jupiter.api.Assertions.assertTrue(payload.get()
                    .contains("\"auto\":{\"use_highways\":0.2}"), payload.get());

            moto.setTipo("HATCHBACK");
            StepVerifier.create(service.calcularDuracionSecuencial(List.of(
                            new UbicacionDTO(-13.16, -74.22), new UbicacionDTO(-13.17, -74.23)), driver))
                    .assertNext(minutes -> assertEquals(15.0, minutes))
                    .verifyComplete();
            org.junit.jupiter.api.Assertions.assertTrue(payload.get().contains("\"costing\":\"auto\""),
                    "Un HATCHBACK registrado debe usar costing auto");
            org.junit.jupiter.api.Assertions.assertTrue(payload.get()
                    .contains("\"auto\":{\"use_highways\":0.2}"), payload.get());
        } finally {
            valhalla.stop(0);
        }
    }

    @Test
    void reportaQueNoHayRutaVial() {
        OsrmService service = service(HttpStatus.OK, "{\"code\":\"NoSegment\"}",
                mock(RepartidorRepository.class), new AtomicReference<>());

        StepVerifier.create(service.calcularRuta(
                        new UbicacionDTO(-13.16, -74.22),
                        new UbicacionDTO(-13.15, -74.21)
                ))
                .expectErrorMatches(error -> error instanceof ApiException exception
                        && exception.getStatus() == HttpStatus.NOT_FOUND)
                .verify();
    }

    @Test
    void ocultaLosDetallesDelErrorDePermisosOSRM() {
        OsrmService service = service(HttpStatus.FORBIDDEN, "{\"error\":\"private detail\"}",
                mock(RepartidorRepository.class), new AtomicReference<>());

        StepVerifier.create(service.calcularRuta(
                        new UbicacionDTO(-13.16, -74.22),
                        new UbicacionDTO(-13.15, -74.21)
                ))
                .expectErrorMatches(error -> error instanceof ApiException exception
                        && exception.getStatus() == HttpStatus.BAD_GATEWAY
                        && "OSRM_AUTH_ERROR".equals(((OsrmOperationalException) exception).getCode())
                        && !((OsrmOperationalException) exception).isRetryable())
                .verify();
    }

    @Test
    void reintentaUnTimeoutTransitorioYConservaSuCodigo() {
        AtomicInteger calls = new AtomicInteger();
        ExchangeFunction exchange = request -> {
            calls.incrementAndGet();
            return Mono.delay(Duration.ofMillis(400)).map(ignored -> ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body("""
                            {"code":"Ok","routes":[{"distance":1000,"duration":60,
                            "geometry":{"coordinates":[[-74.22,-13.16],[-74.21,-13.15]]}}]}
                            """)
                    .build());
        };
        OsrmProperties properties = new OsrmProperties();
        properties.setConnectTimeoutMs(100);
        properties.setResponseTimeoutMs(100);
        properties.setTimeoutMs(1000);
        properties.setRetries(1);
        properties.setRetryBackoffMs(1);
        OsrmService service = new OsrmService(WebClient.builder().baseUrl("http://localhost:5000")
                .exchangeFunction(exchange).build(), properties, mock(RepartidorRepository.class), null, null);

        StepVerifier.create(service.calcularRuta(new UbicacionDTO(-13.16, -74.22),
                        new UbicacionDTO(-13.15, -74.21)))
                .expectErrorMatches(error -> error instanceof OsrmOperationalException operational
                        && "OSRM_TIMEOUT".equals(operational.getCode()) && operational.isRetryable())
                .verify();

        assertEquals(2, calls.get());
    }

    @Test
    void presupuestoTotalOSRMIncluyeIntentosYBackoffSinExtenderElLimiteConfigurado() {
        AtomicInteger calls = new AtomicInteger();
        ExchangeFunction exchange = request -> {
            calls.incrementAndGet();
            return Mono.delay(Duration.ofMillis(200)).map(ignored -> ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body("{\"code\":\"Ok\",\"routes\":[{\"distance\":1,\"duration\":1,"
                            + "\"geometry\":{\"coordinates\":[[-74.22,-13.16],[-74.21,-13.15]]}}]}")
                    .build());
        };
        OsrmProperties properties = new OsrmProperties();
        properties.setConnectTimeoutMs(100);
        properties.setResponseTimeoutMs(100);
        properties.setTimeoutMs(500);
        properties.setRetries(2);
        properties.setRetryBackoffMs(250);
        OsrmService service = new OsrmService(WebClient.builder().baseUrl("http://localhost:5000")
                .exchangeFunction(exchange).build(), properties, mock(RepartidorRepository.class), null, null);
        long startedAt = System.nanoTime();

        StepVerifier.create(service.calcularRuta(new UbicacionDTO(-13.16, -74.22),
                        new UbicacionDTO(-13.15, -74.21)))
                .expectErrorMatches(error -> error instanceof OsrmOperationalException operational
                        && "OSRM_TOTAL_TIMEOUT".equals(operational.getCode()))
                .verify(Duration.ofSeconds(2));

        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
        org.junit.jupiter.api.Assertions.assertTrue(elapsedMs < 900, "el presupuesto excedió el límite con margen");
        org.junit.jupiter.api.Assertions.assertTrue(calls.get() <= 3, "no se permiten intentos fuera del presupuesto");
    }

    @Test
    void usaLaURLCanonicaOSRMComoAudienciaDelIdToken() {
        String audience = "https://osrm-ayacucho-test-nbnprskwlq-uc.a.run.app";
        String token = jwt(audience);
        TestIdTokenCredentials credentials = new TestIdTokenCredentials(token);
        AtomicReference<String> authorization = new AtomicReference<>();
        ExchangeFunction exchange = request -> {
            authorization.set(request.headers().getFirst(HttpHeaders.AUTHORIZATION));
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body("""
                            {"code":"Ok","routes":[{"distance":1000,"duration":60,
                            "geometry":{"coordinates":[[-74.22,-13.16],[-74.21,-13.15]]}}]}
                            """)
                    .build());
        };
        WebClient webClient = WebClient.builder()
                .baseUrl(audience)
                .exchangeFunction(exchange)
                .build();
        OsrmProperties properties = new OsrmProperties();
        properties.setBaseUrl(audience + "/");
        properties.setIamEnabled(true);
        OsrmService service = new OsrmService(
                webClient, properties, mock(RepartidorRepository.class), credentials
        );

        StepVerifier.create(service.calcularRuta(
                        new UbicacionDTO(-13.16, -74.22),
                        new UbicacionDTO(-13.15, -74.21)
                ))
                .expectNextCount(1)
                .verifyComplete();

        assertEquals(audience, credentials.audience.get());
        assertEquals("Bearer " + token, authorization.get());
    }

    @Test
    void rechazaCoordenadasNoFinitasAntesDeConsultarOSRM() {
        OsrmService service = service(HttpStatus.OK, "{}",
                mock(RepartidorRepository.class), new AtomicReference<>());
        assertThrows(ApiException.class, () -> service.calcularRuta(
                new UbicacionDTO(Double.NaN, -74.22),
                new UbicacionDTO(-13.15, -74.21)
        ));
    }

    private static Repartidor repartidor(String id, double latitude, double longitude) {
        Repartidor repartidor = new Repartidor();
        repartidor.setId(id);
        repartidor.setActivo(true);
        repartidor.setEstado(EstadoRepartidor.DISPONIBLE);
        repartidor.setUbicacionActual(new Ubicacion(latitude, longitude));
        return repartidor;
    }

    private static String jwt(String audience) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString(
                "{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = encoder.encodeToString(
                ("{\"aud\":\"" + audience + "\",\"exp\":4102444800}").getBytes(StandardCharsets.UTF_8));
        String signature = encoder.encodeToString("signature".getBytes(StandardCharsets.UTF_8));
        return header + "." + payload + "." + signature;
    }

    private static OsrmService service(
            HttpStatus status,
            String body,
            RepartidorRepository repository,
            AtomicReference<String> requestPath
    ) {
        ExchangeFunction exchange = request -> {
            requestPath.set(request.url().toString());
            return Mono.just(ClientResponse.create(status)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(body)
                    .build());
        };
        WebClient webClient = WebClient.builder()
                .baseUrl("http://localhost:5000")
                .exchangeFunction(exchange)
                .build();
        OsrmProperties properties = new OsrmProperties();
        return new OsrmService(webClient, properties, repository, null);
    }

    private static final class TestIdTokenCredentials
            extends GoogleCredentials implements IdTokenProvider {

        private final String token;
        private final AtomicReference<String> audience = new AtomicReference<>();

        private TestIdTokenCredentials(String token) {
            this.token = token;
        }

        @Override
        public IdToken idTokenWithAudience(
                String targetAudience,
                List<IdTokenProvider.Option> options
        ) throws java.io.IOException {
            audience.set(targetAudience);
            return IdToken.create(token);
        }

        @Override
        public AccessToken refreshAccessToken() {
            return new AccessToken("test-access-token", new Date(4102444800000L));
        }
    }
}
