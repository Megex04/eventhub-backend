# 0007. Outbox replicado frente a libreria compartida, libs/contract-testing y soporte de test duplicado

- Estado: aceptada
- Fecha: 2026-11-26
- Alcance: `catalog-service`, `booking-service` y `notification-service`

## Contexto y problema

`booking-service` necesita el mismo outbox transaccional que `catalog-service` (fila en la misma
transaccion, relay con `FOR UPDATE SKIP LOCKED`, confirm del broker, backoff, orden por agregado). La
tentacion es extraerlo a una libreria compartida. Hay que decidir si hacerlo ahora, y que hacer con lo que
ya se comparte y con lo que se duplica en los tests.

## Alternativas consideradas

1. **Libreria compartida del outbox ya** (modulo `libs/outbox`). Una sola implementacion que corregir.
   Pero con dos usuarios no sabemos aun que varia de verdad: el envelope y el mapeo de eventos son del
   servicio, y una abstraccion prematura se escribe a ciegas y luego estorba.
2. **Replicar y adaptar** (elegida), con una regla para saber cuando extraer.
3. Copiar sin disciplina: descartada; la replica debe poder compararse y la regla de extraccion, escribirse.

## Decision

**El outbox se replica en `booking-service` y se extrae al tercer usuario.** La replica es mecanica; medida
tras normalizar los nombres de servicio, la diferencia entre ambos servicios es:

| Clase | Lineas distintas | Es de dominio de cada servicio |
|---|---|---|
| `BrokerPublishException`, `OutboxBroker`, `OutboxMessage`, `OutboxMetrics`, `OutboxProperties` | 0 | no |
| `OutboxPoller`, `StreamBridgeOutboxBroker` | 2 | no |
| `OutboxRelay` | 10 | no |
| `RoutingKeys` | 7 | si (los eventos que emite cada servicio) |
| `OutboxDomainEventPublisher`, `OutboxEnvelopeFactory` | 63 y 124 | si (mapeo evento a envelope) |

Es decir, el relay, el poller, las propiedades y las metricas son **practicamente identicos** y seran la
libreria; el envelope y el publisher son especificos y se quedan en cada servicio detras de un puerto.
Criterio de extraccion: **al tercer usuario** (notification-service no emite eventos de dominio, asi que
aun no cuenta; el siguiente productor si). Hasta entonces, un cambio en el relay se aplica en **los dos**
servicios y el mismo tipo de test (`OutboxRelayIT`, `OutboxAtomicityIT`) lo ejerce en cada uno.

### `libs/contract-testing` (extraido ya)

Si se extrajo el modulo de **test** `libs/contract-testing`: `EventSchemas` (carga de los JSON Schema de
`contracts/events/` y validacion de payloads) y `OpenApiContracts` (conformidad de respuestas contra el
OpenAPI). Es seguro compartirlo ahora porque no tiene logica de servicio, solo lee `contracts/`, y evita
que cada servicio interprete los contratos a su manera. Lleva la excepcion de Jackson de CLAUDE.md
(networknt 2.x con Jackson 2 solo en el classpath de test).

### Soporte de test: extraido a `libs/test-support` con notification-service

`notification-service` (WebFlux, tercer consumidor de Postgres y Rabbit en tests) cumplio el criterio del
tercer usuario y se extrajo el modulo de test `libs/test-support` (scope test, como `contract-testing`):

| Clase | Antes | Ahora |
|---|---|---|
| `SharedPostgres` | una copia por servicio (16 lineas distintas) | base abstracta en la libreria: un contenedor por JVM **y por nombre de BD**, `max_connections=300`; cada servicio la extiende con su BD y sus propiedades (`extraProperties`: pool de Hikari en booking, URLs R2DBC y Flyway en notification) |
| `SharedRabbit` | una copia por servicio (19 lineas distintas) | una sola clase en la libreria (`containerId`, `host`, `amqpPort`...) |
| `TestTokens` | dos copias (37 lineas distintas) | una clase con la clave de test y las dos familias de tokens: clientes (sin claim de roles: booking y notification) y roles (`realm_access.roles`: catalog, con `expiredOrganizer` y `organizerSignedWithUntrustedKey`) |
| reglas ArchUnit comunes | copiadas en cada `ArchitectureTest` | `CommonArchRules` (capas y dominio parametrizados por paquete base, setters, reloj, `MDC`, estilo); lo que cada capa puede importar sigue en cada servicio porque difiere entre un servicio bloqueante y uno reactivo |

Catalog y booking migraron sin cambios de comportamiento (mismos totales de tests). Dos matices: catalog
hereda `max_connections=300` (solo un ajuste del servidor de pruebas) y su regla de puertos acepta ahora
tambien excepciones, como la de booking.

**Sigue duplicado a proposito:** `TestOutboxSettings` y `ControllableOutboxBroker`. notification-service no
emite eventos, asi que no es un tercer usuario del outbox; se extraeran con el siguiente productor, junto
con el relay.

## Consecuencias

- Un bug del relay hay que corregirlo dos veces mientras haya dos copias; la tabla de arriba dice cuanto
  divergen, y un `diff` normalizado es la forma de comprobar que siguen alineadas.
- Los contratos tienen **un** lector (`libs/contract-testing`), no uno por servicio.
- Al extraer, el relay y las propiedades pasan a la libreria sin cambios de comportamiento, y los dos
  servicios conservan su envelope y su `RoutingKeys`.
