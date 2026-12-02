# 0010. Consumidor imperativo con `block(timeout)` acotado

- Estado: aceptada (N6a: topologia y camino feliz; N6b y N6c completan los fallos y el extremo a extremo)
- Fecha: 2026-12-01
- Alcance: `notification-service`

## Contexto y problema

`notification-service` es reactivo (WebFlux, R2DBC) y consume los eventos de `booking-service` por RabbitMQ.
El caso de uso `RecordNotification` devuelve un `Mono`. Hay que decidir como lo llama el consumidor de mensajes
sin romper lo que ya se probo en booking (ADR 0008): un solo hilo, un mensaje a la vez, reintentos en proceso con
backoff y DLQ sin bloquear la cola.

## Decision

1. **Adaptador consumidor imperativo.** `BookingEventsConsumer` es un `Consumer<Message<byte[]>>` (binding
   `bookingEvents-in-0`). Corre en el hilo del listener AMQP, que **no es un hilo del event loop**, lee el envelope
   (`BookingEventReader`) y llama al caso de uso con `block(timeout)`.
2. **Es el unico lugar donde se permite bloquear.** Una regla de ArchUnit prohibe, fuera de esa clase,
   `Mono.block*`, `Flux.block*`, `CompletableFuture.get/join` y `Thread.sleep`
   (`nothing_blocks_outside_the_message_consumer`). BlockHound sigue activo en los tests reactivos.
3. **El timeout es menor que el tope del backoff.** `eventhub.notification.messaging.block-timeout` (10 s) debe
   quedar por debajo de `back-off-max-interval` (30 s); un test lo comprueba con los valores por defecto. Si vence,
   Reactor lanza `IllegalStateException("Timeout on blocking read ...")` y cancela la suscripcion; el binder lo trata
   como cualquier fallo: reintenta y, al agotar los intentos, envia a la DLQ.
4. **No se usa el binder reactivo.** No se propone `Function<Flux<...>>`: con el binder reactivo el reintento y la
   DLQ configurados para el consumidor no son los de este camino (los errores se resuelven dentro del `Flux`), y
   habria que volver a demostrar el orden, los reintentos y la DLQ que ya estan probados con el binder imperativo.
   Si algun dia se cambia, ese ADR debera demostrar que conserva las tres cosas.

### Topologia (la que booking publica de verdad)

| Elemento | Valor |
|---|---|
| Exchange | `eventhub.events` (topic) |
| Cola | `notification-booking-events` (nombre = grupo, `queue-name-group-only`) |
| Routing keys | `booking.booking.{confirmed,expired,cancelled,payment-refunded}.v1` |
| DLQ | `notification-booking-events.dlq` (`auto-bind-dlq`, `republish-to-dlq`, `requeue-rejected=false`) |
| Consumo | `concurrency 1`, `prefetch 1` |
| Reintentos | 5 intentos, backoff 1 s x2 hasta 30 s |

Las routing keys salen de la descripcion de cada esquema de `contracts/events`; `BookingTopologyConfigTest` las lee
de ahi y las compara con `application.yml`. `booking.booking.created.v1` **no** se enlaza: `BookingCreated` no
genera notificacion, asi que ni siquiera llega a la cola. El tipo desconocido que si llegue (N6b) se confirma con ack.

## Entrega en vivo de mejor esfuerzo

El orden es: fila confirmada en la base de datos -> publicacion al difusor en memoria. La idempotencia es
`UNIQUE (user_id, source_message_id)` con `ON CONFLICT DO NOTHING ... RETURNING`; **solo si se inserto se publica**.

Consecuencia: si el primer intento confirma la fila y falla antes de publicar (un timeout del `block`, una caida del
proceso, un error del difusor), la **reentrega detecta el duplicado y no vuelve a publicar**. Esa notificacion no sale
por el stream abierto en ese momento. No se pierde: esta en la base de datos y el cliente la recibe al reconectar con
`Last-Event-ID` (la reanudacion lee de la BD, ADR 0009 y 0011). Publicar de nuevo en la reentrega romperia la regla de
"una emision SSE por notificacion" cuando el duplicado es solo un reintento de un mensaje ya entregado.

Recomendacion al cliente: **reconciliar al renovar el token** (reconectar siempre con el ultimo `id` recibido) o
consultar el contador de no leidos (`GET /api/v1/notifications/unread-count`) cuando la interfaz lo necesite. Un
contador que no cuadra con lo recibido indica una notificacion pendiente de reanudar.

## Cuando booking emita `v2`

Un cambio incompatible crea `v2` con **otra routing key** (CLAUDE.md). La cola solo esta enlazada a las claves `v1`,
asi que los mensajes `v2` **no llegarian** a este servicio: el broker confirma y los descarta si ninguna cola esta
enlazada. Es un fallo silencioso: se dejarian de generar notificaciones sin ningun error.

Por eso, **antes de que booking emita `v2` de un tipo**: (1) este servicio debe saber leerlo (lector y mapeo de
dominio para `v2`), (2) hay que enlazar la nueva routing key a la cola, manteniendo `v1` mientras convivan, y (3) se
despliega este servicio primero. La regla "version mayor desconocida -> DLQ en el primer intento" (N6b) solo protege
cuando un mensaje con una version que no leemos llega por una clave que si esta enlazada; no sustituye a lo anterior.

## Consecuencias

- **La cola se bloquea mientras un mensaje se reintenta.** Con un solo consumidor y `prefetch 1`, un mensaje que falla
  retiene la cola 1+2+4+8 = 15 s (5 intentos, 4 esperas). Si ademas cada intento agota el `block` (caso de un caso de
  uso colgado), el peor caso es 5 x 10 s + 15 s = 65 s. Es aceptable con este volumen; el tope debe revisarse si el
  volumen crece. Ambos valores son configurables.
- Un reintento tras un timeout puede encontrar la fila ya insertada: el duplicado se ignora, nunca se crea una segunda
  notificacion.
- Mientras el consumidor bloquee un hilo del listener, no bloquea ningun hilo del event loop: BlockHound lo vigila en
  los tests de la parte reactiva.
- Los tests no arrancan el binding con el contexto (`auto-startup=false` en el perfil `test`): un contexto en cache
  competiria por la cola. `BookingEventsConsumerIT` lo arranca y lo detiene.
- Metricas del consumidor (consumidos, fallidos, DLQ, registrados, duplicados) y el manejo de mensajes venenosos y
  desconocidos llegan en N6b.
