# 0009. Cursor de notificaciones, escritor unico y reanudacion sin huecos

- Estado: aceptada y verificada (migracion `V1__create_notification.sql`, adaptador R2DBC, reanudacion y escritor unico; confirmada de extremo a extremo por el humo de `docs/smoke`)
- Fecha: 2026-11-27
- Alcance: `notification-service`

## Contexto y problema

El stream SSE debe poder **reanudarse** con `Last-Event-ID` sin perder ni repetir notificaciones. Para eso
cada notificacion necesita un numero que ordene las del usuario y que sirva de `id` del evento SSE. Hay que
decidir de donde sale ese numero, que garantia de orden da, y como se reanuda un stream sin huecos ni
duplicados cuando hay notificaciones nuevas llegando mientras se relee la base de datos.

## Alternativas consideradas

1. **Reloj** (`created_at`) como orden. Descartada: dos filas pueden compartir el instante y un reloj
   puede retroceder; no es un `id` utilizable como `Last-Event-ID`.
2. **Contador por usuario** (`max(cursor)+1` o una fila de contadores). Descartada: obliga a un
   read-modify-write o a un bloqueo por usuario en el camino caliente.
3. **`BIGINT GENERATED ALWAYS AS IDENTITY`** global (elegida): la base de datos asigna un entero creciente
   sin bloqueos de aplicacion. Los cursores de un usuario no son contiguos, pero si crecientes.

## Decision

### El cursor

`notification.cursor BIGINT GENERATED ALWAYS AS IDENTITY`, ademas de `id UUID` (el id publico de la
notificacion, generado en la aplicacion). El cursor es el `id` del evento SSE y el valor de
`Last-Event-ID`; `cursor > N` es la unica consulta de reanudacion. En el dominio una notificacion sin
guardar (`NewNotification`) **no tiene cursor** y la guardada (`Notification`) siempre lo tiene: no existe
un `Long` nulo en el modelo.

### Por que un solo escritor (`concurrency 1`)

Un valor de la secuencia se asigna al **insertar**, pero la fila solo es visible al **confirmar** la
transaccion. Con dos escritores, la transaccion A podria recibir el cursor 10 y la B el 11, confirmar B
primero y entregar el 11 a un stream en vivo; si el cliente se reconecta con `Last-Event-ID: 11`, el 10
(confirmado despues) **se pierde para siempre**. Con un solo escritor las transacciones se confirman en el
orden en que se numeran, y el cursor coincide con el orden de confirmacion: reanudar con `cursor > N` no
pierde nada.

Por eso el consumidor de eventos de booking tiene `concurrency 1` y `prefetch 1`, y **no se sube sin un
ADR que lo resuelva** (las salidas posibles: asignar el cursor en un unico punto serializado, o
reanudar con una ventana de seguridad que relea y deduplique por `id`). Cada insercion es una sentencia
autocommit: no hay transaccion larga que retrase la visibilidad de un cursor menor.

### Huecos de secuencia: inocuos

La secuencia **no es transaccional**: un valor consumido no se devuelve. Se consumen valores sin que
quede fila cuando:

- `INSERT ... ON CONFLICT DO NOTHING` encuentra un duplicado (el valor ya se habia tomado para la fila
  que no se inserto);
- una transaccion hace rollback tras insertar;
- el servidor se reinicia (la secuencia puede saltar su cache).

Los huecos son **inocuos** porque nadie asume cursores contiguos: la reanudacion usa `cursor > N` (no
`cursor = N + 1`), el cliente solo guarda el ultimo `id` recibido, y el orden por cursor se mantiene.
Los tests no deben afirmar que los cursores son consecutivos, solo crecientes.

**Medido** contra PostgreSQL real (`RecordingOverR2dbcIT`): con un solo escritor, cada insercion que choca con
`ON CONFLICT DO NOTHING` consume **exactamente un** valor de la secuencia. Tres notificaciones separadas por
dos reentregas dejan un hueco de dos entre la segunda y la tercera; los cursores siguen siendo estrictamente
crecientes y sin repetidos.

### Reanudacion sin huecos ni duplicados

Al abrir el stream, en este orden:

1. **Suscribirse a lo vivo** y empezar a guardar en un buffer acotado (antes de leer nada).
2. **Releer de la base de datos** las notificaciones con `cursor > Last-Event-ID`, en paginas de 500
   (configurable) y en orden, hasta que una pagina venga corta. No se trunca: se lee hasta agotar.
3. **Vaciar el buffer vivo** descartando todo elemento con `cursor <=` el ultimo cursor enviado.

Funciona porque quien publica en vivo lo hace **despues de confirmar** la fila: una notificacion queda
(a) en la relectura, (b) en el buffer vivo, o (c) en ambos, y en ese caso el filtro por cursor descarta la
segunda copia. Cualquier intercalado entre la suscripcion, las lecturas y las llegadas esta cubierto por
tests deterministas (fakes con ganchos en cada punto de una lectura y tiempo virtual).

Reglas de los bordes: sin `Last-Event-ID` solo se envia lo nuevo y no se lee la base de datos; un
`Last-Event-ID` **mayor que cualquier cursor existente** no es un error, no reenvia nada y deja el stream
solo en vivo (el umbral del filtro es el ultimo cursor *enviado*, no el `Last-Event-ID` del cliente, para
no dejar sin notificaciones a un cliente con un cursor ajeno a esta base de datos); un valor negativo es
invalido y uno no numerico es un 400 en la capa web.

### Listado paginado con OFFSET

`GET /notifications` pagina por `page`/`size` y devuelve totales (el contrato lo define asi), lo que en SQL
es `LIMIT/OFFSET`. Es una limitacion conocida de ese contrato: **si llegan notificaciones nuevas entre dos
peticiones, el listado (mas recientes primero) se desplaza y un elemento puede repetirse en la pagina
siguiente** (y, si se marcan o eliminan filas, saltarse alguno). El orden es siempre determinista, porque la
consulta ordena por `cursor DESC` (unico por fila, sin empates) y usa el indice `(user_id, cursor DESC)`; lo
que cambia entre peticiones es el conjunto, no el criterio. Los clientes que necesitan una vista sin
repeticiones usan el stream (`Last-Event-ID`), que si es exacto, o deduplican por `id`. Una paginacion por
cursor en el listado exigiria cambiar el contrato y no se hace en este esqueleto.

### Contrapresion

El buffer vivo es **acotado por stream**. Si se llena (cliente lento, o relectura larga con mucho
trafico) **se cierra el stream** con un error `StreamOverflowException` y el cliente reconecta con su
ultimo cursor: la base de datos es la fuente de verdad, asi que cerrar no pierde nada. Descartar en
silencio estaria prohibido porque rompe la garantia de arriba.

## Consecuencias

- Una sola instancia y un solo escritor: es una limitacion consciente (ADR 0011 documenta el camino de
  escalado). Subir la concurrencia del consumidor rompe esta garantia.
- El `cursor` no se debe exponer como contador (hay huecos) ni compararse entre usuarios.
- Un stream que se desborda se reconecta y repite parte del trabajo de relectura: aceptable frente a
  perder una notificacion.
- La migracion `V1__create_notification.sql` crea la columna `cursor`, la restriccion `UNIQUE (user_id, source_message_id)`
  (la idempotencia) y los indices `(user_id, cursor DESC)` y el parcial de no leidas.
