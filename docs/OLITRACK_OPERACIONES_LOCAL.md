# Validación operativa y promoción de una revisión

Esta guía separa el ensayo **local con datos ficticios** de una eventual revisión en **staging**. Un canal preview de Firebase Hosting no aísla por sí solo Auth, Firestore ni el backend. No se usa el proyecto, servicio ni sitio de producción para este ensayo.

## Local: Auth, Firestore, backend y mapa

Desde el directorio del frontend:

```powershell
firebase emulators:start --only auth,firestore --project demo-olitrack-integration --config firebase.emulator.json
npm start -- --configuration emulator --host 127.0.0.1
```

Los dos comandos permanecen activos en terminales distintas. Desde el backend, en otra terminal:

```powershell
$env:FIRESTORE_EMULATOR_HOST = '127.0.0.1:8080'
$env:FIREBASE_AUTH_EMULATOR_HOST = '127.0.0.1:9099'
$env:ROUTING_ENGINE = 'OSRM'
.\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=emulator'
```

Para la suite normal, ejecuta `npm run osrm:test-double` desde el frontend en una terminal independiente. Luego ejecuta `npm run e2e`. Playwright siembra y reinicia el proyecto **demo** en cada caso. Para verificar artefactos de Hosting sin tocar un canal remoto: ejecuta `npm run build -- --configuration emulator`; sirve el resultado localmente con una configuración temporal de Hosting sin la reescritura a Cloud Run de producción. El build emulador ya llama directamente a la API en `127.0.0.1:8081`. El build normal es `npm run build`, pero no debe usarse para iniciar sesión de prueba.

Para usar Hosting Emulator en otro puerto, configura su directorio `public` con el `browser` del build de emulador y deja únicamente la reescritura SPA. Usa un proyecto demo y puertos de hub/log distintos si Auth y Firestore siguen levantados. Comprueba que `/` y `/login` responden. Si también vas a autenticarte desde ese puerto, añade su origen exacto a `APP_CORS_ALLOWED_ORIGINS` del backend **local**.

### Valhalla sin OSRM

1. Genera el grafo de Ayacucho fuera de Cloud Run e inicia Valhalla como indica [Valhalla local](./VALHALLA_LOCAL.md). Verifica que `GET /status` responde y que `POST /route` tiene geometría y tiempos para los dos destinos del escenario. No dejes el doble de OSRM activo en el puerto 5000.
2. Reinicia Spring Boot con `ROUTING_ENGINE=VALHALLA`, `VALHALLA_BASE_URL=http://127.0.0.1:8002`, `VALHALLA_TIMEOUT_MS=8000` y `ROUTING_TIMEZONE=America/Lima`. Los dos emuladores de Firebase se mantienen activos.
3. Desde el frontend establece `OLITRACK_VALHALLA_E2E=1` y ejecuta `npx playwright test --grep "cola individual con Valhalla"`. El caso comprueba dos destinos distintos, una entrega activa, una parada en cola y su orden. Completa la verificación en mapa desde administración y supervisión: ruta con geometría, etiqueta **Estimación base**, comparación HATCHBACK (auto) y MOTO/MOTOCAR (motorcycle) y ruta propia del repartidor. OTRO mantiene el rechazo de Valhalla por perfil no definido.
4. Si no existe runtime/grafo, no presentes la alternativa como real. Ejecuta `node scripts/valhalla-test-double.mjs` en otra terminal y añade `OLITRACK_VALHALLA_SIMULADO=1` a Playwright: ahora comprueba también el payload de las tres coordenadas y el perfil enviado. No uses el doble en un entorno compartido.

### Alertas

Por defecto `APP_ALERTAS_OPERATIVAS_HABILITADAS=false`. Parámetros:

| Variable | Predeterminado | Efecto |
|---|---:|---|
| `APP_ALERTAS_OPERATIVAS_INTERVALO_MS` | 60000 | Cadencia del monitor |
| `APP_ALERTAS_OPERATIVAS_PEDIDOS_RUTA` | 3 | Pedidos detenidos requeridos |
| `APP_ALERTAS_OPERATIVAS_ESPERA_RUTA_MIN` | 5 | Antigüedad mínima del pedido |
| `APP_ALERTAS_OPERATIVAS_GRACIA_ETA_MIN` | 15 | Margen después de ETA y después de la salida |
| `APP_ALERTAS_OPERATIVAS_SIN_ETA_MIN` | 90 | Umbral desde inicio operativo cuando no hay ETA |
| `APP_ALERTAS_OPERATIVAS_SONDA_MS` | 3000 | Tiempo máximo de la sonda HTTP |

Para la prueba simulada habilita solo el backend local con intervalo `1500`, pedidos `1`, espera `0`. En Playwright usa `OLITRACK_ALERTAS_E2E=1` y `OLITRACK_VALHALLA_SIMULADO=1`, con `--grep "alertas operativas detectan"`. La sonda comprueba disponibilidad HTTP, no cobertura del grafo. Las alertas se actualizan por episodio persistido, no al abrir la pantalla. Antes de habilitar el monitor en Cloud Run, define una instancia con CPU disponible entre solicitudes o una alternativa programada; un servicio escalado a cero no hace sondeos.

## Respaldo y restauración reproducibles (solo local)

En el frontend, con los emuladores aislados y la API de pruebas activos, ejecuta el caso `npx playwright test --grep "turno concilia"` para producir pedido, entrega parcial confirmada en efectivo, incidencia, kardex y cierre. La conciliación presupone que una entrega confirmada en efectivo genera un importe esperado; no afirma que la caja haya recibido ese dinero. Los cobros que no se pueden atribuir se señalan para revisión.

Detén Playwright y el backend local antes de capturar (cualquier reintento de asignación escribiría nuevos datos). Mantén Auth y Firestore activos. Desde el frontend:

```powershell
$respaldoPruebas = Join-Path ([System.IO.Path]::GetTempPath()) ('olitrack-respaldo-' + [guid]::NewGuid())
New-Item -ItemType Directory -Path $respaldoPruebas | Out-Null
node scripts/verificar-respaldo-emulator.mjs capturar "$respaldoPruebas/manifiesto.json"
firebase emulators:export "$respaldoPruebas/export" --project demo-olitrack-integration --config firebase.emulator.json
```

Detén el origen y arranca **otro proceso local vacío** en esos mismos puertos del proyecto demo (no arranques el backend, ni siembres, ni uses `--export-on-exit`):

```powershell
firebase emulators:start --only auth,firestore --project demo-olitrack-integration --config firebase.emulator.json --import "$respaldoPruebas/export"
# En otra terminal, con la misma ruta de respaldo:
node scripts/verificar-respaldo-emulator.mjs comparar "$respaldoPruebas/manifiesto.json"
```

El verificador compara hash de campos y cuentas, identifica referencias rotas y exige una parte entregada en efectivo. No exporta credenciales al manifiesto. No vuelvas a ejecutar el seed antes de comparar: borraría los datos importados. Consulta la [referencia de importación/exportación de Firebase](https://firebase.google.com/docs/emulator-suite/install_and_configure).

## Staging y rollback (solo tras autorización; no ejecutado aquí)

Prepara un proyecto Firebase/GCP de staging y un servicio Cloud Run de staging que ya tenga una revisión base sirviendo tráfico. Usa credenciales y una cuenta de servicio restringidas al proyecto de staging. Los contenedores se publican por digest: imagen Spring Boot y un auxiliar nombrado `valhalla` con el grafo precalculado, configuración de lectura y listener en el puerto 8002. Solo Spring Boot recibe tráfico, en el puerto de ingreso declarado. Verifica que el grafo esté en la imagen o en un volumen de solo lectura; no se genera en el arranque.

En PowerShell (sustituye los identificadores por los de **staging**, nunca por los de producción):

```powershell
$proyectoStaging = '<proyecto-staging>'
$servicioStaging = '<servicio-staging-existente>'
$regionStaging = 'us-central1'
$imagenBackend = '<registro>/backend@sha256:<digest>'
$imagenValhalla = '<registro>/valhalla-ayacucho@sha256:<digest>'
gcloud run services describe $servicioStaging --project $proyectoStaging --region $regionStaging --format 'json(status.traffic)'
gcloud run deploy $servicioStaging --project $proyectoStaging --region $regionStaging --execution-environment gen2 --no-traffic --tag candidato `
  --container backend --image $imagenBackend --port 8080 --depends-on valhalla `
  --update-env-vars "FIREBASE_PROJECT_ID=$proyectoStaging,ROUTING_ENGINE=VALHALLA,VALHALLA_BASE_URL=http://127.0.0.1:8002,VALHALLA_TIMEOUT_MS=8000,ROUTING_TIMEZONE=America/Lima,APP_ALERTAS_OPERATIVAS_HABILITADAS=false" `
  --container valhalla --image $imagenValhalla --startup-probe 'httpGet.path=/status,httpGet.port=8002,periodSeconds=5,failureThreshold=12'
gcloud run services describe $servicioStaging --project $proyectoStaging --region $regionStaging --format 'json(status.traffic)'
```

Antes del deploy futuro, confirma que la plantilla Spring Boot tiene configurados explícitamente proyecto, bucket y orígenes de staging; conserva las demás variables y permisos de staging. Si el servicio aún no tiene revisión base, **no uses** estos pasos como primera creación sin tráfico. Comprueba la URL etiquetada con autenticación de staging, primero salud y luego rutas y cola; verifica que el porcentaje de la candidata es cero en la URL estable. Sigue la [referencia multi-contenedor](https://docs.cloud.google.com/run/docs/deploying) y la [guía de revisiones](https://docs.cloud.google.com/run/docs/rollouts-rollbacks-traffic-migration).

Para Firebase Hosting, en una copia de trabajo temporal sustituye la configuración Firebase de `frontend/src/environments/environment.prod.ts` por la configuración **de staging** y genera el build con `npm run build`. Configura en un archivo temporal la reescritura `/api/**` al servicio de staging con `run.pinTag: true` o apunta el build directamente a la URL candidata autorizada. No reutilices el archivo de Hosting con el servicio productivo. En staging, ejecuta `firebase hosting:channel:deploy candidato --project <proyecto-staging> --config <firebase-staging.json>` solo tras autorización; verifica que el API del preview llega a la candidata (no infieras eso del nombre del canal). La [referencia de Hosting](https://firebase.google.com/docs/hosting/full-config#direct_requests_to_a_cloud_run_container) describe la fijación de revisiones.

Prueba en preview: ingreso por rol, mapa con Valhalla y perfil por vehículo, dos pedidos y paradas distintas con OSRM apagado, avance al confirmar, conciliación, alertas deshabilitadas. Ante error, no promociones la revisión. Si ya hubo promoción, vuelve al reparto registrado de Cloud Run; para una revisión anterior única ejecuta `gcloud run services update-traffic <servicio> --project <proyecto> --region <región> --to-revisions <revisión-anterior>=100`. Revierte por separado la versión de Hosting desde su historial de lanzamientos (necesario si cambió la reescritura o quedó fijada a una revisión). Repite el smoke test tras el rollback. Cambiar tráfico o revertir Hosting no restaura Firestore.
