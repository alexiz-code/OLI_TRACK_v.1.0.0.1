# Valhalla local para OLITRACK (Ayacucho–Huamanga)

## Estado verificado en este equipo

- `D:\6to semestre\oli\valhalla` contiene el repositorio fuente oficial de Valhalla, no binarios compilados ni un servicio activo.
- No se encontró `ayacucho.osm.pbf` en `D:\` durante la revisión.
- `docker.exe` no está instalado. `wsl.exe` existe, pero `wsl --status` informa que WSL no está instalado; no se instaló WSL ni se modificó el sistema operativo.
- Por ello no se pudo generar aquí el grafo ni comprobar cobertura/rutas reales de Ayacucho. La conexión del backend queda lista, pero Valhalla local todavía requiere el PBF y un runtime (Docker Desktop/WSL2 o una compilación nativa).

## Levantar con Docker Desktop

Instala/inicia Docker Desktop con backend WSL2 y coloca el archivo recibido en `D:\6to semestre\oli\valhalla-data\ayacucho.osm.pbf`. Desde PowerShell:

```powershell
$data = 'D:\6to semestre\oli\valhalla-data'
New-Item -ItemType Directory -Force -Path $data | Out-Null
# Copia ayacucho.osm.pbf a $data antes de iniciar.
docker pull ghcr.io/valhalla/valhalla-scripted:latest
docker run --rm --name valhalla-ayacucho -p 8002:8002 `
  -v "${data}:/custom_files" `
  -e build_time_zones=True `
  -e build_admins=True `
  -e serve_tiles=True `
  -e server_threads=2 `
  ghcr.io/valhalla/valhalla-scripted:latest
```

El primer inicio importa el PBF y construye las teselas; puede tardar varios minutos y necesita espacio para PBF, teselas e índices. Mantén esa ventana abierta. La base de zonas horarias de Valhalla se construye con `build_time_zones`; las solicitudes de hora se expresan en la zona local `America/Lima`.

Comprueba el servicio y una ruta desde el centro de Huamanga (coordenadas aproximadas; sustituirlas por GPS reales de planta/cliente para la prueba aceptada):

```powershell
$body = @{
  locations = @(
    @{ lat = -13.1588; lon = -74.2239; type = 'break' },
    @{ lat = -13.1648; lon = -74.2185; type = 'break' }
  )
  costing = 'motorcycle'
  units = 'kilometers'
  date_time = @{ type = 1; value = '2026-12-04T09:00' }
} | ConvertTo-Json -Depth 6
Invoke-RestMethod -Method Post -Uri 'http://localhost:8002/route' `
  -ContentType 'application/json' -Body $body
```

Repite cambiando `costing = 'auto'`. Una respuesta válida contiene `trip.summary.length`, `trip.summary.time` y `trip.legs[0].shape`. La geometría retornada por el backend OLITRACK se decodifica a coordenadas Leaflet; distancia se presenta en km y duración en minutos.

## Backend OLITRACK

Configura antes de iniciar Spring Boot:

```powershell
$env:ROUTING_ENGINE = 'VALHALLA' # VALHALLA u OSRM
$env:VALHALLA_BASE_URL = 'http://127.0.0.1:8002'
$env:VALHALLA_TIMEOUT_MS = '8000'
$env:VALHALLA_USE_HIGHWAYS = '0.2' # 0.0–1.0; si se omite, OLITRACK usa 0.5
$env:ROUTING_TIMEZONE = 'America/Lima'
```

La preferencia se envía en `costing_options` bajo el perfil efectivo de cada solicitud
(`auto` o `motorcycle`) y se comparte entre rutas del mapa, rutas por repartidor,
comparaciones y cálculo de paradas en cola. El valor no altera las solicitudes OSRM.
En Cloud Run, para activar la preferencia validada, configura la variable de entorno
`VALHALLA_USE_HIGHWAYS=0.2` en el servicio que use Valhalla; no requiere cambiar el
contrato Angular. El valor permitido es de 0 a 1 y el valor predeterminado es 0.5.

Para volver a OSRM, configura `$env:ROUTING_ENGINE = 'OSRM'`; siguen vigentes `OSRM_BASE_URL`, `OSRM_IAM_ENABLED`, `OSRM_TIMEOUT_MS`, `OSRM_CONNECT_TIMEOUT_MS`, `OSRM_RESPONSE_TIMEOUT_MS`, `OSRM_RETRIES`, `OSRM_RETRY_BACKOFF_MS` y `OSRM_MAX_TABLE_CANDIDATES`.

Vehículos `MOTO`, `MOTOCICLETA` y `MOTOCAR` usan el perfil `motorcycle`; `CARRO`, `AUTO`, `AUTOMOVIL` y `CAMIONETA` usan `auto`. Los tipos desconocidos fallan con explicación y no se comparan como automóviles. Las rutas calculadas usan actualmente **Estimación base**; cambiar la hora local no equivale a datos de tráfico.

## Tráfico

No se identificó una fuente habilitada de tráfico en vivo o velocidades históricas por segmento y franja horaria para Huamanga. Los conteos/estudios urbanos públicos revisados son agregados, no perfiles viales importables; no se usan para modificar los tiempos. Por tanto, OLITRACK no etiquetará rutas como tráfico histórico/en vivo hasta que una fuente con cobertura, frecuencia, licencia y trazabilidad validada se configure.

Para crear un histórico propio, almacenar trazas GPS consentidas con `repartidorId`, `vehiculoId`/perfil, secuencia de latitud-longitud, marca de tiempo UTC, precisión GPS, estado de movimiento y vínculo opcional a entrega; excluir paradas/tiempos de servicio, filtrar muestras de baja precisión y map-match a segmentos. Agregar velocidades por segmento, sentido, perfil de vehículo, día de semana y franja horaria, junto con número de observaciones y fecha de vigencia. Solo habilitar la etiqueta “Con tráfico histórico” con cobertura y umbral de muestras suficientes. Para tráfico en vivo se requiere además una fuente actualizada, con permiso de uso y cobertura demostrada en la zona.

## Fuentes técnicas

- API oficial de rutas Valhalla: https://valhalla.github.io/valhalla/api/route/api-reference/
- Contenedor oficial y generación de teselas: https://github.com/valhalla/valhalla/tree/master/docker
- Estudio de movilidad de Huamanga (datos agregados, no tráfico por segmento): https://repo.munihuamanga.gob.pe/Documentos_mph/Oficinas/Gerencia_de_transportes/2021/pmus_ayacucho.pdf
