# EventHub

Plataforma de eventos con microservicios: catalogo, reservas y notificaciones en tiempo real.
Proyecto de practica de un backend engineer (Java). Idioma de trabajo: **espanol** para docs y
comentarios de alto nivel; **ingles** para codigo, nombres, commits y logs.

## Flujo de trabajo (OBLIGATORIO)

1. **Plan primero.** Antes de escribir codigo, presenta un plan corto y espera aprobacion.
2. Trabaja por **hitos pequenos**; al terminar cada uno: `./mvnw verify` en verde y un commit.
3. **TDD** en dominio y casos de uso: test primero, luego implementacion.
4. Si algo es ambiguo o contradice este archivo o `contracts/`, **pregunta**; no inventes.
5. No agregues dependencias ni funcionalidades fuera del alcance pedido. Justifica cada dependencia nueva.
6. Nunca commitees secretos, `.env` reales ni credenciales.

## Stack

- Java **21** (records, sealed interfaces, pattern matching, virtual threads donde aplique).
- Spring Boot **4.2.x** (Spring Framework 7, Spring Security 7, **Jackson 3**), fijado en el parent pom
  (decision en `docs/adr/0002-spring-boot-4.md`). Para subir de version, **verifica la vigente** en
  start.spring.io; si implica un salto de linea mayor, pregunta antes.
- Jackson 3: paquetes `tools.jackson.*` (databind, `JsonMapper`); las anotaciones siguen en
  `com.fasterxml.jackson.annotation`. Toda libreria que toque JSON debe soportar Jackson 3
  (Jackson 2 solo puede aparecer en el classpath de **test**). Excepcion vigente: swagger-request-validator
  3.0.0 exige `networknt:json-schema-validator` 2.0.1 (Jackson 2), que no puede convivir con la 3.x
  (`NoSuchMethodError`); por eso los tests de esquemas JSON usan la 2.x. Revisar cuando el validador
  OpenAPI soporte Jackson 3.
- Maven con **Maven Wrapper** (`./mvnw`). Monorepo multi-modulo, versiones centralizadas en el parent (`dependencyManagement`).
- PostgreSQL + Flyway. RabbitMQ (Docker Compose o Kubernetes local); no hay cambio de broker.
- Mensajeria via **Spring Cloud Stream** (abstraccion de broker), usando el BOM de Spring Cloud compatible con la version de Boot.
- Auth: Keycloak (Docker Compose o Kubernetes local); sin proveedor de identidad en la nube. Los servicios son **OAuth2 Resource Server** (JWT).
- Tests: JUnit 5, AssertJ, Mockito, Testcontainers, ArchUnit, MockMvc/WebTestClient, networknt
  json-schema-validator **2.x** (ver nota de Jackson abajo), swagger-request-validator
  (artefacto `openapi-request-validator-mockmvc`)
  (conformidad de respuestas con el OpenAPI).

### Convenciones de Spring Boot 4

- Starters con nombres nuevos: `spring-boot-starter-webmvc`, `spring-boot-starter-webmvc-test`,
  `spring-boot-starter-security-oauth2-resource-server`, `spring-boot-starter-flyway`...
  Los tests de MockMvc se anotan con `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc`.
- 422 es `HttpStatus.UNPROCESSABLE_CONTENT` (`UNPROCESSABLE_ENTITY` esta deprecada).
- Los modelos y la configuracion de Jackson salen de `spring.jackson.*` (p. ej.
  `default-property-inclusion: non_null` para omitir campos opcionales).

## Estructura del monorepo

```
eventhub/
  CLAUDE.md
  pom.xml                      # parent (packaging pom)
  docker-compose.yml           # postgres, rabbitmq, keycloak (solo desarrollo local)
  contracts/
    openapi/catalog-api.yaml   # contract-first, fuente de verdad de la API REST
    events/*.schema.json       # JSON Schema de eventos (fuente de verdad de mensajes)
  services/
    catalog-service/           # Spring MVC + JPA
    booking-service/           # Spring MVC + JPA + outbox
    notification-service/      # WebFlux + R2DBC + SSE
  libs/
    contract-testing/          # (test) esquemas de contracts/ y conformidad OpenAPI
    test-support/              # (test) contenedores compartidos, TestTokens, reglas ArchUnit comunes
  docs/
    prompts/                   # prompts por hito para Claude Code
    adr/                       # decisiones de arquitectura (formato MADR corto); indice en adr/README.md
    smoke/                     # humo de extremo a extremo (Compose + los tres servicios) y su transcripcion
    mutations/                 # mutaciones por servicio (booking en la raiz, notification en notification/)
```

## Arquitectura hexagonal (por servicio)

Paquete base: `com.eventhub.<service>` (p. ej. `com.eventhub.catalog`).

```
domain/            # modelo puro: aggregates, entities, value objects, domain events, excepciones de dominio
application/
  port/in/         # casos de uso (interfaces): PublishEventUseCase, ...
  port/out/        # puertos de salida: EventRepository, DomainEventPublisher, Clock, ...
  service/         # implementacion de casos de uso (@Transactional aqui)
infrastructure/
  adapter/in/web/        # controllers (implementan interfaces generadas por OpenAPI), mappers DTO<->dominio
  adapter/out/persistence/   # entidades JPA, repos Spring Data, mappers JPA<->dominio
  adapter/out/messaging/     # outbox, publisher, consumers
  config/                # beans, seguridad, propiedades
```

**Reglas (se verifican con ArchUnit y rompen el build si se violan):**
- `domain` no depende de Spring, JPA, Jackson ni de ningun framework. Solo JDK.
- `application` depende solo de `domain` y de sus propios puertos. Sin anotaciones de web ni de persistencia (excepto `@Transactional` y `@Service`/`@Component`).
- `infrastructure` depende de `application` y `domain`; nunca al reves.
- Las **entidades JPA son distintas** de los aggregates del dominio; se mapean explicitamente (MapStruct o mappers manuales).
- Los controllers no contienen logica de negocio: traducen DTO -> comando -> caso de uso -> DTO.
- Inyeccion por constructor. Prohibido `@Autowired` en campos.

## Modelado de dominio

- Aggregate roots protegen sus invariantes; los setters publicos estan prohibidos. Cambios por metodos con intencion (`publish()`, `cancel(reason)`).
- Value objects como `record` inmutables con validacion en el constructor compacto (`Money`, ids tipados si aportan).
- Dinero: `BigDecimal` con escala 2 y `RoundingMode.HALF_EVEN`. **Nunca** `double`/`float`. En JSON/OpenAPI viaja como string.
- Tiempo: inyectar `java.time.Clock`; **prohibido** `Instant.now()` directo en dominio/aplicacion. Todo en UTC (`Instant`).
- Ids: `UUID` (v7 si hay libreria adoptada; si no, v4). Generados en la aplicacion, no en la BD.
- Violaciones de reglas -> excepciones de dominio propias (sin dependencias de framework), mapeadas a HTTP en el adapter web.
- Eventos de dominio como `sealed interface` + `record`s.

## API REST

- **Contract-first:** editar primero `contracts/openapi/catalog-api.yaml`; generar interfaces con `openapi-generator-maven-plugin`
  (version >= 7.16; `interfaceOnly`, `useSpringBoot4` + `useJackson3`, Jakarta, sin delegate pattern,
  sin anotaciones swagger/springdoc, `date-time` -> `Instant`, modelos con sufijo `Dto`). Salida en
  `target/generated-sources`, nunca versionada. Los controllers implementan esas interfaces.
- El OpenAPI debe declarar **todos** los codigos que el servicio devuelve en la practica; un test de
  conformidad (swagger-request-validator) lo comprueba contra las respuestas reales.
- Prefijo `/api/v1`. Recursos en plural. Paginacion `page`/`size`.
- Errores: **RFC 9457** `application/problem+json` con `ProblemDetail`; un `@RestControllerAdvice` central. Nunca exponer stack traces.
- Mapeo: validacion de campos -> 400; transicion de estado invalida -> 409; regla de negocio incumplida -> 422; no encontrado o sin visibilidad -> 404; sin rol/duenio -> 403.

## Persistencia

- Esquema **solo por Flyway** (`src/main/resources/db/migration`, `V1__...sql`). `spring.jpa.hibernate.ddl-auto=validate`.
- Una BD por servicio; ningun servicio lee tablas de otro.
- Evitar N+1 (`@EntityGraph`/fetch join explicito). `open-in-view=false`.
- Indices justificados en la migracion que los crea.
- Concurrencia optimista: cada guardado de un aggregate existente sube la version **exactamente en 1** y reclama la fila
  antes de tocar filas hijas (ver `docs/adr/0004-event-versioning.md`); un conflicto es 409 `concurrent-modification`.

## Mensajeria

- Esquemas en `contracts/events/`. Todo mensaje usa el **envelope v1** (`messageId`, `type`, `version`, `occurredAt`, `correlationId`, `producer`, `data`).
- Exchange topic `eventhub.events`. Routing key: `<service>.<aggregate>.<event>.v<version>`
  (ej. `catalog.event.published.v1`). Una cola por consumidor+tema, con **DLQ** y reintentos con backoff.
- **Transactional Outbox:** el aggregate y su fila en `outbox_event` se guardan en la misma transaccion;
  un publicador (poller con `FOR UPDATE SKIP LOCKED`) envia al broker y marca `published_at`. Entrega **at-least-once**.
  - `messageId` = id de la fila outbox, estable entre reintentos. Se marca `published_at` **solo tras la
    confirmacion del broker** (publisher confirm, envio sincronico con timeout).
  - Orden **por agregado**: una fila solo se envia si no hay otra anterior sin publicar del mismo agregado.
    Se procesa en `created_at, id` y el lote se corta en el primer fallo.
  - Fallo -> `attempts`/`last_error`/`next_attempt_at` con backoff exponencial; al llegar al tope de intentos
    la fila queda **aparcada** (sigue bloqueando a su agregado hasta que una persona la resuelva).
  - Metricas: `outbox.pending`, `outbox.parked`, `outbox.oldest.age` (segundos).
  - Un confirm del broker no implica cola destino: sin cola enlazada RabbitMQ confirma y descarta. Los
    consumidores declaran sus colas; los eventos previos no se reenvian.
- **Consumidores idempotentes:** tabla `processed_message(message_id PK)`; ignorar duplicados.
- Cambios de esquema **compatibles hacia atras** dentro de una version; un cambio incompatible crea `v2` (nuevo archivo, nueva routing key).
- Todo productor/consumidor tiene un **test de contrato** que valida payloads contra el JSON Schema.

## Seguridad

- Rutas de lectura publicas solo donde el OpenAPI lo indique (`security: []`); el resto exige JWT.
- Rol `ORGANIZER` en el claim de roles del token (Keycloak: `realm_access.roles`); mapear a `ROLE_*`.
- `organizerId`/`userId` salen del claim `sub`, **nunca** del body.
- Validar propiedad del recurso (un organizador solo modifica sus eventos).
- Operaciones administrativas (p. ej. reemision: `POST /actuator/replay`) exigen el rol `ADMIN`, distinto de `ORGANIZER`, y no
  se publican en el OpenAPI. Reemitir envia el **estado actual** (nunca borradores); los consumidores deben ser
  idempotentes por `eventId` (`docs/adr/0003-event-bootstrap-and-replay.md`).
- Secretos por variables de entorno; nunca en `application.yml` versionado.
- El emisor de tokens se configura con `OIDC_ISSUER_URI` (`spring.security.oauth2.resourceserver.jwt.issuer-uri`),
  sin valor por defecto salvo en el perfil `local`.

## Observabilidad

- Logs estructurados (JSON) con `traceId` y `correlationId`. Sin datos personales en logs.
- Actuator: `health` (liveness/readiness) e `info` publicos; `prometheus` exige token. Tracing (OpenTelemetry) pone `traceId`
  en logs y problem+json; OTLP queda desactivado hasta configurar un endpoint. Endpoints sensibles protegidos.
- Propagar `correlationId` del request HTTP al evento y de ahi a los consumidores: `X-Correlation-Id` (UUID valido o se genera) -> MDC -> `CorrelationIdProvider` -> envelope.

## Testing

- Piramide: unit (dominio, sin Spring) > integracion (Testcontainers: Postgres, RabbitMQ) > pocos E2E.
- Nombres: `should_<resultado>_when_<condicion>`. Un concepto por test. Sin `Thread.sleep` (usar Awaitility).
- Cobertura objetivo: dominio >= 90 %, aplicacion >= 80 % (JaCoCo). No perseguir el numero a costa de tests vacios.
- Tests de arquitectura (ArchUnit) en cada servicio.
- Tests de seguridad: sin token (401), rol incorrecto (403), duenio incorrecto (403/404).

## Estilo y calidad

- Metodos cortos, nombres que revelan intencion, sin comentarios que repitan el codigo; comentar el *por que*.
- Preferir `record`, `Optional` solo en retornos, colecciones inmutables, `switch` con patrones sobre `instanceof` en cadena.
- Sin `System.out`, sin `catch (Exception)` generico, sin `null` como valor de negocio.
- Commits: Conventional Commits (`feat(catalog): ...`, `test: ...`, `chore: ...`). Un commit por hito logico.
- Formato: `spotless` o `maven-checkstyle` configurado en el parent; el build falla si hay violaciones.

## Comandos

```bash
docker compose up -d                 # postgres, rabbitmq, keycloak
./mvnw -q verify                     # compila, tests unitarios + integracion, ArchUnit
./mvnw -pl services/catalog-service -am verify
# En un clon limpio `spring-boot:run -pl ...` falla (las libs de test no estan en el reactor ni en ~/.m2): construye el jar y arrancalo
./mvnw -B -pl services/notification-service -am -DskipTests package
java -jar services/notification-service/target/notification-service-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
docs/smoke/smoke.sh                  # humo de extremo a extremo (un solo a la vez; el paso SIGTERM necesita WSL/Linux)
```

## Fuera de alcance (MVP)

Pagos y reembolsos REALES (la pasarela es siempre simulada; el reembolso total simulado SI esta en
alcance en booking-service), reembolsos parciales, asientos numerados, multi-moneda en una misma reserva, multi-tenant.
Tras `PUBLISHED`, las zonas de un evento son **inmutables** (solo `reschedule` y `cancel`).

## booking-service: reglas especificas

### Inventario y concurrencia
- El inventario vive en `booking-service` como **proyeccion local** (`event_projection`, `zone_inventory`) alimentada por eventos
  de catalog. Prohibido llamar de forma sincrona a `catalog-service` para reservar.
- **Reservar es una operacion atomica en SQL**, no leer-modificar-escribir:
  `UPDATE zone_inventory SET reserved = reserved + :qty, version = version + 1
   WHERE event_id = :e AND zone_id = :z AND reserved + :qty <= capacity` y comprobar filas afectadas (0 = sin inventario).
- Liberar: `reserved = reserved - :qty WHERE reserved - :qty >= 0`. Solo se libera en la **transicion** de estado que lo justifica
  (expirar, cancelar), dentro de la misma transaccion; nunca dos veces.
- Con varias zonas en una reserva, actualizar siempre en **orden por `zoneId`** (evita deadlocks).
- Invariante global (con test de estres): `reserved` de cada zona == suma de las cantidades de reservas `PENDING` y `CONFIRMED` de esa zona,
  y `0 <= reserved <= capacity`.

### Proyeccion alimentada por eventos
- Consumidores **idempotentes en dos niveles**: `processed_message(message_id)` y upserts por clave de negocio (`eventId`, `eventId+zoneId`).
- Una reemision (`/actuator/replay` de catalog) **no puede reiniciar `reserved`** ni reabrir un evento `CANCELLED`.
- Proyeccion monotona: se guarda `last_occurred_at` y se ignora todo mensaje con `occurredAt` anterior al ya aplicado; `CANCELLED` es terminal.
- `EventCancelled`: cancela las reservas `PENDING` y `CONFIRMED` del evento (motivo `EVENT_CANCELLED`), libera inventario y reembolsa las `CONFIRMED`.
- Cola y DLQ del consumidor se declaran **al arrancar**. Mensaje invalido o venenoso -> reintentos con backoff -> DLQ; nunca bloquear la cola.

### Reservas
- Estados: `PENDING -> CONFIRMED | EXPIRED | CANCELLED`; `CONFIRMED -> CANCELLED`. `EXPIRED` y `CANCELLED` son terminales.
- Retencion 10 min y maximo 6 entradas totales por reserva, **configurables** (`@ConfigurationProperties`), nunca constantes magicas en el dominio.
- `POST /bookings` exige `Idempotency-Key`; unicidad `(user_id, idempotency_key)`. Misma clave y mismo cuerpo -> misma reserva (200);
  misma clave y otro cuerpo -> 409 `idempotency-key-reuse`. Se compara por huella (hash) normalizada del cuerpo.
- Los precios salen de la proyeccion, nunca del request. `userId` sale del claim `sub`; una reserva ajena responde 404.
- Expiracion: job programado con `FOR UPDATE SKIP LOCKED` por lotes; seguro con varias instancias; usa `Clock` inyectado.

### Pagos (simulados) y reembolsos
- Puerto de salida `PaymentGateway` con `charge` y `refund`, **ambos idempotentes** (clave de idempotencia explicita = `paymentId`, el id del intento de cobro;
  `charge` y `refund` son operaciones distintas con su propio espacio de claves). El dominio y la aplicacion no conocen detalles de la pasarela.
- Adaptador falso solo en perfiles `local`/`dev`/`test`: aprueba salvo `tok_declined`. Un arranque con perfil de produccion sin pasarela real **debe fallar**.
- **Nunca** recibir, loguear ni guardar datos de tarjeta; solo tokens opacos `tok_...`.
- Flujo `pay` (mini-saga):
  1. Validar propiedad, estado `PENDING` y `now < expiresAt` (si ya esta `CONFIRMED`, devolver la misma reserva sin cobrar).
  2. Transaccion corta: registrar la **intencion de cobro** (`payment` en estado interno `INITIATED`; **una sola intencion activa por reserva**, con indice unico parcial sobre `INITIATED`/`CAPTURED`/`REFUND_PENDING`). Asi un cobro jamas queda sin rastro en nuestra BD.
  3. Cobrar **fuera** de la transaccion de base de datos (no mantener locks durante una llamada externa), con clave de idempotencia = `paymentId` (asi un reintento tras un rechazo es un intento nuevo, y repetir el mismo intento no cobra dos veces).
  4. Aprobado -> transaccion corta: recargar con version; si sigue `PENDING` y no expiro -> `CONFIRMED` + pago `CAPTURED` + outbox `BookingConfirmed`.
  5. Si la reserva ya no es pagable (expiro, se cancelo, conflicto de version) -> **reembolsar**, pago `REFUNDED`, outbox `BookingPaymentRefunded`, responder 409 `payment-refunded`.
  6. Si el reembolso falla -> pago `REFUND_PENDING` y un **reconciliador** programado lo reintenta con backoff hasta lograrlo; metrica y alerta de pendientes.
  7. Rechazado -> pago `DECLINED` (interno), 402 `payment-declined`; la reserva sigue `PENDING` y se puede reintentar (nueva intencion).
- **Pagos huerfanos:** el reconciliador tambien revisa pagos `INITIATED` con antiguedad mayor a un umbral (el proceso pudo caer tras cobrar). Repite `charge`
  (idempotente, devuelve el mismo resultado) y resuelve: si cobro aprobado y la reserva sigue `PENDING` y vigente -> confirmar; en cualquier otro caso -> reembolsar.
- Estados de `payment`: internos `INITIATED`, `DECLINED`; visibles en la API `CAPTURED`, `REFUND_PENDING`, `REFUNDED`.
- Garantia a probar con tests deterministicos (pasarela controlable con latches, sin `sleep`): en toda carrera pago vs expiracion el resultado es
  **exactamente uno** de: (`CONFIRMED`, pago `CAPTURED`, inventario retenido) o (`EXPIRED`/`CANCELLED`, pago `REFUNDED`, inventario liberado). Nunca cobro sin entrada ni entrada sin cobro.

### Contratos y mensajeria
- Contratos: `contracts/openapi/booking-api.yaml` y los esquemas `booking-*.v1` de `contracts/events/`. No modificarlos sin avisar y explicar el motivo.
- Outbox: replicar (adaptar) la implementacion de `catalog-service`; **no extraer una libreria compartida todavia** (se evalua al tercer usuario). Si, extraer el
  modulo de **test** `libs/contract-testing` (carga de esquemas desde `contracts/` y validacion de conformidad OpenAPI).
- `messageId` de cada evento emitido = id de la fila de outbox (estable entre reintentos).

### Seguridad
- Cualquier usuario autenticado puede reservar; no se requiere rol especial. Lectura de disponibilidad publica (`security: []` en el contrato).
- `management` de Actuator fuera del puerto publico en perfiles no locales.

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
- **Adaptador consumidor imperativo** (ADR 0010): corre en el hilo del listener AMQP, que no es un hilo del event loop, y suscribe al caso de uso reactivo con
  `block(timeout)`. Es **el unico lugar** donde se permite `block()`. Asi se conservan las semanticas ya probadas de reintento y DLQ de booking.
  Si en la planificacion propones el binder reactivo, justifica que preserva orden, reintentos y DLQ.
- La publicacion al stream en vivo ocurre **despues** de que la fila este confirmada en la BD, nunca antes.
- Metricas: mensajes consumidos, fallidos, enviados a DLQ, notificaciones registradas, duplicados ignorados.

### Cursor y orden (por que `concurrency 1`)
- `cursor` es una columna `BIGINT GENERATED ALWAYS AS IDENTITY`. Con **un solo escritor** (consumidor con concurrency 1), el orden de `cursor` coincide con el orden de commit,
  y por tanto reanudar con `Last-Event-ID` no pierde notificaciones. **Subir la concurrencia rompe esa garantia** (un cursor menor podria confirmarse despues de uno mayor ya entregado):
  no cambiarlo sin un ADR que lo resuelva (ADR 0009).

### SSE
- `GET /api/v1/notifications/stream` (`text/event-stream`), implementado a mano (no generado). Cabeceras: `Cache-Control: no-cache`, `X-Accel-Buffering: no`.
- Formato: `id: <cursor>`, `event: notification`, `data: <JSON de Notification>`; heartbeat `: keepalive` cada ~20 s (configurable).
- **Reanudacion sin huecos ni duplicados:** suscribirse primero a la fuente en vivo (con buffer), luego reenviar desde la BD las de `cursor > Last-Event-ID` en paginas de 500 hasta agotar las pendientes (en orden, sin truncar),
  y descartar del flujo en vivo las de `cursor <=` el ultimo reenviado. `Last-Event-ID` invalido -> 400.
- **Aislamiento:** un usuario nunca recibe notificaciones de otro (test explicito con dos usuarios conectados a la vez).
- **Contrapresion:** buffer acotado por suscriptor; si se desborda, **se cierra el stream** y el cliente reconecta con `Last-Event-ID` (la BD es la fuente de verdad). Nada de descartar en silencio.
- El stream **se cierra cuando expira el token** (`exp` del JWT); el cliente reautentica y reconecta.
- Maximo 5 streams simultaneos por usuario (configurable); el sexto -> 429 `too-many-streams`. Los contadores se liberan al cerrarse el stream, sea cual sea la causa (test de fuga).
- Difusion en memoria (`Sinks.Many`) de una **sola instancia**: documentado como limitacion y camino de escalado (ADR 0011), sin implementarlo.
- **Apagado ordenado** (fijado por `ShutdownOrderIT`, ADR 0011): primero el consumidor de mensajeria, despues los streams abiertos (`StreamsShutdown`), despues el servidor web y por ultimo el pool de BD.
  Los streams se cierran **antes** que el servidor web o este esperaria su plazo completo (`timeout-per-shutdown-phase`). El cierre por apagado es el motivo `shutdown`: no cuenta como `client_disconnect` ni como error.
  Un `takeUntilOther` va siempre sobre el flujo **ya compuesto** del stream: una fuente que no completa (la senal de desborde) no debe retenerlo.
- **Arranque con el broker degradado:** timeouts de conexion y de RPC de canal acotados (5 s) para fallar rapido; el vigilante de arranque de los tests deja evidencia si el contexto no se crea (ADR 0010).

### API REST y seguridad
- Contract-first para los endpoints REST desde `contracts/openapi/notification-api.yaml` (interfaces reactivas generadas, `interfaceOnly`). El endpoint SSE queda fuera de la generacion.
- `userId` desde `sub` (si no es UUID -> 401); notificacion ajena -> 404; listados filtrados **en SQL** por usuario (test con dos usuarios y paginacion).
- ProblemDetail (RFC 9457) como en los otros servicios, tambien para 401/403 (en WebFlux via `ServerAuthenticationEntryPoint`/`ServerAccessDeniedHandler`) y para errores del framework.
- Conformidad de las respuestas REST con el OpenAPI; para el SSE, tests de cabeceras y formato.

### Soporte de test compartido
- Con este tercer servicio se **extrae** a `libs/test-support` (scope test) lo que catalog y booking duplican: contenedores compartidos de PostgreSQL y RabbitMQ, `TestTokens` y las reglas
  de ArchUnit comunes. Catalog y booking deben seguir en verde. Hecho (ADR 0007).

## COSTO 0 (regla que manda sobre todo el anexo)

- El proyecto cuesta **0**: sin cuentas de nube, sin metodos de pago, sin servicios de pago ni SaaS de pago. Todo corre en mi maquina o en GitHub Actions sobre un repositorio **publico**.
- Si algo pudiera costar (un servicio con nivel gratuito que pide tarjeta, un runner de pago, almacenamiento por encima de la cuota, un repositorio privado), **paras y me preguntas** antes de seguir.
- El repositorio se mantiene **publico**: de ello dependen los minutos de Actions, GHCR y los escaneos gratuitos. Decision registrada en `docs/adr/0014-*` (cuando se escriba) y en `docs/phase2-local-k8s-design.md`.
- La integracion con Azure (ACR, Container Apps, Bicep, OIDC a Azure, Service Bus, Entra, Key Vault, Log Analytics, presupuesto y teardown) esta **descartada**; su diseno queda archivado en `docs/archive/phase2-azure-design.md` y no se ejecutara.

## Alcance de la Fase 2

- **Dentro:** `Dockerfile` por servicio, compose completo, CI en GitHub Actions, seguridad de la cadena de suministro, publicacion de imagenes en GHCR y **Kubernetes local con kind + Kustomize**
  (hitos K1..K3 de `docs/phase2-local-k8s-design.md`; K3 opcional; K4, Argo CD local, **descartado**).
- **Fuera:** cualquier nube o Kubernetes remoto, cambios de comportamiento en los servicios, multi-region, multi-entorno.
- **Orden fijo:** D1..D6 (imagenes, compose, CI, seguridad, GHCR) antes que K1..K3. Compose sigue siendo la forma normal de trabajar; Kubernetes local es opcional.
  Compose y kind **no se ejecutan a la vez** (memoria de mi PC: el compose completo ya ocupa ~3,6 GB de limites).

## Imagenes de contenedor

- Un `Dockerfile` por servicio en `services/<servicio>/Dockerfile`. **Se construye a partir del jar ya verificado por Maven** (construir una vez, empaquetar despues); el
  `Dockerfile` no compila ni ejecuta tests.
- **Jar en capas** (jarmode `tools`, `extract --layers`): dependencias, dependencias snapshot y aplicacion en capas separadas. Las capas se toman de `list-layers`, no de memoria.
- **Imagen base de solo JRE 21** (distribucion Temurin u otra equivalente), **fijada por digest** y actualizada por Dependabot. Nunca `latest`.
- **Usuario no root** (uid/gid fijos, por ejemplo 10001), sin shell interactiva innecesaria, sin herramientas de compilacion, sin ficheros de tests ni de configuracion local en la imagen.
- `ENTRYPOINT` en **forma exec** para que la JVM sea el proceso 1 y reciba `SIGTERM` (apagado ordenado). Probado: `docker stop` con un stream SSE abierto termina el
  contenedor en menos de 10 s.
- Opciones de JVM por `JAVA_TOOL_OPTIONS` (por ejemplo `-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError`). **BlockHound nunca va en la imagen** (solo en tests).
- Etiquetas OCI (`org.opencontainers.image.source`, `revision`, `version`, `created`). Sin secretos, sin tokens, sin credenciales en ninguna capa (se comprueba).
- Un `.dockerignore` estricto. Cada imagen pasa `scripts/images/check-image.sh` (no root, presupuesto de tamano, etiquetas, sin `latest` en la base, arranca y responde su health).
- Nombres: `ghcr.io/<owner en minusculas>/eventhub-<servicio>` con etiquetas `sha-<corto>`, `main` y, para releases, la version (`<servicio>-vX.Y.Z` -> `X.Y.Z`).

## Configuracion y secretos

- Doce factores: **toda la configuracion por variables de entorno** (el enlace relajado de Spring Boot basta). Ninguna URL, usuario o clave de entorno en el repositorio ni en la imagen.
- **Cero secretos de larga vida** en GitHub: nada de contrasenas, claves ni cadenas de conexion en `secrets`. Los workflows no necesitan mas credencial que el `GITHUB_TOKEN` efimero.
- Los **secretos de desarrollo de Kubernetes local** se crean al desplegar (`scripts/k8s/up.sh`) y **nunca se commitean**.
- Perfiles: `local`/`test` como hasta ahora; la configuracion entra por variables de entorno, no por un perfil con valores incrustados.

## GitHub Actions

- **Permisos minimos:** `permissions: contents: read` a nivel de workflow; cada job eleva solo lo que necesita (`packages: write`, `security-events: write`; `publish`, ademas, `attestations: write` e `id-token: write` para firmar las atestaciones).
- **Acciones fijadas por SHA de commit completo** (con el numero de version en un comentario) y mantenidas por Dependabot. Se verifica la ultima version estable al escribirlas.
- Prohibido `pull_request_target` y usar secretos en workflows disparados desde forks. Entradas de usuario nunca interpoladas directamente en `run:` (usar variables de entorno).
- `concurrency` con cancelacion en PR, `timeout-minutes` en todos los jobs, cache de Maven via `setup-java`, `./mvnw -B -ntp`.
- **El CI debe poder fallar:** cada job tiene una rotura deliberada documentada que lo pone en rojo (test que falla, Spotless, YAML de OpenAPI invalido, imagen con root).
- `actionlint` valida los workflows. Los scripts bash del CI pasan `shellcheck`.
- `mvnw` debe tener el bit de ejecucion en el indice de Git (`git update-index --chmod=+x`): el repo se desarrolla en Windows y se ejecuta en Linux.
- Los tests que corrian en Windows deben pasar en Linux sin retries que enmascaren fallos. Un test inestable se arregla, no se reintenta.
- La pasada de mutaciones (horas) **no** corre en CI; sigue siendo manual y documentada.

## Cadena de suministro

- Dependabot para `maven`, `github-actions` y `docker`, agrupando actualizaciones menores y de parche.
- Escaneo de dependencias en PR (dependency review) y de imagenes (Trivy) con politica: **falla con CRITICAL o HIGH que tengan correccion**. Las excepciones se registran
  en un fichero versionado con motivo y fecha de caducidad; sin excepciones permanentes.
- CodeQL para Java. SBOM (CycloneDX) y atestaciones de procedencia en las imagenes publicadas.
- Escaneo de secretos con proteccion de push activada en el repositorio (ajustes manuales documentados).
- Antes de configurar escaneos que dependan de la visibilidad del repositorio (CodeQL, dependency review, secret scanning), **comprobar si es publico o privado** y adaptar; documentar lo que no este disponible.

## Rama protegida y proceso

- `main` protegida (ruleset): PR obligatorio, comprobaciones requeridas (`verify`, `contracts`, `images`, `lint-workflows`, `k8s-e2e`), sin force-push, historial por **merge commit**.
- Todo cambio de `.github/`, `k8s/` y `Dockerfile` se muestra como diff y **se espera mi respuesta antes de commitear**, igual que los contratos.
- El job `k8s-e2e` empezo como comprobacion **no requerida** y, al ser estable, ya esta entre las requeridas del ruleset. `e2e`, CodeQL y dependency review siguen sin serlo.

## Kubernetes local (hitos K1..K3)

- **kind** (un nodo, en Docker) y **Kustomize** (`k8s/base` + `k8s/overlays/{local,ci}`), YAML plano sin plantillas. Un manifiesto por componente: catalog, booking, notification, keycloak, postgres, rabbitmq.
- Probes de Spring Boot (startup, readiness, liveness) por el puerto de gestion. `securityContext` de las apps: `runAsNonRoot`, uid/gid **10001**, `readOnlyRootFilesystem: true` (con `emptyDir` en `/tmp`),
  `allowPrivilegeEscalation: false`, `capabilities.drop: [ALL]`, `seccompProfile: RuntimeDefault`. Las excepciones de los componentes de terceros se documentan en su manifiesto.
- **Limites de memoria tomados de las mediciones** de `docs/smoke/README.md` (no inventados). Sin limite de CPU hasta medirla en K1.
- `notification-service` es de **instancia unica** (ADR 0011): `replicas: 1` y `strategy: Recreate`.
- `scripts/k8s/up.sh local` crea el cluster y despliega; los secretos de desarrollo se generan al desplegar y **no se commitean**. Ingress: **ingress-nginx** con el SSE sin buffering y timeouts largos.
- CI: job `k8s-e2e` con un **cluster kind efimero** por ejecucion. El binario de kind se fija por version y **`sha256`** (`sha256sum -c`); **nunca `curl | bash`**. Las imagenes se cargan con `kind load`, sin registro.
  Debe poder fallar (rotura deliberada documentada) y destruye el cluster siempre.
- Las decisiones se registran en ADR: 0014 (costo 0 y Kubernetes local), 0015 (Kustomize), 0016 (cluster efimero en CI), 0017 (observabilidad local). 0012 y 0013 siguen reservados para D.
