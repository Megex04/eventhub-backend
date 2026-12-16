# Kubernetes local (kind + Kustomize)

Manifiestos planos de EventHub para un cluster **kind** de un nodo. Opcional: Docker Compose sigue siendo la forma normal de trabajar, y **Compose y kind no se ejecutan a la vez**
(memoria). Decisiones: [ADR 0014](../docs/adr/0014-local-kubernetes-zero-cost.md) y [ADR 0015](../docs/adr/0015-kustomize.md). El arranque automatico (`scripts/k8s/up.sh`) y el job de CI llegan en K2.

```
k8s/base/             namespace (Pod Security restricted), config, y un manifiesto por componente
k8s/overlays/local/   base + Ingress (hosts *.localtest.me; el SSE sin buffering y con timeouts largos)
k8s/overlays/ci/      local + imagenes etiquetadas `ci` + sin volumenes persistentes (emptyDir)
```

## Lo que el despliegue debe crear (y que nunca se commitea)

| Objeto | Contenido | Origen |
|---|---|---|
| Secret `eventhub-db` | `DB_USER`, `DB_PASSWORD` | valores de desarrollo, al desplegar |
| Secret `eventhub-rabbitmq` | `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | idem |
| Secret `eventhub-keycloak` | `KC_BOOTSTRAP_ADMIN_USERNAME`, `KC_BOOTSTRAP_ADMIN_PASSWORD` | idem |
| ConfigMap `postgres-init` | `docker/postgres/*.sql` | `kubectl create configmap --from-file` (una sola fuente, sin copias) |
| ConfigMap `keycloak-realm` | `docker/keycloak/eventhub-realm.json` | idem |

## Orden de arranque

1. Postgres, RabbitMQ y Keycloak (esperar sus rollouts). Los Services sin cabeza no resuelven hasta que el pod esta listo: una app que arranca antes cae con
   `UnknownHostException: postgres` y Kubernetes la reinicia (visto en K1: 3 reinicios y luego estable).
2. booking y notification: **antes que catalog**. Sus consumidores declaran las colas al arrancar y los eventos anteriores no se reenvian.
3. catalog.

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
