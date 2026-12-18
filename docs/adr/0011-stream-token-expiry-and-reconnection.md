# 0011. Stream SSE: caducidad del token, reconexion y limite de una instancia

- Estado: aceptada. El limite de una instancia es una **limitacion documentada**; el camino de escalado queda descrito pero **no esta implementado ni decidido en detalle** (ver abajo)
- Fecha: 2026-11-29
- Alcance: `notification-service`

## Contexto y problema

El stream `GET /api/v1/notifications/stream` vive mientras vive el token con el que se abrio: el servidor lo
cierra en el `exp` del JWT, y el cliente reautentica y reconecta con `Last-Event-ID`.

Catalog y booking no configuran ninguna tolerancia de reloj: usan el validador de JWT por defecto de Spring,
que **acepta un token hasta 60 s despues de su `exp`**. Notification usa el mismo validador, asi que la politica
del resto de la API es la misma en los tres servicios. Para un endpoint normal esa tolerancia es inocua. Para
un stream no lo es: un token que caduco hace 1 s se acepta, y como el stream se cierra en `exp` (que ya paso),
se abriria y se cerraria al instante, dejando al cliente en un bucle de reconexiones sin saber por que.

## Decision

1. **El stream, y solo el stream, responde 401 si `exp <= ahora` al abrirse.** Es el mismo `ProblemDetail` de
   seguridad que ya existe (`type = unauthorized`, `WWW-Authenticate: Bearer error="invalid_token"`), con el
   `Clock` inyectado. Un token sin `exp` tampoco abre un stream: no habria cuando cerrarlo.
2. **El resto de los endpoints conserva el validador por defecto** (tolerancia de 60 s), igual que catalog y
   booking. No se baja la tolerancia de forma global: cambiaria el comportamiento de toda la API por un caso
   que solo afecta al stream.
3. **El stream se cierra exactamente en `exp`**, sin sumarle la tolerancia.
4. Tests con `exp = ahora - 1 s` (dentro de la tolerancia) y `exp = ahora`: ambos son 401 en el stream y 200 en
   el listado.

### Recomendacion al cliente

- **Renovar el token antes de reconectar.** Reconectar con el token que acaba de caducar da 401.
- **Reconectar con backoff exponencial y jitter**, no en bucle cerrado: muchos clientes cuyos tokens caducan a
  la vez (por ejemplo tras un despliegue) no deben abrir todos a la vez.
- **Enviar siempre el ultimo `id` recibido en `Last-Event-ID`.** Los latidos (`: keepalive`) son comentarios y no
  llevan `id`, asi que nunca lo mueven. Un cierre del servidor (token caducado, desbordamiento del buffer, error)
  no pierde nada: la base de datos es la fuente de verdad (ADR 0009).

## Consecuencias

- Un cliente con el reloj adelantado o con un token a punto de caducar recibe 401 en el stream aunque la API
  normal le responda 200. Es intencionado y se explica a quien llame por el `invalid_token`.
- La logica de "caduco" esta en el adaptador web del stream, no en la configuracion de seguridad, porque solo
  aplica a este endpoint.
- Un cierre limpio por caducidad y uno por error del servidor son iguales para el cliente (el flujo termina); en
  ambos reconecta con `Last-Event-ID`. Se distinguen por la metrica `notification.stream.closed{reason}`.

## Como termina un stream y que se registra (N5c2)

- **Todo final es un final normal para el cliente.** Caducidad del token, desbordamiento del buffer o un fallo
  a mitad de camino (por ejemplo, la lectura de la segunda pagina de una reanudacion) cierran la respuesta como
  cualquier otra: sin evento de error ni pila, y con el ultimo bloque bien terminado. El cliente reconecta con su
  ultimo `Last-Event-ID` y recibe el resto exactamente una vez. El error no llega al manejador de errores por
  defecto, que lo registraria entero.
- **Cada stream informa una sola vez de por que termino**, con un motivo de un conjunto cerrado
  (`StreamCloseReason`): `client_disconnect`, `token_expired`, `overflow`, `error` y `subscribe_timeout`. Cada uno es
  la etiqueta de `notification.stream.closed{reason}`, y todas existen a cero desde el arranque.
  `notification.stream.open` es el numero de streams abiertos en esta instancia.
- **El registro lleva el motivo, el ultimo cursor enviado y la clase de la excepcion; nunca su mensaje ni su pila.**
  El mensaje de una excepcion puede contener un fragmento de un payload (un importe, un id de reserva), y los logs
  salen del servicio. La entrega en vivo que falla (`LiveDeliveryFailures`) sigue la misma regla: id, cursor, tipo y
  clase.
- **El "ultimo cursor enviado" es el que el servicio tenia listo para enviar**, no necesariamente el que el cliente
  llego a recibir (puede haber unas pocas notificaciones en transito que el corte descarta). Quien manda para
  reconectar es siempre el ultimo `id` que el cliente recibio.
- **`StreamCloseReason` vive en `application.stream`**, no en el dominio ni en un puerto: es un concepto de la
  aplicacion (como termina un stream), y la regla de arquitectura de los puertos solo admite interfaces, records y
  excepciones.

## Cliente: `EventSource` o `fetch`

`EventSource` del navegador **no permite poner la cabecera `Authorization`**, y el servicio exige `Bearer` (JWT). No se
acepta el token en la query: acabaria en logs de proxies y en el historial. Por eso el cliente debe leer el stream con
`fetch` (cuerpo como flujo) o una libreria que lo haga, y **gestionar el mismo `Last-Event-ID` a mano**.

Ventajas del `EventSource` nativo que se pierden y hay que reproducir en el cliente: la reconexion automatica y el
envio automatico de `Last-Event-ID`. Ademas, `EventSource` deja de reconectar ante un 401, que es justo lo que ocurre
con un token caducado. Con `fetch` el cliente renueva el token, reconecta con backoff y jitter y manda el ultimo `id`.
Un cliente que no sea un navegador (curl, un servicio) no tiene este problema.

## Politica de `exp` y 401

- Al abrir: `exp <= ahora` (o sin `exp`) -> 401 con `invalid_token`, aunque el validador por defecto aun lo aceptaria
  en el resto de la API (tolerancia de 60 s).
- Abierto: el stream termina exactamente en `exp` (motivo `token_expired`), sin tolerancia. No se envia un 401 a mitad
  de un stream (HTTP ya respondio 200): el cierre es el aviso, y el 401 llega al **reconectar** con el token viejo.
- Consecuencia para el cliente: cierre limpio sin error -> renovar el token -> reconectar con `Last-Event-ID`.

### Por que en Docker Desktop (WSL2) el stream puede cerrar antes del `exp`

El plazo se calcula con el reloj de pared (`exp - Clock.instant()`) pero lo cumple un temporizador de Reactor, que usa el reloj **monotonico** (`nanoTime`). Si los dos relojes no avanzan igual, el cierre
ocurre antes o despues del `exp` del reloj de pared. Se vio en el cluster kind de Windows (diciembre de 2026):

- Con un token de 120 s (`accessTokenLifespan` bajado solo en el cluster de prueba) y el stream abierto 1 s despues del `iat`, el cierre llego **4,7 s antes** del `exp` en tres ejecuciones seguidas, con motivo
  `token_expired` (metrica) y el mismo resultado medido con el reloj de Windows y con el del nodo. Con un token de 900 s, un stream cerro a los 818 s: **82 s antes**.
- Dentro del nodo, `sleep 100` (monotonico) tardo **94,8 s y 96,1 s** de reloj de pared, mientras `/proc/uptime` avanzaba 100 s: en la VM de WSL2 el reloj monotonico corre mas deprisa que el de pared
  (4-5 % en esa medicion). No es un fallo del servicio: lo mismo adelantaria cualquier temporizador (el latido de 20 s tambien).

Consecuencia: el cierre anticipado es inofensivo, porque el cliente ya renueva el token y reconecta con `Last-Event-ID` sin perder nada. No se anade margen ni correccion: es un artefacto de esa VM (no se midio en los runners de CI, donde ningun test depende de que el cierre ocurra
exactamente en `exp`). Si algun dia hiciera falta, la salida seria calcular el plazo con el mismo reloj monotonico que lo cumple, no restar un margen.

## Limitacion: un token revocado no se detecta

El JWT se valida **una sola vez, al abrir**, de forma local (firma, emisor, `exp`). Si el token o la sesion se revoca en
el emisor despues, el stream **sigue abierto hasta el `exp` del token**. La ventana maxima es la vida restante del
token; con tokens de vida corta (en Keycloak, 5 minutos por defecto) es acotada. No se hace introspeccion ni se escucha
un back-channel logout: anadirlo costaria una llamada al emisor por stream o un canal de revocacion, y queda fuera del
MVP. Si el riesgo no es aceptable para un despliegue, la salida es reducir la vida del token de acceso.

## Instancia unica y camino de escalado

**Hoy el servicio es de una sola instancia, por diseno (CLAUDE.md).** Dos piezas lo imponen:

1. **Cursor con un escritor unico (ADR 0009).** `cursor` es `BIGINT GENERATED ALWAYS AS IDENTITY` y el consumidor tiene
   `concurrency 1`; asi el orden del cursor coincide con el de commit y `Last-Event-ID` no pierde notificaciones. Con
   varios escritores un cursor menor podria confirmarse despues de uno mayor ya entregado, y una reanudacion lo saltaria.
2. **Difusor en memoria (`Sinks.Many`) y slots por usuario en memoria.** Una notificacion registrada en una instancia
   solo llega a los streams abiertos **en esa misma instancia**, y el limite de 5 streams se cuenta por instancia.

Con dos instancias, el mismo evento lo consumiria solo la que lo reciba de la cola: los streams de la otra no lo verian
en vivo hasta reconectar (la BD sigue siendo la fuente de verdad, asi que no se pierde, solo se retrasa). No hay perdida
de datos, pero si perdida de inmediatez y un limite de streams multiplicado.

**Camino (no implementado, a decidir con su propio ADR cuando haga falta):**

- *Reparto en vivo:* un canal de difusion entre instancias (por ejemplo una cola/exchange fanout con una cola por
  instancia, o `LISTEN/NOTIFY` de PostgreSQL) que cada instancia use para alimentar su `Sinks.Many` local. Debe llegar
  **despues del commit** y respetar el descarte por cursor ya existente.
- *Limite por usuario:* mover el contador a un almacen compartido (Redis o una tabla con TTL/heartbeat) o relajarlo a un
  limite por instancia documentado.
- *Orden del cursor:* mantener un unico escritor (una sola instancia consume, por eleccion de lider o una cola
  exclusiva) o cambiar la reanudacion a una marca que no dependa del orden de commit. Subir la concurrencia sin esto
  rompe la garantia de no perder notificaciones.

Hasta entonces, desplegar **una replica**; esta recogido como limitacion en el README del servicio.

## Orden de apagado

Al recibir SIGTERM el servicio para en este orden (una fase mayor para antes):

1. **Consumidor** (`ConsumerShutdown`, fase `DEFAULT_PHASE - 256`): deja de tomar mensajes y el que esta en vuelo termina
   y se publica a los streams, que aun estan abiertos.
2. **Streams** (`StreamsShutdown`, `DEFAULT_PHASE - 512`): completa las fuentes en vivo y cada stream termina limpio.
3. **Servidor web** (apagado ordenado, `DEFAULT_PHASE - 1024`, con `server.shutdown: graceful`): espera las peticiones en
   curso. Como los streams ya cerraron, no espera el plazo (`spring.lifecycle.timeout-per-shutdown-phase`, 20 s).
4. **Pool de la base de datos**: no es un ciclo de vida, se destruye al cerrar el contexto, despues de todos los anteriores.

Por que `ConsumerShutdown` y no dejarlo a su suerte: el binding de entrada para en la fase `DEFAULT_PHASE - 3000`, por debajo
del servidor web; sin ayuda pararia el ultimo, y un mensaje en vuelo terminaria con los streams ya cerrados (guardado, sin
entrega en vivo; el cliente lo recupera con `Last-Event-ID`). `ShutdownOrderIT` fija el orden leyendo las fases de los beans
reales del contexto, y el humo de N7a lo comprueba con un SIGTERM real y un stream abierto.

Una pausa y reanudacion del contexto (la cache de contextos de los tests la hace) para y vuelve a arrancar estos ciclos de
vida: `StreamsShutdown.start()` abre una fuente en vivo nueva. `ConsumerShutdown.start()` no arranca el binding: lo
arranca su propio ciclo de vida.

### Confirmado con un proceso real (humo de N7a)

El orden de las fases lo fija `ShutdownOrderIT`, pero un SIGTERM real al servicio con un stream abierto
(`docs/smoke/`, paso 9) destapo un defecto que los tests no veian: **el apagado ordenado del servidor web esperaba
los 20 s completos**. Los streams no terminaban aunque `StreamsShutdown` cerrara el difusor.

Causa: el stream es un `merge` de las notificaciones, el latido y la senal de desborde. La senal de desborde solo emite
si el buffer se llena, asi que nunca completa; como `merge` completa cuando completan todas sus fuentes, el stream
seguia abierto cuando las notificaciones ya habian terminado.

Correccion: `takeUntilOther` sobre el flujo ya compuesto (el nivel mas externo), con una senal que se emite solo al
**completar** las notificaciones (un fallo debe llegar al cliente como error, no ocultarse como un fin normal). El cierre
por apagado tiene su propio motivo, `SHUTDOWN` (etiqueta `shutdown`): no se cuenta como `client_disconnect` ni como
`error`. Cubierto por `StreamShutdownTest` (en reposo, a mitad de una reanudacion y con los temporizadores pendientes)
y por `StreamShutdownIT` (un stream real por HTTP termina en segundos).

Medido por el humo despues de la correccion: SIGTERM con un stream abierto -> el proceso sale en ~3,3 s, el apagado
ordenado del servidor web termina en milisegundos (antes 20 s) y el cliente ve el stream terminar limpio.

Limite conocido: al completar, el flujo compuesto puede descartar la ultima notificacion que aun no habia entregado
(esta en el buffer del `merge`). Es aceptable: se guardo en la base de datos y el cliente la recupera al reconectar con
`Last-Event-ID`.

