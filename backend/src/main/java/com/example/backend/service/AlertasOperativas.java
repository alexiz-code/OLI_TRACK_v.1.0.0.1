package com.example.backend.service;

import com.example.backend.config.OsrmProperties;
import com.example.backend.model.*;
import com.example.backend.repository.EntregaParcialRepository;
import com.example.backend.repository.PedidoRepository;
import com.example.backend.util.ReactiveFirebase;
import com.google.cloud.firestore.Firestore;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class AlertasOperativas {
    public record Alerta(String id, String tipo, String referencia, String mensaje, Date desde) {}
    private record Condicion(String id, String tipo, String referencia, String mensaje) {}
    private final Firestore firestore;
    private final PedidoRepository pedidos;
    private final EntregaParcialRepository entregas;
    private final WebClient valhalla;
    private final OsrmProperties rutas;
    private final boolean habilitadas;
    private final int acumulados;
    private final int gracia;
    private final int sinEta;
    private final int timeout;
    private final int antiguedadMinima;
    private final AtomicBoolean evaluando = new AtomicBoolean();

    public AlertasOperativas(Firestore firestore, PedidoRepository pedidos, EntregaParcialRepository entregas,
            @Qualifier("valhallaWebClient") WebClient valhalla, OsrmProperties rutas,
            @Value("${app.alertas.operativas.habilitadas:false}") boolean habilitadas,
            @Value("${app.alertas.operativas.pedidos-ruta:3}") int acumulados,
            @Value("${app.alertas.operativas.gracia-eta-min:15}") int gracia,
            @Value("${app.alertas.operativas.sin-eta-min:90}") int sinEta,
            @Value("${app.alertas.operativas.sonda-ms:3000}") int timeout,
            @Value("${app.alertas.operativas.espera-ruta-min:5}") int antiguedadMinima) {
        this.firestore = firestore;
        this.pedidos = pedidos;
        this.entregas = entregas;
        this.valhalla = valhalla;
        this.rutas = rutas;
        this.habilitadas = habilitadas;
        this.acumulados = Math.max(1, acumulados);
        this.gracia = Math.max(0, gracia);
        this.sinEta = Math.max(1, sinEta);
        this.timeout = Math.max(100, timeout);
        this.antiguedadMinima = Math.max(0, antiguedadMinima);
    }

    @Scheduled(initialDelayString = "${app.alertas.operativas.intervalo-ms:60000}",
            fixedDelayString = "${app.alertas.operativas.intervalo-ms:60000}")
    public void evaluar() {
        if (!habilitadas || !evaluando.compareAndSet(false, true)) return;
        Mono.defer(this::actualizar).doFinally(senal -> evaluando.set(false))
                .subscribe(ignorado -> {}, error -> LoggerFactory.getLogger(getClass())
                .warn("No se pudo evaluar alertas operativas", error));
    }

    private Mono<Boolean> valhallaNoDisponible() {
        if (!"VALHALLA".equalsIgnoreCase(rutas.getEngine())) return Mono.just(false);
        return valhalla.get().uri("/status").retrieve().toBodilessEntity().map(r -> false)
                .timeout(Duration.ofMillis(timeout)).onErrorReturn(true);
    }

    public Mono<Void> actualizar() {
        return Mono.zip(valhallaNoDisponible(), pedidos.findAll().collectList(),
                entregas.findByField("estado", EstadoEntregaParcial.EN_CAMINO.name()).collectList())
                .flatMap(t -> {
                    Instant ahora = Instant.now();
                    List<Condicion> condiciones = new ArrayList<>();
                    if (t.getT1()) condiciones.add(new Condicion("valhalla", "VALHALLA_NO_DISPONIBLE", "",
                            "Valhalla no respondió correctamente a la sonda local del motor."));
                    var espera = t.getT2().stream().filter(ColaOperativa::vigente)
                            .filter(p -> "ESPERANDO_RUTA".equals(p.getEstadoAsignacion()))
                            .filter(p -> p.getCreadoEn() != null && !p.getCreadoEn().toInstant().isAfter(ahora.minusSeconds(60L * antiguedadMinima)))
                            .count();
                    if (espera >= acumulados) condiciones.add(new Condicion("cola-ruta", "PEDIDOS_ESPERANDO_RUTA", "",
                            espera + " pedidos en ESPERANDO_RUTA."));
                    for (Pedido p : t.getT2()) {
                        if (p.getEstado() != EstadoPedido.EN_CAMINO || p.getModalidadReparto() == ModalidadReparto.MULTIPLE) continue;
                        Date inicio = OperacionesService.lista(p.getHistorialEstados()).stream()
                                .filter(h -> h.getEstado() == EstadoPedido.EN_CAMINO && h.getFecha() != null)
                                .map(HistorialEstado::getFecha).max(Comparator.naturalOrder()).orElse(null);
                        if (vencida(ahora, inicio, p.getAsignadoEn(), p.getEtaRutaMinutos()))
                            condiciones.add(vencida("pedido-" + p.getId(), p.getId()));
                    }
                    for (EntregaParcial e : t.getT3()) {
                        if (vencida(ahora, e.getInicioOperativoEn(), e.getAsignadoEn(), e.getTiempoEstimadoMinutos()))
                            condiciones.add(vencida("entrega-" + e.getId(), e.getId()));
                    }
                    return persistir(condiciones, ahora);
                });
    }

    private Condicion vencida(String id, String referencia) {
        return new Condicion(id, "ENTREGA_ACTIVA_VENCIDA", referencia, "Entrega activa por encima del umbral configurado.");
    }

    private boolean vencida(Instant ahora, Date inicio, Date asignada, Double eta) {
        if (inicio == null) return false;
        Instant limite = inicio.toInstant().plusSeconds(60L * sinEta);
        if (asignada != null && eta != null && eta > 0) {
            limite = asignada.toInstant().plusSeconds((long) Math.ceil((eta + gracia) * 60));
            // Una entrega recién promovida no alerta solo por el tiempo que pasó en cola.
            Instant minima = inicio.toInstant().plusSeconds(gracia * 60L);
            if (limite.isBefore(minima)) limite = minima;
        }
        return ahora.isAfter(limite);
    }

    private Mono<Void> persistir(List<Condicion> condiciones, Instant ahora) {
        var col = firestore.collection("alertasOperativas");
        var porId = condiciones.stream().collect(Collectors.toMap(Condicion::id, Function.identity()));
        return ReactiveFirebase.defer(() -> firestore.runTransaction(tx -> {
            var existentes = tx.get(col).get().getDocuments();
            Set<String> conocidos = new HashSet<>();
            for (var doc : existentes) {
                conocidos.add(doc.getId());
                var condicion = porId.get(doc.getId());
                boolean activa = Boolean.TRUE.equals(doc.getBoolean("activa"));
                if (condicion == null && activa) tx.update(doc.getReference(), "activa", false, "hasta", Date.from(ahora));
                if (condicion != null && !activa) tx.set(doc.getReference(), datos(condicion, ahora));
                if (condicion != null && activa && !condicion.mensaje().equals(doc.getString("mensaje")))
                    tx.update(doc.getReference(), "mensaje", condicion.mensaje());
            }
            condiciones.stream().filter(c -> !conocidos.contains(c.id()))
                    .forEach(c -> tx.create(col.document(c.id()), datos(c, ahora)));
            return true;
        })).then();
    }

    private Map<String, Object> datos(Condicion c, Instant ahora) {
        return Map.of("tipo", c.tipo(), "referencia", c.referencia(), "mensaje", c.mensaje(),
                "desde", Date.from(ahora), "activa", true);
    }

    public Mono<List<Alerta>> activas() {
        return ReactiveFirebase.defer(() -> firestore.collection("alertasOperativas").whereEqualTo("activa", true).get())
                .flatMapMany(result -> Flux.fromIterable(result.getDocuments()))
                .map(doc -> new Alerta(doc.getId(), doc.getString("tipo"), doc.getString("referencia"),
                        doc.getString("mensaje"), doc.getDate("desde"))).collectList();
    }
}
