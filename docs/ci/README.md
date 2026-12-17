# Como corre el CI

Un solo workflow, `.github/workflows/ci.yml`, con cinco jobs. Sus **nombres son estables** porque el ruleset de `main` los exige
(`verify`, `contracts`, `images`, `lint-workflows`, `e2e`); renombrar uno lo desengancha. No hay filtros por ruta: GitHub trata un job
saltado como exito, asi que un filtro dejaria pasar un cambio sin comprobarlo.

| Job | Que comprueba | Notas |
|---|---|---|
| `verify` | `./mvnw -B -ntp clean verify`: Spotless, tests unitarios y de integracion (Testcontainers), ArchUnit y los umbrales de JaCoCo | Sube los jars verificados (artefacto `service-jars`, 1 dia). En fallo sube los informes (7 dias). Totales de tests y cobertura en el resumen del job |
| `contracts` | Los tres OpenAPI son validos, los esquemas de eventos son JSON Schema 2020-12 validos, y `gen_events.py` no cambia ni crea nada en `contracts/events` | Herramientas Python con versiones fijas en `scripts/ci/requirements-ci.txt` |
| `lint-workflows` | `actionlint` sobre `.github/workflows` y `shellcheck` sobre todos los `*.sh` | Falla con avisos y errores de shellcheck (`--severity=warning`); las notas de estilo de los scripts antiguos no |
| `images` (necesita `verify`) | Construye las tres imagenes **a partir de los jars de `verify`** (sin recompilar) y pasa las reglas estaticas de `check-image.sh` | La fase de arranque necesita Postgres y RabbitMQ y va en `e2e` |
| `e2e` (necesita `verify`) | Arranque de las tres imagenes, `iss-check.sh` y el humo completo contra `docker-compose.full.yml` (incluye `docker stop` con SSE abierto < 10 s) | En fallo sube transcripciones, `docker compose logs` y `docker stats` |

## Reglas que se aplican a todo el workflow

- `permissions: contents: read` a nivel de workflow; ningun job pide mas. `persist-credentials: false` en todos los checkouts (nada hace push).
- Todas las acciones fijadas por SHA de commit completo con la version en un comentario (Dependabot las mantiene). Los SHA se comprobaron contra el commit al que
  apunta el tag (en las acciones usadas hoy todos los tags son ligeros).
- `actionlint` y `shellcheck` se descargan de su release oficial con el sha256 verificado (`sha256sum --check`). actionlint publica `checksums.txt`; **ShellCheck no publica
  fichero de sumas**: se usa el `digest` que GitHub calcula para el asset, contrastado con una descarga. Nunca `curl | bash`.
- `concurrency` cancela solo en `pull_request`. Cada job tiene `timeout-minutes`. Sin reintentos de tests.
- Las entradas de usuario y los valores de `github.*` **no se interpolan en `run:`**: solo aparecen en `env:` y `concurrency`. Los pasos `run:` usan `shell: bash` (por defecto del workflow),
  que en Linux es `bash -eo pipefail`: un fallo a mitad de una tuberia no se traga.
- Python fijado a `3.13` (`setup-python`) y herramientas Python con versiones exactas (`scripts/ci/requirements-ci.txt`).
- **Nada con aspecto de JWT se sube como artefacto**: antes de cada subida de diagnostico hay un paso que busca `eyJ[A-Za-z0-9_-]{10,}`; si encuentra algo, falla y la subida se omite.
  Los artefactos de diagnostico duran 7 dias como maximo (los jars, 1).
- `scripts/ci/summary.py` escribe los totales de tests y la cobertura en el resumen del job y **no oculta nada**: si un modulo no reporta tests, si no hay ningun informe o si los
  informes traen fallos, imprime un `WARNING` y sale con 1 (el paso se pone rojo aunque Maven haya dicho verde).

## Job `k8s-e2e` (cluster kind efimero)

Despliega las mismas imagenes que `e2e` en un cluster kind creado para la ejecucion y lo destruye siempre al final (ADR 0016). **No es una comprobacion requerida** del ruleset todavia: se anade
(`REQUIRED_CHECKS="verify contracts images lint-workflows k8s-e2e" scripts/repo/protect-main.sh`) cuando lleve un tiempo estable.

- kind es el binario de la release (`0.33.0`) con su `sha256` escrito en el workflow; la imagen del nodo, un digest en `k8s/kind/cluster.yaml`. Para actualizarlos: version nueva, suma nueva (`kind-linux-amd64.sha256sum`) y un PR.
- Usa `scripts/k8s/up.sh ci` y `SMOKE_TARGET=k8s docs/smoke/smoke.sh`, los mismos que en local. Si falla sube `k8s-e2e-diagnostics` (recursos, eventos, `describe` y logs de cada pod, actuales y anteriores, e ingress), con los tokens redactados, 7 dias.
- Como `e2e`, descarga imagenes de Docker Hub y Quay dentro del cluster: un limite de descargas es un fallo de entorno, no del codigo.

## Docker Hub y el reintento del `docker pull`

Las imagenes de infraestructura del compose estan fijadas por digest. El job `e2e` hace **un unico reintento, solo del `docker compose pull`** (fallos de red del registro o limite de
descargas de Docker Hub); nunca de tests. Si el limite de Docker Hub se vuelve habitual, la salida es un espejo de las imagenes oficiales: configurar el demonio con
`registry-mirrors: ["https://mirror.gcr.io"]` antes del `pull` (cache publica de Google para imagenes oficiales de Docker Hub) o publicar copias propias en GHCR.

## Publicacion de imagenes en GHCR (job `publish`)

- **Cuando:** en cada push a `main` (las tres imagenes) y en una etiqueta `<servicio>-vX.Y.Z` (solo ese servicio). El job `plan` decide la matriz; la etiqueta se valida con un patron
  estricto (`catalog|booking|notification`, version `X.Y.Z`) y llega al script por `env`, nunca interpolada en `run:`. `publish` espera a `verify`, `contracts`, `images` y `e2e`.
- **Credencial:** solo el `GITHUB_TOKEN` efimero. `publish` es el unico job con permisos elevados: `packages: write`, `attestations: write` (guardar la atestacion) e `id-token: write`
  (el token OIDC con el que Sigstore firma). Ningun secreto nuevo.
- **Etiquetas:** `ghcr.io/<owner en minusculas>/eventhub-<servicio>:sha-<7 caracteres>` y `:main`; en una etiqueta de release, `:sha-...` y `:X.Y.Z` (sin `main`).
  El resumen del job muestra la referencia por digest, que es la que hay que usar para desplegar.
- **Cadena de suministro:** SBOM CycloneDX generado con el Trivy fijado y atestacion de procedencia (SLSA) mas atestacion del SBOM, ambas empujadas al registro. El propio job las
  **verifica** con `gh attestation verify` contra la imagen recien subida. Un consumidor hace lo mismo:
  `gh attestation verify oci://ghcr.io/<owner>/eventhub-<servicio>@sha256:<digest> --owner <owner>`.
- **Visibilidad (paso manual, una sola vez):** un paquete nuevo de GHCR nace **privado** aunque el repositorio sea publico. Tras la primera publicacion, en
  *Packages > eventhub-<servicio> > Package settings* hay que **cambiar la visibilidad a publica** (y comprobar que esta enlazado al repositorio). Hecho eso, `docker pull` no necesita
  credenciales; mientras sea privado exige `docker login ghcr.io` con un token con `read:packages`. El humo y `kind load` no dependen de esto (usan imagenes locales).
- **Retencion (propuesta, sin automatizar):** GHCR no borra nada solo. Se conservan para siempre las versiones `X.Y.Z`; las `sha-*` y `main` se pueden podar a mano cuando el
  almacenamiento moleste (los paquetes publicos de un repositorio publico no cuentan contra ninguna cuota). Si se automatiza, un workflow programado con
  `actions/delete-package-versions` que borre `sha-*` de mas de 30 dias y conserve las 10 mas recientes; quedaria como decision aparte.

## Workflows con `schedule`

Cuando se anada la ejecucion semanal (D4): **GitHub desactiva los workflows programados tras 60 dias sin actividad en el repositorio**; hay que reactivarlos a mano desde la pestana
Actions (o con un commit). Un CI nocturno que parece verde porque dejo de ejecutarse es un falso consuelo: comprobar la fecha de la ultima ejecucion.

## Rotura deliberada

Cada job tiene una rotura documentada que lo pone en rojo: ver [`mutations.md`](mutations.md).
