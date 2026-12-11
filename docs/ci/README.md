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

## Docker Hub y el reintento del `docker pull`

Las imagenes de infraestructura del compose estan fijadas por digest. El job `e2e` hace **un unico reintento, solo del `docker compose pull`** (fallos de red del registro o limite de
descargas de Docker Hub); nunca de tests. Si el limite de Docker Hub se vuelve habitual, la salida es un espejo de las imagenes oficiales: configurar el demonio con
`registry-mirrors: ["https://mirror.gcr.io"]` antes del `pull` (cache publica de Google para imagenes oficiales de Docker Hub) o publicar copias propias en GHCR.

## Workflows con `schedule`

Cuando se anada la ejecucion semanal (D4): **GitHub desactiva los workflows programados tras 60 dias sin actividad en el repositorio**; hay que reactivarlos a mano desde la pestana
Actions (o con un commit). Un CI nocturno que parece verde porque dejo de ejecutarse es un falso consuelo: comprobar la fecha de la ultima ejecucion.

## Rotura deliberada

Cada job tiene una rotura documentada que lo pone en rojo: ver [`mutations.md`](mutations.md).
