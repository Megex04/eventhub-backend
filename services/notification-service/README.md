# notification-service

Notificaciones en tiempo real de EventHub: Spring WebFlux + R2DBC + PostgreSQL, arquitectura hexagonal
(variante reactiva) y API contract-first (`contracts/openapi/notification-api.yaml`). Consume los eventos de
`booking-service` por RabbitMQ (Spring Cloud Stream), guarda **una notificacion por evento y por usuario** y la
entrega por **SSE** (`text/event-stream`) a quien tenga un stream abierto; quien no lo tenga la lee por REST.

Decisiones: [`docs/adr`](../../docs/adr/README.md) (0009 cursor y escritor unico, 0010 consumidor imperativo y DLQ,
0011 stream, caducidad del token, apagado y limite de una instancia). Mutaciones:
[`docs/mutations/notification`](../../docs/mutations/notification/README.md). Humo de extremo a extremo:
[`docs/smoke`](../../docs/smoke/README.md).

## Requisitos y entorno

Java 21 y Docker (Compose v2). Los comandos son de bash (Linux, macOS, WSL o Git Bash) y se lanzan **desde la raiz
del repositorio**. No hace falta `jq`: los ejemplos extraen campos con `sed`.

```bash
docker compose up -d          # postgres (bases catalog, booking y notification), rabbitmq y keycloak
docker compose ps             # espera a que los tres esten "healthy" (keycloak tarda ~40 s)
```

La base `notification` la crea `docker/postgres/init-notification.sql` **solo cuando el volumen se crea por primera
vez**. En un volumen ya existente:
`docker compose exec postgres psql -U eventhub -d catalog -c "CREATE DATABASE notification;"`.

```bash
./mvnw -B -pl services/notification-service -am -DskipTests package     # construye el jar
export POSTGRES_PASSWORD=eventhub_dev RABBITMQ_DEFAULT_PASS=eventhub_dev   # valores de .env.example
java -jar services/notification-service/target/notification-service-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

Escucha en `http://localhost:8084` (el perfil `local` sirve el actuator en ese mismo puerto; en los demas perfiles el
actuator va aparte, en el **8085**). `curl http://localhost:8084/actuator/health/readiness` responde 200 cuando esta listo.

> **`spring-boot:run -pl services/notification-service` no funciona en un clon limpio**: las bibliotecas de test
> `libs/test-support` y `libs/contract-testing` no estan en el reactor de ese comando ni en `~/.m2`, y Maven falla al
> resolver las dependencias. El jar construido con `-am` si funciona (comprobado en un clon limpio). Con las
> bibliotecas instaladas (`./mvnw -DskipTests install -pl services/notification-service -am`) `spring-boot:run` tambien.

| Variable | Para que | Por defecto |
|---|---|---|
| `POSTGRES_PASSWORD` | contrasena de PostgreSQL (perfil `local`) | **ninguno** |
| `RABBITMQ_DEFAULT_PASS` | contrasena de RabbitMQ (perfil `local`) | **ninguno** |
| `OIDC_ISSUER_URI` | emisor de los JWT | `http://localhost:8080/realms/eventhub` en `local`; ninguno fuera |
| `POSTGRES_USER`, `POSTGRES_PORT`, `NOTIFICATION_DB` | conexion | `eventhub`, `5432`, `notification` |
| `RABBITMQ_DEFAULT_USER`, `RABBITMQ_HOST`, `RABBITMQ_PORT` | conexion | `eventhub`, `localhost`, `5672` |
| `KEYCLOAK_PORT` | puerto de Keycloak | `8080` |

Fuera del perfil `local` hay que dar `R2DBC_URL` (runtime reactivo), `DB_URL` (solo Flyway, JDBC al arrancar),
`DB_USER`, `DB_PASSWORD`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD` y `OIDC_ISSUER_URI`. Nada de esto se versiona.

### Ajustes (`eventhub.notification.*`)

Se validan al arrancar: un valor invalido detiene el servicio.

| Propiedad | Valor | Que controla |
|---|---|---|
| `streams.max-per-user` | `5` | streams simultaneos por usuario; el sexto recibe 429 `too-many-streams` |
| `streams.resume-page-size` | `500` | notificaciones por pagina al reanudar con `Last-Event-ID` |
| `streams.live-buffer-capacity` | `1000` | buffer acotado por suscriptor; si se desborda se **cierra** el stream (el cliente reconecta) |
| `streams.heartbeat-interval` | `20s` | latido `: keepalive` |
| `streams.subscribe-within` | `15s` | plazo para que el cliente empiece a leer el stream |
| `streams.retry-after` | `5s` | `Retry-After` del 429 |
| `messaging.block-timeout` | `10s` | tope del `block()` del consumidor (debe quedar por debajo del backoff maximo) |
| `spring.cloud.stream.bindings.bookingEvents-in-0.consumer.*` | 5 intentos, 1 s x2 hasta 30 s, `concurrency 1`, `prefetch 1` | reintentos en proceso antes de la DLQ |
| `spring.lifecycle.timeout-per-shutdown-phase` | `20s` | tope de cada fase del apagado ordenado |

## Endpoints

Todos exigen JWT (`Authorization: Bearer ...`); el usuario sale del claim `sub` (si no es un UUID, 401), nunca del
cuerpo ni de la URL. Una notificacion ajena responde 404.

| Metodo y ruta | Que hace |
|---|---|
| `GET /api/v1/notifications?unread=&page=&size=` | mis notificaciones, mas recientes primero (`size` maximo 100) |
| `GET /api/v1/notifications/unread-count` | `{"count": n}` |
| `POST /api/v1/notifications/read-all` | marca todas como leidas; `{"updated": n}` |
| `POST /api/v1/notifications/{id}/read` | marca una (idempotente: conserva el `readAt` original) |
| `GET /api/v1/notifications/stream` | stream SSE; cabecera opcional `Last-Event-ID` (un entero >= 0; si no, 400) |

Errores: `application/problem+json` (RFC 9457), tambien para 401/403 y los errores del framework; `type` es
`https://eventhub.dev/problems/<slug>`.

| Codigo | Cuando | slug |
|---|---|---|
| 400 | parametro invalido o `Last-Event-ID` mal formado | `validation-failed` |
| 401 | falta el token, no es valido o su `sub` no es un UUID | `unauthorized` |
| 404 | notificacion ajena o inexistente | `not-found` |
| 405 | metodo no permitido | `method-not-allowed` |
| 406 | el stream pide un tipo distinto de `text/event-stream` | `not-acceptable` |
| 429 | mas de `max-per-user` streams abiertos (lleva `Retry-After`) | `too-many-streams` |
| 500 | error inesperado, sin detalles internos | `internal-error` |

## Probar con curl

Usuarios del realm (solo desarrollo): `customer1` / `customer1_dev`, `customer2` / `customer2_dev`,
`organizer` / `organizer_dev` y `admin` / `admin_dev`. Client publico: `eventhub-web`. Estos comandos se han ejecutado
tal cual en un clon limpio. Para ver llegar una notificacion sin levantar catalog ni booking, se publica a mano en
RabbitMQ un `BookingConfirmed` con el envelope v1 (lo mismo que haria booking).

### 1. Token, usuario y mensaje de prueba

```bash
token() {  # token <usuario> <contrasena>
  curl -s -X POST http://localhost:8080/realms/eventhub/protocol/openid-connect/token \
    -d grant_type=password -d client_id=eventhub-web -d username="$1" -d password="$2" \
    | sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p'
}
new_uuid() {  # un UUID v4 con od y /dev/urandom: Git Bash no tiene uuidgen ni /proc
  h=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n'); echo "${h:0:8}-${h:8:4}-4${h:13:3}-a${h:17:3}-${h:20:12}"
}
N=http://localhost:8084
CUS=$(token customer1 customer1_dev)
# el userId del evento es el claim `sub` del token
USER_ID=$(printf '%s===' "$(echo "$CUS" | cut -d. -f2 | tr '_-' '/+')" | base64 -d 2>/dev/null | sed -n 's/.*"sub":"\([^"]*\)".*/\1/p')
```

### 2. Abrir el stream y provocar una notificacion

```bash
curl -N -H "Authorization: Bearer $CUS" $N/api/v1/notifications/stream     # en una terminal; Ctrl+C para salir
```

En otra terminal (con las variables del paso 1):

```bash
ENV='{"messageId":"'$(new_uuid)'","type":"BookingConfirmed","version":1,"occurredAt":"2026-12-01T10:00:00Z","correlationId":"'$(new_uuid)'","producer":"booking-service","data":{"bookingId":"'$(new_uuid)'","userId":"'$USER_ID'","eventId":"'$(new_uuid)'","paymentId":"'$(new_uuid)'","total":{"amount":"150.00","currency":"PEN"},"confirmedAt":"2026-12-01T10:00:00Z"}}'
curl -s -u eventhub:eventhub_dev -H content-type:application/json \
  http://localhost:15672/api/exchanges/%2F/eventhub.events/publish -X POST \
  -d '{"properties":{"content_type":"application/json"},"routing_key":"booking.booking.confirmed.v1","payload":"'"$(echo "$ENV" | sed 's/"/\\"/g')"'","payload_encoding":"string"}'
```

La primera terminal muestra (abreviado):

```
: stream open

id: 23
event: notification
data: {"id":"ae0f2cce-...","cursor":23,"type":"BOOKING_CONFIRMED","payload":{"bookingId":"...","eventId":"...","paymentId":"...", ...}}
```

`id` es el `cursor`: el cliente lo reenvia como `Last-Event-ID` para **reanudar sin huecos ni duplicados** (la base de
datos es la fuente de verdad; la entrega en vivo es de mejor esfuerzo). Cada ~20 s llega un `: keepalive`. Las cabeceras
de la respuesta son `Content-Type: text/event-stream`, `Cache-Control: no-cache` y `X-Accel-Buffering: no`.

```bash
curl -N -H "Authorization: Bearer $CUS" -H "Last-Event-ID: 22" $N/api/v1/notifications/stream   # reenvia el 23 y sigue en vivo
curl -s -o /dev/null -w "%{http_code}\n" -H "Authorization: Bearer $CUS" -H "Last-Event-ID: abc" $N/api/v1/notifications/stream   # 400
```

El stream **se cierra solo cuando expira el token** (`exp`) y cuando el servicio se apaga; el cliente reautentica o
reconecta con `Last-Event-ID` (ver ADR 0011).

### 3. REST

```bash
curl -s -H "Authorization: Bearer $CUS" $N/api/v1/notifications/unread-count               # {"count":1}
curl -s -H "Authorization: Bearer $CUS" "$N/api/v1/notifications?unread=true&size=2"       # {"content":[...],"page":0,"size":2,"totalElements":1,"totalPages":1}
curl -s -X POST -H "Authorization: Bearer $CUS" $N/api/v1/notifications/read-all           # {"updated":1}
```

## Topologia de mensajeria

Comprobada en el broker con el servicio en marcha:

| Pieza | Valor |
|---|---|
| Exchange (lo declara booking) | `eventhub.events`, topic |
| Cola | `notification-booking-events` (durable), 1 consumidor, `prefetch 1` |
| Enlaces | `booking.booking.confirmed.v1`, `...expired.v1`, `...cancelled.v1`, `...payment-refunded.v1` |
| DLQ | `notification-booking-events.dlq` (durable) |
| Eventos -> tipo | `BookingConfirmed` -> `BOOKING_CONFIRMED`, `BookingExpired` -> `BOOKING_EXPIRED`, `BookingCancelled` -> `BOOKING_CANCELLED`, `BookingPaymentRefunded` -> `PAYMENT_REFUNDED`. `BookingCreated` no notifica. |

Cola y DLQ se declaran **al arrancar**. Un fallo reintenta en proceso (1+2+4+8 s) y despues va a la DLQ sin bloquear los
mensajes siguientes. Un tipo desconocido o `BookingCreated` se confirma (ack) y se cuenta como `ignored`; una version mayor
desconocida del envelope va a la DLQ en el primer intento. Detalle en el ADR 0010.

## Metricas

Prometheus (`/actuator/prometheus`) **exige token**; sin el, 401. `health` e `info` son publicos.

```bash
ADM=$(token admin admin_dev)
curl -s -H "Authorization: Bearer $ADM" $N/actuator/prometheus | grep '^notification_'
```

| Metrica | Que cuenta |
|---|---|
| `notification_messages_consumed_total{outcome}` | intentos por resultado: `recorded`, `duplicate`, `ignored`, `poison`, `failed` (cuenta intentos, no mensajes: un veneno suma varios) |
| `notification_messages_dead_lettered_total` | mensajes enviados a la DLQ |
| `notification_stream_closed_total{reason}` | cierres de stream: `client_disconnect`, `token_expired`, `overflow`, `subscribe_timeout`, `shutdown`, `error` |
| `notification_stream_open` | streams abiertos ahora |
| `notification_live_delivery_failed_total` | notificaciones guardadas cuyo envio en vivo fallo (el cliente las recupera al reconectar) |

En condiciones sanas `notification_messages_dead_lettered_total` no crece y `notification_stream_open` vuelve a 0 cuando
nadie esta conectado (un valor que no baja es una fuga de streams). `shutdown` es un cierre causado por el apagado del
servicio: no cuenta como `client_disconnect` ni como `error`.

## Runbook: inspeccionar y reprocesar la DLQ

**Probado** contra el RabbitMQ del Compose: un mensaje con ids vacios (veneno) agoto los reintentos, aparecio en la DLQ,
se saco, se corrigio y se devolvio a su ruta original; se registro la notificacion y la DLQ quedo en 0.

La DLQ guarda el cuerpo original completo (con ids de usuario e importes): su acceso se restringe **igual que el de la cola
principal** (ADR 0010). Los comandos usan la API de gestion de RabbitMQ (`RMQ` es el prefijo de curl).

```bash
RMQ="-s -u eventhub:eventhub_dev -H content-type:application/json http://localhost:15672/api"
curl $RMQ/queues/%2F/notification-booking-events.dlq | sed -n 's/.*"messages":\([0-9]*\).*/\1/p'   # cuantos hay (las estadisticas se refrescan cada ~5 s)
```

1. **Inspeccionar sin consumir** (`ack_requeue_true` lo deja en la DLQ):

   ```bash
   curl $RMQ/queues/%2F/notification-booking-events.dlq/get -X POST \
     -d '{"count":1,"ackmode":"ack_requeue_true","encoding":"auto"}'
   ```

   Mira `properties.headers`: `x-original-exchange` y `x-original-routingKey` (a donde devolverlo) y
   `x-exception-stacktrace`; la causa util es la linea `Caused by: ...PoisonMessageException: Required text field missing or
   malformed: messageId`. Solo nombra el campo, nunca su valor.
2. **Entender la causa antes de tocar nada.** `PoisonMessageException` (JSON roto, envelope invalido o campo obligatorio
   ausente) y `UnsupportedVersionException` (version mayor del envelope) **no se arreglan reintentando**: o se corrige el
   productor (booking) o se corrige el mensaje a mano. Un fallo transitorio (base de datos caida) si basta reenviarlo igual.
3. **Sacarlo de la DLQ** (`ack_requeue_false` lo elimina; guarda el JSON devuelto) y, si hace falta, corregir el
   `payload`.
4. **Devolverlo a su ruta original** con la API de publicacion; el `messageId` del envelope es la clave de idempotencia,
   asi que reenviar uno ya procesado se ignora como duplicado:

   ```bash
   curl $RMQ/exchanges/%2F/eventhub.events/publish -X POST \
     -d '{"properties":{"content_type":"application/json"},"routing_key":"booking.booking.confirmed.v1","payload":"<el JSON corregido, con las comillas escapadas>","payload_encoding":"string"}'
   ```
5. **Comprobar:** `notification_messages_consumed_total{outcome="recorded"}` sube en 1, la DLQ vuelve a 0 y
   `unread-count` del usuario sube en 1.

## Apagado

`SIGTERM` (o `docker stop`) cierra en este orden: consumidor de mensajeria, streams SSE abiertos, servidor web (espera las
peticiones en curso) y pool de base de datos. Un stream abierto termina limpio y el proceso sale en segundos (medido en el
humo: ~3 s). Los streams se cierran **antes** que el servidor web: si no, el servidor esperaria su plazo completo (20 s).
Detalle y el defecto que lo destapo, en el ADR 0011.

## Tests

```bash
./mvnw -pl services/notification-service -am verify   # unitarios, integracion (Testcontainers), ArchUnit y cobertura
docs/mutations/notification/run.sh                    # 43 mutaciones (necesita Docker y arbol limpio; una a la vez)
docs/smoke/smoke.sh                                   # humo de extremo a extremo con los tres servicios
```

Los `*IT` usan PostgreSQL y RabbitMQ reales con Testcontainers y **comparten un unico contexto de Spring**. Los tests
reactivos corren con BlockHound activo: una llamada bloqueante en un hilo no bloqueante los hace fallar. `docs/smoke/run`
y los logs del humo no se versionan.

## Limitaciones conocidas

- **Entrega en vivo de mejor esfuerzo:** la base de datos es la fuente de verdad; si el envio en vivo falla o el buffer
  se desborda, el stream se cierra y el cliente recupera lo perdido con `Last-Event-ID`.
- **Una sola instancia:** la difusion es en memoria (`Sinks.Many`); varias instancias requieren un camino de escalado que
  el ADR 0011 describe y **no implementa**.
- **Un token revocado no se detecta** mientras no expire (el servicio no consulta al emisor); el stream se cierra en `exp`.
- **Paginacion con OFFSET** en el listado REST: simple y suficiente a este volumen, degrada con paginas muy profundas
  (ADR 0009).
- **`concurrency 1` es una garantia, no un ajuste:** subirla rompe el orden de `cursor` frente al de commit y con ello la
  reanudacion sin huecos (ADR 0009).
- Sin retencion ni purga de notificaciones, sin push ni correo, sin fan-out de eventos de catalog (fuera de alcance del MVP).
