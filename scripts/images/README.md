# check-image.sh

`scripts/images/check-image.sh <imagen> [Dockerfile]` aplica la politica de imagenes de CLAUDE.md. Reglas:
no root (uid numerico), base sin `latest` y fijada por digest, cuatro etiquetas OCI, presupuesto de tamano
(`MAX_SIZE_MB`, 480 por defecto: las imagenes miden 375-404 MB, la base JRE ya pesa ~305 MB), sin ficheros de test/config local/claves
en las capas, y arranque con respuesta `UP` de `/actuator/health` (Postgres y RabbitMQ desechables en una red propia).

El arranque usa el perfil `dev` (`CHECK_PROFILE`): booking se niega a arrancar sin pasarela real salvo en `local`/`dev`/`test`, que es la guarda
pedida por CLAUDE.md, no un fallo de la imagen.

## Mutaciones comprobadas (cada una debe poner el script en rojo)

| Mutacion | Regla que la detecta |
|---|---|
| Imagen derivada con `USER root` | `image runs as root` |
| Dockerfile con base `eclipse-temurin:latest` | `base image missing or uses latest` |
| Dockerfile con base `21-jre` sin digest | `base image is not pinned by digest` |
| Imagen sin etiquetas `source`/`revision`/... | `missing OCI label ...` |
| Fichero con `BEGIN RSA PRIVATE KEY` en `/application` | `suspicious files in the image` |
| `MAX_SIZE_MB=100` | `size ... exceeds the 100 MB budget` |
