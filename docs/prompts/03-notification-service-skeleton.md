# Prompt 03: esqueleto de `notification-service`

> Prerrequisitos: `booking-service` mergeado en `main` y etiquetado (`booking-service-v1.0.0`).
> Uso: crea la rama `feat/notification-service-skeleton` desde `main`, copia al repo `contracts/openapi/notification-api.yaml` y agrega a `CLAUDE.md` el contenido de
> `docs/claude-md-additions-notification.md`. Ejecuta `claude`, activa el **modo plan** (Shift+Tab) y pega el bloque. Revisa el plan antes de aprobarlo.

---

```text
Lee primero CLAUDE.md completo (incluido el anexo de notification-service), contracts/openapi/notification-api.yaml, los esquemas booking-*.v1 de contracts/events/
y los ADR existentes. Son la fuente de verdad: si algo de lo que te pido los contradice, avisame antes de implementar.

OBJETIVO
Crear notification-service (Spring WebFlux + R2DBC + PostgreSQL) con arquitectura hexagonal reactiva, contract-first para la API REST, un endpoint SSE reanudable,
consumo idempotente de eventos de booking y el mismo nivel de rigor que catalog y booking.

PRIMERO: entra en modo plan. Presenta un plan por hitos (N1..N7, ajustando lo que consideres necesario), las dependencias nuevas con su justificacion y las preguntas abiertas.
No escribas codigo hasta que yo apruebe.

HITOS (un commit Conventional por bloque logico; ./mvnw clean verify en verde en TODO el repositorio al terminar cada hito)

N1. Build, entorno y extraccion de soporte de test
- Modulo services/notification-service (puerto 8084; gestion 8085 fuera de local/test) y base de datos `notification` en el docker-compose (init script como el de booking).
  Dependencias: WebFlux, R2DBC PostgreSQL, Flyway (+ driver JDBC solo para migrar), Security Resource Server, Validation, Spring Cloud Stream Rabbit, Actuator/Micrometer,
  y en test: reactor-test, BlockHound, Testcontainers, ArchUnit. Mismas decisiones de versiones, formato y perfiles que los otros servicios. Gate de JaCoCo del dominio (solo con sus tests unitarios).
- Extrae a libs/test-support (scope test) lo duplicado entre catalog y booking: contenedores compartidos de PostgreSQL y RabbitMQ, TestTokens y las reglas de ArchUnit comunes.
  Catalog y booking deben seguir en verde SIN cambios de comportamiento. Actualiza el ADR 0007.

N2. Dominio (TDD, sin Reactor ni Spring)
- Notification (id, cursor, userId, type, payload, createdAt, readAt), NotificationType y sealed interface NotificationPayload con un record por tipo (espejo de los 4 eventos).
- Comportamiento: markRead idempotente que conserva el readAt original; creacion desde los datos de cada evento (mapeo evento -> notificacion como funciones puras).
- Excepciones de dominio como en los otros servicios. Tests exhaustivos, incluidos los bordes y la idempotencia.

N3. Aplicacion (reactiva)
- Puertos de entrada y salida reactivos (repositorio, difusor en vivo NotificationBroadcaster, Clock, CorrelationIdProvider, contador de streams) y casos de uso:
  RecordNotification (idempotente; informa si inserto), ListNotifications, GetUnreadCount, MarkNotificationRead, MarkAllRead y StreamNotifications (reanudacion + tiempo real).
- StreamNotifications: suscribirse primero a lo vivo con buffer acotado, reenviar desde la BD cursor > lastEventId en paginas de 500 hasta agotar las pendientes (en orden) y descartar del vivo lo ya reenviado;
  heartbeat; cierre por expiracion del token; cierre por desbordamiento del buffer; limite de streams por usuario con liberacion garantizada en cualquier cierre.
- Fakes en memoria y suites abstractas de contrato por repositorio (se ejecutaran tambien contra R2DBC). Tests con StepVerifier y tiempo virtual, sin sleep.

N4. Persistencia R2DBC
- Flyway V1: tabla notification con cursor BIGINT GENERATED ALWAYS AS IDENTITY, id UUID unico, user_id, type, payload jsonb, source_message_id, created_at (timestamptz), read_at;
  UNIQUE (user_id, source_message_id); indices (user_id, cursor DESC) y parcial de no leidas. Validacion de esquema contra las entidades.
- Insercion idempotente con ON CONFLICT DO NOTHING ... RETURNING; paginacion y filtros por usuario en SQL; contador de no leidas; markRead y markAllRead atomicos y concurrentes seguros;
  consulta de reanudacion con limite.
- Tests con Testcontainers y BlockHound: duplicados, paginacion con dos usuarios, concurrencia de markRead, orden de cursor con un solo escritor, y la suite de contrato contra R2DBC.

N5. Web y seguridad
- Interfaces reactivas generadas desde notification-api.yaml (interfaceOnly) para los endpoints REST; el endpoint SSE se implementa a mano. Si la generacion reactiva da problemas con algun
  tipo, propon la alternativa en el plan.
- ProblemDetail para todos los errores (incluidos 401/403 de WebFlux y errores del framework), con type propio (too-many-streams, etc.).
- Resource Server JWT reactivo: userId desde sub (no UUID -> 401); notificacion ajena -> 404; ruta del stream autenticada.
- SSE: cabeceras Cache-Control no-cache y X-Accel-Buffering no; formato id/event/data; Last-Event-ID invalido -> 400; heartbeat configurable; 429 al exceder el limite de streams.
- Filtro de X-Correlation-Id con Reactor Context y volcado al MDC. Gestion en 8085 con /actuator/prometheus protegido.
- Tests con WebTestClient: cada endpoint REST y error del contrato, conformidad con el OpenAPI (adapta el validador a WebTestClient o valida la respuesta capturada con el validador core),
  y para el SSE cabeceras, formato, heartbeat, reanudacion, expiracion del token, limite de streams y aislamiento entre dos usuarios conectados a la vez.

N6. Mensajeria (consumidor)
- Cola notification-booking-events con las 4 routing keys, DLQ, concurrency 1 y prefetch 1, declaradas al arrancar. Reintentos **en proceso** con backoff (mismos criterios que booking: total modesto y configurable); al agotarse -> DLQ, sin bloquear los siguientes. JSON roto, envelope invalido o campo obligatorio
  ausente de un tipo conocido -> reintentos y DLQ. Version mayor desconocida del envelope -> DLQ en el primer intento (reintentar no la arregla).
  Tipo desconocido o `BookingCreated` (no notifica) -> **ack** + log debug + metrica, nunca DLQ. **Lector tolerante:** ignora campos desconocidos, falla si falta uno obligatorio.
- Adaptador consumidor imperativo que suscribe al caso de uso con block(timeout) (unica clase con block(), verificado por ArchUnit). Publica al difusor DESPUES del commit y solo si se inserto.
- Tests: contrato de los 4 payloads consumidos con casos negativos; duplicado (un solo registro y una sola emision SSE); mensaje invalido a DLQ (tras reintentos) sin bloquear al siguiente; tipo desconocido y BookingCreated con ack y metrica; de extremo a extremo
  (mensaje en RabbitMQ -> cliente SSE conectado lo recibe); reconexion con Last-Event-ID recibe lo perdido exactamente una vez; broker pausado y reanudado; metricas.
- Mutaciones: quitar ON CONFLICT/idempotencia, publicar al difusor antes del commit y quitar el descarte de duplicados entre reenvio y vivo; cada una debe romper algun test.

N7. Calidad y documentacion
- ArchUnit: reglas comunes (libs/test-support) mas: domain sin Reactor; ningun block() fuera del adaptador consumidor; sin Thread.sleep; sin JDBC fuera de Flyway; convencion de nombres de tests.
- README del servicio: entorno, flujo curl (token de customer1, curl -N al stream, listar, marcar leida), runbooks (DLQ: inspeccion y reenvio; stream que no llega por proxies que hacen buffering;
  streams agotados) y limitaciones (una instancia, sin retencion, sin fan-out de catalog).
- ADR 0009 (cursor identity y escritor unico), ADR 0010 (consumidor imperativo con block acotado), ADR 0011 (instancia unica y camino de escalado); amplia docs/audit-claude-md.md.
- Extiende scripts/e2e-smoke.sh: pagar una reserva -> el stream de customer1 recibe BOOKING_CONFIRMED; con el stream desconectado cancelar la reserva; reconectar con Last-Event-ID
  y recibir las pendientes exactamente una vez; customer2 no recibe nada de customer1.
- Prueba desde clon limpio (docker compose down -v, repositorio Maven aislado, clean verify, script e2e) y tres clean verify consecutivos en verde en toda la raiz.

RESTRICCIONES
- No modifiques catalog ni booking salvo para adoptar libs/test-support. Si descubres una incoherencia en sus contratos o comportamiento, detente y preguntame.
- No modifiques contracts/ sin avisarme y explicar el motivo (muestrame el diff antes).
- No implementes fan-out de eventos de catalog, push/email, retencion ni multi-instancia: solo documenta el camino.
- No subas la concurrencia del consumidor por encima de 1 (ver cursor y orden en CLAUDE.md).

CRITERIOS DE ACEPTACION
- docker compose up -d && ./mvnw clean verify en verde desde cero (los tres servicios y las librerias).
- Todos los endpoints REST del OpenAPI implementados y cubiertos; SSE cubierto; respuestas conformes.
- Reanudacion con Last-Event-ID sin huecos ni duplicados, probada tambien con dos clientes y reconexiones repetidas (repite 10 veces sin fallos).
- BlockHound activo y en verde; ningun block() fuera del adaptador consumidor.
- Flujo de punta a punta: pagar una reserva en booking -> el cliente SSE de ese usuario recibe BOOKING_CONFIRMED.

Al finalizar cada hito dame un resumen de 3-5 lineas: que hiciste, decisiones y que sigue. Empieza con el plan.
```

---

## Seguimientos utiles

```text
Revisa estrictamente el flujo de reanudacion de StreamNotifications: enumera cada intercalado posible entre "suscribirse a lo vivo", "leer de la BD" y "descartar duplicados"
y demuestra con un test determinista (tiempo virtual y fakes) que ninguno pierde ni duplica una notificacion. No cambies codigo todavia.
```

```text
Escribe un test de fuga: abre y cierra 200 streams por todas las causas posibles (cliente que se va, token expirado, desbordamiento, error) y comprueba que el contador
de streams por usuario vuelve a 0 y que no quedan suscriptores en el difusor.
```
