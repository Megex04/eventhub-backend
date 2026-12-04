# EventHub

Plataforma de eventos con microservicios: catalogo, reservas y notificaciones en tiempo real. Proyecto de practica de
un backend engineer (Java 21, Spring Boot 4.2). Las reglas de trabajo y de arquitectura estan en [`CLAUDE.md`](CLAUDE.md);
las decisiones, en [`docs/adr`](docs/adr/README.md).

## Servicios

| Servicio | Puerto | Gestion (actuator) | Stack | Que hace |
|---|---|---|---|---|
| [catalog-service](services/catalog-service/README.md) | 8081 | mismo puerto | Spring MVC + JPA | eventos y zonas; publica `EventPublished`, `EventRescheduled` y `EventCancelled` por outbox |
| [booking-service](services/booking-service/README.md) | 8082 | 8083 (en `local`, el 8082) | Spring MVC + JPA | reservas, inventario como proyeccion local, pagos simulados; publica eventos de reserva por outbox |
| [notification-service](services/notification-service/README.md) | 8084 | 8085 (en `local`, el 8084) | WebFlux + R2DBC | consume eventos de booking y entrega notificaciones por REST y SSE |

Contratos (fuente de verdad): `contracts/openapi/*.yaml` (REST) y `contracts/events/*.schema.json` (eventos, envelope v1).
Bibliotecas de test compartidas: `libs/contract-testing` y `libs/test-support` (scope test).

```
catalog-service --catalog.*.v1--> RabbitMQ (eventhub.events) --> booking-service --booking.*.v1--> RabbitMQ --> notification-service --SSE/REST--> cliente
```

## Infraestructura local

Docker Compose levanta PostgreSQL (bases `catalog`, `booking` y `notification`), RabbitMQ y Keycloak (realm `eventhub`
importado). Solo para desarrollo.

| Servicio | Puerto | Notas |
|---|---|---|
| Keycloak | 8080 | usuarios de desarrollo en el README de cada servicio |
| PostgreSQL | 5432 | un usuario, una base por servicio |
| RabbitMQ | 5672 / 15672 | AMQP / consola de gestion |

```bash
cp .env.example .env          # opcional: compose usa estos mismos valores por defecto
docker compose up -d
docker compose ps             # los tres "healthy" (keycloak tarda ~40 s)
./mvnw -B -DskipTests package # construye los jars de los tres servicios
export POSTGRES_PASSWORD=eventhub_dev RABBITMQ_DEFAULT_PASS=eventhub_dev
java -jar services/catalog-service/target/catalog-service-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

(Booking y notification se arrancan igual con su jar; los detalles, variables y ajustes estan en el README de cada uno.)

## Humo de extremo a extremo

[`docs/smoke/smoke.sh`](docs/smoke/README.md) arranca los tres servicios y recorre una compra completa: token, evento creado y
publicado, proyeccion en booking, reserva, pago, notificacion por SSE, REST y un SIGTERM real con un stream abierto
(este ultimo paso necesita WSL o Linux; si no esta, se salta y lo dice). Guarda una transcripcion sin tokens.

```bash
docker compose up -d && ./mvnw -B -DskipTests package && docs/smoke/smoke.sh
```

## Tests

```bash
./mvnw -B clean verify                          # todo: unitarios, integracion (Testcontainers), ArchUnit, JaCoCo, Spotless
./mvnw -B -pl services/notification-service -am verify   # un servicio y lo que necesita
```

Los tests de integracion arrancan PostgreSQL y RabbitMQ con Testcontainers: necesitan Docker en marcha, pero **no** el
`docker compose` (conviene pararlo para no competir por memoria). Mutaciones: `docs/mutations` (booking) y
`docs/mutations/notification`.

## Mapa de la documentacion

- [`docs/adr`](docs/adr/README.md): decisiones de arquitectura, con indice.
- [`docs/smoke`](docs/smoke/README.md): humo de extremo a extremo y su transcripcion de referencia.
- [`docs/mutations`](docs/mutations/README.md): mutaciones que prueban que los tests detectan bugs de verdad.
- [`docs/audit-claude-md.md`](docs/audit-claude-md.md): auditoria del codigo frente a `CLAUDE.md`.
- `docs/prompts`: prompts por hito.
