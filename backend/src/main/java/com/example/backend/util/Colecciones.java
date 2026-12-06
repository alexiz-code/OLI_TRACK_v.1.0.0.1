package com.example.backend.util;

/**
 * Nombres de las colecciones de Firestore usadas por OLITRACK.
 * Centralizarlos evita errores de tipeo dispersos por los repositorios.
 */
public final class Colecciones {

    public static final String USUARIOS = "usuarios";
    public static final String CLIENTES = "clientes";
    public static final String REPARTIDORES = "repartidores";
    public static final String PRODUCTOS = "productos";
    public static final String INVENTARIOS = "inventarios";
    public static final String PEDIDOS = "pedidos";
    public static final String DETALLE_PEDIDOS = "detallePedidos";
    public static final String INCIDENCIAS = "incidencias";
    public static final String KARDEX = "kardex";
    public static final String OPERACIONES_STOCK_PEDIDOS = "operacionesStockPedidos";
    public static final String CONSULTAS = "consultas";
    public static final String NOTIFICACIONES = "notificaciones";
    public static final String ZONAS = "zonas";
    public static final String CONFIGURACION = "configuracion";
    public static final String AUDITORIA = "auditoria";
    public static final String PROMOCIONES = "promociones";
    public static final String FAQS = "faqs";
    public static final String VEHICULOS = "vehiculos";
    public static final String HISTORIAL_VEHICULOS = "historialVehiculos";
    public static final String INVENTARIO_VEHICULOS = "inventarioVehiculos";
    public static final String MOVIMIENTOS_INVENTARIO_VEHICULOS = "movimientosInventarioVehiculos";
    public static final String RESERVAS_STOCK = "reservasStock";
    public static final String ENTREGAS_PARCIALES = "entregasParciales";
    public static final String RESOLUCIONES_ENTREGAS = "resolucionesEntregas";
    public static final String OPERACIONES_VEHICULO = "operacionesInventarioVehiculo";
    public static final String VENTAS_LIBRES = "ventasLibres";
    public static final String SECUENCIAS_PEDIDOS = "secuenciasPedidos";
    public static final String BLOQUEOS_OPERATIVOS = "bloqueosOperativos";
    public static final String RESERVACIONES_PEDIDO = "reservacionesPedido";

    private Colecciones() {
    }
}
