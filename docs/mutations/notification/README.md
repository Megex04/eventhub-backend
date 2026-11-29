# Mutaciones de notification-service

Cada `.patch` introduce un bug a proposito. `run.sh` aplica uno a uno, ejecuta la suite del servicio,
cuenta los tests que fallan y revierte el parche. Sale con codigo 1 si alguna mutacion no rompe nada.
Exige arbol limpio. Mismo mecanismo que `docs/mutations/run.sh` (booking-service).

```bash
docs/mutations/notification/run.sh        # todas
docs/mutations/notification/run.sh 01     # una
```

| Mutacion | Que rompe | Tests que fallan | Clases que la detectan |
|---|---|---|---|
| 01-mark-read-overwrites-read-at | `markRead` ya no conserva el `readAt` original: cada llamada lo pisa | 3 | NotificationTest |
| 02-mark-read-by-skips-ownership-check | `markReadBy` no comprueba el propietario: una notificacion ajena se marca leida | 3 | NotificationTest |
| 03-stream-without-cursor-dedupe | el vivo ya no descarta lo que tiene cursor menor o igual al ultimo enviado: lo que esta en la relectura y en el buffer sale dos veces | 9 | StreamNotificationsServiceTest |
| 04-stream-truncates-the-replay-to-one-page | la reanudacion lee una sola pagina y no sigue hasta agotar las pendientes | 12 | StreamNotificationsServiceTest |
| 05-stream-does-not-release-the-slot-when-it-ends | el slot no se libera cuando el stream termina, falla o se cancela | 9 | StreamLeakTest, StreamNotificationsServiceTest |
| 06-close-does-not-release-the-slot | `close()` de un stream que nunca se suscribio no libera el slot | 3 | StreamLeakTest, StreamNotificationsServiceTest |
| 07-record-fails-when-publishing-fails | un fallo al publicar en vivo hace fallar `RecordNotification` (no se hace ack) | 3 | RecordNotificationServiceTest |
| 08-stream-subscribes-to-live-after-the-first-read | se suscribe a lo vivo despues de la primera lectura: lo que llega durante la relectura se pierde | 2 | StreamNotificationsServiceTest |

Resultado medido el 2026-11-28 sobre el hito N3 (dominio y aplicacion). Las mutaciones de persistencia
(idempotencia con `ON CONFLICT`) y del consumidor (publicar antes del commit) llegan con N4 y N6, cuando
exista algo contra lo que ejecutarlas.
