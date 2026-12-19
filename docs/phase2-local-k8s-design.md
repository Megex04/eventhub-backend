# Fase 2 (revisada): Kubernetes local, costo 0

> Sustituye a `docs/archive/phase2-azure-design.md` (aplazado, no se ejecutara). Decisiones confirmadas por el usuario el 2026-12-12. Los hitos D1..D6 (imagenes, compose, CI, cadena de suministro, GHCR) no cambian.
> Los hitos K1..K4 de abajo se detallaran en un prompt propio (`docs/prompts/05-local-k8s.md`) cuando D1..D6 esten cerrados. Lo marcado como **decision pendiente** se confirma antes de ejecutar.

## 0. Regla de COSTO 0 (manda sobre todo lo demas)

- Sin cuentas de nube, sin metodos de pago, sin servicios de pago ni SaaS de pago. Todo corre en la maquina del usuario o en GitHub Actions sobre un repositorio **publico**.
- Si algo pudiera costar (un servicio con nivel gratuito que pide tarjeta, un runner de pago, almacenamiento por encima de la cuota, un repositorio privado), **se para y se pregunta**.
- Si el repositorio dejara de ser publico, los minutos de Actions, GHCR y los escaneos gratuitos dejan de estar garantizados: se para y se pregunta antes.

## 1. Decisiones

| Tema | Decision |
|---|---|
| Donde corre | **Kubernetes local con kind** (un nodo, en Docker). Compose sigue siendo la forma normal de trabajar |
| Manifiestos | **Kustomize** (`base` + `overlays`), YAML plano, sin plantillas (ADR 0015) |
| CI | Job `k8s-e2e` con un **cluster kind efimero** por ejecucion (ADR 0016) |
| Registro de imagenes | GHCR (D5, gratis para repos publicos). En local y en CI las imagenes se cargan con `kind load docker-image`, sin registro |
| Broker e identidad | Sin cambios: RabbitMQ y Keycloak. No hay cambio de broker ni de proveedor de identidad |
| Notification | Instancia unica (ADR 0011): 1 replica, `strategy: Recreate` |

## 2. Hitos

### K1. Manifiestos Kustomize

```text
k8s/
  base/
    namespace.yaml
    catalog/  booking/  notification/  keycloak/  postgres/  rabbitmq/   # deployment|statefulset, service, configmap
  overlays/
    local/    # kind: ingress con host, imagePullPolicy IfNotPresent, imagenes cargadas
    ci/       # igual que local con etiquetas de imagen por sha, sin volumenes persistentes
```

- **Probes** (Spring Boot): `startupProbe` generosa (el arranque de Spring es lento), `readinessProbe` en `/actuator/health/readiness`, `livenessProbe` en `/actuator/health/liveness`,
  por el puerto de gestion (segun el compose: catalog 8081, booking 8083, notification 8085; se confirman en K1). Postgres: `pg_isready`. RabbitMQ: `rabbitmq-diagnostics -q ping`. Keycloak: su endpoint de salud.
- **securityContext** de las tres apps: `runAsNonRoot`, `runAsUser/Group 10001`, `readOnlyRootFilesystem: true` (con `emptyDir` en `/tmp`), `allowPrivilegeEscalation: false`,
  `capabilities.drop: [ALL]`, `seccompProfile: RuntimeDefault`. Postgres, RabbitMQ y Keycloak usan el uid de su imagen y un volumen escribible; cualquier excepcion se documenta en el manifiesto.
  Se intenta la etiqueta de Pod Security `restricted` en el namespace; si un tercero no cumple, `baseline` para ese componente, justificado.
- **Recursos** tomados de `docs/smoke/README.md` ("Memoria"), los mismos limites que el compose; `requests` = el maximo medido:

  | Componente | Medido | request | limit |
  |---|---|---|---|
  | catalog | 359-402 MiB | 400Mi | 640Mi |
  | booking | 373-401 MiB | 400Mi | 640Mi |
  | notification | 322-352 MiB | 352Mi | 576Mi |
  | keycloak (`start-dev`) | 680-742 MiB | 750Mi | 1Gi |
  | postgres | 100-133 MiB | 140Mi | 256Mi |
  | rabbitmq | 121-166 MiB | 170Mi | 512Mi |

  Suma de limites: ~3,6 GiB (igual que el compose). Sin limite de CPU (no esta medido; evita estrangular la JVM). **Decision tomada:** K1 mide la CPU y fija los `requests` de CPU a partir de esa medicion.
- **notification:** `replicas: 1`, `strategy: Recreate` (nunca dos instancias a la vez: el cursor `IDENTITY` exige escritor unico, ADR 0009/0011), `terminationGracePeriodSeconds` mayor que
  `timeout-per-shutdown-phase`, y un `preStop` corto para que el Service deje de enviarle trafico antes del `SIGTERM`.
- Los datos de Postgres y RabbitMQ usan PVC en `local` y `emptyDir` en `ci`. Una base por servicio (init script como en el compose).

### K2. `scripts/k8s/up.sh` y job de CI `k8s-e2e`

- `scripts/k8s/up.sh local`: crea el cluster kind (config versionada), carga las imagenes, genera los **secretos de desarrollo al desplegar** (`kubectl create secret ... --from-literal`
  con valores aleatorios o de desarrollo; **nunca se commitean**, `.gitignore` cubre cualquier fichero de apoyo), aplica el overlay y espera a que todo este listo. `down.sh` lo destruye.
- Ingress: **ingress-nginx** segun lo pedido, con la ruta del stream SSE sin buffering (`proxy-buffering: off`) y con `proxy-read-timeout` y `proxy-send-timeout` largos
  (el latido de 20 s mantiene vivo el stream; aun asi se mide un stream abierto 10+ minutos). La app ya envia `X-Accel-Buffering: no`.
  **Decision tomada: se usa ingress-nginx.** Antes de K2 se verifica su estado vigente (es posible que el proyecto ya no reciba mantenimiento) y se fija version y digest; al ser un cluster
  efimero y local, un componente congelado es aceptable. Se documenta en el ADR 0014 y la revision de Gateway API queda como alternativa, no como trabajo previsto.
- **Emisor de tokens:** los servicios validan el `iss` del JWT contra `OIDC_ISSUER_URI`. Con Keycloak detras del ingress, el host del emisor debe resolver igual desde fuera y desde los pods.
  **Decision tomada:** un host `*.localtest.me` (resuelve a 127.0.0.1) y una regla de CoreDNS que lo reescriba al Service de Keycloak dentro del cluster. Se prueba en K2.
- **Job `k8s-e2e`** (en `.github/workflows/ci.yml`; se muestra como diff y se espera tu respuesta): reutiliza los jars/imagenes del job que ya los construyo, instala kind desde el binario de la release
  **fijado por version y `sha256`** (`sha256sum -c`; nunca `curl | bash`), imagen de nodo fijada por digest, crea el cluster, carga las imagenes, aplica el overlay `ci`, espera los rollouts,
  ejecuta el humo (`scripts/e2e-smoke.sh` adaptado para entrar por el ingress), vuelca logs si falla y **siempre** destruye el cluster. `timeout-minutes` acotado; permisos minimos.
  **Debe poder fallar:** rotura deliberada documentada (p. ej. una probe apuntando a una ruta inexistente). **Decision tomada:** empieza como comprobacion **no requerida**; se anade al ruleset solo cuando sea estable.
- Prohibido en esta fase: `pull_request_target`, secretos de larga vida, cualquier paso que necesite credenciales externas.

### K3. Observabilidad local (opcional)

Overlay `observability` que se activa a mano: Prometheus + Grafana con manifiestos planos fijados por version/digest, sin Loki ni Tempo (memoria). Prometheus raspa el puerto de gestion de las
tres apps dentro del cluster; como `/actuator/prometheus` exige token, se configura el raspado con `oauth2` (client credentials de un cliente de Keycloak de solo lectura, secreto creado al desplegar).
Panel basico: reinicios, DLQ, streams abiertos, 5xx, `outbox.pending`/`outbox.parked`. Presupuesto de memoria propio y medido antes de aceptarlo (ADR 0017).

### K4. Argo CD local (descartado)

> **Descartado el 2026-12-18**: no se hace. K1..K3 estan hechos y mergeados; el resto de esta seccion queda como diseno archivado.

Instalacion minima fijada por version y checksum en un namespace propio, con una `Application` que apunta a `k8s/overlays/local` de este repositorio publico (sin credenciales).
Es un ejercicio de GitOps: nada de el es necesario para K1-K3. Solo se hace si la memoria lo permite y nunca junto a K3 en una maquina justa (se mide).

## 3. ADR previstos

| ADR | Tema |
|---|---|
| 0012, 0013 | Siguen reservados para D: imagenes y CI/cadena de suministro (aun no escritos) |
| **0014** | Costo 0 y Kubernetes local en lugar de nube: contexto, regla, alternativas descartadas (Azure Container Apps, AKS, clusters gratuitos en la nube que piden tarjeta) |
| **0015** | Kustomize en lugar de Helm: YAML plano y revisable, integrado en `kubectl`, sin plantillas; Helm solo si hiciera falta consumir un chart de terceros |
| **0016** | Cluster efimero en CI: kind por ejecucion, sin cluster persistente ni estado compartido; imagenes cargadas, no descargadas |
| **0017** | Observabilidad local: alcance (Prometheus + Grafana), raspado con token, presupuesto de memoria, que queda fuera |

## 4. Riesgos

- **Memoria de la maquina (el mayor).** El compose completo ya ocupa ~3,6 GiB de limites. Kubernetes anade el nodo de kind (kubelet, etcd, apiserver, CoreDNS) y el ingress: contad ~1-1,5 GiB mas,
  asi que ~5 GiB para K1, mas lo que consuma Docker Desktop/WSL. **Compose y kind nunca a la vez.** Compose sigue siendo la forma normal de trabajar; Kubernetes local es opcional y se enciende para probarlo.
  Si un paso supera la memoria, se para y se avisa (regla ya vigente). K3 es opcional por esto (K4 se descarto).
- **ingress-nginx** puede estar sin mantenimiento (ver K2). **Emisor de tokens** detras de ingress (ver K2).
- **Windows:** los scripts se ejecutan en Git Bash/WSL; mantener `LF` y el bit de ejecucion en el indice.
- **Falsos positivos de entorno:** como paso con BlockHound en Linux, el CI en un cluster real puede destapar fallos que no se ven en local. Se tratan como en D3: se para y se cuenta antes de corregir.
- **Costo:** el unico riesgo es salirse de la regla (repositorio privado, runner de pago). Se vigila en cada PR que toque `.github/`.
