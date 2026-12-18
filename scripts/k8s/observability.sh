#!/usr/bin/env bash
# Opt-in observability on the running local cluster (K3, ADR 0017): Prometheus and Grafana in the namespace `observability`.
# Usage: scripts/k8s/observability.sh up | down        (the cluster must already be up: scripts/k8s/up.sh local)
#
# `up` creates the Keycloak client `prometheus` (service account, no roles: any valid token may read /actuator/prometheus) and the Secret that holds its
# secret, both with a random value generated here, only when missing, and never written to a file; then it applies k8s/observability.
set -euo pipefail
cd "$(dirname "$0")/../.."

cluster=eventhub
kc() { kubectl --context "kind-${cluster}" "$@"; }
say() { printf '\n== %s\n' "$*"; }

case "${1:-}" in
  up) ;;
  down)
    kc delete namespace observability --ignore-not-found --wait
    echo "the Keycloak client 'prometheus' stays in the realm (it disappears with the cluster)"
    exit 0 ;;
  *) echo "usage: $0 up|down" >&2; exit 2 ;;
esac

kc -n eventhub get deployment/keycloak > /dev/null 2>&1 || { echo "the cluster is not up: scripts/k8s/up.sh local" >&2; exit 1; }

say "Namespace"
kc apply -f k8s/observability/namespace.yaml > /dev/null

say "Secret and Keycloak client 'prometheus'"
if kc -n observability get secret prometheus-oauth > /dev/null 2>&1; then
  client_secret=$(kc -n observability get secret prometheus-oauth -o jsonpath='{.data.client-secret}' | base64 -d)
  echo "secret/prometheus-oauth kept"
else
  client_secret=$(head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n')
fi
# The secret goes in through stdin, not in the command line. kcadm authenticates as the bootstrap admin of the pod (its own environment).
printf '%s\n' "$client_secret" | kc -n eventhub exec -i deployment/keycloak -- sh -c '
  set -eu
  read -r client_secret
  kcadm=/opt/keycloak/bin/kcadm.sh
  cfg=/tmp/kcadm.config
  "$kcadm" config credentials --config "$cfg" --server http://localhost:8080 --realm master \
    --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" > /dev/null
  id=$("$kcadm" get clients --config "$cfg" -r eventhub -q clientId=prometheus --fields id --format csv --noquotes)
  if [ -z "$id" ]; then
    "$kcadm" create clients --config "$cfg" -r eventhub -s clientId=prometheus -s enabled=true -s publicClient=false \
      -s serviceAccountsEnabled=true -s standardFlowEnabled=false -s directAccessGrantsEnabled=false \
      -s "secret=$client_secret" > /dev/null
    echo "client prometheus created"
  else
    "$kcadm" update "clients/$id" --config "$cfg" -r eventhub -s "secret=$client_secret" > /dev/null
    echo "client prometheus updated"
  fi
  rm -f "$cfg"'
kc -n observability create secret generic prometheus-oauth "--from-literal=client-secret=${client_secret}" \
  --dry-run=client -o yaml | kc apply -f - > /dev/null

kc -n observability get secret grafana-admin > /dev/null 2>&1 \
  || kc -n observability create secret generic grafana-admin "--from-literal=admin-password=$(head -c 18 /dev/urandom | od -An -tx1 | tr -d ' \n')" > /dev/null

say "Prometheus and Grafana"
kc apply -k k8s/observability > /dev/null
kc -n observability rollout status deployment/prometheus --timeout=180s
kc -n observability rollout status deployment/grafana --timeout=180s
echo "Prometheus: kubectl --context kind-${cluster} -n observability port-forward svc/prometheus 9090   then http://localhost:9090"
echo "Grafana:    kubectl --context kind-${cluster} -n observability port-forward svc/grafana 3000       then http://localhost:3000 (read-only without login)"
echo "            admin password: kubectl --context kind-${cluster} -n observability get secret grafana-admin -o jsonpath='{.data.admin-password}' | base64 -d"
echo "Tear down:  scripts/k8s/observability.sh down"
