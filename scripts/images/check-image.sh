#!/usr/bin/env bash
# Verifies the policy of CLAUDE.md for one image. Exits non-zero on the first broken rule group.
# Usage: scripts/images/check-image.sh <image> [Dockerfile]
#   MAX_SIZE_MB   size budget (default 480)
#   CHECK_PROFILE profile for the start check (default dev: booking refuses to start without a real
#                 PaymentGateway unless the profile is local, dev or test, which is the intended guard)
#   SKIP_RUNTIME  set to 1 to skip the start-and-health check (rules below it still run)
set -uo pipefail

image=${1:?usage: check-image.sh <image> [Dockerfile]}
max_mb=${MAX_SIZE_MB:-480}
failures=0
fail() { echo "FAIL: $*" >&2; failures=$((failures + 1)); }
ok() { echo "ok:   $*"; }
compose_image() { sed -n "/^  $1:\$/,/^  [a-z]/s/^ *image: *//p" docker-compose.full.yml | head -n 1; }

docker image inspect "$image" > /dev/null || { echo "image not found: $image" >&2; exit 2; }
fmt() { docker image inspect "$image" --format "$1"; }

service=$(fmt '{{index .Config.Labels "org.opencontainers.image.title"}}')
dockerfile=${2:-services/${service}/Dockerfile}

# 1. Not root (numeric uid, because a name could still map to 0).
user=$(fmt '{{.Config.User}}')
case "$user" in
  ""|0|0:*|root|root:*) fail "image runs as root (USER='${user}')" ;;
  *) ok "runs as '${user}'" ;;
esac

# 2. Base image: pinned by digest and never `latest`.
base=$(grep -E '^ARG JAVA_IMAGE=' "$dockerfile" | head -n 1 | cut -d= -f2-)
case "$base" in
  *:latest*|"") fail "base image missing or uses latest: '${base}'" ;;
  *@sha256:????????????????????????????????????????????????????????????????) ok "base pinned by digest" ;;
  *) fail "base image is not pinned by digest: '${base}'" ;;
esac

# 3. OCI labels present and non-empty.
for label in source revision version created; do
  value=$(fmt "{{index .Config.Labels \"org.opencontainers.image.${label}\"}}")
  [ -n "$value" ] && ok "label ${label}" || fail "missing OCI label org.opencontainers.image.${label}"
done

# 4. Size budget.
size_mb=$(( $(fmt '{{.Size}}') / 1024 / 1024 ))
[ "$size_mb" -le "$max_mb" ] && ok "size ${size_mb} MB <= ${max_mb} MB" || fail "size ${size_mb} MB exceeds the ${max_mb} MB budget"

# 5. No test, local-config or secret-looking files in the layers. The OS trust stores (public CA certificates,
#    different on every distribution) are skipped: they are not secrets, and the base image owns them.
leaks=$(docker run --rm --user 10001:10001 --entrypoint sh "$image" -c '
  find / -xdev \( -path /proc -o -path /sys -o -path /etc/pki -o -path /usr/share/pki -o -path /usr/share/gnupg -o -path /etc/ssl \) -prune -o -type f \
    \( -name "*-tests.jar" -o -name ".env" -o -name ".env.*" -o -name "application-local*" -o -name "*.pem" -o -name "*.p12" -o -name "*.jks" -o -name "id_rsa*" \) -print 2>/dev/null
  grep -rIlE "BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{36}" /application 2>/dev/null' )
[ -z "$leaks" ] && ok "no tests, local config or secret-looking files" || fail "suspicious files in the image: ${leaks}"

# 6. Starts and answers its health. Throwaway Postgres and RabbitMQ on a private network; the issuer is lazy.
if [ "${SKIP_RUNTIME:-0}" != "1" ]; then
  tag=$$
  net="check-${tag}"
  cleanup() { docker rm -f "pg-${tag}" "mq-${tag}" "app-${tag}" > /dev/null 2>&1; docker network rm "$net" > /dev/null 2>&1; }
  trap cleanup EXIT
  docker network create "$net" > /dev/null
  # The infrastructure images are the ones of docker-compose.full.yml (pinned by digest and bumped by
  # Dependabot there), so the start check cannot drift from what the stack really runs.
  pg_image=$(compose_image postgres)
  mq_image=$(compose_image rabbitmq)
  docker run -d --name "pg-${tag}" --network "$net" -e POSTGRES_PASSWORD=check -e POSTGRES_DB="$service" "$pg_image" > /dev/null
  docker run -d --name "mq-${tag}" --network "$net" -e RABBITMQ_DEFAULT_USER=check -e RABBITMQ_DEFAULT_PASS=check "$mq_image" > /dev/null
  for _ in $(seq 1 30); do docker exec "pg-${tag}" pg_isready -h 127.0.0.1 -U postgres -q 2>/dev/null && break; sleep 1; done
  # The services name their databases after themselves (catalog, booking, notification).
  db=${service%-service}
  docker exec "pg-${tag}" psql -h 127.0.0.1 -U postgres -tc "SELECT 1 FROM pg_database WHERE datname='${db}'" | grep 1 > /dev/null \
    || docker exec "pg-${tag}" psql -h 127.0.0.1 -U postgres -c "CREATE DATABASE ${db}" > /dev/null
  for _ in $(seq 1 60); do docker exec "mq-${tag}" rabbitmq-diagnostics -q ping > /dev/null 2>&1 && break; sleep 1; done

  mport=$(fmt '{{range $p, $_ := .Config.ExposedPorts}}{{$p}} {{end}}' | tr ' ' '\n' | sed 's#/tcp##' | sort -n | tail -n 1)
  docker run -d --name "app-${tag}" --network "$net" \
    -e "DB_URL=jdbc:postgresql://pg-${tag}:5432/${db}" -e "R2DBC_URL=r2dbc:postgresql://pg-${tag}:5432/${db}" \
    -e DB_USER=postgres -e DB_PASSWORD=check \
    -e "RABBITMQ_HOST=mq-${tag}" -e RABBITMQ_USER=check -e RABBITMQ_PASSWORD=check \
    -e OIDC_ISSUER_URI=http://issuer.invalid/realms/check     -e SPRING_PROFILES_ACTIVE="${CHECK_PROFILE:-dev}" \
    "$image" > /dev/null
  healthy=0
  for _ in $(seq 1 90); do
    docker exec "app-${tag}" curl -fsS "http://localhost:${mport}/actuator/health" 2>/dev/null | grep '"status":"UP"' > /dev/null && { healthy=1; break; }
    [ "$(docker inspect -f '{{.State.Running}}' "app-${tag}")" = "true" ] || break
    sleep 2
  done
  if [ "$healthy" = 1 ]; then ok "starts and reports UP on :${mport}"; else fail "did not report UP on :${mport}"
    docker logs --tail 15 "app-${tag}" 2>&1 | cut -c1-300 >&2
    echo "--- RabbitMQ (${mq_image}) ---" >&2
    docker logs --tail 25 "mq-${tag}" 2>&1 | cut -c1-300 >&2
    docker inspect -f 'rabbitmq running={{.State.Running}} exit={{.State.ExitCode}}' "mq-${tag}" >&2
  fi
fi

[ "$failures" -eq 0 ] && echo "PASS: $image" || { echo "$failures rule(s) failed for $image" >&2; exit 1; }
