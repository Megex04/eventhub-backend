# ADR 0014: Costo cero y Kubernetes local en lugar de nube

- Estado: aceptada
- Fecha: 2026-12-15
- Alcance: la Fase 2 (imagenes, CI y Kubernetes local)

## Contexto

La Fase 2 iba a desplegar en Azure (Container Apps, ACR, Bicep, Service Bus, Entra...). El proyecto es de practica y **no puede costar dinero**: nada de cuentas de nube, metodos de pago ni SaaS de pago.
Se quiere, aun asi, ejercitar Kubernetes, los manifiestos, las sondas y la seguridad del pod.

## Decision

1. **COSTO 0 manda sobre todo lo demas.** Todo corre en la maquina del usuario o en GitHub Actions sobre un repositorio **publico**. Si algo pudiera costar, se para y se pregunta.
2. **Kubernetes local con kind** (un nodo, dentro de Docker) en lugar de cualquier nube. Compose sigue siendo la forma normal de trabajar; kind es opcional y **nunca corre a la vez que Compose** (memoria).
3. Sin cambio de broker ni de proveedor de identidad: RabbitMQ y Keycloak, como siempre.
4. Las imagenes se cargan en el nodo con `kind load docker-image` (sin registro). GHCR (D5) queda para publicarlas, no para desplegar en local.
5. La integracion con Azure queda **descartada**; su diseno se archiva en `docs/archive/phase2-azure-design.md` y no se ejecutara.

## Por que kind y no minikube

Misma funcion, pero kind no necesita una maquina virtual (menos memoria en un PC justo), se instala como un unico binario que se puede fijar por version y `sha256`, y arranca rapido, que es lo que
hace falta para un cluster **efimero por ejecucion** en CI (ADR 0016). minikube es una alternativa valida, descartada por peso y por la cadena de suministro mas larga.

## Consecuencias

- Lo que se aprende es Kubernetes real (probes, `securityContext`, PVC, Ingress, `Recreate`), no servicios gestionados de una nube.
- El nodo de kind y el ingress suman ~1-1,5 GiB al compose: de ahi la regla de no ejecutarlos juntos. Medido en K1: el nodo con los seis pods ocupo unos 2,9 GiB.
- El repositorio debe seguir siendo publico (ver ADR 0013).

## ingress-nginx esta retirado (revisado el 2026-12-16)

El repositorio `kubernetes/ingress-nginx` esta archivado desde marzo de 2026: la v1.15.1 (2026-03-19) es la ultima version y no habra correcciones de seguridad. Se mantiene **fijado y copiado**
en `k8s/vendor/` (con `sha256` y las imagenes por digest) porque el cluster es local o efimero y solo escucha en `127.0.0.1`: un componente congelado es aceptable aqui. La alternativa si se quisiera
revisar es Gateway API con un controlador mantenido (los Ingress pasarian a `HTTPRoute`); no es trabajo previsto.

## Alternativas descartadas

- Azure Container Apps, AKS y los clusters gratuitos en la nube que piden tarjeta: incumplen la regla de costo cero.
- minikube: ver arriba.
