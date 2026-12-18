# Ajustes del repositorio (los ejecuta el propietario)

Nada de esto lo hace el CI ni un agente: necesita permisos de administrador. La opcion rapida es el script; la checklist de abajo es lo mismo a mano mas lo que no se puede
automatizar. El repositorio debe ser **publico** (regla de costo 0); el script se niega a seguir si no lo es.

## Opcion rapida

```bash
gh auth login                                  # como propietario, una vez
DRY_RUN=1 scripts/repo/protect-main.sh         # muestra lo que enviaria, sin cambiar nada
scripts/repo/protect-main.sh                   # pide confirmacion y aplica (YES=1 para no preguntar)
```

El script es idempotente (actualiza el ruleset `main` si existe) y no imprime tokens.

## Checklist

1. **Ruleset de `main`** (Settings > Rules > Rulesets > New branch ruleset), `Enforcement: Active`, objetivo: la rama por defecto.
   - [ ] Restrict deletions.
   - [ ] Block force pushes.
   - [ ] Require a pull request before merging: **0** aprobaciones (trabaja una sola persona); metodo de fusion permitido: **solo Merge**.
   - [ ] Require status checks to pass: `verify`, `contracts`, `images`, `lint-workflows`, `k8s-e2e`. Sin "up to date" obligatorio. Sin actores con bypass.
   - `e2e`, CodeQL y dependency review **no** son requeridas; se anadirian cuando lleven un tiempo estables (`REQUIRED_CHECKS="verify contracts images lint-workflows k8s-e2e e2e"`).
2. **Actions** (Settings > Actions > General > Workflow permissions): [ ] *Read repository contents and packages permissions*; [ ] desmarcar *Allow GitHub Actions to create and approve pull requests*.
3. **Secretos** (Settings > Advanced Security): [ ] Secret scanning y [ ] **Push protection** activados. [ ] Dependency graph y Dependabot alerts activados; [ ] Dependabot security updates (aun pendiente).
4. **GHCR** (tras la primera publicacion): para cada paquete `eventhub-catalog`, `eventhub-booking` y `eventhub-notification`, *Package settings*: [ ] visibilidad **Public**; [ ] enlazado al repositorio.
   Un paquete nuevo nace privado; publico, `docker pull` no pide credenciales.
5. **Comprobacion**: abre un PR que rompa algo adrede (por ejemplo, un test que falla, ver `docs/ci/mutations.md`) y confirma que el boton de fusion queda bloqueado por la comprobacion requerida; cierra el PR sin fusionar.

## Si hay que saltarse el ruleset

No hay actores con bypass a proposito. Para una emergencia: desactivar el ruleset (Enforcement: Disabled), hacer el cambio y volver a activarlo; queda en el registro de auditoria.
