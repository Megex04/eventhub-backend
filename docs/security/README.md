# Seguridad de la cadena de suministro

Todo lo de aqui es **gratis** porque el repositorio es **publico** (regla de COSTO 0 de `CLAUDE.md`). Si dejara de serlo, se para y se pregunta.

## Que queda cubierto

| Cobertura | Herramienta | Donde | Comportamiento |
|---|---|---|---|
| Actualizaciones de dependencias | Dependabot (`maven`, `github-actions`, `docker`, `docker-compose`) | `.github/dependabot.yml` | Semanal, menores y parches agrupados. Boot y Spring Cloud solo reciben parches: la linea se sube a mano |
| Vulnerabilidades en imagenes | Trivy `0.77.0`, binario fijado por `sha256` | job `images` de `ci.yml` | Falla con CRITICAL o HIGH **que tengan correccion** |
| Vulnerabilidades en dependencias nuevas | Dependency review | `dependency-review.yml` | En PR, falla con HIGH o superior |
| Analisis estatico | CodeQL (`java-kotlin`) | `codeql.yml` | En PR, en `main` y semanal |
| Secretos | Secret scanning con proteccion de push | ajuste del repositorio (activo) | Bloquea el push que contiene un secreto conocido |
| Acciones de GitHub | Fijadas por SHA de commit completo | todos los workflows | Dependabot las mantiene |
| SBOM y procedencia de imagenes | CycloneDX (Trivy) + `actions/attest` | job `publish` de `ci.yml` | Atestaciones empujadas a GHCR y verificadas en el propio job |

## Por que Trivy es un binario y no `trivy-action`

El proyecto Trivy publico un aviso de que su ecosistema fue comprometido en marzo de 2026. Una accion de terceros ejecuta codigo mutable con acceso al job; un binario con
`sha256` escrito en el workflow es lo unico que no se mueve. Mismo criterio que `actionlint` y `ShellCheck` en `lint-workflows`. Para actualizar Trivy: nueva version,
nuevo `sha256` del asset `Linux-64bit.tar.gz` (del fichero `trivy_<v>_checksums.txt` de la release) y un PR.

## Imagen base elegida (medida el 2026-12-13, Trivy 0.77.0, solo CRITICAL/HIGH con correccion)

| Base | Hallazgos | `curl` | Decision |
|---|---|---|---|
| `eclipse-temurin:21-jre` (Ubuntu 26.04) | 4 (glibc `CVE-2026-136270`) | si | descartada |
| `...21-jre-noble` / `-jammy` (Ubuntu 24.04 / 22.04) | 3 (la misma CVE) | si | descartada |
| `...21-jre-alpine` | 12 (busybox, openssl) | no | descartada |
| `sapmachine`, `liberica` Debian, `amazoncorretto` AL2023 | 2 / 18 / 14 | | descartadas |
| `azul/zulu-openjdk` (Ubuntu/Debian) | 0 | **no** | descartada: sin `curl`, los healthchecks del compose y `check-image.sh` lo usan |
| **`eclipse-temurin:21-jre-ubi9-minimal`** | **0** | si | **elegida** (mismo proveedor de JRE, `shadow-utils` para `groupadd`/`useradd`) |

`ubi10-minimal` tambien sale limpia; se elige la 9 por madurez. Si Ubuntu publica el glibc corregido, no hace falta volver: Dependabot sigue la etiqueta elegida.

## `scram` 3.3

`com.ongres.scram:scram-client` y `scram-common` llegan transitivos por `r2dbc-postgresql` (notification-service) en 3.2, con `CVE-2026-53712` (HIGH, corregida en 3.3). El parent los fija a
3.3 en `dependencyManagement` (propiedad `scram.version`). Quitar el pin cuando el BOM de Boot o el driver traigan >= 3.3.

## Excepciones del escaneo

`.trivyignore.yaml` en la raiz. Cada excepcion lleva **motivo** y **fecha de caducidad** (`expired_at`, como mucho 30 dias); al caducar, el escaneo vuelve a fallar.
**No hay excepciones permanentes.** Una excepcion se revisa en el PR que la anade.

## El gate tiene que poder fallar

Rotura deliberada para comprobar el job `images`: anadir una CVE conocida con correccion a las dependencias de un servicio, o construir con una base antigua
(`JAVA_IMAGE=<digest viejo> scripts/build-images.sh`). El job debe ponerse en rojo con la tabla de Trivy. Se comprobo localmente con Trivy `0.77.0` sobre los jars y la base.

## Lo que NO cubre

- No hay escaneo de secretos dentro de la imagen mas alla de `check-image.sh` (sin credenciales en ninguna capa).
- No se escanean las imagenes de terceros del compose (Postgres, RabbitMQ, Keycloak): solo las tres propias. Dependabot las mantiene al dia.
- CodeQL y dependency review **no son comprobaciones requeridas** de `main` al principio; se anadiran al ruleset (D6) cuando se vea que son estables.
- Dependabot en PR propios: los tokens de esos PR son de solo lectura; si la subida de resultados de CodeQL falla en ellos, se documenta aqui.

## Ajustes manuales del repositorio (los haces tu)

1. **Settings > Code security**: confirmar que *Dependency graph*, *Dependabot alerts*, *Dependabot security updates* y *Secret scanning + push protection* estan activos (hoy:
   secret scanning y push protection activos; *Dependabot security updates* figura **desactivado**).
2. **Settings > Actions > General**: permisos por defecto de `GITHUB_TOKEN` en solo lectura (hoy lo estan) y sin aprobar PR desde Actions (hoy asi).
3. Tras el primer PR de Dependabot: revisar *Insights > Dependency graph > Dependabot* y comprobar que **lee la imagen base**. Los `Dockerfile` usan
   `ARG JAVA_IMAGE=...` y `FROM ${JAVA_IMAGE}`, y Dependabot puede no resolver esa indireccion. Si no la ve, se propone cambiar el `FROM` a un literal (un cambio de `Dockerfile`, que
   se muestra como diff y espera tu respuesta).
