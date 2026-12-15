# ADR 0012: Imagenes de contenedor

- Estado: aceptada
- Fecha: 2026-12-15
- Alcance: catalog, booking y notification (`services/<servicio>/Dockerfile`)

## Contexto

Los tres servicios se despliegan como imagenes (compose completo, GHCR y, mas adelante, Kubernetes local). Las imagenes deben ser pequenas, reproducibles, no correr como root y dejar que
el apagado ordenado de los servicios (sobre todo el de notification, ADR 0011) funcione dentro de un contenedor.

## Decision

1. **Se construye una vez y se empaqueta despues.** El `Dockerfile` no compila ni ejecuta tests: copia el jar que ya verifico Maven (`verify` lo sube como artefacto y `scripts/build-images.sh` lo empaqueta).
2. **Jar en capas** con `-Djarmode=tools ... extract --layers`. Las capas se copian de menos a mas volatil (dependencias, cargador, dependencias snapshot, aplicacion): un cambio de codigo solo reescribe la ultima.
3. **Base de solo JRE 21, `eclipse-temurin:21-jre-ubi9-minimal`, fijada por digest** (el indice multi-arquitectura) y mantenida por Dependabot. Nunca `latest`. Se eligio midiendo con Trivy (CRITICAL o HIGH con
   correccion): las bases Ubuntu arrastraban una CVE de glibc sin correccion en la imagen y Alpine, otras de busybox y openssl; la tabla esta en `docs/security/README.md`.
4. **Usuario no root** con uid/gid fijos 10001 (previsible para volumenes y para el `securityContext` de Kubernetes), sin shell de login, sin herramientas de compilacion ni tests.
5. **`ENTRYPOINT` en forma exec**: la JVM es el proceso 1 y recibe `SIGTERM`. Probado: `docker stop` con un stream SSE abierto termina en menos de 10 s.
6. Opciones de JVM por `JAVA_TOOL_OPTIONS` (`-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError`). BlockHound nunca entra en la imagen (solo en tests).
7. Etiquetas OCI (`source`, `revision`, `version`, `created`), un `.dockerignore` estricto y ningun secreto ni credencial en ninguna capa.
8. **Cada imagen pasa `scripts/images/check-image.sh`**: no root, presupuesto de tamano (480 MB), etiquetas, base fijada por digest, sin ficheros sospechosos, y que arranca y responde su health. Las imagenes
   de PostgreSQL y RabbitMQ del arranque salen de `docker-compose.full.yml` para que el script pruebe lo mismo que el stack.

## Consecuencias

- La imagen depende de que el jar este verificado: construir una imagen sin pasar por `verify` es posible en local, pero el CI nunca lo hace.
- La base UBI minimal trae `microdnf` y no `apt`; el script de comprobacion usa el `curl` de la imagen.
- Subir de JRE o de distribucion es un cambio de digest que Dependabot propone y que el CI valida (Trivy mas `check-image.sh`).
- Con `readOnlyRootFilesystem` (Kubernetes local) hay que dar un `emptyDir` en `/tmp`.

## Alternativas descartadas

- Bases Ubuntu (Noble, Jammy) y Alpine, por los hallazgos de Trivy; Debian y Amazon Corretto, por mas hallazgos o peso (ver `docs/security/README.md`).
- Compilar dentro del `Dockerfile`: duplica el trabajo de Maven y construye algo distinto de lo que verifico el CI.
