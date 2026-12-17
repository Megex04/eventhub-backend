#!/usr/bin/env bash
# Creates the local kind cluster and deploys EventHub on it (Kustomize overlay `local` or `ci`).
# Usage: scripts/k8s/up.sh [local|ci]            (default: local)
#   IMAGE_TAG   tag of the images to load (default: local for `local`, ci for `ci`); build them first with scripts/build-images.sh
#   KIND        path to the kind binary (default: `kind` in PATH, else .tools/kind.exe; see k8s/README.md)
#
# Docker Compose and kind must not run at the same time (memory, and the host port 8080): this script refuses to start if Compose containers are up.
# The development secrets are generated here with random values, only when they do not exist yet, and are never written to a file.
set -euo pipefail
cd "$(dirname "$0")/../.."

overlay=${1:-local}
case "$overlay" in
  local) default_tag=local ;;
  ci) default_tag=ci ;;
  *) echo "usage: $0 [local|ci]" >&2; exit 2 ;;
esac
tag=${IMAGE_TAG:-$default_tag}
cluster=eventhub
if [ -n "${KIND:-}" ]; then kind_bin=$KIND
elif command -v kind > /dev/null; then kind_bin=kind
elif [ -x .tools/kind.exe ]; then kind_bin=.tools/kind.exe
else echo "kind not found: see k8s/README.md (pinned download)" >&2; exit 2
fi
kc() { kubectl --context "kind-${cluster}" "$@"; }
say() { printf '\n== %s\n' "$*"; }

say "Pre-flight"
docker info > /dev/null 2>&1 || { echo "Docker is not running" >&2; exit 1; }
running=$(docker ps --format '{{.Names}}' | grep -E '^eventhub' | grep -v -- '-control-plane$' || true)
if [ -n "$running" ]; then
  echo "Docker Compose containers are running; stop them first (they do not fit in memory together with kind):" >&2
  echo "$running" >&2
  exit 1
fi
for service in catalog booking notification; do
  docker image inspect "eventhub-${service}:${tag}" > /dev/null 2>&1 \
    || { echo "image eventhub-${service}:${tag} missing: IMAGE_TAG=${tag} scripts/build-images.sh" >&2; exit 1; }
done
(cd k8s/vendor && sha256sum --check --strict --quiet SHA256SUMS) || { echo "k8s/vendor does not match SHA256SUMS" >&2; exit 1; }

say "Cluster ${cluster}"
# A variable and a here-string, not a pipe into `grep -q`: under pipefail grep may close the pipe early and the pipeline then reports a failure.
existing=$("$kind_bin" get clusters 2> /dev/null || true)
if grep -qx "$cluster" <<< "$existing"; then
  echo "already exists"
else
  "$kind_bin" create cluster --name "$cluster" --config k8s/kind/cluster.yaml --wait 120s
fi

say "Images (loaded into the node, no registry)"
for service in catalog booking notification; do
  "$kind_bin" load docker-image "eventhub-${service}:${tag}" --name "$cluster"
done

say "ingress-nginx (vendored, pinned)"
kc apply -f k8s/vendor/ingress-nginx-v1.15.1.yaml > /dev/null
kc -n ingress-nginx wait --for=condition=ready pod --selector=app.kubernetes.io/component=controller --timeout=180s
# A ready controller pod is not a ready admission webhook: applying an Ingress right away can fail with "failed calling webhook". Ask the webhook itself (server-side dry run) until it answers.
webhook_ready=0
for _ in $(seq 1 60); do
  if kc apply --dry-run=server -f - > /dev/null 2>&1 << 'EOF_INGRESS'
apiVersion: networking.k8s.io/v1
kind: Ingress
metadata: {name: webhook-probe, namespace: default}
spec:
  ingressClassName: nginx
  rules: [{host: probe.localtest.me, http: {paths: [{path: /, pathType: Prefix, backend: {service: {name: probe, port: {number: 80}}}}]}}]
EOF_INGRESS
  then webhook_ready=1; break; fi
  sleep 2
done
[ "$webhook_ready" -eq 1 ] || { echo "the ingress-nginx admission webhook did not answer within 120 s" >&2; exit 1; }

say "Namespace and development secrets"
kc apply -f k8s/base/namespace.yaml > /dev/null
random() { head -c 18 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
ensure_secret() { # name key=value...
  local name=$1
  shift
  kc -n eventhub get secret "$name" > /dev/null 2>&1 && { echo "secret/$name kept"; return; }
  kc -n eventhub create secret generic "$name" "$@" > /dev/null && echo "secret/$name created"
}
ensure_secret eventhub-db --from-literal=DB_USER=eventhub "--from-literal=DB_PASSWORD=$(random)"
ensure_secret eventhub-rabbitmq --from-literal=RABBITMQ_USER=eventhub "--from-literal=RABBITMQ_PASSWORD=$(random)"
ensure_secret eventhub-keycloak --from-literal=KC_BOOTSTRAP_ADMIN_USERNAME=admin "--from-literal=KC_BOOTSTRAP_ADMIN_PASSWORD=$(random)"
# Single source: the files that Docker Compose also uses.
kc -n eventhub create configmap postgres-init --from-file=docker/postgres/init-booking.sql --from-file=docker/postgres/init-notification.sql \
  --dry-run=client -o yaml | kc apply -f - > /dev/null
kc -n eventhub create configmap keycloak-realm --from-file=docker/keycloak/eventhub-realm.json \
  --dry-run=client -o yaml | kc apply -f - > /dev/null

# Order matters: the consumers (booking, notification) declare their queues at start-up and earlier events are not resent, so they are
# up before the producer (catalog); and an app that starts before Postgres resolves crashes and restarts.
deploy_tier() { # tier then the workloads to wait for
  local tier=$1
  shift
  kc apply -k "k8s/overlays/${overlay}" -l "eventhub.io/tier=${tier}" > /dev/null
  for workload in "$@"; do kc -n eventhub rollout status "$workload" --timeout=300s; done
}
say "Platform and infrastructure"
deploy_tier platform
deploy_tier infra statefulset/postgres statefulset/rabbitmq deployment/keycloak
say "Consumers, then the producer"
deploy_tier consumer deployment/booking deployment/notification
deploy_tier producer deployment/catalog

say "Everything applied once more (idempotent) and ready"
kc apply -k "k8s/overlays/${overlay}" > /dev/null
echo "Keycloak:  http://keycloak.localtest.me:8080   (admin password: kubectl -n eventhub get secret eventhub-keycloak -o jsonpath='{.data.KC_BOOTSTRAP_ADMIN_PASSWORD}' | base64 -d)"
echo "API:       http://api.localtest.me:8080/api/v1/..."
echo "Smoke:     SMOKE_TARGET=k8s docs/smoke/smoke.sh"
echo "Tear down: scripts/k8s/down.sh"
