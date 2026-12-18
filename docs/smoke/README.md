# Humo de extremo a extremo

Una compra completa, de punta a punta, con los tres servicios arrancados localmente y la
infraestructura en Docker Compose. Sirve para ver que las piezas funcionan juntas, no sustituye a los
tests de cada servicio.

## Que recorre

0. Docker Compose: RabbitMQ, PostgreSQL y Keycloak.
1. Arranque de catalog (8081), booking (8082) y notification (8084) desde sus jars.
2. Tokens de Keycloak (`organizer`, `customer1`, `customer2`).
3. El comprador abre el stream SSE (`curl -N`) antes de que pase nada.
4. El organizador crea y publica un evento en catalog.
5. Espera, con plazo y sin sleep fijo, a que booking tenga la proyeccion del evento.
6. El comprador reserva con `Idempotency-Key` (repetirla devuelve la misma reserva) y paga; 6b: dos
   reservas concurrentes de otro comprador llevan cada una la hora a la que corrio su peticion (pueden coincidir al microsegundo: dos peticiones que salen a la vez leen el mismo tick del reloj).
7. La notificacion `BOOKING_CONFIRMED` llega por el stream; se mide la latencia.
8. REST: `unread-count`, listado y `read-all`; otro usuario no ve la notificacion.
9. Apagado: SIGTERM real a notification-service con un stream abierto. El proceso debe salir en
   menos de 10 s y el stream debe terminar limpio (`curl` sale con 0).

El script se detiene en el primer paso que falla y dice cual; no reintenta ni lo esquiva.

## Prerequisitos

- Docker (Compose v2), Java 21, `bash`, `curl` y `python` (para leer JSON; no hace falta `jq`).
- Los jars construidos: `./mvnw -DskipTests package`.
- Puertos libres: 8080 (Keycloak), 8081, 8082, 8084, 5432 y 5672. Si algo ya sirve en 8081, 8082 u
  8084 el script se niega a empezar.
- **Paso 9 (SIGTERM):** necesita WSL con Ubuntu y un JRE 21 en `~/eventhub-jre`. Windows no tiene
  SIGTERM, asi que ese paso rearranca notification-service con una JVM de Linux y la para con
  `kill -TERM` (`wsl-service.sh`). **Si no hay WSL o falta el JRE, el paso 9 se salta** y el script
  termina diciendo "steps 1-8; step 9 skipped". En Linux o macOS no hace falta WSL (pendiente de
  adaptar el script: hoy el paso 9 solo sabe usar WSL).
- Instalar el JRE en WSL (una vez, en el directorio de usuario, sin tocar el sistema):

```bash
wsl -d Ubuntu -e bash -c 'mkdir -p "$HOME/eventhub-jre" && curl -fsSL "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jre/hotspot/normal/eclipse" | tar xz -C "$HOME/eventhub-jre" --strip-components=1'
```

## Sobre Kubernetes local (`SMOKE_TARGET=k8s`)

Las mismas imagenes en el cluster kind de `k8s/` (ver `k8s/README.md`), entrando por el ingress: `scripts/build-images.sh && scripts/k8s/up.sh local && SMOKE_TARGET=k8s docs/smoke/smoke.sh`.
El token se pide a `keycloak.localtest.me:8080` y las llamadas van a `api.localtest.me:8080`. El paso 9 borra el pod de notification con un stream abierto: debe desaparecer en menos de 30 s
(5 s de `preStop` + 20 s de la fase de apagado + margen) y el stream debe terminar limpio a traves del ingress. Compose y kind no corren a la vez.

## Uso

```bash
docs/smoke/smoke.sh                 # al terminar para los servicios que arranco
SMOKE_KEEP_UP=1 docs/smoke/smoke.sh # los deja arrancados
```

## Que hay que saber

- **Una ejecucion a la vez.** Dos comparten servicios y comprador y se ven los datos una a la otra
  (un candado en `docs/smoke/.lock` lo impide; borrarlo si la ejecucion anterior murio).
- **La base de datos persiste.** El comprador acumula notificaciones de ejecuciones anteriores, asi
  que las comprobaciones son relativas (`unread-count` sube en 1 respecto al valor previo).
- **Sin tokens en ficheros.** Todo lo que el script imprime pasa por un filtro que reemplaza `Bearer ...`
  y cualquier JWT por `***`; los tokens nunca se escriben a los logs del script. Los logs de los
  servicios (`docs/smoke/run/`, ignorado por git) no llevan tokens.
- `transcripts/` guarda una transcripcion de referencia de una ejecucion buena.
- Windows: los servicios se arrancan con `start-service.ps1` (consola oculta propia) y se paran con
  `taskkill`. El apagado ordenado se prueba solo en el paso 9.

## Contra contenedores (`SMOKE_TARGET=compose`)

Corre el mismo flujo contra las imagenes, con `docker-compose.full.yml` (proyecto `eventhub-full`, independiente del compose de desarrollo).

```bash
scripts/build-images.sh                       # jars + imagenes eventhub-<servicio>:local
SMOKE_TARGET=compose docs/smoke/smoke.sh      # levanta el compose (--wait), recorre los pasos 2-8 y 9, y lo baja
docs/smoke/iss-check.sh                       # con el compose arriba (SMOKE_KEEP_UP=1): validacion del emisor
```

- Paso 9: `docker stop -t 30` del contenedor de notification con un stream SSE abierto; debe tardar menos de 10 s y el `curl -N` terminar con 0.
  El camino WSL sigue siendo el del modo `jars`.
- **Emisor del token:** los servicios validan `iss` contra `OIDC_ISSUER_URI` (externo, `http://localhost:8080/realms/eventhub`) y descargan las claves de
  `...JWT_JWK_SET_URI` (interno, `http://keycloak:8080/...`). `iss-check.sh` demuestra las dos mitades: un token pedido desde el host da 200 y uno pedido
  dentro de la red (`iss` con `keycloak:8080`, firma valida) da 401.
- Solo se publican 8080 (Keycloak), 8081, 8082 y 8084. Los puertos de gestion (8083, 8085), Postgres y RabbitMQ quedan dentro de la red.
- Booking arranca con el perfil `dev`: sin pasarela real solo arranca en `local`, `dev` o `test`. Este compose es solo de desarrollo.

### Memoria

Medida con `docker stats --no-stream` tras el flujo de compra completo, en **dos pasadas** (la segunda con los limites ya aplicados). No es un maximo garantizado: el heap de una JVM crece hasta su techo. Limite = mayor medida x 1,5 redondeado.

| Contenedor | Medido | `mem_limit` |
|---|---|---|
| catalog | 359-402 MiB | 640m |
| booking | 373-401 MiB | 640m |
| notification | 322-352 MiB | 576m |
| keycloak (`start-dev`) | 680-742 MiB | 1g |
| postgres | 100-133 MiB | 256m |
| rabbitmq | 121-166 MiB | 512m (el limite de memoria de RabbitMQ se calcula sobre el del contenedor) |

Keycloak lleva 1g porque, ejecutando `start-dev` con el realm importado, mide 680-742 MiB: con 768m se quedaba al 88 % y un pico lo mataria por OOM. Es la medicion, no una cifra generica.

Con `MaxRAMPercentage=75` el heap maximo es el 75 % del limite, asi que bajar el limite baja el techo del heap. Se pueden sustituir con `MEM_<SERVICIO>`.
