package com.example.backend.service;

import com.example.backend.config.OsrmProperties;
import com.example.backend.dto.CompararRepartidoresDTO;
import com.example.backend.dto.RutaDTO;
import com.example.backend.dto.UbicacionDTO;
import com.example.backend.exception.ApiException;
import com.example.backend.exception.OsrmOperationalException;
import com.example.backend.model.EstadoRepartidor;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.util.GpsElegibilidad;
import com.example.backend.model.Repartidor;
import com.example.backend.model.Ubicacion;
import com.example.backend.repository.RepartidorRepository;
import com.example.backend.repository.VehiculoRepository;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.IdTokenCredentials;
import com.google.auth.oauth2.IdTokenProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.retry.Retry;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.Locale;
import java.util.Map;
import java.time.ZoneId;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import reactor.core.publisher.Flux;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;

@Service
public class OsrmService {

    private static final Logger log = LoggerFactory.getLogger(OsrmService.class);

    private final WebClient webClient;
    private final WebClient valhallaWebClient;
    private final OsrmProperties properties;
    @org.springframework.beans.factory.annotation.Value("${app.pedidos.gps-max-age-minutes:10}")
    private long gpsMaxAgeMinutes = 10;
    private final RepartidorRepository repartidorRepository;
    private final VehiculoRepository vehiculoRepository;
    private final IdTokenCredentials idTokenCredentials;

    public OsrmService(
            WebClient osrmWebClient,
            OsrmProperties properties,
            RepartidorRepository repartidorRepository,
            GoogleCredentials googleCredentials
    ) {
        this(osrmWebClient, properties, repartidorRepository, googleCredentials, null);
    }

    public OsrmService(WebClient osrmWebClient, OsrmProperties properties, RepartidorRepository repartidorRepository,
                       GoogleCredentials googleCredentials, VehiculoRepository vehiculoRepository) {
        this(osrmWebClient, properties, repartidorRepository, googleCredentials, vehiculoRepository, osrmWebClient);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public OsrmService(@Qualifier("osrmWebClient") WebClient osrmWebClient, OsrmProperties properties,
                       RepartidorRepository repartidorRepository, GoogleCredentials googleCredentials,
                       VehiculoRepository vehiculoRepository,
                       @Qualifier("valhallaWebClient") WebClient valhallaWebClient) {
        this.webClient = osrmWebClient;
        this.valhallaWebClient = valhallaWebClient;
        this.properties = properties;
        this.repartidorRepository = repartidorRepository;
        this.vehiculoRepository = vehiculoRepository;
        this.idTokenCredentials = createIdTokenCredentials(properties, googleCredentials);
    }

    public Mono<RutaDTO> calcularRuta(UbicacionDTO origen, UbicacionDTO destino) {
        return calcularRuta(origen, destino, "auto");
    }

    private Mono<RutaDTO> calcularRuta(UbicacionDTO origen, UbicacionDTO destino, String profile) {
        validarCoordenadas(origen);
        validarCoordenadas(destino);

        if (usaValhalla()) return calcularRutaValhalla(origen, destino, profile);

        String coordinates = punto(origen) + ";" + punto(destino);
        String path = "/route/v1/driving/" + coordinates
                + "?overview=full&geometries=geojson&steps=false";

        return get(path).map(response -> {
            validarRespuestaOk(response, "No existe una ruta entre estos puntos.");
            JsonNode route = response.path("routes").path(0);
            JsonNode geometry = route.path("geometry").path("coordinates");
            if (!route.isObject() || !geometry.isArray() || geometry.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "OSRM devolvió una ruta incompleta.");
            }

            List<RutaDTO.CoordenadaDTO> points = new ArrayList<>(geometry.size());
            for (JsonNode coordinate : geometry) {
                if (!coordinate.isArray() || coordinate.size() < 2
                        || !coordinate.get(0).isNumber() || !coordinate.get(1).isNumber()) {
                    throw new ApiException(HttpStatus.BAD_GATEWAY, "OSRM devolvió una geometría inválida.");
                }
                points.add(new RutaDTO.CoordenadaDTO(
                        coordinate.get(1).asDouble(),
                        coordinate.get(0).asDouble()
                ));
            }

            return new RutaDTO(
                    "OK",
                    route.path("distance").asDouble() / 1000.0,
                    route.path("duration").asDouble() / 60.0,
                    List.copyOf(points),
                    null
            );
        });
    }

    /** Calcula desde el GPS de un repartidor usando el perfil de su vehículo registrado. */
    public Mono<RutaDTO> calcularRutaParaRepartidor(UbicacionDTO origen, UbicacionDTO destino, Repartidor repartidor) {
        if (vehiculoRepository == null || repartidor.getVehiculoId() == null || repartidor.getVehiculoId().isBlank()) {
            return Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "No se puede identificar el tipo de vehículo del repartidor para calcular la ruta."));
        }
        return vehiculoRepository.findById(repartidor.getVehiculoId())
                .switchIfEmpty(Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "El vehículo asignado no existe; no se puede elegir un perfil de ruta.")))
                .flatMap(vehiculo -> {
                    String profile = perfilVehiculo(vehiculo.getTipo());
                    if (profile == null) return Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "Tipo de vehículo no compatible con rutas: " + vehiculo.getTipo()));
                    return calcularRuta(origen, destino, profile);
                });
    }

    static String perfilVehiculo(String tipo) {
        if (tipo == null) return null;
        return switch (tipo.trim().toUpperCase(Locale.ROOT)) {
            case "MOTO", "MOTOCICLETA", "MOTORCYCLE", "MOTOCAR" -> "motorcycle";
            case "CARRO", "AUTO", "AUTOMOVIL", "AUTOMÓVIL", "CAMIONETA", "CAR",
                    "SEDAN", "SEDÁN", "HATCHBACK", "STATION WAGON", "STATION_WAGON", "SUV",
                    "COUPE", "COUPÉ", "MULTIPROPOSITO", "MULTIPROPÓSITO" -> "auto";
            default -> null;
        };
    }

    private boolean usaValhalla() {
        return "VALHALLA".equalsIgnoreCase(properties.getEngine());
    }

    private Mono<RutaDTO> calcularRutaValhalla(UbicacionDTO origen, UbicacionDTO destino, String profile) {
        Map<String, Object> payload = valhallaPayload(List.of(
                        Map.of("lat", origen.getLatitud(), "lon", origen.getLongitud(), "type", "break"),
                        Map.of("lat", destino.getLatitud(), "lon", destino.getLongitud(), "type", "break")), profile);
        return valhallaWebClient.post().uri("/route").contentType(MediaType.APPLICATION_JSON).bodyValue(payload)
                .exchangeToMono(response -> {
                    if (response.statusCode().is5xxServerError()) {
                        return Mono.error(new OsrmOperationalException("ROUTING_NO_DISPONIBLE",
                                HttpStatus.BAD_GATEWAY, "El servicio Valhalla no está disponible temporalmente.", true));
                    }
                    return response.bodyToMono(JsonNode.class).switchIfEmpty(Mono.error(
                            new ApiException(HttpStatus.BAD_GATEWAY, "Valhalla devolvió una respuesta vacía.")));
                })
                .timeout(Duration.ofMillis(properties.getValhallaTimeoutMs()))
                .onErrorMap(error -> !(error instanceof ApiException), error ->
                        new OsrmOperationalException("ROUTING_NO_DISPONIBLE", HttpStatus.BAD_GATEWAY,
                                "El servicio Valhalla no está disponible temporalmente.", true))
                .map(response -> convertirRutaValhalla(response, profile));
    }

    /** Construye una solicitud Valhalla única para rutas simples y secuencias de cola. */
    private Map<String, Object> valhallaPayload(List<Map<String, Object>> locations, String profile) {
        String localDeparture = LocalDateTime.now(ZoneId.of(properties.getTimezone()))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
        return Map.of(
                "locations", locations,
                "costing", profile,
                "costing_options", Map.of(profile, Map.of("use_highways", properties.getValhallaUseHighways())),
                "units", "kilometers",
                "date_time", Map.of("type", 1, "value", localDeparture));
    }

    private RutaDTO convertirRutaValhalla(JsonNode response, String profile) {
        if (response.has("error_code") || !response.path("trip").isObject()) {
            String error = response.path("error").asText("");
            String normalized = error.toLowerCase(Locale.ROOT);
            int errorCode = response.path("error_code").asInt(-1);
            if (normalized.contains("no data found") || normalized.contains("no suitable edges")) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Destino fuera de la cobertura vial de Valhalla.");
            }
            if (normalized.contains("no path") || normalized.contains("unconnected regions")
                    || errorCode == 170 || errorCode == 442) {
                throw new ApiException(HttpStatus.NOT_FOUND, "No se encontró una ruta vial conectada entre estos puntos.");
            }
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Valhalla no pudo calcular la ruta solicitada.");
        }
        JsonNode summary = response.path("trip").path("summary");
        JsonNode legs = response.path("trip").path("legs");
        if (!summary.path("length").isNumber() || !summary.path("time").isNumber()
                || !legs.isArray() || legs.isEmpty() || !legs.path(0).path("shape").isTextual()) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Valhalla devolvió una ruta incompleta.");
        }
        List<RutaDTO.CoordenadaDTO> geometry = decodePolyline6(legs.path(0).path("shape").asText());
        if (geometry.size() < 2) throw new ApiException(HttpStatus.BAD_GATEWAY, "Valhalla devolvió una geometría vacía.");
        return new RutaDTO("OK", summary.path("length").asDouble(), summary.path("time").asDouble() / 60.0,
                List.copyOf(geometry), null, "ESTIMACION_BASE");
    }

    private List<RutaDTO.CoordenadaDTO> decodePolyline6(String encoded) {
        List<RutaDTO.CoordenadaDTO> points = new ArrayList<>();
        int index = 0, latitude = 0, longitude = 0;
        while (index < encoded.length()) {
            int[] decodedLat = decodeValue(encoded, index); index = decodedLat[1]; latitude += decodedLat[0];
            int[] decodedLon = decodeValue(encoded, index); index = decodedLon[1]; longitude += decodedLon[0];
            points.add(new RutaDTO.CoordenadaDTO(latitude / 1_000_000d, longitude / 1_000_000d));
        }
        return points;
    }

    private int[] decodeValue(String encoded, int start) {
        int result = 0, shift = 0, index = start, value;
        do {
            if (index >= encoded.length()) throw new ApiException(HttpStatus.BAD_GATEWAY, "Valhalla devolvió una geometría inválida.");
            value = encoded.charAt(index++) - 63;
            result |= (value & 0x1f) << shift; shift += 5;
        } while (value >= 0x20);
        return new int[]{(result & 1) != 0 ? ~(result >> 1) : (result >> 1), index};
    }

    public Mono<Double> calcularDuracionSecuencial(List<UbicacionDTO> paradas) {
        return calcularDuracionSecuencial(paradas, "auto");
    }

    /** Calcula el recorrido completo de la cola con el motor y perfil del vehículo asignado. */
    public Mono<Double> calcularDuracionSecuencial(List<UbicacionDTO> paradas, Repartidor repartidor) {
        if (!usaValhalla()) return calcularDuracionSecuencial(paradas, "auto");
        if (vehiculoRepository == null || repartidor == null
                || repartidor.getVehiculoId() == null || repartidor.getVehiculoId().isBlank()) {
            return Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "No se puede identificar el vehículo del repartidor para calcular la secuencia de entregas."));
        }
        return vehiculoRepository.findById(repartidor.getVehiculoId())
                .switchIfEmpty(Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "El vehículo asignado no existe; no se puede elegir un perfil de ruta.")))
                .flatMap(vehiculo -> {
                    String profile = perfilVehiculo(vehiculo.getTipo());
                    if (profile == null) return Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "Tipo de vehículo no compatible con rutas: " + vehiculo.getTipo()));
                    return calcularDuracionSecuencial(paradas, profile);
                });
    }

    private Mono<Double> calcularDuracionSecuencial(List<UbicacionDTO> paradas, String profile) {
        if (paradas == null || paradas.size() < 2) {
            return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "Se requieren al menos dos puntos para calcular la ruta."));
        }
        paradas.forEach(OsrmService::validarCoordenadas);
        if (usaValhalla()) {
            List<Map<String, Object>> locations = paradas.stream()
                    .map(point -> Map.<String, Object>of("lat", point.getLatitud(), "lon", point.getLongitud(), "type", "break"))
                    .toList();
            Map<String, Object> payload = valhallaPayload(locations, profile);
            return valhallaWebClient.post().uri("/route").contentType(MediaType.APPLICATION_JSON).bodyValue(payload)
                    .exchangeToMono(response -> {
                        if (response.statusCode().is5xxServerError()) return Mono.error(new OsrmOperationalException(
                                "ROUTING_NO_DISPONIBLE", HttpStatus.BAD_GATEWAY,
                                "El servicio Valhalla no está disponible temporalmente.", true));
                        return response.bodyToMono(JsonNode.class).switchIfEmpty(Mono.error(
                                new ApiException(HttpStatus.BAD_GATEWAY, "Valhalla devolvió una respuesta vacía.")));
                    })
                    .timeout(Duration.ofMillis(properties.getValhallaTimeoutMs()))
                    .onErrorMap(error -> !(error instanceof ApiException)
                                    && !(error instanceof OsrmOperationalException), error ->
                            new OsrmOperationalException("ROUTING_NO_DISPONIBLE", HttpStatus.BAD_GATEWAY,
                                    "El servicio Valhalla no está disponible temporalmente.", true))
                    .map(response -> {
                        if (response.has("error_code") || !response.path("trip").isObject()
                                || !response.path("trip").path("summary").path("time").isNumber()) {
                            throw new ApiException(HttpStatus.NOT_FOUND, "Valhalla no pudo calcular la secuencia de entregas.");
                        }
                        return response.path("trip").path("summary").path("time").asDouble() / 60.0;
                    });
        }
        String coordinates = paradas.stream().map(point -> OsrmService.punto(point)).collect(Collectors.joining(";"));
        String path = "/route/v1/driving/" + coordinates + "?overview=false&steps=false";
        return get(path).map(response -> {
            validarRespuestaOk(response, "OSRM no pudo calcular la secuencia de entregas.");
            JsonNode route = response.path("routes").path(0);
            if (!route.isObject() || !route.path("duration").isNumber()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "OSRM devolvió una duración de ruta inválida.");
            }
            return route.path("duration").asDouble() / 60.0;
        });
    }

    public Mono<CompararRepartidoresDTO> compararRepartidores(UbicacionDTO destino) {
        validarCoordenadas(destino);

        return repartidorRepository.findAll()
                .filter(repartidor -> repartidor.getEstado() == EstadoRepartidor.DISPONIBLE
                        || repartidor.getEstado() == EstadoRepartidor.EN_RUTA)
                .filter(Repartidor::isActivo)
                .filter(repartidor -> GpsElegibilidad.ubicacionReciente(
                        repartidor.getUbicacionActual(), gpsMaxAgeMinutes))
                .filterWhen(repartidor -> {
                    if (vehiculoRepository == null) return Mono.just(true);
                    if (repartidor.getVehiculoId() == null) return Mono.just(false);
                    return vehiculoRepository.findById(repartidor.getVehiculoId())
                            .map(vehiculo -> vehiculo.isActivo()
                                    && repartidor.getId().equals(vehiculo.getRepartidorId())
                                    && EstadoOperativoVehiculo.permiteAsignacion(vehiculo.getEstadoOperativo()))
                            .defaultIfEmpty(false);
                })
                .take((long) properties.getMaxTableCandidates() + 1)
                .collectList()
                .flatMap(repartidores -> {
                    if (repartidores.isEmpty()) {
                        return Mono.just(new CompararRepartidoresDTO("SIN_REPARTIDORES", null, List.of()));
                    }
                    if (repartidores.size() > properties.getMaxTableCandidates()) {
                        return Mono.error(new ApiException(
                                HttpStatus.PAYLOAD_TOO_LARGE,
                                "Hay demasiados repartidores disponibles para una sola comparación."
                        ));
                    }

                    if (usaValhalla()) return compararConValhalla(repartidores, destino);

                    String origins = repartidores.stream()
                            .map(repartidor -> punto(repartidor.getUbicacionActual()))
                            .reduce((first, second) -> first + ";" + second)
                            .orElseThrow();
                    String sources = IntStream.range(0, repartidores.size())
                            .mapToObj(Integer::toString)
                            .collect(Collectors.joining(";"));
                    String path = "/table/v1/driving/" + origins + ";" + punto(destino)
                            + "?sources=" + sources
                            + "&destinations=" + repartidores.size()
                            + "&annotations=duration,distance";

                    return get(path).map(response -> convertirComparacion(response, repartidores));
                });
    }

    private Mono<CompararRepartidoresDTO> compararConValhalla(List<Repartidor> repartidores, UbicacionDTO destino) {
        return Flux.fromIterable(repartidores)
                .concatMap(repartidor -> calcularRutaParaRepartidor(
                                new UbicacionDTO(repartidor.getUbicacionActual().getLatitud(),
                                        repartidor.getUbicacionActual().getLongitud()), destino, repartidor)
                        .map(ruta -> new CompararRepartidoresDTO.ResultadoRepartidorDTO(repartidor.getId(), "OK",
                                ruta.distanciaKm(), ruta.duracionMinutos(), ruta.tipoEstimacion()))
                        .onErrorResume(ApiException.class, error -> {
                            String state = error.getStatus() == HttpStatus.NOT_FOUND
                                    ? (error.getMessage().toLowerCase(Locale.ROOT).contains("fuera de la cobertura")
                                            ? "DESTINO_FUERA_COBERTURA" : "SIN_RUTA")
                                    : error.getStatus() == HttpStatus.UNPROCESSABLE_ENTITY ? "VEHICULO_NO_COMPATIBLE" : null;
                            if (state == null) return Mono.error(error);
                            return Mono.just(new CompararRepartidoresDTO.ResultadoRepartidorDTO(
                                    repartidor.getId(), state, null, null, "ESTIMACION_BASE"));
                        }))
                .collectList()
                .map(results -> {
                    results.sort(Comparator.comparing(CompararRepartidoresDTO.ResultadoRepartidorDTO::duracionMinutos,
                            Comparator.nullsLast(Comparator.naturalOrder())));
                    String recommended = results.stream().filter(result -> "OK".equals(result.estado()))
                            .map(CompararRepartidoresDTO.ResultadoRepartidorDTO::repartidorId).findFirst().orElse(null);
                    return new CompararRepartidoresDTO(recommended == null ? "SIN_RUTAS" : "OK", recommended,
                            List.copyOf(results));
                });
    }

    private CompararRepartidoresDTO convertirComparacion(JsonNode response, List<Repartidor> repartidores) {
        validarRespuestaOk(response, "OSRM no pudo comparar los repartidores.");
        JsonNode durations = response.path("durations");
        JsonNode distances = response.path("distances");
        if (!durations.isArray() || durations.size() != repartidores.size()
                || !distances.isArray() || distances.size() != repartidores.size()) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "OSRM devolvió una matriz de tiempos inválida.");
        }

        List<CompararRepartidoresDTO.ResultadoRepartidorDTO> results = new ArrayList<>();
        for (int index = 0; index < repartidores.size(); index++) {
            JsonNode duration = durations.path(index).path(0);
            JsonNode distance = distances.path(index).path(0);
            boolean reachable = duration.isNumber() && distance.isNumber();
            results.add(new CompararRepartidoresDTO.ResultadoRepartidorDTO(
                    repartidores.get(index).getId(),
                    reachable ? "OK" : "SIN_RUTA",
                    reachable ? distance.asDouble() / 1000.0 : null,
                    reachable ? duration.asDouble() / 60.0 : null
            ));
        }

        results.sort(Comparator.comparing(
                CompararRepartidoresDTO.ResultadoRepartidorDTO::duracionMinutos,
                Comparator.nullsLast(Comparator.naturalOrder())
        ));
        String recommendation = results.stream()
                .filter(result -> "OK".equals(result.estado()))
                .map(CompararRepartidoresDTO.ResultadoRepartidorDTO::repartidorId)
                .findFirst()
                .orElse(null);

        return new CompararRepartidoresDTO(
                recommendation == null ? "SIN_RUTAS" : "OK",
                recommendation,
                List.copyOf(results)
        );
    }

    private Mono<JsonNode> get(String path) {
        String endpoint = path.startsWith("/table/") ? "table" : "route";
        long startedAt = System.nanoTime();
        WebClient.RequestHeadersSpec<?> request = webClient.get().uri(path);
        Mono<JsonNode> response;
        if (idTokenCredentials == null) {
            response = enviar(request);
        } else {
            response = Mono.fromCallable(() -> {
                        idTokenCredentials.refreshIfExpired();
                        return idTokenCredentials.getAccessToken().getTokenValue();
                    })
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(token -> enviar(request.headers(headers -> headers.setBearerAuth(token))));
        }

        int intentosMaximos = properties.getRetries() + 1;
        long timeoutTotalMs = Math.max(100L, properties.getTimeoutMs());
        long backoffMaxMs = properties.getRetries() == 0 ? 1L
                : Math.max(1L, Math.min(properties.getRetryBackoffMs(),
                        timeoutTotalMs / (2L * intentosMaximos)));
        long presupuestoIntentoMs = Math.max(1L,
                (timeoutTotalMs - properties.getRetries() * backoffMaxMs) / intentosMaximos);
        long timeoutTransporteMs = properties.getConnectTimeoutMs() + properties.getResponseTimeoutMs() + 100L;
        long intentoTimeoutMs = Math.min(timeoutTransporteMs, presupuestoIntentoMs);
        return response
                .timeout(Duration.ofMillis(intentoTimeoutMs))
                .onErrorMap(TimeoutException.class, error ->
                        new OsrmOperationalException("OSRM_TIMEOUT", HttpStatus.GATEWAY_TIMEOUT,
                                "OSRM excedió el tiempo total permitido.", true))
                .onErrorMap(error -> !(error instanceof ApiException), error -> {
                    String className = error.getClass().getSimpleName();
                    String code = className.contains("Connect") ? "OSRM_CONNECT_TIMEOUT"
                            : className.contains("ReadTimeout") ? "OSRM_RESPONSE_TIMEOUT"
                            : "OSRM_NO_DISPONIBLE";
                    log.debug("Falló OSRM endpoint={} causa={}", endpoint, code);
                    return new OsrmOperationalException(code, HttpStatus.BAD_GATEWAY,
                            "El motor OSRM no está disponible temporalmente.", true);
                })
                .retryWhen(Retry.backoff(properties.getRetries(), Duration.ofMillis(backoffMaxMs))
                        .maxBackoff(Duration.ofMillis(backoffMaxMs))
                        .filter(error -> error instanceof OsrmOperationalException operational
                                && operational.isRetryable())
                        .doBeforeRetry(signal -> log.debug("Reintentando OSRM endpoint={} causa={} intento={}",
                                endpoint, codigoFallo(signal.failure()), signal.totalRetries() + 1)))
                .onErrorMap(reactor.core.Exceptions::isRetryExhausted,
                        error -> error.getCause() == null ? error : error.getCause())
                .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                .onErrorMap(TimeoutException.class, error -> new OsrmOperationalException(
                        "OSRM_TOTAL_TIMEOUT", HttpStatus.GATEWAY_TIMEOUT,
                        "OSRM excedió el tiempo total permitido para los reintentos.", true))
                .doFinally(signal -> log.debug("OSRM endpoint={} resultado={} latenciaMs={}", endpoint, signal,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)));
    }

    private String codigoFallo(Throwable error) {
        return error instanceof OsrmOperationalException operational ? operational.getCode() : "OSRM_NO_DISPONIBLE";
    }

    private Mono<JsonNode> enviar(WebClient.RequestHeadersSpec<?> request) {
        return request.retrieve()
                .onStatus(HttpStatusCode::isError, response -> {
                    int status = response.statusCode().value();
                    log.warn("OSRM rechazó la solicitud con HTTP {}.", status);
                    if (response.statusCode().is5xxServerError() || status == 429) {
                        return Mono.error(new OsrmOperationalException("OSRM_NO_DISPONIBLE",
                                HttpStatus.BAD_GATEWAY, "OSRM no está disponible temporalmente.", true));
                    }
                    if (status == 401 || status == 403) {
                        return Mono.error(new OsrmOperationalException("OSRM_AUTH_ERROR",
                                HttpStatus.BAD_GATEWAY, "OSRM rechazó la autenticación del servicio.", false));
                    }
                    return Mono.error(new ApiException(HttpStatus.BAD_GATEWAY,
                            "El motor OSRM rechazó la solicitud (HTTP " + status + ")."));
                })
                .bodyToMono(JsonNode.class)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.BAD_GATEWAY,
                        "El motor OSRM devolvió una respuesta vacía."
                )));
    }

    private void validarRespuestaOk(JsonNode response, String noRouteMessage) {
        String code = response.path("code").asText();
        if ("NoRoute".equals(code) || "NoTable".equals(code) || "NoSegment".equals(code)) {
            throw new ApiException(HttpStatus.NOT_FOUND, noRouteMessage);
        }
        if (!"Ok".equals(code)) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "OSRM devolvió un error al calcular la ruta.");
        }
    }

    private static IdTokenCredentials createIdTokenCredentials(
            OsrmProperties properties,
            GoogleCredentials credentials
    ) {
        if (!properties.isIamEnabled()) {
            return null;
        }
        URI serviceUri = URI.create(properties.getBaseUrl());
        if (!"https".equalsIgnoreCase(serviceUri.getScheme())
                || serviceUri.getHost() == null
                || (serviceUri.getRawPath() != null
                        && !serviceUri.getRawPath().isEmpty()
                        && !"/".equals(serviceUri.getRawPath()))
                || serviceUri.getRawQuery() != null
                || serviceUri.getRawFragment() != null) {
            throw new IllegalStateException(
                    "OSRM_BASE_URL debe ser una URL HTTPS válida cuando OSRM_IAM_ENABLED=true."
            );
        }
        if (!(credentials instanceof IdTokenProvider provider)) {
            throw new IllegalStateException(
                    "Las credenciales ADC no pueden emitir ID tokens para OSRM; usa la identidad de runtime de Cloud Run."
            );
        }
        return IdTokenCredentials.newBuilder()
                .setIdTokenProvider(provider)
                .setTargetAudience(properties.getBaseUrl().replaceAll("/+$", ""))
                .build();
    }

    private static void validarCoordenadas(UbicacionDTO location) {
        if (location == null || !coordenadasValidas(location.getLatitud(), location.getLongitud())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Las coordenadas no son válidas.");
        }
    }

    private static boolean coordenadasValidas(Ubicacion location) {
        return location != null && coordenadasValidas(location.getLatitud(), location.getLongitud());
    }

    private static boolean coordenadasValidas(Double latitude, Double longitude) {
        return latitude != null && longitude != null
                && Double.isFinite(latitude) && Double.isFinite(longitude)
                && latitude >= -90 && latitude <= 90
                && longitude >= -180 && longitude <= 180;
    }

    private static String punto(UbicacionDTO point) {
        return point.getLongitud() + "," + point.getLatitud();
    }

    private static String punto(Ubicacion point) {
        return point.getLongitud() + "," + point.getLatitud();
    }
}
