# Anexo para CLAUDE.md: reglas de `notification-service`

> Agrega este bloque al final de `CLAUDE.md`. **Amplia** las reglas existentes para un servicio **reactivo** (WebFlux + R2DBC);
> donde choque con una regla general (por ejemplo `@Transactional`, JDBC, `block()`), manda este anexo para `notification-service`.

## notification-service: reglas especificas

### Stack reactivo
- Spring WebFlux, Spring Data R2DBC (o `DatabaseClient`) y Reactor. **Flyway usa JDBC solo al arrancar** (migraciones); en el camino de ejecucion
  no hay JDBC ni llamadas bloqueantes.
- Puerto 8084 (gestion en 8085 fuera de local/test). Base de datos `notification` (init script en el compose, como `booking`).
- Hexagonal con matices reactivos:
  - `domain`: **sin Reactor**, sin Spring, sin Jackson. Solo JDK.
  - `application`: puede usar `Mono`/`Flux` (Reactor es una biblioteca, no un framework de aplicacion); los puertos son reactivos. Sin anotaciones de Spring.
  - `infrastructure`: adaptadores (web, R2DBC, mensajeria) y `@Configuration`.
- **Prohibido `.block()`, `.toFuture().get()`, `Thread.sleep` y JDBC** en `domain`, `application` y adaptadores web/persistencia. La **unica** excepcion es la clase del
  adaptador consumidor de mensajeria (ver mas abajo). Se verifica con ArchUnit.
- **BlockHound** activo en todos los tests reactivos (instalado una vez). Un test que dispare una llamada bloqueante en un hilo no bloqueante debe fallar.
- Tests reactivos con `StepVerifier` y `VirtualTimeScheduler`; nunca `sleep`.
- Propagacion de contexto: `X-Correlation-Id` y `traceId` viajan por el **Reactor Context** y se vuelcan al MDC (habilitar la propagacion automatica de contexto
  de Reactor/Micrometer). Test: el log de un consumidor y el de una peticion HTTP llevan su correlationId.

### Notificaciones
- Una notificacion **por evento y por usuario**. Eventos consumidos (solo de `booking-service`):
  `BookingConfirmed` -> `BOOKING_CONFIRMED`; `BookingExpired` -> `BOOKING_EXPIRED`; `BookingCancelled` -> `BOOKING_CANCELLED`;
  `BookingPaymentRefunded` -> `PAYMENT_REFUNDED`. `BookingCreated` **no** genera notificacion.
- Dominio: `Notification` (id UUID, cursor, userId, type, payload tipado, createdAt, readAt), `NotificationType` y un `sealed interface NotificationPayload`
  con un `record` por tipo (espejo del evento). La serializacion a JSON es de `infrastructure`.
- `markRead` es idempotente y conserva el `readAt` original. `markAllRead` devuelve cuantas cambiaron.
- **Idempotencia:** `UNIQUE (user_id, source_message_id)` y `INSERT ... ON CONFLICT DO NOTHING` con `RETURNING`; solo si se inserto se publica al stream en vivo.
  Un duplicado at-least-once no genera dos notificaciones ni dos emisiones SSE. No se usa tabla `processed_message`: la propia clave unica es la idempotencia (ADR).
- `source_message_id` = `messageId` del envelope del evento. `userId` y `bookingId` salen del `data` del evento.
- Sin ampliaciones fuera de alcance: no hay fan-out de eventos de catalog, ni push/email, ni retencion/purga, ni multi-instancia.

### Consumo de eventos
- Una cola `notification-booking-events` con las 4 routing keys `booking.booking.<confirmed|expired|cancelled|payment-refunded>.v1`; DLQ `notification-booking-events.dlq`.
  Cola y DLQ se **declaran al arrancar**. `concurrency 1`, `prefetch 1`.
- Reintentos **en proceso** con backoff (mismos criterios que booking: total modesto y configurable); al agotarse -> DLQ, sin bloquear los siguientes. JSON roto, envelope invalido o campo obligatorio
  ausente de un tipo conocido -> reintentos y DLQ. Version mayor desconocida del envelope -> DLQ en el primer intento (reintentar no la arregla).
  Tipo desconocido o `BookingCreated` (no notifica) -> **ack** + log debug + metrica, nunca DLQ. **Lector tolerante:** ignora campos desconocidos, falla si falta uno obligatorio.
- **Adaptador consumidor imperativo** (decision a documentar en ADR): corre en el hilo del listener AMQP, que no es un hilo del event loop, y suscribe al caso de uso reactivo con
  `block(timeout)`. Es **el unico lugar** donde se permite `block()`. Asi se conservan las semanticas ya probadas de reintento y DLQ de booking.
  Si en la planificacion propones el binder reactivo, justifica que preserva orden, reintentos y DLQ.
- La publicacion al stream en vivo ocurre **despues** de que la fila este confirmada en la BD, nunca antes.
- Metricas: mensajes consumidos, fallidos, enviados a DLQ, notificaciones registradas, duplicados ignorados.

### Cursor y orden (por que `concurrency 1`)
- `cursor` es una columna `BIGINT GENERATED ALWAYS AS IDENTITY`. Con **un solo escritor** (consumidor con concurrency 1), el orden de `cursor` coincide con el orden de commit,
  y por tanto reanudar con `Last-Event-ID` no pierde notificaciones. **Subir la concurrencia rompe esa garantia** (un cursor menor podria confirmarse despues de uno mayor ya entregado):
  no cambiarlo sin un ADR que lo resuelva.

### SSE
- `GET /api/v1/notifications/stream` (`text/event-stream`), implementado a mano (no generado). Cabeceras: `Cache-Control: no-cache`, `X-Accel-Buffering: no`.
- Formato: `id: <cursor>`, `event: notification`, `data: <JSON de Notification>`; heartbeat `: keepalive` cada ~20 s (configurable).
- **Reanudacion sin huecos ni duplicados:** suscribirse primero a la fuente en vivo (con buffer), luego reenviar desde la BD las de `cursor > Last-Event-ID` en paginas de 500 hasta agotar las pendientes (en orden, sin truncar),
  y descartar del flujo en vivo las de `cursor <=` el ultimo reenviado. `Last-Event-ID` invalido -> 400.
- **Aislamiento:** un usuario nunca recibe notificaciones de otro (test explicito con dos usuarios conectados a la vez).
- **Contrapresion:** buffer acotado por suscriptor; si se desborda, **se cierra el stream** y el cliente reconecta con `Last-Event-ID` (la BD es la fuente de verdad). Nada de descartar en silencio.
- El stream **se cierra cuando expira el token** (`exp` del JWT); el cliente reautentica y reconecta.
- Maximo 5 streams simultaneos por usuario (configurable); el sexto -> 429 `too-many-streams`. Los contadores se liberan al cerrarse el stream, sea cual sea la causa (test de fuga).
- Difusion en memoria (`Sinks.Many`) de una **sola instancia**: documentado como limitacion y camino de escalado (ADR), sin implementarlo.

### API REST y seguridad
- Contract-first para los endpoints REST desde `contracts/openapi/notification-api.yaml` (interfaces reactivas generadas, `interfaceOnly`). El endpoint SSE queda fuera de la generacion.
- `userId` desde `sub` (si no es UUID -> 401); notificacion ajena -> 404; listados filtrados **en SQL** por usuario (test con dos usuarios y paginacion).
- ProblemDetail (RFC 9457) como en los otros servicios, tambien para 401/403 (en WebFlux via `ServerAuthenticationEntryPoint`/`ServerAccessDeniedHandler`) y para errores del framework.
- Conformidad de las respuestas REST con el OpenAPI; para el SSE, tests de cabeceras y formato.

### Soporte de test compartido
- Con este tercer servicio se **extrae** a `libs/test-support` (scope test) lo que catalog y booking duplican: contenedores compartidos de PostgreSQL y RabbitMQ, `TestTokens` y las reglas
  de ArchUnit comunes. Catalog y booking deben seguir en verde. Actualizar el ADR 0007.
