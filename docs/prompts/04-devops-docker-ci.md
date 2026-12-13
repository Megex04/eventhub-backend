# Prompt 04: Fase 2.1 y 2.2 (imagenes, compose completo, CI y cadena de suministro)

> Prerrequisitos: Fase 1 cerrada (`notification-service-v1.0.0` en `main`, humo de extremo a extremo en verde).
> Uso: crea la rama `feat/devops-images-ci` desde `main`, y comprueba que `CLAUDE.md` ya incluye el anexo de la Fase 2 (regla de COSTO 0 incluida).
> Ejecuta `claude`, activa el **modo plan** (Shift+Tab) y pega el bloque. Revisa el plan antes de aprobarlo.
> Este prompt cumple la regla de **COSTO 0**: solo lo que es gratis (Docker, GitHub Actions sobre repositorio publico, GHCR). Kubernetes local viene en los hitos K1..K4 (ver `docs/phase2-local-k8s-design.md`).

---

```text
Lee primero CLAUDE.md completo (incluido el anexo de la Fase 2), docs/phase2-local-k8s-design.md, docs/smoke/ y los ADR existentes. Son la fuente de verdad: si algo de lo que te pido
los contradice, avisame antes de implementar.

OBJETIVO
Dejar catalog, booking y notification empaquetados como imagenes de contenedor reproducibles y seguras, ejecutables juntas con Docker Compose, con un pipeline de CI en GitHub Actions
que verifique todo (build, tests, contratos, imagenes, humo de extremo a extremo) y proteja `main`. Sin tocar el comportamiento de los servicios.

PRIMERO: entra en modo plan. Presenta un plan por hitos (D1..D6, ajustando lo que consideres necesario), las acciones/herramientas nuevas con su version verificada y las preguntas
abiertas. No escribas codigo hasta que yo apruebe. Verifica en la documentacion oficial (no de memoria) las versiones actuales de cada accion de GitHub y de cada imagen base.

HITOS (un commit Conventional por bloque logico; ./mvnw clean verify en verde en TODO el repositorio al terminar cada hito; los cambios de .github/, Dockerfile e infra se me
muestran como diff y esperas mi respuesta antes de commitear)

D1. Imagenes de los tres servicios
- services/<servicio>/Dockerfile multi-etapa a partir del jar YA construido (ARG JAR_FILE), con el jar en capas: ejecuta `java -Djarmode=tools -jar <jar> list-layers` para
  saber las capas reales y usa `extract --layers --destination`. Referencia (adaptala; no la copies a ciegas):
    ARG JAVA_IMAGE=eclipse-temurin:21-jre        # fijar por digest
    FROM ${JAVA_IMAGE} AS extract
    WORKDIR /build
    ARG JAR_FILE
    COPY ${JAR_FILE} application.jar
    RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted
    FROM ${JAVA_IMAGE}
    (crear grupo y usuario de sistema con uid/gid fijos 10001; WORKDIR /application)
    COPY --from=extract --chown=... /build/extracted/<capa>/ ./      (una instruccion por capa, de la menos a la mas cambiante)
    USER 10001:10001
    ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
    ENTRYPOINT ["java", "-jar", "application.jar"]
- Decide con evidencia: imagen base (comprueba que existe la herramienta que uses para el healthcheck del compose; si no, propon alternativa), etiquetas OCI, EXPOSE por servicio
  (8081, 8082, 8084; gestion 8085 en notification y los de catalog y booking segun sus configs), y que el jar no sea "totalmente ejecutable" (incompatible con jarmode tools).
- .dockerignore estricto. scripts/build-images.sh (./mvnw -DskipTests package + docker build de los tres) para uso local en Git Bash, y scripts/images/check-image.sh <imagen> que falle
  si: corre como root, la base usa `latest` o no esta fijada por digest, falta alguna etiqueta OCI, el tamano supera un presupuesto que fijaras con evidencia, hay ficheros de test/config
  local o algo que parezca un secreto en las capas, o el contenedor no arranca y responde su health.
- Prueba del apagado ordenado dentro del contenedor: con un stream SSE abierto, `docker stop` termina en menos de 10 s (la JVM debe ser el proceso 1).
- Tests/pruebas: el propio check-image.sh con una "mutacion" documentada por regla (por ejemplo una imagen de prueba con USER root debe fallar).

D2. Compose completo y humo en contenedores
- Un compose (fichero adicional o perfil `apps`) que levante RabbitMQ, los Postgres, Keycloak y los tres servicios desde las imagenes, con healthchecks y `depends_on` por salud,
  configuracion solo por variables de entorno y sin publicar puertos innecesarios.
- Cuidado con la trampa del emisor de Keycloak: el `iss` del token debe coincidir con el issuer-uri que validan los servicios dentro de la red de compose. Resuelvelo de forma
  documentada (nombre de host de Keycloak, o el humo obtiene el token dentro de la red) y deja una prueba que lo demuestre.
- Adapta docs/smoke/ para que corra contra este compose en Linux y en Windows (Git Bash): el paso de apagado real pasa a ser `docker stop -t 30` midiendo el tiempo (< 10 s),
  manteniendo el camino WSL si sigue siendo util. El humo sigue sin imprimir tokens.
- Una transcripcion de referencia del humo contra contenedores.

D3. Workflow de CI (.github/workflows/ci.yml)
- Disparadores: pull_request y push a main. Permisos minimos, concurrency, timeout-minutes, acciones fijadas por SHA.
- Jobs:
  * verify: JDK 21 (Temurin), cache de Maven, `./mvnw -B -ntp clean verify` (incluye Spotless, JaCoCo, ArchUnit y Testcontainers sobre el Docker del runner). Sube informes de tests
    y de cobertura como artefactos si falla. Comprueba antes el bit de ejecucion de mvnw en el indice de Git.
  * contracts: valida con openapi-spec-validator los tres YAML, valida que contracts/gen_events.py no produce diferencias (git diff --exit-code) y que los esquemas de eventos son validos.
  * lint-workflows: actionlint sobre .github/workflows y shellcheck sobre scripts/ y docs/smoke/.
  * images (needs: verify): construye las tres imagenes a partir de los jars de verify (artefacto), ejecuta check-image.sh y el escaneo (D4). No publica en PR.
  * e2e: el humo del compose en push a main, workflow_dispatch y una ejecucion nocturna; no en cada PR.
- Todo debe pasar en Linux sin retries que enmascaren fallos. Si algun test falla solo en Linux, investiga y arreglalo (CRLF, mayusculas en rutas, permisos); no lo desactives.
- Mutaciones de CI documentadas y probadas en una rama desechable (docs/ci/mutations.md): un test roto, una violacion de Spotless, un YAML de OpenAPI invalido, un Dockerfile con
  USER root y un workflow con un error de actionlint deben poner en rojo el job correspondiente.

D4. Seguridad de la cadena de suministro
- .github/dependabot.yml (maven, github-actions, docker; actualizaciones agrupadas).
- Escaneo de imagenes con Trivy en el job images: falla con CRITICAL o HIGH con correccion disponible; excepciones solo en un fichero versionado con motivo y caducidad.
- Antes de configurar CodeQL (Java), dependency review y secret scanning, comprueba con `gh repo view --json visibility` si el repositorio es publico o privado, y adapta o
  documenta lo no disponible. CodeQL en un workflow aparte. SBOM CycloneDX y atestacion de procedencia en las imagenes publicadas (D5).
- docs/security/README.md con lo que queda cubierto, lo que no y los ajustes manuales del repositorio (proteccion de push de secretos, etc.).

D5. Publicacion de imagenes en GHCR (gratis)
- Job publish dentro del mismo workflow, solo en push a main y en etiquetas `<servicio>-vX.Y.Z`, con `needs: [verify, contracts, images]` y permisos elevados SOLO en ese job
  (packages: write; attestations/id-token solo si hace falta para la atestacion). Usa GITHUB_TOKEN, ningun secreto nuevo.
- Etiquetado: sha-<corto> y main en cada push a main (los tres servicios); en una etiqueta `<servicio>-vX.Y.Z`, solo ese servicio con la version. Propon la politica de retencion.
- Comprueba y documenta la visibilidad del paquete en GHCR y como se hace `docker pull` (publico o con token), para el humo y para Azure mas adelante.

D6. Proteccion del repositorio y documentacion
- Entrega una checklist para que YO configure en GitHub (ruleset de main: PR obligatorio, comprobaciones requeridas verify/contracts/images/lint-workflows, sin force-push, merge commit;
  proteccion de push de secretos; permisos de Actions por defecto de solo lectura). Si `gh api` lo permite sin privilegios especiales, preparalo como script que YO ejecuto; no lo ejecutes tu.
- Insignia de estado del CI en el README raiz y seccion "Como corre el CI" y "Como construir y ejecutar las imagenes".
- ADR 0012 (imagenes: jar en capas, base fijada por digest, no root, apagado) y ADR 0013 (CI/CD y cadena de suministro: permisos minimos, SHA, GHCR).
- Una pasada final: abre un PR de prueba desde la rama para comprobar que todos los jobs corren y que, rompiendo algo adrede, el merge queda bloqueado por la comprobacion requerida.

REGLAS TRANSVERSALES
- No toques el comportamiento de los servicios. Si el CI en Linux destapa un fallo real, paras y me lo cuentas antes de corregirlo.
- Un unico commit por bloque logico, mensajes Conventional (ci:, build:, docs:, chore:), y push por hito. Cualquier cosa de .github/, Dockerfile o scripts/ se me muestra como diff y
  esperas mi respuesta antes de commitear.
- Nada de secretos en el repositorio ni en los logs; el humo y los scripts nunca imprimen tokens.
- Costo 0: no crees cuentas ni recursos de nube y no uses nada de pago. Si algo pudiera costar, paras y me preguntas.
- Si un paso supera la memoria de mi maquina (Docker Desktop con WSL), paras y avisas; no lo relances en bucle. Ejecuta por modulos y sin -T en local.
```

---

## Despues de cada hito (para ti)

- D1: construye en Git Bash con `scripts/build-images.sh` y prueba `docker run` de un servicio; confirma que `docker stop` con un stream abierto termina en menos de 10 s.
- D2: `docker compose` completo arriba y humo en verde; pasame la transcripcion.
- D3/D4/D5: el primer PR mostrara el CI en vivo; si algo falla solo en Linux, trae el log.
- D6: configura el ruleset de `main` con la checklist y haz la prueba de merge bloqueado.
