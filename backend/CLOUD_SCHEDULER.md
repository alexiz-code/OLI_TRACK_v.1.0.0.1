# Reintentos de asignación en Cloud Run

Cloud Scheduler puede activar `POST /internal/jobs/pedidos/reintentar` cada minuto. El endpoint valida dentro de la aplicación la firma Google OIDC, la audiencia configurada y el correo de una cuenta de servicio dedicada. No depende de que Cloud Run IAM proteja la URL y no acepta un secreto compartido en cabeceras. La ruta falla cerrada con `503` si falta configuración y rechaza tokens ausentes o inválidos con `401`.

El proceso reutiliza el servicio y las reservas idempotentes de pedidos existentes. La ejecución local `@Scheduled` queda como respaldo oportunista, pero Cloud Scheduler es el disparador duradero cuando Cloud Run escala a cero. La aplicación coalesce ejecuciones concurrentes en una instancia; los leases e idempotencia por pedido son la protección entre instancias.

## Configuración de aplicación

Definir en el servicio Cloud Run:

- `PEDIDOS_SCHEDULER_AUDIENCE`: URL base HTTPS del servicio Cloud Run (sin path), idéntica a `--oidc-token-audience`.
- `PEDIDOS_SCHEDULER_SERVICE_ACCOUNT`: correo exacto de la cuenta de servicio dedicada al job.
- `PEDIDOS_ASIGNACION_LEASE_MS`: duración base del lease por pedido (90 s por defecto); el backend la extiende al menos 20 s más que el timeout de asignación configurado.

Si cualquiera falta, el endpoint no ejecuta el scheduler. No configurar `PEDIDOS_SCHEDULER_TOKEN`; el token OIDC se emite automáticamente en cada invocación.

## Configuración manual

Los siguientes comandos son una guía; no se han ejecutado desde esta rama. Confirmar proyecto, servicio, región, cuenta runtime y políticas existentes antes de aplicarlos. Según la página de precios consultada el 28-11-2026, Cloud Scheduler ofrece 3 jobs gratuitos por cuenta de facturación y factura USD 0.10 por job por cada 31 días sobre ese nivel; confirmar el precio vigente antes de crearlo. No requiere Secret Manager. Cloud Scheduler necesita permiso para actuar como la cuenta de servicio (`roles/iam.serviceAccountUser` para quien crea el job); la cuenta de servicio invocadora necesita `roles/run.invoker` si el servicio Cloud Run es privado. En un servicio público, la validación OIDC de aplicación sigue siendo obligatoria; no se recomienda abrir nuevas políticas IAM para este endpoint.

```bash
set -euo pipefail

PROJECT_ID="REEMPLAZAR_PROYECTO"
REGION="REEMPLAZAR_REGION"
SERVICE="REEMPLAZAR_SERVICIO_CLOUD_RUN"
SCHEDULER_SA="olitrack-pedidos-scheduler@${PROJECT_ID}.iam.gserviceaccount.com"
JOB_NAME="olitrack-reintentar-pedidos"

gcloud services enable cloudscheduler.googleapis.com --project "$PROJECT_ID"
gcloud iam service-accounts create olitrack-pedidos-scheduler \
  --project "$PROJECT_ID" --display-name "OLITRACK Cloud Scheduler"

SERVICE_URL="$(gcloud run services describe "$SERVICE" --project "$PROJECT_ID" \
  --region "$REGION" --format='value(status.url)')"

# Configurar estos dos valores en la revisión de Cloud Run mediante el proceso aprobado:
# PEDIDOS_SCHEDULER_AUDIENCE=$SERVICE_URL
# PEDIDOS_SCHEDULER_SERVICE_ACCOUNT=$SCHEDULER_SA

# Si el servicio es privado, un administrador debe otorgar roles/run.invoker
# a esta cuenta sobre el servicio, y roles/iam.serviceAccountUser al creador del job.
# Para el servicio público actual, no cambiar IAM para intentar proteger solo esta ruta.

gcloud scheduler jobs create http "$JOB_NAME" \
  --project "$PROJECT_ID" --location "$REGION" \
  --schedule '*/1 * * * *' --time-zone 'America/Lima' \
  --uri "${SERVICE_URL}/internal/jobs/pedidos/reintentar" \
  --http-method POST --attempt-deadline 180s \
  --max-retry-attempts 3 --max-retry-duration 300s \
  --oidc-service-account-email "$SCHEDULER_SA" \
  --oidc-token-audience "$SERVICE_URL"
```

Si el job ya existe, inspeccionarlo antes y usar `gcloud scheduler jobs update http`; no crear un segundo job con el mismo propósito. Un minuto es la frecuencia inicial recomendada para recuperar rápidamente pedidos pendientes. La ejecución de backend está limitada por `PEDIDOS_REINTENTO_TIMEOUT_SEGUNDOS` (por defecto 120 s), por debajo del `--attempt-deadline` sugerido de 180 s.

## Verificación y reversión

```bash
gcloud scheduler jobs describe "$JOB_NAME" --project "$PROJECT_ID" --location "$REGION"
gcloud scheduler jobs run "$JOB_NAME" --project "$PROJECT_ID" --location "$REGION"
gcloud logging read 'resource.type="cloud_run_revision" AND textPayload:"Reintento de pedidos"' \
  --project "$PROJECT_ID" --limit 50
```

Confirmar una ejecución exitosa desde el historial de Cloud Scheduler y los logs de la revisión; revisar que no aparezcan tokens en los logs. No usar pedidos de producción como prueba funcional.

Para pausar sin borrar configuración:

```bash
gcloud scheduler jobs pause "$JOB_NAME" --project "$PROJECT_ID" --location "$REGION"
```

Para reanudar o revertir completamente el job:

```bash
gcloud scheduler jobs resume "$JOB_NAME" --project "$PROJECT_ID" --location "$REGION"
gcloud scheduler jobs delete "$JOB_NAME" --project "$PROJECT_ID" --location "$REGION"
```

Tras eliminar el job, retirar `PEDIDOS_SCHEDULER_AUDIENCE` y `PEDIDOS_SCHEDULER_SERVICE_ACCOUNT` de una nueva revisión de Cloud Run para dejar la ruta deshabilitada (`503`). El scheduler local oportunista permanece sujeto a la asignación de CPU de Cloud Run.

Referencias oficiales: [Cloud Scheduler HTTP jobs](https://cloud.google.com/sdk/gcloud/reference/scheduler/jobs/create/http), [Cloud Scheduler para Cloud Run](https://cloud.google.com/run/docs/triggering/using-scheduler), [autenticación servicio a servicio de Cloud Run](https://cloud.google.com/run/docs/authenticating/service-to-service) y [cuotas y precios de Cloud Scheduler](https://cloud.google.com/scheduler/pricing).
