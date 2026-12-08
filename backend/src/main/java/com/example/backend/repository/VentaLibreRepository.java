package com.example.backend.repository;

import com.example.backend.exception.ApiException;
import com.example.backend.model.EstadoOperativoVehiculo;
import com.example.backend.model.InventarioVehiculo;
import com.example.backend.model.Vehiculo;
import org.springframework.http.HttpStatus;
import com.example.backend.model.MovimientoInventarioVehiculo;
import com.example.backend.model.TipoMovimientoVehiculo;
import com.example.backend.model.Kardex;
import com.example.backend.model.TipoMovimiento;
import com.example.backend.model.VentaLibre;
import com.example.backend.util.Colecciones;
import com.example.backend.util.ReactiveFirebase;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

import java.util.Date;
import java.util.UUID;

@Repository
public class VentaLibreRepository extends FirestoreRepository<VentaLibre> {
    private final Firestore firestore;

    public VentaLibreRepository(Firestore firestore) {
        super(firestore, Colecciones.VENTAS_LIBRES, VentaLibre.class);
        this.firestore = firestore;
    }

    public VentaLibre verificarReintento(VentaLibre venta, String uid) {
        if (venta == null || !uid.equals(venta.getUsuarioResponsableId())) {
            throw new ApiException(HttpStatus.CONFLICT, "El identificador de operación no está disponible.");
        }
        return venta;
    }

    public Mono<VentaLibre> registrarVenta(
            String operacionId,
            VentaLibre venta,
            String vehiculoId,
            String productoId,
            int cantidad
    ) {
        DocumentReference operacionRef = firestore.collection(Colecciones.OPERACIONES_VEHICULO)
                .document(operacionId);
        DocumentReference stockRef = firestore.collection(Colecciones.INVENTARIO_VEHICULOS)
                .document(vehiculoId + "_" + productoId);
        DocumentReference ventaRef = collection().document(operacionId);

        return ReactiveFirebase.defer(() -> firestore.runTransaction(transaction -> {
            DocumentSnapshot operacion = transaction.get(operacionRef).get();
            if (operacion.exists()) {
                DocumentSnapshot ventaExistente = transaction.get(ventaRef).get();
                if (!ventaExistente.exists()) {
                    throw new IllegalStateException("La operación de venta ya existe, pero falta su comprobante.");
                }
                return verificarReintento(ventaExistente.toObject(VentaLibre.class), venta.getUsuarioResponsableId());
            }
            Vehiculo vehiculo = transaction.get(firestore.collection(Colecciones.VEHICULOS).document(vehiculoId))
                    .get().toObject(Vehiculo.class);
            if (vehiculo == null || !vehiculo.isActivo()
                    || !venta.getRepartidorId().equals(vehiculo.getRepartidorId())
                    || !EstadoOperativoVehiculo.permiteAsignacion(vehiculo.getEstadoOperativo())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "El vehículo ya no está habilitado para esta venta.");
            }
            if (venta.getClienteId() != null) {
                var clienteActual = transaction.get(firestore.collection(Colecciones.CLIENTES)
                        .document(venta.getClienteId())).get();
                if (!Boolean.TRUE.equals(clienteActual.getBoolean("activo"))) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "El cliente no está autorizado para esta venta.");
                }
                venta.setReferenciaComprador(clienteActual.getString("nombreNegocio"));
            }
            com.google.cloud.firestore.QuerySnapshot inventariosVehiculo = transaction.get(
                    firestore.collection(Colecciones.INVENTARIO_VEHICULOS).whereEqualTo("vehiculoId", vehiculoId)).get();
            java.util.List<com.google.cloud.firestore.QueryDocumentSnapshot> coincidencias = inventariosVehiculo
                    .getDocuments().stream()
                    .filter(documento -> productoId.equals(documento.getString("productoId")))
                    .toList();
            if (coincidencias.size() > 1) {
                throw new IllegalStateException("Hay inventarios duplicados para el vehículo y producto indicados.");
            }
            DocumentSnapshot stockSnapshot = coincidencias.isEmpty()
                    ? transaction.get(stockRef).get()
                    : coincidencias.get(0);
            if (!stockSnapshot.exists()) {
                throw new IllegalStateException("El vehículo no tiene stock registrado para este producto.");
            }
            InventarioVehiculo stock = stockSnapshot.toObject(InventarioVehiculo.class);
            if (stock == null) {
                throw new IllegalStateException("No se pudo leer el stock del vehículo.");
            }
            if ((stock.getVehiculoId() != null && !vehiculoId.equals(stock.getVehiculoId()))
                    || (stock.getProductoId() != null && !productoId.equals(stock.getProductoId()))) {
                throw new IllegalStateException("El documento de inventario no corresponde al vehículo y producto solicitados.");
            }
            stock.setVehiculoId(vehiculoId);
            stock.setProductoId(productoId);
            int disponible = stock.getDisponible();
            if (cantidad <= 0) {
                throw new IllegalArgumentException("La cantidad debe ser mayor que cero.");
            }
            if (disponible < cantidad) {
                throw new IllegalStateException("Stock insuficiente en el vehículo.");
            }

            String saldoInicialId = UUID.nameUUIDFromBytes(("saldo-inicial|MOTO|" + vehiculoId + "|" + productoId)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            DocumentReference saldoInicialRef = firestore.collection(Colecciones.KARDEX).document(saldoInicialId);
            DocumentSnapshot saldoInicialActual = transaction.get(saldoInicialRef).get();
            if (!saldoInicialActual.exists()) {
                Kardex inicial = new Kardex();
                inicial.setId(saldoInicialId); inicial.setProductoId(productoId); inicial.setTipoMovimiento(TipoMovimiento.SALDO_INICIAL);
                inicial.setCantidad(0); inicial.setStockAnterior(stock.getStockFisico()); inicial.setStockNuevo(stock.getStockFisico());
                inicial.setUbicacionTipo("MOTO"); inicial.setUbicacionId(vehiculoId); inicial.setVehiculoId(vehiculoId);
                inicial.setRepartidorId(stock.getRepartidorId()); inicial.setStockFisicoAnterior(stock.getStockFisico());
                inicial.setStockFisicoNuevo(stock.getStockFisico()); inicial.setReservadoAnterior(stock.getReservado());
                inicial.setReservadoNuevo(stock.getReservado()); inicial.setDisponibleAnterior(disponible);
                inicial.setDisponibleNuevo(disponible); inicial.setReferenciaTipo("SALDO_INICIAL");
                inicial.setReferenciaId("MOTO:" + vehiculoId + ":" + productoId);
                inicial.setMotivo("Saldo inicial verificado al iniciar el kardex"); inicial.setCreadoEn(new Date());
                transaction.set(saldoInicialRef, inicial);
            }

            venta.setId(operacionId);
            venta.setOperacionId(operacionId);
            venta.setVehiculoId(vehiculoId);
            venta.setEstado("CONFIRMADA");
            stock.setVendido(stock.getVendido() + cantidad);
            stock.setActualizadoEn(new Date());
            DocumentReference stockRealRef = stockSnapshot.getReference();
            stock.setId(stockSnapshot.getId());
            transaction.set(stockRealRef, stock);
            transaction.set(ventaRef, venta);

            Kardex kardex = new Kardex();
            kardex.setId("ventaLibre_" + operacionId);
            kardex.setProductoId(productoId);
            kardex.setTipoMovimiento(TipoMovimiento.VENTA_LIBRE);
            kardex.setCantidad(cantidad);
            kardex.setStockAnterior(stock.getStockFisico() + cantidad);
            kardex.setStockNuevo(stock.getStockFisico());
            kardex.setMotivo("VENTA LIBRE " + operacionId + " · VEHICULO " + vehiculoId);
            kardex.setUbicacionTipo("MOTO"); kardex.setUbicacionId(vehiculoId); kardex.setVehiculoId(vehiculoId);
            kardex.setRepartidorId(venta.getRepartidorId());
            kardex.setStockFisicoAnterior(stock.getStockFisico() + cantidad); kardex.setStockFisicoNuevo(stock.getStockFisico());
            kardex.setReservadoAnterior(stock.getReservado()); kardex.setReservadoNuevo(stock.getReservado());
            kardex.setDisponibleAnterior(stock.getDisponible() + cantidad); kardex.setDisponibleNuevo(stock.getDisponible());
            kardex.setReferenciaTipo("VENTA_LIBRE"); kardex.setReferenciaId(operacionId); kardex.setOperacionId(operacionId);
            kardex.setResponsableId(venta.getUsuarioResponsableId()); kardex.setCreadoEn(new Date());
            transaction.set(firestore.collection(Colecciones.KARDEX).document(kardex.getId()), kardex);

            MovimientoInventarioVehiculo movimiento = new MovimientoInventarioVehiculo();
            movimiento.setId(UUID.randomUUID().toString());
            movimiento.setOperacionId(operacionId);
            movimiento.setVehiculoId(vehiculoId);
            movimiento.setVehiculoOrigenId(vehiculoId);
            movimiento.setRepartidorId(venta.getRepartidorId());
            movimiento.setProductoId(productoId);
            movimiento.setTipoMovimiento(TipoMovimientoVehiculo.VENTA_LIBRE);
            movimiento.setCantidad(cantidad);
            movimiento.setMotivo("Venta libre confirmada");
            movimiento.setUsuarioResponsableId(venta.getUsuarioResponsableId());
            transaction.set(firestore.collection(Colecciones.MOVIMIENTOS_INVENTARIO_VEHICULOS)
                    .document(movimiento.getId()), movimiento);
            transaction.set(operacionRef, java.util.Map.of(
                    "tipo", "VENTA_LIBRE",
                    "vehiculoId", vehiculoId,
                    "productoId", productoId,
                    "cantidad", cantidad,
                    "creadoEn", new Date()
            ));
            return venta;
        }));
    }

}
