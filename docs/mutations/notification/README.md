# Mutaciones de notification-service

Cada `.patch` introduce un bug a proposito. `run.sh` aplica uno a uno, ejecuta la suite del servicio,
cuenta los tests que fallan y revierte el parche. Sale con codigo 1 si alguna mutacion no rompe nada.
Exige arbol limpio. Mismo mecanismo que `docs/mutations/run.sh` (booking-service).

```bash
docs/mutations/notification/run.sh        # todas
docs/mutations/notification/run.sh 01     # una
```

**Margen minimo** marca las mutaciones que detecta un solo test: todas se detectan, pero si ese test se rompe o se renombra la mutacion sobrevive sin aviso. Medicion final: 43 de 43 detectadas.

| Mutacion | Que rompe | Tests que fallan | Clases que la detectan |
|---|---|---|---|
| 01-mark-read-overwrites-read-at | `markRead` ya no conserva el `readAt` original: cada llamada lo pisa | 13 | InMemoryNotificationRepositoryContractTest,NotificationQueriesTest,NotificationTest |
| 02-mark-read-by-skips-ownership-check | `markReadBy` no comprueba el propietario: una notificacion ajena se marca leida | 3 | NotificationTest |
| 03-stream-without-cursor-dedupe | el vivo ya no descarta lo que tiene cursor menor o igual al ultimo enviado: lo que esta en la relectura y en el buffer sale dos veces | 9 | StreamNotificationsServiceTest |
| 04-stream-truncates-the-replay-to-one-page | la reanudacion lee una sola pagina y no sigue hasta agotar las pendientes | 25 | ReplayOverR2dbcIT,StreamClosureIT,StreamClosuresTest,StreamNotificationsServiceTest,StreamResumeIT,StreamShutdownTest,StreamsAndPoolIT |
| 05-stream-does-not-release-the-slot-when-it-ends | el slot no se libera cuando el stream termina, falla o se cancela | 18 | StreamClosureIT,StreamLeakTest,StreamLimitsIT,StreamNotificationsServiceTest,StreamShutdownTest,StreamSocketLevelIT |
| 06-close-does-not-release-the-slot | `close()` de un stream que nunca se suscribio no libera el slot | 4 | StreamLeakTest,StreamNotificationsServiceTest |
| 07-record-fails-when-publishing-fails | un fallo al publicar en vivo hace fallar `RecordNotification` (no se hace ack) | 4 | FailureLoggingTest,RecordNotificationServiceTest |
| 08-stream-subscribes-to-live-after-the-first-read | se suscribe a lo vivo despues de la primera lectura: lo que llega durante la relectura se pierde | 2 | StreamNotificationsServiceTest |
| 09-insert-without-on-conflict | la insercion pierde `ON CONFLICT DO NOTHING`: una reentrega es un error en vez de un no-op | 8 | BookingEventsEndToEndIT,BookingEventsResilienceIT,R2dbcNotificationRepositoryContractIT,RecordingOverR2dbcIT |
| 10-mark-read-overwrites-in-sql | el `UPDATE` pierde el `COALESCE`: marcar leida de nuevo pisa el `readAt` original | 2 | R2dbcNotificationRepositoryContractIT |
| 11-mark-read-ignores-the-owner-in-sql | el `UPDATE` ignora `user_id`: la notificacion ajena se marca leida | 2 | R2dbcNotificationRepositoryContractIT |
| 12-stream-merge-without-prefetch-1 | `merge` con el prefetch por defecto (32): absorbe elementos y esconde el desbordamiento del buffer acotado | 4 | StreamClosuresTest,StreamLeakTest,StreamNotificationsServiceTest |
| 13-stream-heartbeat-without-backpressure-drop | un latido que el cliente no puede tomar hace fallar el stream | 1 | StreamNotificationsServiceTest (**margen minimo**: un solo test) |
| 14-mark-all-read-without-user-filter | `markAllRead` sin filtro de `user_id`: marca las de todos | 5 | NotificationsApiIT,R2dbcNotificationRepositoryContractIT,TwoUsersIT,UserFromTokenIT |
| 15-list-without-user-filter | el listado y su total sin filtro de `user_id` | 10 | NotificationsApiIT,R2dbcNotificationRepositoryContractIT,TwoUsersIT,UserFromTokenIT |
| 16-unread-count-without-user-filter | el contador de no leidas sin filtro de `user_id` | 12 | NotificationsApiIT,R2dbcNotificationRepositoryContractIT,StreamsAndPoolIT,TwoUsersIT,UserFromTokenIT |
| 17-subscribe-timer-not-cancelled-on-subscribe | el temporizador de `subscribeWithin` no se cancela al suscribirse el stream | 3 | StreamClosuresTest,StreamNotificationsServiceTest,StreamShutdownTest |
| 18-any-subject-is-accepted | cualquier `sub` se acepta como `userId`, aunque no sea un UUID | 2 | SecurityIT |
| 19-the-500-leaks-the-exception-message | el 500 devuelve el mensaje de la excepcion en el ProblemDetail | 5 | CorrelationIdIT,ProblemHandlerIT |
| 20-429-without-retry-after | el 429 de `too-many-streams` sale sin la cabecera `Retry-After` | 4 | ProblemHandlerIT,RetryAfterConfigIT,RetryAfterRoundingIT,StreamLimitsIT |
| 21-correlation-id-not-in-the-context | el filtro no escribe el `correlationId` en el Reactor Context: el log no lo lleva al MDC | 1 | CorrelationIdIT (**margen minimo**: un solo test) |
| 22-context-propagation-not-enabled | se quita `spring.reactor.context-propagation=auto`: el Reactor Context ya no llega al MDC tras un salto de hilo | 1 | CorrelationIdIT (**margen minimo**: un solo test) |
| 23-user-id-from-the-query | el controller lee el usuario de `?userId=` cuando viene, en vez de solo del token | 3 | UserFromTokenIT |
| 24-foreign-notification-answers-differently | marcar una notificacion ajena ya no es "no encontrada": se contesta distinto que una inexistente | 10 | ErrorResponsesIT,MissingOrForeignIT,NotificationQueriesTest,NotificationTest,OpenApiConformanceIT,TwoUsersIT,UserFromTokenIT |
| 25-size-limit-removed | desaparece el maximo de `size`, en el caso de uso y en el contrato | 3 | NotificationQueriesTest,RequestValidationIT |
| 26-validator-ignores-response-headers | el validador ignora las cabeceras de respuesta obligatorias que faltan (el `Retry-After` del 429) | 1 | ResponseConformanceTest (**margen minimo**: un solo test) |
| 27-undeclared-properties-check-disabled | el comprobador opt-in de propiedades no declaradas no hace nada | 7 | ResponseConformanceTest |
| 28-broadcaster-without-user-filter | el difusor entrega a cada stream lo publicado para cualquier usuario | 4 | SinkNotificationBroadcasterTest,StreamIsolationIT,StreamNotificationsServiceTest,StreamSocketLevelIT |
| 29-last-event-id-ignored | el stream valida `Last-Event-ID` pero lo ignora: no reanuda | 8 | StreamClosureIT,StreamHeartbeatIT,StreamIsolationIT,StreamResumeIT |
| 30-stream-without-accel-buffering-header | el stream sale sin `X-Accel-Buffering: no` | 1 | StreamFormatIT (**margen minimo**: un solo test) |
| 31-stream-compression-enabled | la compresion se activa tambien para `text/event-stream` | 1 | StreamFormatIT (**margen minimo**: un solo test) |
| 32-slot-not-released-when-the-response-is-cancelled | el slot no se libera cuando el cliente cancela la respuesta (si el stream termina o falla, si lo libera) | 10 | StreamClosureIT,StreamLeakTest,StreamLimitsIT,StreamNotificationsServiceTest,StreamSocketLevelIT |
| 33-stream-ignores-the-token-expiry | el stream no termina en el `exp` del token | 5 | StreamClosureIT,StreamClosuresTest,StreamLeakTest,StreamNotificationsServiceTest |
| 34-mid-stream-error-reaches-the-client | un fallo a mitad de stream no se convierte en un final limpio: llega al manejador de errores por defecto, que lo registra con su mensaje y su pila | 1 | StreamClosureIT (**margen minimo**: un solo test) |
| 35-unknown-type-throws | un tipo desconocido (o `BookingCreated`) lanza en vez de confirmarse con ack: se reintenta y acaba en la DLQ | 2 | BookingEventsConsumerTest,BookingEventsResilienceIT |
| 36-unsupported-version-is-retried | se quita `retryable-exceptions`: la version mayor desconocida se reintenta 5 veces antes de la DLQ | 2 | BookingEventsResilienceIT,BookingTopologyConfigTest |
| 37-payload-in-the-log | el rechazo de un mensaje venenoso escribe el cuerpo en el log | 4 | BookingEventsConsumerTest,BookingEventsResilienceIT |
| 38-poison-swallowed-with-ack | el veneno se registra pero no se relanza: el binder lo confirma con ack y no llega a la DLQ | 10 | BookingEventsConsumerTest,BookingEventsResilienceIT |
| 39-retries-without-limit | `max-attempts` sin limite practico en la configuracion de produccion (solo lo ve el test de configuracion: el perfil `test` fija sus propios intentos) | 1 | BookingTopologyConfigTest (**margen minimo**: un solo test) |
| 40-ack-before-commit | el consumidor se suscribe sin `block`: confirma el mensaje antes de que la fila este confirmada | 10 | BookingEventsConsumerTest,BookingEventsEndToEndIT |
| 41-concurrency-two | `concurrency: 2` en el binding: dos escritores, el orden del cursor deja de ser el del commit | 3 | BookingEventsEndToEndIT,BookingTopologyConfigTest |
| 42-user-misrouted | el `userId` de la notificacion sale de otro campo del evento (`bookingId`) | 13 | BookingEventMappingTest |
| 43-broadcast-before-commit | se publica al stream antes de que exista la fila, con un cursor que aun no tiene | 5 | BookingEventsEndToEndIT |

Las mutaciones 11, 14, 15 y 16 las detecta, entre otros, el test de dos usuarios con datos mezclados
(`should_keep_every_operation_inside_the_users_own_data_...`), que cubre contador, listado, marcar leida y
marcar todas.

Resultado medido el 2026-11-28 sobre el hito N4 (dominio, aplicacion y persistencia) y el 2026-11-29 para
las 17-22 sobre N5a (errores, seguridad y correlacion; las 17, 21 y 22 las rompe un solo test cada una). Las 17-22 se
volvieron a medir sobre el arbol final de N5a, tras el fix (traceId en el cuerpo, `Retry-After` configurable y redondeado hacia arriba)
y tras quitar las ramas inalcanzables (403, 415, `AuthenticationException`): los mismos numeros. Las 23-27 se midieron
sobre el arbol final de N5b. Las 28-31 se midieron sobre N5c1 (endpoint SSE). Las 05 y 06 dejaron de aplicar cuando N5a
modifico `StreamNotificationsService` y nadie lo vio; se regeneraron en N5c1 y otra vez en N5c2 (cambia el codigo que
rodean: 05, 06 y 17). Para que no
vuelva a pasar, `run.sh --check` comprueba sin compilar que todos los parches aplican y falla con ruido si alguno no:
se ejecuta al cierre de cada hito. Las 26 y 27 viven en `libs/contract-testing`: `run.sh` cuenta tambien los tests de esa libreria.
La 25 quita el maximo en los dos sitios (caso de uso y contrato): quitar solo uno no se veria, porque el otro lo sigue
imponiendo (defensa en profundidad). Las 32-34 se midieron sobre N5c2 (cierre del stream). Las 35-39 se midieron sobre N6b (consumidor: veneno,
version desconocida, tipo desconocido, logs y reintentos), cada una sobre su familia (`BookingEvent*Test`,
`BookingTopologyConfigTest` y `BookingEventsResilienceIT`).

Recuentos medidos de las 35-39 (tests que fallan; quien los ve):

- 35 `unknown-type-throws`: 2 (`BookingEventsConsumerTest`, `BookingEventsResilienceIT`).
- 36 `unsupported-version-is-retried`: 2 (`BookingEventsResilienceIT`, `BookingTopologyConfigTest`).
- 37 `payload-in-the-log`: 4 (`BookingEventsConsumerTest`, `BookingEventsResilienceIT`).
- 38 `poison-swallowed-with-ack`: 10 (`BookingEventsConsumerTest`, `BookingEventsResilienceIT`).
- 39 `retries-without-limit`: 1, y **solo la detecta `BookingTopologyConfigTest`**: el perfil `test` fija sus propios
  intentos (5, con esperas cortas), asi que ningun test de integracion ve el valor de produccion. Si ese test se
  borrara, esta mutacion sobreviviria.

## Como se mide

- **Familia de tests.** Cada mutacion de stream (05, 06, 17, 28-34) solo ejecuta la familia que puede verla, la de
  `families.conf` (`Stream*Test`, `*Closures*Test`, `FailureLoggingTest`, `SinkNotificationBroadcasterTest`,
  `InMemoryStreamSlotsTest` y `Stream*IT`). Una mutacion sin linea en ese fichero ejecuta el modulo entero. El numero
  de la tabla es el de esa familia.
- **Plazos.** La JVM de tests muere a los 10 min (`-Dsurefire.timeout`) y la medicion entera a los 15
  (`MUTATION_TIMEOUT`): si salta, la fila dice `CUELGUE`, cuenta como superviviente y hay que abrir seguimiento. Dentro
  de los tests, JUnit corta a los 60 s, todo `StepVerifier.verify()` a los 10 s y el cliente SSE de test espera 30 s a
  un evento.
- **El arbol no se restaura con `git checkout`.** `run.sh` solo deshace el parche con `git apply -R`; si no esta
  aplicado, avisa y no toca nada. Un respaldo con `git checkout` ya costo trabajo sin commitear una vez.
- **Antes de cerrar un hito:** `run.sh --check`.

Las 09-11 y las 18-25 y 28-34 necesitan Docker (Testcontainers). Las 40-43 (extremo a extremo con RabbitMQ real) se midieron sobre N6c, una a una y sin otras tareas en paralelo.
En la 43 el cursor falso es alto a proposito: con cursor 0 el stream lo descarta (`cursor <= ultimo enviado`) y la mutacion no se notaba. La 41 la ven dos clases: el IT mide el efecto (dos llamadas a la vez) y el test de configuracion fija el valor.
