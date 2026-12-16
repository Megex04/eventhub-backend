# ADR 0015: Kustomize en lugar de Helm

- Estado: aceptada
- Fecha: 2026-12-15
- Alcance: `k8s/`

## Contexto

Los manifiestos de EventHub son seis componentes y dos entornos (`local` y `ci`) que solo se diferencian en unas pocas cosas (host del ingress, etiquetas de imagen, almacenamiento).

## Decision

**Kustomize** (`k8s/base` mas `k8s/overlays/{local,ci}`), con YAML plano y sin plantillas. Un manifiesto por componente (Service y workload juntos).

- `kubectl kustomize` viene en `kubectl`: no hay otra herramienta que instalar ni fijar.
- Los overlays solo parchean lo que cambia (`images`, y un parche JSON para cambiar el PVC por un `emptyDir` en `ci`); lo que se lee en `base` es lo que se despliega.
- Nada con datos sensibles: los Secrets y los dos ConfigMap que salen de ficheros del repositorio (`docker/`) los crea el despliegue (K2), de modo que no hay copias ni secretos versionados.

## Consecuencias

- Sin logica de plantilla: lo que no cabe en un parche se escribe a mano. Para dos overlays es aceptable.
- El overlay `ci` depende de `local` (`resources: ../local`): un cambio en `local` llega a `ci`.
- Helm solo se usaria para consumir un chart de terceros (por ejemplo, un ingress), no para los manifiestos propios.

## Alternativas descartadas

- Helm: plantillas Go sobre YAML, valores por entorno y una herramienta mas, para un problema que dos overlays resuelven.
- YAML duplicado por entorno: deriva garantizada.
