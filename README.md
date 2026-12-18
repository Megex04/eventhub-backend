# EventHub

[![CI](https://github.com/Megex04/eventhub-backend/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Megex04/eventhub-backend/actions/workflows/ci.yml)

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

## Como corre el CI

Un solo workflow, [`ci.yml`](.github/workflows/ci.yml), en cada PR y en cada push a `main` (mas CodeQL y dependency review en sus propios workflows). Construye **una vez** y empaqueta despues.

| Job | Que comprueba |
|---|---|
| `verify` | `./mvnw verify` de todo el monorepo (unitarios, integracion con Testcontainers, ArchUnit, JaCoCo, Spotless); sube los jars verificados |
| `contracts` | OpenAPI y JSON Schema de `contracts/` validos |
| `lint-workflows` | `actionlint` y `shellcheck` (binarios fijados por `sha256`) |
| `images` | empaqueta los jars en imagenes, reglas estaticas (`check-image.sh`) y Trivy (CRITICAL o HIGH con correccion fallan) |
| `e2e` | arranque de las tres imagenes y humo de extremo a extremo con el compose completo |
| `publish` | solo en `main` y en etiquetas `<servicio>-vX.Y.Z`: sube a GHCR con SBOM y atestaciones |

`main` esta protegida por un ruleset (PR obligatorio, merge commit, comprobaciones `verify`, `contracts`, `images`, `lint-workflows` y `k8s-e2e`). Detalles, roturas deliberadas y
ajustes manuales: [`docs/ci`](docs/ci/README.md), [`docs/ci/repo-settings.md`](docs/ci/repo-settings.md) y [`docs/security`](docs/security/README.md).

## Como construir y ejecutar las imagenes

```bash
./mvnw -B -DskipTests package                 # los jars (una sola compilacion)
scripts/build-images.sh                       # eventhub-<servicio>:local para los tres (o pasa nombres: catalog booking)
scripts/images/check-image.sh eventhub-catalog:local   # no root, tamano, etiquetas, base fijada, arranca y responde su health
docker compose -f docker-compose.full.yml up -d --wait # postgres, rabbitmq, keycloak y los tres servicios
```

Cada imagen es un jar en capas sobre una base de solo JRE 21 fijada por digest, corre como uid 10001 y recibe `SIGTERM` como proceso 1 (ver
[ADR 0012](docs/adr/0012-container-images.md)). Las publicadas viven en `ghcr.io/megex04/eventhub-<servicio>` con las etiquetas `sha-<7>` y `main` (o `X.Y.Z` en un release).

```bash
docker pull ghcr.io/megex04/eventhub-catalog:main     # sin login solo si el paquete es publico
gh attestation verify oci://ghcr.io/megex04/eventhub-catalog:main --owner megex04   # procedencia (SLSA)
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
- [`docs/ci`](docs/ci/README.md) y [`docs/security`](docs/security/README.md): CI, ruleset, cadena de suministro.
- `docs/prompts`: prompts por hito.
