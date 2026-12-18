# Kubernetes local (kind + Kustomize)

Manifiestos planos de EventHub para un cluster **kind** de un nodo. Opcional: Docker Compose sigue siendo la forma normal de trabajar, y **Compose y kind no se ejecutan a la vez**
(memoria). Decisiones: [ADR 0014](../docs/adr/0014-local-kubernetes-zero-cost.md) y [ADR 0015](../docs/adr/0015-kustomize.md). El cluster se crea y se despliega con `scripts/k8s/up.sh` (K2); el job `k8s-e2e` de CI (cluster efimero, ADR 0016) usa los mismos scripts.

```
k8s/base/             namespace (Pod Security restricted), config, y un manifiesto por componente
k8s/overlays/local/   base + Ingress (hosts *.localtest.me; el SSE sin buffering y con timeouts largos)
k8s/overlays/ci/      local + imagenes etiquetadas `ci` + sin volumenes persistentes (emptyDir)
k8s/kind/             configuracion del cluster (nodo fijado por digest, puerto 8080 solo en 127.0.0.1)
k8s/vendor/           ingress-nginx v1.15.1 copiado y verificado por sha256 (ver su README)
```

## Uso

```bash
scripts/build-images.sh                     # eventhub-<servicio>:local
scripts/k8s/up.sh local                     # cluster kind + ingress-nginx + secretos de desarrollo + overlay, en orden
SMOKE_TARGET=k8s docs/smoke/smoke.sh        # humo de extremo a extremo por el ingress
scripts/k8s/down.sh                         # destruye el cluster
```

- Compose y kind **no a la vez**: `up.sh` se niega a arrancar si hay contenedores de Compose, y el puerto 8080 del anfitrion es el mismo.
- Los hosts son `keycloak.localtest.me` y `api.localtest.me` (resuelven a 127.0.0.1; si tu DNS filtra esos nombres, anade ambos a `hosts`).
- Los secretos de desarrollo se generan al desplegar con valores aleatorios, solo si no existen, y no se escriben en ningun fichero.

## Lo que el despliegue debe crear (y que nunca se commitea)

| Objeto | Contenido | Origen |
|---|---|---|
| Secret `eventhub-db` | `DB_USER`, `DB_PASSWORD` | valores de desarrollo, al desplegar |
| Secret `eventhub-rabbitmq` | `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | idem |
| Secret `eventhub-keycloak` | `KC_BOOTSTRAP_ADMIN_USERNAME`, `KC_BOOTSTRAP_ADMIN_PASSWORD` | idem |
| ConfigMap `postgres-init` | `docker/postgres/*.sql` | `kubectl create configmap --from-file` (una sola fuente, sin copias) |
| ConfigMap `keycloak-realm` | `docker/keycloak/eventhub-realm.json` | idem |

## Orden de arranque (lo hace `up.sh` con la etiqueta `eventhub.io/tier`)

1. Postgres, RabbitMQ y Keycloak (esperar sus rollouts). Los Services sin cabeza no resuelven hasta que el pod esta listo: una app que arranca antes cae con
   `UnknownHostException: postgres` y Kubernetes la reinicia (visto en K1: 3 reinicios y luego estable).
2. booking y notification: **antes que catalog**. Sus consumidores declaran las colas al arrancar y los eventos anteriores no se reenvian.
3. catalog.

## Observabilidad (K3, opcional, ADR 0017)

Con el cluster levantado (`scripts/k8s/up.sh local`): `scripts/k8s/observability.sh up` crea el cliente `prometheus` en Keycloak (sin roles), sus secretos y despliega Prometheus y Grafana en el
namespace `observability`; `down` lo borra. No forma parte de los overlays `local` ni `ci`. Se entra con `port-forward` (el script imprime los comandos y como leer la contrasena de admin).
Anade unos 470 MiB (Grafana la mayor parte); medidas y limitaciones en el ADR.

## Que se midio en K1 (kind v0.33.0, nodo Kubernetes 1.35.8, maquina de 16 CPU)

Memoria de los pods tras unos minutos (pico, `memory.peak` del cgroup) y CPU en reposo (ventana de 45 s sobre `cpu.stat`):

| Componente | Memoria (pico) | request / limit | CPU en reposo | CPU request |
|---|---|---|---|---|
| catalog | 356 MiB | 400Mi / 640Mi | 7m | 100m |
| booking | 360 MiB | 400Mi / 640Mi | 8m | 100m |
| notification | 280 MiB | 352Mi / 576Mi | 5m | 100m |
| keycloak | 810 MiB | 820Mi / 1Gi | 21m | 200m |
| postgres | 162 MiB | 170Mi / 256Mi | 11m | 50m |
| rabbitmq | 248 MiB | 250Mi / 512Mi | 384m | 300m |

- Los `requests` de memoria son el maximo medido. Los de CPU cubren el reposo con holgura: **no hay limite de CPU** (cada app gasta unos 35-40 s de CPU al arrancar y un limite lo estrangularia).
- RabbitMQ gasta mucha CPU en reposo porque Erlang crea un planificador por nucleo; en una maquina con menos nucleos sera menor.
- El nodo de kind completo (kubelet, apiserver, etcd y los 6 pods) ocupo unos 2,9 GiB.

## Excepciones de Pod Security (`restricted`) de los terceros

Las tres apps cumplen `restricted` con `readOnlyRootFilesystem` y un `emptyDir` en `/tmp`. Postgres, RabbitMQ y Keycloak tambien lo cumplen (no root, sin escalada de privilegios, `drop: [ALL]`, seccomp
`RuntimeDefault`); su unica excepcion es el sistema de ficheros raiz **escribible** (sus imagenes escriben en rutas fuera de los volumenes). Esta anotado en cada manifiesto.

## Comprobar sin cluster

```bash
kubectl kustomize k8s/overlays/local     # y ci
```

## kind en local

`kind` no esta en el repositorio. Se descarga una version fijada a `.tools/` (ignorada por git) y se verifica su sha256 contra el publicado en la release:

```bash
mkdir -p .tools && curl -fsSL -o .tools/kind.exe https://github.com/kubernetes-sigs/kind/releases/download/v0.33.0/kind-windows-amd64
echo "4b22adaa135368c5a465d56bbd8e520cbea87272a06ca00b6078e7b81515c9fc  .tools/kind.exe" | sha256sum --check --strict
.tools/kind.exe create cluster --name eventhub-k1 --image kindest/node:v1.35.8@sha256:07b2536e30b803ed61d1677a79df6115f798ce64c80f9e22f6ed45afd09323c0
```

(`kubectl` 1.34 admite un nodo 1.35: una version de diferencia como maximo. Para Linux, `kind-linux-amd64` con su propio sha256.)

## Lo que enseno K2

- **El emisor de tokens no necesita CoreDNS.** Los servicios comparan el `iss` como texto y piden las claves al Service por `jwk-set-uri`. Lo que fallo fue otra cosa: detras del ingress, Keycloak construia el
  `iss` con el puerto que le reenvia nginx (80) y no el 8080 del cliente, y todos los servicios devolvian 401. Se arreglo fijando el nombre publico en Keycloak (`KC_HOSTNAME`, desde la clave
  `KEYCLOAK_PUBLIC_URL` de `eventhub-config`) en lugar de fiarse de las cabeceras del proxy.
- **Memoria tras un flujo de compra completo** (cgroup, humo en kind): catalog 357 MiB, booking 411, notification 327, keycloak 803, postgres 174, rabbitmq 183. El `request` de booking subio a 420Mi.
- **Apagado:** borrar el pod de notification con un stream abierto lo retira en ~8 s y el stream termina limpio (`curl` sale con 0) a traves del ingress; el `Deployment` con `Recreate` levanta
  una sola instancia.
