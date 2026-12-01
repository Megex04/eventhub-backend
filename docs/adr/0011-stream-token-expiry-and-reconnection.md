# 0011. Stream SSE: caducidad del token, reconexion y limite de una instancia

- Estado: aceptada para la caducidad, la reconexion (N5c1) y el cierre del stream (N5c2); el camino de escalado esta **pendiente** (ver abajo)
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

## Camino de escalado: pendiente

El difusor en vivo es en memoria (`Sinks.Many`) y los slots por usuario tambien: **una sola instancia**, como
fija CLAUDE.md. El ADR 0009 remite a este ADR para el camino de escalado a varias instancias; **no esta decidido
ni implementado** y no se inventa aqui. Cuando se aborde habra que resolver, como minimo, el reparto de las
notificaciones a los streams de otras instancias, el limite de 5 streams por usuario entre instancias y que la
garantia de orden del cursor (un solo escritor) siga valiendo. Queda anotado para la pasada final de N5 / N7.
