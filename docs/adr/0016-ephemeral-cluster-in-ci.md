# ADR 0016: Cluster efimero en CI

- Estado: aceptada
- Fecha: 2026-12-17
- Alcance: job `k8s-e2e` de `.github/workflows/ci.yml`

## Contexto

Los manifiestos de `k8s/` solo valen si se despliegan de verdad: probes, `securityContext`, orden de arranque, ingress y emisor de tokens se rompen de formas que `kubectl kustomize` no ve
(en K2 aparecio un 401 en todos los servicios por el puerto del `iss` detras del ingress). Hace falta un cluster en CI, sin estado compartido y sin coste.

## Decision

1. **Un cluster kind nuevo por ejecucion**, creado y destruido dentro del job; nunca un cluster persistente ni estado entre ejecuciones. El ultimo paso (`scripts/k8s/down.sh`) corre siempre (`if: always()`).
2. **kind es el binario de la release fijado por version y `sha256`** (`sha256sum --check`; nunca `curl | bash`) y el nodo, la imagen `kindest/node` fijada por digest en `k8s/kind/cluster.yaml`.
3. **Imagenes cargadas, no descargadas**: el job construye las tres a partir de los jars de `verify` (etiqueta `ci`) y las carga con `kind load docker-image`. No usa ningun registro ni credencial.
4. El job usa **los mismos scripts que el desarrollo local** (`scripts/k8s/up.sh ci` y el humo con `SMOKE_TARGET=k8s`): lo que corre en CI es lo que se prueba en la maquina.
5. Los nombres `keycloak.localtest.me` y `api.localtest.me` se anaden a `/etc/hosts` del runner para no depender de DNS publico.
6. Permisos minimos (`contents: read`), `timeout-minutes` en el job y en los pasos largos, diagnosticos (recursos, eventos, logs de cada pod, incluido el anterior, y del ingress) subidos solo si falla, con la
   misma redaccion de tokens que `e2e`.
7. **Debe poder fallar**: rotura deliberada documentada (`docs/ci/mutations.md`, nº 8).
8. **Empezo como comprobacion no requerida** del ruleset y se anadio cuando fue estable (2026-12-18: verde en los PR de K2 y K3, y la mutacion nº 8 probada).

## Consecuencias

- Cada ejecucion cuesta unos minutos de runner (publico, gratis) y descarga las imagenes de infraestructura de Docker Hub y Quay: un limite de descargas puede dar un fallo ajeno al codigo (el mismo riesgo que `e2e`).
- ingress-nginx esta retirado y se usa congelado (`k8s/vendor/`, ADR 0014): aceptable en un cluster que dura minutos y no escucha fuera del runner.
- No hay un segundo cluster ni entorno: un fallo solo aqui es del manifiesto o del entorno de Linux, y se trata como en D3 (se para y se cuenta antes de corregir).

## Aprendido al probarlo

- **Un pod de controlador listo no es un webhook de admision listo.** La primera mutacion (PR #24) puso `k8s-e2e` en rojo, pero por `failed calling webhook "validate.nginx.ingress.kubernetes.io"` al aplicar los Ingress, no por la probe rota: un rojo por la razon equivocada no prueba nada y el job podia fallar con codigo sano. `scripts/k8s/up.sh` ahora pregunta al propio webhook (dry run en servidor, 120 s como maximo) antes de aplicar nada con Ingress (PR #25). La mutacion se repitio y fallo por `deployment/catalog` (`docs/ci/mutations.md`, nº 8).
- Una mutacion solo cuenta si falla **por la razon esperada**: se lee el motivo del rojo, no solo el color.

## Alternativas descartadas

- Un cluster persistente (auto-hospedado o en la nube): coste y estado compartido.
- Solo validar los manifiestos (`kubectl kustomize`, `--dry-run`): no habria detectado el emisor, las probes ni el orden de arranque.
- `helm/kind-action` y otras acciones de terceros: codigo mutable con acceso al job; el binario fijado es lo unico que no se mueve.
