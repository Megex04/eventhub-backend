# 0010. Consumidor imperativo con `block(timeout)` acotado

- Estado: aceptada y verificada (topologia, fallos y DLQ, arranque con el broker degradado; el humo de `docs/smoke` y el runbook de la DLQ del README del servicio se ejecutaron contra un RabbitMQ real). Quedan **dos asuntos abiertos**, al final.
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

## Que pasa con cada mensaje (N6b)

| Mensaje | Intentos | Resultado | `consumed{outcome}` |
|---|---|---|---|
| Valido y aplicado | 1 | ack, fila nueva y emision SSE | `recorded` |
| Duplicado (misma `messageId` y usuario) | 1 | ack, sin fila ni emision | `duplicate` |
| Tipo desconocido con envelope valido, o `BookingCreated` | 1 | ack + log `debug` + metrica; nunca DLQ | `ignored` |
| Version mayor desconocida (`version` > 1) | 1 | DLQ al primer intento: el binder no la reintenta (`retryable-exceptions`) | `poison` |
| JSON roto, envelope invalido o campo obligatorio ausente o mal formado de un tipo conocido (un importe numerico, un id que no es UUID) | 5 | reintentos con backoff y DLQ | `poison` |
| El caso de uso falla, o el `block` vence | 5 | reintentos con backoff y DLQ | `failed` |

Cuenta cada **intento**, no cada mensaje: uno que se reintenta cinco veces suma cinco. `notification.messages.dead.lettered`
cuenta los mensajes enviados a la DLQ (uno por mensaje). Los cinco contadores existen a cero desde el arranque.

`UnsupportedVersionException` es una clase aparte de `PoisonMessageException` a proposito: la primera no se reintenta, la
segunda si, y el clasificador de reintentos del binder decide por la clase.

**Lector tolerante.** Ignora los campos desconocidos del envelope y de `data` (no los lee), y solo guarda en la base de
datos lo que el contrato nombra: el `payload` se construye con el record tipado de cada evento, asi que un campo extra no
llega a persistirse ni a salir por la API. Falla si falta uno obligatorio. Un importe que llega como numero y no como
cadena se rechaza (CLAUDE.md: el dinero viaja como cadena).

**La DLQ conserva el original.** El mensaje se republica con el cuerpo intacto y con las cabeceras `x-original-exchange` y
`x-original-routingKey`, que dicen por que clave llego. La cola principal queda vacia y el siguiente mensaje valido se
procesa (cubierto en cada caso del `BookingEventsResilienceIT`).

## Datos personales en la DLQ y en los logs

Un evento lleva ids de usuario y reserva e importes. Dos consecuencias:

- **El acceso a la DLQ se restringe igual que el de la cola principal.** La DLQ guarda el cuerpo original completo, asi
  que quien pueda leerla ve lo mismo que quien lee `notification-booking-events`: mismos usuarios del broker, mismos
  permisos, misma retencion. No es una cola "de depuracion" con menos control.
- **La cabecera de excepcion de `republish-to-dlq` solo lleva nombres de campo.** El binder copia a `x-exception-message` y
  `x-exception-stacktrace` el mensaje de la excepcion y su traza, y las excepciones de este servicio nombran el campo que
  falla ("userId must be a UUID"), nunca su valor. Por eso el lector **no encadena la causa** del parser JSON: sus mensajes
  citan el texto que no pudo leer, que es payload. Ni los logs ni esas cabeceras deben contener un valor del payload; un
  test con un valor reconocible en un JSON roto, en un id invalido y en un importe lo comprueba sobre los logs de todo el
  proceso y sobre las cabeceras de la DLQ. Si se anade una excepcion nueva, su mensaje debe seguir esa regla.

El consumidor registra, al fallar, el resultado, el intento, la **clase** de la excepcion y si va a reintentarse o a la DLQ.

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

## Arranque con el broker degradado: fallar rapido

La cola y su DLQ se declaran al arrancar el binding. **El servicio debe fallar rapido, no esperar, si el broker esta
degradado** (alarma de memoria o de disco, red que no responde, broker pausado): un arranque que se queda minutos en una
llamada al broker deja al orquestador sin senal y a una persona sin diagnostico.

- **Los plazos estan acotados en la configuracion, no en el codigo.** En Spring Boot 4.2.0 existe
  `spring.rabbitmq.channel-rpc-timeout` y su valor **por defecto es de 10 minutos**; `spring.rabbitmq.connection-timeout`
  no tiene valor por defecto. `application.yml` fija los dos a 5 s. Comprobado: con el broker pausado despues de abrir una
  conexion, el arranque del binding vuelve a los 5006 ms, es decir, los 5 s llegan a la conexion que usa el binder.
- **Limitacion observada:** esa espera acotada **termina sin lanzar una excepcion**; el binder registra el fallo de la
  declaracion y sigue. Un servicio que arranca con el broker degradado puede quedar levantado sin consumidor hasta que
  `RabbitAdmin` redeclare la cola al reconectar. Declararlo "listo" en ese estado no es fallar rapido. Pendiente
  (no implementado): que la comprobacion de readiness incluya que la cola existe (declaracion pasiva) y que el arranque
  falle si no se puede confirmar en el plazo.
- **En los tests**, una creacion de contexto que no termina no la cubre `@Timeout` ni el limite de ciclo de vida de
  JUnit. `StartupWatchdogExtension` da a cada clase 120 s desde `beforeAll` hasta el primer `beforeEach` (el tramo donde
  se crea el contexto) y, si vence, **recoge la evidencia en caliente** en `target/stall-evidence/<instante>/`: todos los
  hilos con su pila (el principal primero), la lista y el estado de los contenedores, los logs, las alarmas, la memoria y
  las conexiones de RabbitMQ, `docker system df` y el espacio libre en disco. Despues interrumpe el hilo y, si no
  reacciona en 20 s, termina la JVM: el build falla en un par de minutos, no en los 10 del limite del fork. Ademas,
  `junit.jupiter.execution.timeout.lifecycle.method.default = 2m` acota `@BeforeAll` y `@BeforeEach`.
- **Causa del paron observado (dos veces: 439 s y 507 s, siempre tras abrir la conexion y antes de declarar la cola):
  no determinada.** La hipotesis del RPC por defecto (10 min) queda descartada para este servicio, porque los 5 s si
  se aplican. Siguen abiertas la alarma de memoria o de disco del broker y la resolucion de nombres en Docker sobre
  Windows; la evidencia de la proxima vez decidira entre ellas.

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
- Tiempos de produccion de los reintentos: 5 intentos, backoff 1 s x2 hasta 30 s. Los tests los acortan (200 ms hasta
  800 ms) por propiedad en el perfil `test`; `BookingTopologyConfigTest` fija los de produccion.

## Asuntos abiertos

Decisiones **no tomadas** ni implementadas; no son parte de lo aceptado arriba.

1. **Readiness y cola declarada.** La comprobacion de readiness no verifica que la cola exista (declaracion pasiva) y el
   arranque no falla si no puede confirmarlo en el plazo: con el broker degradado el servicio puede quedar levantado sin
   consumidor hasta que `RabbitAdmin` redeclare la cola (ver "Arranque con el broker degradado").
2. **Causa del paron de arranque de los tests en Docker sobre Windows: no determinada** (dos observaciones, 439 s y 507 s).
   El vigilante de arranque (`StartupWatchdogExtension`) hace que el build falle en un par de minutos y deje evidencia; no
   explica la causa. No se ha vuelto a observar en las ejecuciones de N7.
