# ADR 0013: CI/CD y cadena de suministro

- Estado: aceptada
- Fecha: 2026-12-15
- Alcance: el repositorio (`.github/`, `scripts/`, ajustes de GitHub)

## Contexto

El proyecto cuesta **cero** (regla de `CLAUDE.md`): sin nube, sin metodos de pago, GitHub Actions sobre un repositorio **publico**. Se desarrolla en Windows y se ejecuta en Linux, y el CI es lo que
demuestra que un cambio es seguro de fusionar. La integracion con Azure se descarto (diseno archivado en `docs/archive/`).

## Decision

1. **Un workflow, jobs con nombre estable.** `verify`, `contracts`, `lint-workflows`, `images`, `e2e` y `publish`. Sin filtros de rutas: una comprobacion requerida que se salta cuenta como superada.
2. **Permisos minimos.** `permissions: contents: read` en el workflow; cada job eleva lo justo. `publish` es el unico con `packages: write`, `attestations: write` e `id-token: write`. Ninguna credencial
   mas que el `GITHUB_TOKEN` efimero: **cero secretos de larga vida** en GitHub. Sin `pull_request_target`; las entradas de usuario (nombres de rama o de etiqueta) llegan por `env`, nunca dentro de `run:`.
3. **Todo lo que se ejecuta esta fijado.** Acciones por SHA de commit completo con la version en un comentario; Trivy, actionlint y ShellCheck como binarios con `sha256` verificado (nunca `curl | bash`,
   y Trivy no como accion de terceros: su ecosistema sufrio un compromiso en 2026). Dependabot mantiene `maven`, `github-actions`, `docker` y `docker-compose`.
4. **Politica de vulnerabilidades.** Trivy falla con CRITICAL o HIGH **que tengan correccion**; las excepciones van en `.trivyignore.yaml` con motivo y caducidad, sin excepciones permanentes. Dependency
   review y CodeQL (Java) corren en sus propios workflows y, al empezar, no son comprobaciones requeridas.
5. **Publicacion en GHCR** con el `GITHUB_TOKEN`, solo en `main` y en etiquetas `<servicio>-vX.Y.Z`, despues de `verify`, `contracts`, `images` y `e2e` (se anade `e2e` a lo pedido: es la unica prueba de arranque real
   y publicar una imagen cuyo humo fallo seria peor que esperar unos 2 minutos). Etiquetas `sha-<7>` y `main`, o `X.Y.Z` en un release. Cada imagen lleva SBOM CycloneDX y atestaciones de procedencia (SLSA) y del SBOM,
   y el propio job las verifica con `gh attestation verify`.
6. **El CI debe poder fallar.** Cada job tiene una rotura deliberada documentada (`docs/ci/mutations.md`). Los tests de Windows deben pasar en Linux sin reintentos: un test inestable se arregla, no se reintenta
   (asi se encontraron una fuga de huecos de stream en `acquire` y una carrera de BlockHound con el temporizador de Reactor).
7. **`main` protegida por un ruleset**: PR obligatorio (0 aprobaciones, trabaja una sola persona), merge commit, sin force-push ni borrado, comprobaciones `verify`, `contracts`, `images`, `lint-workflows` y `k8s-e2e` (esta ultima se anadio al ser estable, ADR 0016).
   La configuracion es un script que ejecuta el propietario (`scripts/repo/protect-main.sh`), con la checklist de ajustes manuales en `docs/ci/repo-settings.md`.

## Consecuencias

- **El repositorio debe seguir siendo publico**: de ello dependen los minutos de Actions, GHCR gratis, CodeQL, dependency review y secret scanning. Si dejara de serlo, se para y se pregunta.
- Los paquetes de GHCR nacen privados; hacerlos publicos es un paso manual unico (documentado).
- Actualizar una herramienta fijada (Trivy, actionlint, ShellCheck) es un PR con la version y el `sha256` nuevos.
- No hay retencion automatica de versiones en GHCR: se propone conservar las `X.Y.Z` y podar a mano `sha-*` y `main`.
- El job `publish` no se ejerce en los PR: su primera prueba real es el push a `main`.

## Alternativas descartadas

- Azure (ACR, Container Apps, OIDC a Azure): descartado por costo; ver `docs/archive/phase2-azure-design.md`.
- `trivy-action` y otras acciones de terceros para herramientas de seguridad: codigo mutable con acceso al job.
- Reintentar tests inestables en el CI: enmascara defectos reales.
