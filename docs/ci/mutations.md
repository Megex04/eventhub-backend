# Mutaciones del CI (el CI debe poder fallar)

Un job que nunca ha estado en rojo no demuestra nada. Cada mutacion se aplica en una **rama desechable** (`ci-mutation/<n>`) abierta como PR contra `main`, se confirma que el job
indicado falla por la razon esperada y se descarta la rama. Los resultados se anotan en la columna final cuando se ejecutan.

| # | Mutacion | Job que debe fallar | Razon esperada | Resultado |
|---|---|---|---|---|
| 1 | Un test existente con `assertThat(...).isEqualTo(<valor equivocado>)` | `verify` | fallo de un test en surefire | **2026-12-16**, PR #18 (cerrado sin fusionar): `verify` en rojo (`expected: 6 but was: 5`), el resto en verde o saltado, `mergeStateStatus=BLOCKED` y `gh pr merge` rechazado por la politica de la rama base |
| 2 | Quitar un espacio de sangria en un `.java` (violacion de Spotless) | `verify` | `spotless:check` | pendiente |
| 3 | Romper el YAML de `contracts/openapi/catalog-api.yaml` (por ejemplo, un `$ref` a un esquema inexistente) | `contracts` | `openapi-spec-validator` | pendiente |
| 3b | Editar a mano un esquema de `contracts/events/` sin regenerar (o crear un fichero nuevo en esa carpeta) | `contracts` | `git diff --exit-code` / `git status --porcelain` | pendiente |
| 4 | `USER root` al final de `services/catalog-service/Dockerfile` | `images` | `check-image.sh`: `image runs as root` | pendiente |
| 5 | Un `run:` con `${{ github.event.pull_request.title }}` interpolado, o una clave desconocida en el workflow | `lint-workflows` | `actionlint` | pendiente |
| 6 | Quitar el `exit 1` que acompana al `cd "$(dirname "$0")/.."` de un script `.sh` (SC2164, nivel warning) | `lint-workflows` | `shellcheck` | pendiente |
| 7 | Cambiar el puerto `jwk-set-uri` del compose a uno inexistente | `e2e` | `iss-check.sh` o el humo | pendiente |
| 8 | En `k8s/base/catalog.yaml`, apuntar la `readinessProbe` a `/actuator/health/inexistente` | `k8s-e2e` | `up.sh`: `deployment/catalog` no llega a estar listo (`rollout status` agota su plazo) | **2026-12-17**, PR #26 (cerrado sin fusionar), run 50176372329: `k8s-e2e` en rojo tras 7 min 41 s (`Waiting for deployment "catalog" rollout to finish: 0 of 1 updated replicas are available...` y `error: timed out waiting for the condition`), `verify`, `e2e` e `images` en verde, y `Destroy the cluster` corrio. **El primer intento (PR #24) fallo por otra causa**: `failed calling webhook "validate.nginx.ingress.kubernetes.io"` (ver ADR 0016); corregido en el PR #25 y repetida la mutacion. |

Importante: la mutacion 1 (y la prueba final de D6) tambien comprueba que, con el ruleset activo, **el merge queda bloqueado** por la comprobacion requerida.
