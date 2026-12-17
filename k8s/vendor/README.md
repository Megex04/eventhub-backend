# Componentes de terceros copiados al repositorio

## ingress-nginx v1.15.1

- Origen: `https://raw.githubusercontent.com/kubernetes/ingress-nginx/controller-v1.15.1/deploy/static/provider/kind/deploy.yaml`, copiado sin cambios.
- `SHA256SUMS` guarda su suma; `scripts/k8s/up.sh` la comprueba antes de aplicarlo. Las dos imagenes (`controller` y `kube-webhook-certgen`) ya van fijadas por digest en el propio manifiesto.
- **El proyecto esta retirado**: el repositorio de `kubernetes/ingress-nginx` esta archivado desde marzo de 2026 y la v1.15.1 (2026-03-19) es la ultima version; no habra correcciones de seguridad.
  Es aceptable aqui porque el cluster es local o efimero y solo escucha en `127.0.0.1` (ver ADR 0014). Si se quisiera revisar, la alternativa es Gateway API con un controlador mantenido.
- Para cambiar de version: descargar el manifiesto de la nueva etiqueta, regenerar `SHA256SUMS` y revisar el diff.
