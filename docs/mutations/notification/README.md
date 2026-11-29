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

Resultado medido el 2026-11-27 sobre el hito N2 (dominio). Las mutaciones de idempotencia y de orden de
publicacion del consumidor llegan con el hito N6, cuando exista algo contra lo que ejecutarlas.
