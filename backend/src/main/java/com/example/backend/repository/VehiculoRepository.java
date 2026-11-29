package com.example.backend.repository;

import com.example.backend.model.Vehiculo;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.util.Colecciones;
import com.example.backend.util.ReactiveFirebase;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.QuerySnapshot;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Objects;

@Repository
public class VehiculoRepository extends FirestoreRepository<Vehiculo> {
    public VehiculoRepository(Firestore firestore) {
        super(firestore, Colecciones.VEHICULOS, Vehiculo.class);
    }

    @Override
    public Mono<Vehiculo> findById(String id) {
        if (id == null || id.isBlank()) return Mono.empty();
        return ReactiveFirebase.<DocumentSnapshot>defer(() -> firestore.collection(Colecciones.VEHICULOS)
                        .document(id).get())
                .filter(DocumentSnapshot::exists)
                .map(this::mapearCompatible);
    }

    @Override
    public Flux<Vehiculo> findAll() {
        return ReactiveFirebase.<QuerySnapshot>defer(() -> firestore.collection(Colecciones.VEHICULOS).get())
                .flatMapIterable(QuerySnapshot::getDocuments)
                .map(this::mapearCompatible);
    }

    @Override
    public Flux<Vehiculo> findByField(String campo, Object valor) {
        return ReactiveFirebase.<QuerySnapshot>defer(() -> firestore.collection(Colecciones.VEHICULOS)
                        .whereEqualTo(campo, valor).get())
                .flatMapIterable(QuerySnapshot::getDocuments)
                .map(this::mapearCompatible);
    }

    private Vehiculo mapearCompatible(DocumentSnapshot snapshot) {
        Vehiculo vehiculo = Objects.requireNonNull(snapshot.toObject(Vehiculo.class),
                "No se pudo deserializar el documento de vehículo " + snapshot.getId());
        vehiculo.setId(snapshot.getId());
        vehiculo.setEstadoOperativo(EstadoOperativoVehiculo.resolver(
                snapshot.getString("estadoOperativo"), snapshot.getString("estado")));
        return vehiculo;
    }
}
