# ADR 0017: Observabilidad local (Prometheus y Grafana)

- Estado: aceptada
- Fecha: 2026-12-18
- Alcance: `k8s/observability/` y `scripts/k8s/observability.sh`; solo cluster local, nunca CI

## Contexto

Los servicios ya exponen metricas (`/actuator/prometheus`, que exige un JWT valido), pero nada las recoge ni las muestra. Hace falta verlas en el cluster local sin salir del costo 0 ni de la
memoria de la maquina (compose completo ~3,6 GiB; kind y compose nunca a la vez).

## Decision

1. **Prometheus y Grafana** en un namespace propio `observability` (Pod Security `restricted`), con YAML plano de Kustomize fuera de los overlays `local` y `ci`: se activa a mano con
   `scripts/k8s/observability.sh up` y se quita con `down` (borra el namespace). CI no lo ejecuta.
2. **Imagenes fijadas por version y digest** (`quay.io/prometheus/prometheus`, `grafana/grafana`), usuario no root, raiz de solo lectura, sin token de ServiceAccount. Sin persistencia
   (`emptyDir`, 6 h de datos): es una herramienta de aprendizaje, no un almacen.
3. **Raspado con token.** `/actuator/prometheus` solo exige un JWT valido (cualquier rol), asi que Prometheus usa `oauth2` con *client credentials* de un cliente de Keycloak `prometheus`
   (cuenta de servicio, sin roles: no puede usar ni `/api/v1` ni `/actuator/replay`). El cliente y su secreto aleatorio se crean **al desplegar** (`kcadm` dentro del pod, secreto por stdin) y el
   secreto vive solo en un Secret del cluster; el realm importado, que comparte compose, no cambia. Objetivos estaticos por nombre de Service: sin descubrimiento, sin RBAC.
4. **Grafana aprovisionada desde ficheros** (datasource y el panel `EventHub overview`: objetivos, reinicios, streams abiertos, DLQ, 5xx, cierres de stream y outbox). Contrasena de admin aleatoria
   en un Secret; acceso anonimo de solo lectura; sin telemetria ni comprobacion de actualizaciones.
5. **Fuera de alcance:** Loki, Tempo, Alertmanager, `kube-state-metrics`, persistencia y exposicion por ingress (se entra con `port-forward`).

## Medido (cluster kind, tras `docs/smoke/smoke.sh` con `SMOKE_TARGET=k8s`)

| Componente | Memoria total | Anonima | Limite |
|---|---|---|---|
| prometheus | 41 MiB | 36 MiB | 400 Mi |
| grafana | 428 MiB | 245 MiB | 512 Mi |

K3 anade unos 470 MiB; el nodo kind completo ocupa 4,48 GiB. Con el limite inicial de Grafana (384 Mi) la lectura llego a 383 MiB con 5130 eventos de presion del cgroup: se subio a 300 Mi de
peticion y 512 Mi de limite, sin eventos desde entonces. Sin `oom_kill` en ningun pod.

## Consecuencias

- **Reinicios.** No hay `kube-state-metrics`; el panel cuenta arranques de la JVM (`changes(process_start_time_seconds[1h])`). Un pod sustituido (el humo borra el de notification) cuenta como
  reinicio aunque la columna `RESTARTS` de Kubernetes siga en 0, y es lo que se quiere ver.
- **Contadores que nacen distintos de cero.** Prometheus no cuenta el primer valor de una serie nueva: `rate`/`increase` subestiman el primer 5xx o el primer cierre de stream, y un pod
  nuevo reinicia sus contadores. Los paneles de errores usan `or vector(0)` para mostrar 0 y no "sin datos".
- Un secreto nuevo en cada `down` + `up`: el cliente `prometheus` se queda en el realm y se actualiza con el secreto nuevo (probado). `up` repetido conserva ambos secretos.
- Grafana 13 es pesada para un panel de nueve graficos; es el coste de usar la imagen oficial sin personalizar.

## Alternativas descartadas

- Metricas desde un cliente con rol `ORGANIZER`/`ADMIN`: permisos de mas para leer metricas.
- El cliente `prometheus` en el realm importado: el secreto estaria en el repositorio (regla de no commitear secretos) y compose lo compartiria.
- `kube-state-metrics`, Loki y Tempo: memoria que la maquina no sobra y no hacen falta para este panel.
- Un chart de Helm (kube-prometheus-stack): plantillas y decenas de objetos que no se necesitan (ADR 0015).
