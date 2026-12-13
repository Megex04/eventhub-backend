> **ARCHIVADO, NO SE USARA.** Era la copia fuente del anexo de la Fase 2 de `CLAUDE.md` e incluia Azure (Bicep, OIDC, Key Vault, control de costes). El anexo vigente vive en `CLAUDE.md`
> y sigue la regla de COSTO 0. Se conserva solo como registro historico.

# Anexo para CLAUDE.md: reglas de la Fase 2 (contenedores, CI/CD y Azure)

> Agrega este bloque al final de `CLAUDE.md` (ya esta agregado). Amplia las reglas existentes para todo lo que no es codigo de aplicacion: imagenes, GitHub Actions,
> cadena de suministro, Bicep y despliegue en Azure. Donde choque con una regla general, manda este anexo para los ficheros de `.github/`, `infra/`, `scripts/` y los `Dockerfile`.

## Alcance de la Fase 2

- **Dentro:** `Dockerfile` por servicio, compose completo, CI en GitHub Actions, seguridad de la cadena de suministro, publicacion de imagenes, infraestructura como codigo
  (Bicep) y despliegue en Azure Container Apps con OIDC.
- **Fuera:** cambios de comportamiento en los servicios (salvo los que exija el cambio de broker/identidad, que se decidiran con ADR), Kubernetes/AKS, multi-region,
  multi-entorno con aprobaciones complejas.
- **Orden fijo:** primero lo que no cuesta nada de Azure (imagenes, compose, CI, seguridad, GHCR) y solo despues los recursos de Azure. **Nada se crea en Azure sin aprobacion
  explicita del usuario en el chat**, y los comandos `az` contra su suscripcion los ejecuta el usuario, no el agente (el agente prepara los scripts).

## Imagenes de contenedor

- Un `Dockerfile` por servicio en `services/<servicio>/Dockerfile`. **Se construye a partir del jar ya verificado por Maven** (construir una vez, empaquetar despues); el
  `Dockerfile` no compila ni ejecuta tests.
- **Jar en capas** (jarmode `tools`, `extract --layers`): dependencias, dependencias snapshot y aplicacion en capas separadas. Las capas se toman de `list-layers`, no de memoria.
- **Imagen base de solo JRE 21** (distribucion Temurin u otra equivalente), **fijada por digest** y actualizada por Dependabot. Nunca `latest`.
- **Usuario no root** (uid/gid fijos, por ejemplo 10001), sin shell interactiva innecesaria, sin herramientas de compilacion, sin ficheros de tests ni de configuracion local en la imagen.
- `ENTRYPOINT` en **forma exec** para que la JVM sea el proceso 1 y reciba `SIGTERM` (apagado ordenado). Probado: `docker stop` con un stream SSE abierto termina el
  contenedor en menos de 10 s.
- Opciones de JVM por `JAVA_TOOL_OPTIONS` (por ejemplo `-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError`). **BlockHound nunca va en la imagen** (solo en tests).
- Etiquetas OCI (`org.opencontainers.image.source`, `revision`, `version`, `created`). Sin secretos, sin tokens, sin credenciales en ninguna capa (se comprueba).
- Un `.dockerignore` estricto. Cada imagen pasa `scripts/images/check-image.sh` (no root, presupuesto de tamano, etiquetas, sin `latest` en la base, arranca y responde su health).
- Nombres: `ghcr.io/<owner en minusculas>/eventhub-<servicio>` con etiquetas `sha-<corto>`, `main` y, para releases, la version (`<servicio>-vX.Y.Z` -> `X.Y.Z`).

## Configuracion y secretos

- Doce factores: **toda la configuracion por variables de entorno** (el enlace relajado de Spring Boot basta). Ninguna URL, usuario o clave de entorno en el repositorio ni en la imagen.
- **Cero secretos de larga vida** en GitHub: nada de contrasenas, claves ni cadenas de conexion en `secrets`. La autenticacion con Azure es **OIDC** (credenciales federadas).
  Los identificadores no sensibles (client id, tenant id, subscription id) van como **variables** del entorno de GitHub, no como secretos.
- En Azure, los secretos de aplicacion viven en **Key Vault** y las aplicaciones los leen con **identidad administrada**.
- Perfiles: `local`/`test` como hasta ahora; la configuracion de la nube entra por variables, no por un perfil con valores incrustados.

## GitHub Actions

- **Permisos minimos:** `permissions: contents: read` a nivel de workflow; cada job eleva solo lo que necesita (`packages: write`, `id-token: write`, `security-events: write`).
- **Acciones fijadas por SHA de commit completo** (con el numero de version en un comentario) y mantenidas por Dependabot. Se verifica la ultima version estable al escribirlas.
- Prohibido `pull_request_target` y usar secretos en workflows disparados desde forks. Entradas de usuario nunca interpoladas directamente en `run:` (usar variables de entorno).
- `concurrency` con cancelacion en PR, `timeout-minutes` en todos los jobs, cache de Maven via `setup-java`, `./mvnw -B -ntp`.
- **El CI debe poder fallar:** cada job tiene una rotura deliberada documentada que lo pone en rojo (test que falla, Spotless, YAML de OpenAPI invalido, imagen con root).
- `actionlint` valida los workflows. Los scripts bash del CI pasan `shellcheck`.
- `mvnw` debe tener el bit de ejecucion en el indice de Git (`git update-index --chmod=+x`): el repo se desarrolla en Windows y se ejecuta en Linux.
- Los tests que corrian en Windows deben pasar en Linux sin retries que enmascaren fallos. Un test inestable se arregla, no se reintenta.
- La pasada de mutaciones (horas) **no** corre en CI; sigue siendo manual y documentada.

## Cadena de suministro

- Dependabot para `maven`, `github-actions` y `docker`, agrupando actualizaciones menores y de parche.
- Escaneo de dependencias en PR (dependency review) y de imagenes (Trivy) con politica: **falla con CRITICAL o HIGH que tengan correccion**. Las excepciones se registran
  en un fichero versionado con motivo y fecha de caducidad; sin excepciones permanentes.
- CodeQL para Java. SBOM (CycloneDX) y atestaciones de procedencia en las imagenes publicadas.
- Escaneo de secretos con proteccion de push activada en el repositorio (ajustes manuales documentados).
- Antes de configurar escaneos que dependan de la visibilidad del repositorio (CodeQL, dependency review, secret scanning), **comprobar si es publico o privado** y adaptar; documentar lo que no este disponible.

## Rama protegida y proceso

- `main` protegida (ruleset): PR obligatorio, comprobaciones requeridas (`verify`, `contracts`, `images`, `lint-workflows`), sin force-push, historial por **merge commit**.
- Todo cambio de `.github/`, `infra/` y `Dockerfile` se muestra como diff y **se espera mi respuesta antes de commitear**, igual que los contratos.
- Los workflows de despliegue usan **entornos de GitHub** con reglas de proteccion; el despliegue a `dev` requiere aprobacion manual mientras el proyecto este en practica.

## Azure e infraestructura como codigo (a partir del hito E1)

- **Bicep**, un modulo por recurso o grupo coherente, parametros en `.bicepparam`, sin valores sensibles en parametros (`@secure()` solo para lo imprescindible y nunca versionado).
- `az bicep build` y lint en CI; **`what-if` en cada PR** que toque `infra/`; el despliegue real solo desde `main` y por entorno protegido.
- **OIDC:** una identidad por entorno con credencial federada acotada al **entorno de GitHub** (no comodines de rama), audiencia `api://AzureADTokenExchange`, y el rol minimo
  necesario sobre el grupo de recursos (nunca `Owner` ni a nivel de suscripcion).
- Antes de crear la credencial federada se **lee el formato real del claim `sub`** del repositorio: los repositorios creados despues del 15 de julio de 2026 usan un `sub`
  inmutable que incluye los identificadores de propietario y repositorio, distinto del formato clasico `repo:<owner>/<repo>:environment:<env>`.
- **Control de costes obligatorio desde el primer recurso:** etiquetas (`project`, `env`), alerta de presupuesto, SKUs minimos, y un script de desmontaje (`infra/scripts/teardown.sh`)
  probado. Se verifica el precio de cada SKU en la calculadora de Azure antes de desplegarlo.
- `notification-service` es de **instancia unica** (ADR 0011): replicas minimas y maximas = 1.
- Las decisiones de este bloque se registran en ADR (siguientes numeros libres tras el 0011).
