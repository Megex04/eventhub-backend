> **APLAZADO, NO SE EJECUTARA.** El proyecto es de COSTO 0 y toda la integracion con Azure esta descartada (ver `docs/phase2-local-k8s-design.md`, ADR 0014 previsto).
> Se conserva solo como registro historico de lo que se penso.

# Fase 2: diseno de despliegue en Azure (Container Apps + Bicep + OIDC)

> Documento de decisiones y plan. Los hitos D1..D6 (imagenes y CI) estan en `docs/prompts/04-devops-docker-ci.md` y **no cuestan nada de Azure**.
> Los hitos E1..E7 de abajo se detallaran en un prompt propio cuando D1..D6 esten cerrados. Todo lo marcado como **decision pendiente** se confirma antes de ejecutar.

## 1. Decisiones ya tomadas

| Tema | Decision |
|---|---|
| Donde corre | **Azure Container Apps** (modo consumo), un entorno unico `dev` |
| Infraestructura como codigo | **Bicep** |
| Despliegue | **GitHub Actions con OIDC** (credenciales federadas), sin secretos de larga vida |
| Registro de imagenes | GHCR primero (gratis, hitos D5); **Azure Container Registry** al llegar a E2 (pull con identidad administrada) |
| Notification | Instancia unica (ADR 0011): replicas minimas y maximas = 1 |

## 2. Arquitectura objetivo (entorno `dev`)

```text
GitHub Actions --OIDC--> Entra ID (identidad federada) --> Azure (grupo de recursos rg-eventhub-dev)
                                                              |
  ACR (imagenes) --pull con identidad administrada--> Container Apps Environment + Log Analytics
                                                       |-- catalog-service        (ingress externo)
                                                       |-- booking-service        (ingress externo)
                                                       |-- notification-service   (ingress externo, 1 replica, SSE)
  Key Vault (secretos) <--identidad administrada-- las tres apps
  PostgreSQL Flexible Server (3 bases: catalog, booking, notification)
  Service Bus (Standard: topics) en lugar de RabbitMQ
  Identidad: Keycloak (en Container Apps) o Microsoft Entra ID  <-- decision pendiente
```

## 3. Hechos verificados que condicionan el diseno

- **Ingress de Container Apps y SSE.** El tiempo de inactividad por defecto de las peticiones es de **4 minutos** y solo se puede subir (hasta 30) con el ingress premium. El latido de
  `notification-service` cada 20 s queda muy por debajo, pero hay que **comprobarlo en la practica** (E4): un stream abierto 10+ minutos con latidos. Algunas fuentes hablan ademas de un
  tope de peticion de unos 240 s. Si el ingress cortase el stream, el cliente reconecta con `Last-Event-ID` y la reanudacion no pierde nada (ADR 0009); aun asi debe quedar medido y documentado.
- **OIDC de GitHub con Azure.** El workflow necesita `permissions: id-token: write` y la accion `azure/login`; la audiencia recomendada es `api://AzureADTokenExchange`; GitHub recomienda
  proteger los entornos que se usen en las politicas OIDC. **Importante:** los repositorios creados despues del **15 de julio de 2026** usan por defecto un `sub` inmutable que incluye los
  identificadores de propietario y repositorio. Antes de crear la credencial federada hay que leer el `sub` real del repositorio (E1) en lugar de asumir el formato clasico.
- **Dockerfile de Spring Boot.** El jarmode `tools` con `extract --layers` es el mecanismo vigente; las capas se leen con `list-layers`.
- Service Bus necesita el nivel **Standard** para tener topics (el basico solo tiene colas).

## 4. Hitos de Azure (a detallar tras D6)

| Hito | Contenido |
|---|---|
| **E1. Arranque (una sola vez, lo ejecuta el usuario)** | Script `infra/bootstrap/bootstrap.sh`: grupo de recursos, identidad administrada asignada por el usuario para GitHub, **credencial federada** acotada al entorno `dev` (con el `sub` real), asignaciones de rol minimas sobre el grupo, alerta de presupuesto. El agente prepara el script; **el usuario lo ejecuta con `az login`**. Variables (no secretos) en el entorno `dev` de GitHub. |
| **E2. Base** | Bicep: Log Analytics, entorno de Container Apps, ACR, Key Vault, identidades de las apps (`AcrPull`, acceso a Key Vault). Workflow que hace `what-if` en PR y despliegue en `main` con aprobacion. |
| **E3. Datos y mensajeria** | PostgreSQL Flexible Server (SKU minimo burstable) con las 3 bases; Service Bus Standard con los topics/suscripciones. Prueba de teardown y recreacion completa. |
| **E4. Aplicaciones** | Las 3 Container Apps con sondas de salud (`/actuator/health`, puerto de gestion), variables de entorno y referencias a Key Vault; humo contra Azure; **prueba del stream SSE de 10+ minutos** y del apagado ordenado. |
| **E5. Despliegue continuo** | Pipeline: build -> push a ACR -> actualizacion de revision de cada app; reversion documentada; aprobacion en el entorno. |
| **E6. Broker e identidad (cambios de codigo)** | Perfil `azure`: Service Bus en lugar de RabbitMQ (binder de Spring Cloud Azure) y Entra ID o Keycloak. **Cada cambio exige ADR** y revalidar las semanticas que hoy dependen de RabbitMQ (concurrency 1 y prefetch 1, DLQ, reintentos, orden, idempotencia). Las suites de integracion de mensajeria se repiten contra el broker nuevo. |
| **E7. Observabilidad** | OpenTelemetry -> Application Insights, alertas (DLQ, streams abiertos, errores 5xx, reinicios), panel basico. |

## 5. Decisiones pendientes (las confirmo antes de E1)

1. **Region** de Azure (cercania y disponibilidad de los SKUs).
2. **Identidad:** Keycloak dentro de Container Apps (mas barato y mas fiel a lo local) o Microsoft Entra ID (mas realista; Bicep no crea registros de aplicacion de Entra de forma nativa
   y requiere pasos adicionales).
3. **Autenticacion de PostgreSQL:** usuario y clave en Key Vault, o autenticacion Entra con identidad administrada (mas segura, mas trabajo en Spring).
4. **Presupuesto mensual** y umbrales de la alerta; politica de apagado cuando no se use (desmontar el grupo de recursos entero o detener lo que se pueda).
5. **Repositorio publico o privado** (afecta a CodeQL, dependency review y secret scanning, y a como Container Apps puede descargar de GHCR).

## 6. Control de costes (obligatorio)

- Todos los recursos con etiquetas `project=eventhub` y `env=dev`. Alerta de presupuesto creada **antes** que cualquier recurso de pago.
- Verifica el precio de cada SKU en la calculadora de precios de Azure antes de desplegarlo. Lo que suele pesar mas en un proyecto asi: PostgreSQL Flexible Server, Service Bus Standard,
  ACR y el volumen de Log Analytics. Container Apps en consumo cobra por uso y tiene cuota gratuita mensual (comprueba los limites vigentes).
- `infra/scripts/teardown.sh` elimina el entorno completo y se prueba (destruir y recrear con un comando) antes de dejar nada encendido.
- Regla practica: si no vas a usarlo en los proximos dias, desmontalo. El entorno se reconstruye desde Bicep y las migraciones de Flyway.

## 6bis. ADR previstos (numeros siguientes al 0011)

- 0012 Imagenes (jar en capas, base por digest, no root). 0013 CI/CD y cadena de suministro. 0014 Topologia en Azure y control de costes.
  0015 OIDC y modelo de identidades. 0016 Broker en Azure (Service Bus). 0017 Identidad de usuarios (Keycloak o Entra).

## 7. Riesgos conocidos

- **Cambio de broker (E6):** es el mayor riesgo tecnico de la fase. Las garantias de orden, concurrencia 1 y DLQ de notification se disenaron para RabbitMQ; hay que demostrarlas de nuevo.
- **Instancia unica de notification:** un despliegue con revision nueva puede solapar brevemente dos instancias si no se configura el modo de revisiones unico; el cursor `IDENTITY` exige
  escritor unico (ADR 0009). Se configura y se prueba en E4.
- **Tiempos de arranque de Spring** en Container Apps con recursos pequenos: ajustar sondas de inicio para no reiniciar en bucle.
