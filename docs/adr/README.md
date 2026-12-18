# Decisiones de arquitectura (ADR)

Formato MADR corto: contexto, decision, consecuencias. Una decision aceptada se **enmienda con una nueva seccion fechada o con un
ADR nuevo**; no se reescribe para que parezca que siempre fue asi.

| ADR | Decision | Alcance | Estado |
|---|---|---|---|
| [0001](0001-hexagonal-and-outbox.md) | Arquitectura hexagonal y outbox transaccional | catalog (patron repetido en booking y notification) | aceptada |
| [0002](0002-spring-boot-4.md) | Spring Boot 4.2, Spring Framework 7 y Jackson 3 como base del stack | todos | aceptada |
| [0003](0003-event-bootstrap-and-replay.md) | Bootstrap y reemision de `EventPublished` | catalog | implementada |
| [0004](0004-event-versioning.md) | Version de un evento y concurrencia optimista | catalog | aceptada |
| [0005](0005-inventory-as-local-projection.md) | Inventario como proyeccion local con `UPDATE` condicional y `CHECK` | booking | aceptada |
| [0006](0006-payment-saga.md) | Mini-saga de pago y reembolso; se cobra fuera de la transaccion | booking | aceptada |
| [0007](0007-outbox-replicated-and-test-support.md) | Outbox replicado, `libs/contract-testing` y soporte de test compartido | catalog, booking, notification | aceptada |
| [0008](0008-consuming-catalog-events.md) | Consumo de eventos de catalog | booking | aceptada |
| [0009](0009-notification-cursor-and-single-writer.md) | Cursor de notificaciones, escritor unico y reanudacion sin huecos | notification | aceptada y verificada |
| [0010](0010-imperative-consumer-with-bounded-block.md) | Consumidor imperativo con `block(timeout)` acotado, DLQ y arranque con el broker degradado | notification | aceptada y verificada; **2 asuntos abiertos** |
| [0011](0011-stream-token-expiry-and-reconnection.md) | Stream SSE: caducidad del token, reconexion, orden de apagado y limite de una instancia | notification | aceptada; el escalado a varias instancias **no esta decidido** |
| [0012](0012-container-images.md) | Imagenes de contenedor: jar en capas, base de solo JRE fijada por digest, usuario no root y apagado ordenado | todos | aceptada |
| [0013](0013-ci-cd-and-supply-chain.md) | CI/CD y cadena de suministro: permisos minimos, acciones y herramientas fijadas, GHCR con atestaciones, ruleset | repositorio | aceptada |
| [0014](0014-local-kubernetes-zero-cost.md) | Costo cero y Kubernetes local (kind) en lugar de nube | repositorio | aceptada |
| [0015](0015-kustomize.md) | Kustomize en lugar de Helm para los manifiestos | `k8s/` | aceptada |
| [0016](0016-ephemeral-cluster-in-ci.md) | Cluster kind efimero por ejecucion en CI (`k8s-e2e`), binario fijado por `sha256` | repositorio | aceptada |
| [0017](0017-local-observability.md) | Prometheus y Grafana locales con raspado por token, fuera de CI | `k8s/observability/` | aceptada |

Los ADR 0009 a 0011 forman una cadena: el cursor y el escritor unico (0009) son lo que hace correcta la reanudacion del
stream (0011) y lo que obliga a que el consumidor tenga `concurrency 1` (0010).
