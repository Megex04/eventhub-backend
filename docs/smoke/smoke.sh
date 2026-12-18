#!/usr/bin/env bash
# End-to-end smoke of EventHub on a developer machine. Docker Compose gives RabbitMQ, PostgreSQL and
# Keycloak; the three services run locally from their jars. The flow follows one purchase from the
# organizer's event to the notification the buyer gets over SSE, then stops notification-service
# with a stream still open.
#
#   docs/smoke/smoke.sh              # builds nothing: run `./mvnw -DskipTests package` first
#   SMOKE_KEEP_UP=1 docs/smoke/smoke.sh   # leave the services running afterwards
#   SMOKE_TARGET=compose docs/smoke/smoke.sh   # the three services as IMAGES, from docker-compose.full.yml
#                                              # (scripts/build-images.sh first); step 9 is `docker stop` timed
#   SMOKE_TARGET=k8s docs/smoke/smoke.sh       # the same images on the local kind cluster (scripts/k8s/up.sh first), through the ingress;
#                                              # step 9 deletes the notification pod with a stream open and times it
#
# It stops at the first step that fails and says which one; it never retries a failed step or
# works around it. The transcript goes to docs/smoke/transcripts/. No fixed sleeps: every wait is a
# poll with a deadline.
set -uo pipefail

cd "$(dirname "$0")/../.." || exit 1
ROOT="$(pwd)"
HERE="$ROOT/docs/smoke"
RUN="$HERE/run"
mkdir -p "$HERE/transcripts"
# One run at a time: two runs share the services and the buyer, and each one sees the other's data.
LOCK="$HERE/.lock"
if ! mkdir "$LOCK" 2>/dev/null; then
  echo "!! another smoke run holds $LOCK (remove it if that run is gone)"
  exit 2
fi
rm -rf "$RUN"
mkdir -p "$RUN"
STAMP="$(date +%Y%m%d-%H%M%S)"
TRANSCRIPT="$HERE/transcripts/smoke-$STAMP.txt"
# A JWT must never reach a file that is kept: everything the script prints goes through this filter.
redact() { sed -u -E 's/Bearer [A-Za-z0-9._~+\/=-]+/Bearer ***/g; s/eyJ[A-Za-z0-9._-]{20,}/***/g'; }
exec > >(redact | tee "$TRANSCRIPT") 2>&1

TARGET="${SMOKE_TARGET:-jars}"
FULL=(docker compose -f docker-compose.full.yml)
if [ "$TARGET" = k8s ]; then
  # Through the ingress, with the issuer host the services were configured with (k8s/base/config.yaml).
  KEYCLOAK="http://keycloak.localtest.me:8080"
  CATALOG="http://api.localtest.me:8080"
  BOOKING="$CATALOG"
  NOTIFICATION="$CATALOG"
  KUBECTL=(kubectl --context kind-eventhub -n eventhub)
else
  KEYCLOAK="http://localhost:8080"
  CATALOG="http://localhost:8081"
  BOOKING="http://localhost:8082"
  NOTIFICATION="http://localhost:8084"
fi
REALM_URL="$KEYCLOAK/realms/eventhub"
export POSTGRES_PASSWORD="${POSTGRES_PASSWORD:-eventhub_dev}"
export RABBITMQ_DEFAULT_PASS="${RABBITMQ_DEFAULT_PASS:-eventhub_dev}"

PIDS=()
SSE_PID=""

say() { printf '\n== %s\n' "$*"; }
ok() { printf '   ok: %s\n' "$*"; }

fail() {
  printf '\n!! FAILED at step: %s\n' "$*"
  printf '   transcript: %s\n   logs: %s\n' "$TRANSCRIPT" "$RUN"
  exit 1
}

cleanup() {
  rmdir "$LOCK" 2>/dev/null
  [ "$TARGET" = compose ] && [ "${SMOKE_KEEP_UP:-0}" != "1" ] && "${FULL[@]}" down -v >/dev/null 2>&1
  [ -n "${LOGS_PID:-}" ] && kill "$LOGS_PID" 2>/dev/null
  [ -n "${WSL_SH:-}" ] && [ "${SMOKE_KEEP_UP:-0}" != "1" ] && MSYS_NO_PATHCONV=1 wsl.exe -d Ubuntu -e bash "$WSL_SH" kill "$WSL_LOG" >/dev/null 2>&1
  [ -n "$SSE_PID" ] && kill "$SSE_PID" 2>/dev/null
  if [ "${SMOKE_KEEP_UP:-0}" != "1" ]; then
    for pid in "${PIDS[@]:-}"; do
      [ -n "$pid" ] && taskkill //PID "$pid" //T //F >/dev/null 2>&1
    done
  fi
}
trap cleanup EXIT

# until_ok "description" seconds command...: polls (every 1 s) until the command succeeds.
until_ok() {
  local what="$1" limit="$2"
  shift 2
  local end=$((SECONDS + limit))
  until "$@" >/dev/null 2>&1; do
    [ "$SECONDS" -ge "$end" ] && fail "$what (no answer within ${limit} s)"
    sleep 1
  done
  ok "$what"
}

# json 'expression' < body: prints the value of a Python expression over the parsed document d.
json() { python -c "import sys,json; d=json.load(sys.stdin); print($1)"; }

token() {
  curl -sf -X POST "$REALM_URL/protocol/openid-connect/token" \
    -d grant_type=password -d client_id=eventhub-web -d "username=$1" -d "password=$2" |
    json "d['access_token']"
}

# ---- 0/1. infrastructure and services ----
if [ "$TARGET" = k8s ]; then
  say "0/1. Cluster (scripts/k8s/up.sh has deployed it)"
  for workload in statefulset/postgres statefulset/rabbitmq deployment/keycloak deployment/booking deployment/notification deployment/catalog; do
    "${KUBECTL[@]}" rollout status "$workload" --timeout=5s >/dev/null 2>&1 || fail "$workload is not ready (scripts/k8s/up.sh, then: ${KUBECTL[*]} get pods)"
  done
  ok "every workload is rolled out"
  "${KUBECTL[@]}" get pods --no-headers -o custom-columns='POD:.metadata.name,READY:.status.containerStatuses[0].ready,RESTARTS:.status.containerStatuses[0].restartCount' | sed 's/^/   | /'
  until_ok "keycloak realm is served through the ingress" 60 curl -sf "$REALM_URL/.well-known/openid-configuration"
elif [ "$TARGET" = compose ]; then
  say "0/1. Stack from images (docker-compose.full.yml)"
  for img in catalog booking notification; do
    docker image inspect "eventhub-$img:${IMAGE_TAG:-local}" >/dev/null 2>&1 || fail "image eventhub-$img:${IMAGE_TAG:-local} missing (scripts/build-images.sh)"
  done
  "${FULL[@]}" up -d --wait >/dev/null 2>&1 || fail "docker compose up --wait (see: ${FULL[*]} ps)"
  ok "all containers healthy"
  "${FULL[@]}" ps --format 'table {{.Service}}	{{.Status}}' | sed 's/^/   | /'
else
  # ---- 0. infrastructure ----
  say "0. Infrastructure (docker compose)"
  docker compose up -d >/dev/null 2>&1 || fail "docker compose up"
  until_ok "keycloak realm is served" 120 curl -sf "$REALM_URL/.well-known/openid-configuration"
  until_ok "rabbitmq answers" 60 docker compose exec -T rabbitmq rabbitmq-diagnostics -q ping
  until_ok "postgres answers" 60 docker compose exec -T postgres pg_isready -U eventhub

  # ---- 1. the three services ----
  start_service() {
    local name="$1" port="$2"
    local jar
    jar="$(cygpath -w "$ROOT/services/$name/target/$name-0.1.0-SNAPSHOT.jar")"
    local pid pidfile="$RUN/$name.pid"
    rm -f "$pidfile"
    powershell.exe -NoProfile -File "$(cygpath -w "$HERE/start-service.ps1")"     -Jar "$jar" -Log "$(cygpath -w "$RUN/$name.log")" -PidFile "$(cygpath -w "$pidfile")" >/dev/null
    pid="$(tr -d '\r\n ' <"$pidfile" 2>/dev/null)"
    case "$pid" in ''|*[!0-9]*) fail "start $name (no valid pid: '$pid')" ;; esac
    PIDS+=("$pid")
    eval "PID_${name//-/_}=$pid"
    ok "$name started (pid $pid)"
    until_ok "$name is ready" 120 curl -sf "http://localhost:$port/actuator/health/readiness"
  }

  say "1. Services"
  for port in 8081 8082 8084; do
    curl -s -o /dev/null --max-time 2 "http://localhost:$port/actuator/health"     && fail "port $port is already served by something else: stop it first"
  done
  for name in catalog-service booking-service notification-service; do
    [ -f "services/$name/target/$name-0.1.0-SNAPSHOT.jar" ] || fail "jar of $name missing (./mvnw -DskipTests package)"
  done
  start_service catalog-service 8081
  start_service booking-service 8082
  start_service notification-service 8084

fi

# ---- 2. tokens ----
say "2. Tokens from Keycloak"
ORGANIZER_TOKEN="$(token organizer organizer_dev)" || fail "token of organizer"
BUYER_TOKEN="$(token customer1 customer1_dev)" || fail "token of customer1"
[ -n "$ORGANIZER_TOKEN" ] && [ -n "$BUYER_TOKEN" ] || fail "empty token"
ok "organizer and customer1 have tokens"

# ---- 3. the buyer opens the stream before anything happens ----
say "3. Buyer opens the notification stream (curl -N)"
curl -sN -H "Authorization: Bearer $BUYER_TOKEN" -H "Accept: text/event-stream" \
  "$NOTIFICATION/api/v1/notifications/stream" >"$RUN/sse.out" 2>"$RUN/sse.err" &
SSE_PID=$!
until_ok "the stream is open (server wrote its first comment)" 20 grep -q "stream open" "$RUN/sse.out"

auth=(-H "Authorization: Bearer $BUYER_TOKEN")
# The database outlives a run, so the buyer may already have notifications: everything is relative.
BASELINE="$(curl -sf "${auth[@]}" "$NOTIFICATION/api/v1/notifications/unread-count" | json "d['count']")" || fail "baseline unread-count"
ok "the buyer starts with $BASELINE unread notification(s)"

# ---- 4. catalog: create and publish ----
say "4. Organizer creates and publishes an event in catalog"
STARTS="$(python -c "import datetime as t; print((t.datetime.now(t.timezone.utc)+t.timedelta(days=30)).strftime('%Y-%m-%dT%H:%M:%SZ'))")"
ENDS="$(python -c "import datetime as t; print((t.datetime.now(t.timezone.utc)+t.timedelta(days=30,hours=3)).strftime('%Y-%m-%dT%H:%M:%SZ'))")"
CREATE_BODY="{\"title\":\"Smoke concert $STAMP\",\"venue\":\"Smoke Hall\",\"startsAt\":\"$STARTS\",\"endsAt\":\"$ENDS\",\"zones\":[{\"name\":\"General\",\"price\":{\"amount\":\"50.00\",\"currency\":\"USD\"},\"capacity\":100}]}"
CREATED="$(curl -sf -X POST "$CATALOG/api/v1/events" -H "Authorization: Bearer $ORGANIZER_TOKEN" \
  -H "Content-Type: application/json" -d "$CREATE_BODY")" || fail "create event"
EVENT_ID="$(echo "$CREATED" | json "d['id']")"
ZONE_ID="$(echo "$CREATED" | json "d['zones'][0]['id']")"
ok "event $EVENT_ID created, zone $ZONE_ID"
curl -sf -X POST "$CATALOG/api/v1/events/$EVENT_ID/publish" -H "Authorization: Bearer $ORGANIZER_TOKEN" \
  >/dev/null || fail "publish event"
ok "event published"

# ---- 5. booking: projection ----
say "5. Wait for the projection in booking-service (poll with a deadline)"
until_ok "availability of the event is served by booking" 60 \
  curl -sf "$BOOKING/api/v1/availability/$EVENT_ID"

# ---- 6. reserve and pay ----
say "6. Buyer reserves with an Idempotency-Key and pays"
KEY="$(python -c "import uuid; print(uuid.uuid4())")"
BOOK_BODY="{\"eventId\":\"$EVENT_ID\",\"items\":[{\"zoneId\":\"$ZONE_ID\",\"quantity\":2}]}"
BOOKED="$(curl -sf -X POST "$BOOKING/api/v1/bookings" -H "Authorization: Bearer $BUYER_TOKEN" \
  -H "Content-Type: application/json" -H "Idempotency-Key: $KEY" -d "$BOOK_BODY")" || fail "create booking"
BOOKING_ID="$(echo "$BOOKED" | json "d['id']")"
ok "booking $BOOKING_ID status $(echo "$BOOKED" | json "d['status']")"
AGAIN="$(curl -sf -X POST "$BOOKING/api/v1/bookings" -H "Authorization: Bearer $BUYER_TOKEN" \
  -H "Content-Type: application/json" -H "Idempotency-Key: $KEY" -d "$BOOK_BODY")" || fail "repeat booking"
[ "$(echo "$AGAIN" | json "d['id']")" = "$BOOKING_ID" ] || fail "same Idempotency-Key gave another booking"
ok "same Idempotency-Key and body: same booking"
PAID="$(curl -sf -X POST "$BOOKING/api/v1/bookings/$BOOKING_ID/pay" -H "Authorization: Bearer $BUYER_TOKEN" \
  -H "Content-Type: application/json" -d '{"paymentToken":"tok_approved"}')" || fail "pay booking"
[ "$(echo "$PAID" | json "d['status']")" = "CONFIRMED" ] || fail "booking not CONFIRMED after pay: $PAID"
ok "booking CONFIRMED"
PAID_AT_MS="$(date +%s%3N)"

say "6b. Two concurrent bookings by another buyer each get a createdAt from the moment their request ran"
B2_TOKEN="$(token customer2 customer2_dev)" || fail "token of customer2"
PAIR=()
STARTED_MS="$(date +%s%3N)"
for n in 1 2; do
  curl -sf -X POST "$BOOKING/api/v1/bookings" -H "Authorization: Bearer $B2_TOKEN"     -H "Content-Type: application/json" -H "Idempotency-Key: $(python -c "import uuid; print(uuid.uuid4())")"     -d "$BOOK_BODY" >"$RUN/concurrent-$n.json" &
  PAIR+=($!)
done
# Only these two: a bare wait would also wait for the open stream.
wait "${PAIR[@]}"
FINISHED_MS="$(date +%s%3N)"
for n in 1 2; do [ -s "$RUN/concurrent-$n.json" ] || fail "concurrent booking $n did not answer"; done
C1="$(json "d['createdAt']" <"$RUN/concurrent-1.json")"
C2="$(json "d['createdAt']" <"$RUN/concurrent-2.json")"
[ "$(json "d['id']" <"$RUN/concurrent-1.json")" != "$(json "d['id']" <"$RUN/concurrent-2.json")" ] || fail "two keys gave one booking"
# Two independent bookings may legitimately get the same createdAt: the clock ticks in microseconds and two requests released together can read it in the
# same one (seen twice on CI). What must hold is that each one carries the time its request ran, not a constant or a stale value. The tolerance covers
# the skew between this host and the containers (Docker Desktop runs them in a VM whose clock can be a few seconds off).
SKEW_MS=5000
epoch_ms() { python -c "import datetime,sys; print(int(datetime.datetime.fromisoformat(sys.argv[1].replace('Z','+00:00')).timestamp()*1000))" "$1"; }
for created in "$C1" "$C2"; do
  created_ms="$(epoch_ms "$created")"
  { [ "$created_ms" -ge $((STARTED_MS - SKEW_MS)) ] && [ "$created_ms" -le $((FINISHED_MS + SKEW_MS)) ]; } \
    || fail "createdAt $created is outside the time its request ran ($STARTED_MS..$FINISHED_MS ms)"
done
ok "each createdAt falls inside the time its request ran: $C1 / $C2"

# ---- 7. the notification arrives ----
say "7. The notification arrives over SSE"
# Polled every 50 ms (until_ok polls every second, too coarse to measure a latency).
SSE_DEADLINE=$((SECONDS + 60))
until grep -q "^event: notification" "$RUN/sse.out"; do
  [ "$SECONDS" -ge "$SSE_DEADLINE" ] && fail "no notification reached the open stream within 60 s"
  sleep 0.05
done
SSE_SEEN_MS="$(date +%s%3N)"
ok "an 'event: notification' reached the open stream"
echo "   latency: pay response -> notification on the stream: $((SSE_SEEN_MS - PAID_AT_MS)) ms (client side, polled every 50 ms)"
echo "   --- what the stream received ---"
sed 's/^/   | /' "$RUN/sse.out"
grep -q "BOOKING_CONFIRMED" "$RUN/sse.out" || fail "the notification is not BOOKING_CONFIRMED"
SERVER_LATENCY="$(grep "^data:" "$RUN/sse.out" | head -1 | sed 's/^data: //' | json "int((__import__('datetime').datetime.fromisoformat(d['createdAt'].replace('Z','+00:00')) - __import__('datetime').datetime.fromisoformat(d['payload']['confirmedAt'].replace('Z','+00:00'))).total_seconds()*1000)")"
echo "   latency: booking confirmedAt -> notification createdAt: ${SERVER_LATENCY} ms (outbox poll + broker + consumer)"
grep -q "$BOOKING_ID" "$RUN/sse.out" || fail "the notification does not name the booking"
ok "BOOKING_CONFIRMED for booking $BOOKING_ID"

# ---- 8. REST: unread-count, list, read-all ----
say "8. REST: unread-count, list, read-all"
UNREAD="$(curl -sf "${auth[@]}" "$NOTIFICATION/api/v1/notifications/unread-count" | json "d['count']")" || fail "unread-count"
[ "$UNREAD" = "$((BASELINE + 1))" ] || fail "unread-count is $UNREAD, expected $((BASELINE + 1)) (baseline $BASELINE + this purchase)"
ok "unread-count = $UNREAD (baseline $BASELINE + 1)"
LISTED="$(curl -sf "${auth[@]}" "$NOTIFICATION/api/v1/notifications?page=0&size=50")" || fail "list"
grep -q "$BOOKING_ID" <<<"$LISTED" || fail "the list does not contain this booking's notification"
ok "list contains the notification of booking $BOOKING_ID ($(echo "$LISTED" | json "d['totalElements']") in total)"
UPDATED="$(curl -sf -X POST "${auth[@]}" "$NOTIFICATION/api/v1/notifications/read-all" | json "d['updated']")" || fail "read-all"
[ "$UPDATED" = "$UNREAD" ] || fail "read-all updated $UPDATED, expected $UNREAD"
ok "read-all updated $UPDATED"
[ "$(curl -sf "${auth[@]}" "$NOTIFICATION/api/v1/notifications/unread-count" | json "d['count']")" = "0" ] || fail "unread-count is not 0 after read-all"
ok "unread-count = 0"
OTHER_TOKEN="$B2_TOKEN"
OTHER_UNREAD="$(curl -sf -H "Authorization: Bearer $OTHER_TOKEN" "$NOTIFICATION/api/v1/notifications/unread-count" | json "d['count']")" || fail "unread-count of customer2"
OTHER_LIST="$(curl -sf -H "Authorization: Bearer $OTHER_TOKEN" "$NOTIFICATION/api/v1/notifications?page=0&size=50")" || fail "list of customer2"
grep -q "$BOOKING_ID" <<<"$OTHER_LIST" && fail "another user sees this booking's notification"
ok "another user does not see it (isolation); customer2 has $OTHER_UNREAD unread of its own"

# ---- 9. shutdown with the stream open ----
if [ "$TARGET" = k8s ]; then
  say "8b. Memory of the pods (cgroup of each container, after the purchase flow)"
  for workload in deployment/catalog deployment/booking deployment/notification deployment/keycloak pod/postgres-0 pod/rabbitmq-0; do
    mem="$(MSYS_NO_PATHCONV=1 "${KUBECTL[@]}" exec "$workload" -- cat /sys/fs/cgroup/memory.current 2>/dev/null)" || mem=""
    [ -n "$mem" ] && echo "   $workload: $((mem / 1048576)) MiB"
  done
  say "9. Delete the notification pod with a stream still open (limit 30 s = 5 s preStop + 20 s shutdown phase + margin)"
  [ -n "$SSE_PID" ] && kill "$SSE_PID" 2>/dev/null
  wait "$SSE_PID" 2>/dev/null
  SSE_PID=""
  POD="$("${KUBECTL[@]}" get pod -l app=notification -o jsonpath='{.items[0].metadata.name}')" || fail "find the notification pod"
  SHUT_TOKEN="$(token customer1 customer1_dev)" || fail "token for the shutdown stream"
  curl -sN -H "Authorization: Bearer $SHUT_TOKEN" -H "Accept: text/event-stream" "$NOTIFICATION/api/v1/notifications/stream" >"$RUN/sse-shutdown.out" 2>"$RUN/sse-shutdown.err" &
  SSE_PID=$!
  until_ok "the stream is open through the ingress" 20 grep -q "stream open" "$RUN/sse-shutdown.out"
  "${KUBECTL[@]}" logs -f "$POD" >"$RUN/notification-pod.log" 2>&1 &
  LOGS_PID=$!
  start=$(date +%s.%N)
  "${KUBECTL[@]}" delete pod "$POD" --wait=true >/dev/null || fail "kubectl delete pod"
  elapsed=$(python -c "print(round($(date +%s.%N) - $start, 1))")
  echo "   the pod took ${elapsed} s to go away"
  python -c "import sys; sys.exit(0 if $elapsed < 30 else 1)" || fail "the pod did not stop within 30 s (${elapsed} s)"
  ok "the pod stopped within the limit (30 s)"
  wait "$SSE_PID"
  SSE_RC=$?
  SSE_PID=""
  echo "   curl -N exit code: $SSE_RC (0 = the response ended cleanly through the ingress; 18 or 56 = it was cut)"
  [ "$SSE_RC" = "0" ] || fail "the stream did not end cleanly (curl exit $SSE_RC): $(cat "$RUN/sse-shutdown.err")"
  ok "the stream ended cleanly"
  echo "   --- shutdown lines of the pod log ---"
  grep -iE "graceful|Commencing|shutdown|Stopping" "$RUN/notification-pod.log" | tail -8 | cut -c1-240 | sed 's/^/   | /'
  "${KUBECTL[@]}" rollout status deployment/notification --timeout=120s >/dev/null || fail "the replacement pod did not become ready"
  ok "the replacement pod is ready (Recreate: one instance, never two)"
  say "SMOKE PASSED (k8s)"
  echo "transcript: $TRANSCRIPT"
  exit 0
fi
if [ "$TARGET" = compose ]; then
  say "8b. Memory of the containers (docker stats, after the purchase flow)"
  mapfile -t CONTAINER_IDS < <("${FULL[@]}" ps -q)
  docker stats --no-stream --format '   {{.Name}}: {{.MemUsage}} ({{.MemPerc}})' "${CONTAINER_IDS[@]}"
  say "9. docker stop with a stream still open (limit 10 s)"
  [ -n "$SSE_PID" ] && kill "$SSE_PID" 2>/dev/null
  wait "$SSE_PID" 2>/dev/null
  SSE_PID=""
  SHUT_TOKEN="$(token customer1 customer1_dev)" || fail "token for the shutdown stream"
  curl -sN -H "Authorization: Bearer $SHUT_TOKEN" -H "Accept: text/event-stream" "$NOTIFICATION/api/v1/notifications/stream" >"$RUN/sse-shutdown.out" 2>"$RUN/sse-shutdown.err" &
  SSE_PID=$!
  until_ok "the stream is open on the container" 20 grep -q "stream open" "$RUN/sse-shutdown.out"
  start=$(date +%s.%N)
  docker stop -t 30 "$("${FULL[@]}" ps -q notification)" >/dev/null || fail "docker stop"
  elapsed=$(python -c "print(round($(date +%s.%N) - $start, 1))")
  echo "   docker stop took ${elapsed} s"
  python -c "import sys; sys.exit(0 if $elapsed < 10 else 1)" || fail "notification did not stop within 10 s (${elapsed} s)"
  ok "the container stopped within the limit (10 s)"
  wait "$SSE_PID"
  SSE_RC=$?
  SSE_PID=""
  echo "   curl -N exit code: $SSE_RC (0 = the server ended the response cleanly; 18 or 56 = it was cut)"
  [ "$SSE_RC" = "0" ] || fail "the stream did not end cleanly (curl exit $SSE_RC): $(cat "$RUN/sse-shutdown.err")"
  ok "the stream ended cleanly"
  echo "   exit code of the container: $(docker inspect -f '{{.State.ExitCode}}' "$("${FULL[@]}" ps -aq notification)") (143 = 128+15: the JVM ended on SIGTERM after its shutdown hooks; 137 would be SIGKILL)"
  echo "   --- shutdown lines of the log ---"
  "${FULL[@]}" logs notification 2>&1 | grep -iE "graceful|Commencing|shutdown|Stopping" | tail -8 | cut -c1-240 | sed 's/^/   | /'
  say "SMOKE PASSED (compose)"
  echo "transcript: $TRANSCRIPT"
  exit 0
fi

# ---- 9 (jars). real SIGTERM, under WSL ----
if ! wsl.exe -d Ubuntu -e bash -c 'test -x "$HOME/eventhub-jre/bin/java"' >/dev/null 2>&1; then
  say "9. SKIPPED: no WSL (Ubuntu) with a JRE in ~/eventhub-jre; see docs/smoke/README.md"
  say "SMOKE PASSED (steps 1-8; step 9 skipped)"
  echo "transcript: $TRANSCRIPT"
  exit 0
fi
say "9. SIGTERM to notification-service with a stream still open"
# Windows has no SIGTERM: the service is restarted under a Linux JVM in WSL (see wsl-service.sh).
[ -n "$SSE_PID" ] && kill "$SSE_PID" 2>/dev/null
wait "$SSE_PID" 2>/dev/null
SSE_PID=""
# PID_notification_service is set by start_service through eval.
# shellcheck disable=SC2154
taskkill //PID "$PID_notification_service" //T //F >/dev/null 2>&1
until_ok "the Windows notification-service released its port" 30 bash -c '! curl -sf -o /dev/null --max-time 2 http://localhost:8084/actuator/health'
# Git Bash would rewrite the /mnt/... arguments of wsl.exe as Windows paths.
wsl() { MSYS_NO_PATHCONV=1 wsl.exe -d Ubuntu "$@"; }
WSL_SH="$(wsl -e wslpath -a "$(cygpath -m "$HERE/wsl-service.sh")" | tr -d '\r')"
WSL_JAR="$(wsl -e wslpath -a "$(cygpath -m "$ROOT/services/notification-service/target/notification-service-0.1.0-SNAPSHOT.jar")" | tr -d '\r')"
WSL_LOG="$(wsl -e wslpath -a "$(cygpath -m "$RUN/notification-wsl.log")" | tr -d '\r')"
wsl -e bash "$WSL_SH" start "$WSL_JAR" "$WSL_LOG" >/dev/null 2>&1 || fail "start notification-service under WSL"
until_ok "notification-service under WSL is ready" 120 curl -sf "http://localhost:8084/actuator/health/readiness"
SHUT_TOKEN="$(token customer1 customer1_dev)" || fail "token for the shutdown stream"
curl -sN -H "Authorization: Bearer $SHUT_TOKEN" -H "Accept: text/event-stream"   "$NOTIFICATION/api/v1/notifications/stream" >"$RUN/sse-shutdown.out" 2>"$RUN/sse-shutdown.err" &
SSE_PID=$!
until_ok "the stream is open on the WSL instance" 20 grep -q "stream open" "$RUN/sse-shutdown.out"
STOP_OUT="$(wsl -e bash "$WSL_SH" term "$WSL_LOG" 10 | tr -d '\r')"
echo "   SIGTERM: $STOP_OUT"
case "$STOP_OUT" in
  EXITED*) ok "the process exited within the limit (10 s)" ;;
  *) fail "notification-service did not exit within 10 s: $STOP_OUT" ;;
esac
wait "$SSE_PID"
SSE_RC=$?
SSE_PID=""
echo "   curl -N exit code: $SSE_RC (0 = the server ended the response cleanly; 18 or 56 = it was cut)"
[ "$SSE_RC" = "0" ] || fail "the stream did not end cleanly (curl exit $SSE_RC): $(cat "$RUN/sse-shutdown.err")"
ok "the stream ended cleanly"
echo "   --- shutdown lines of the log ---"
grep -iE "graceful|Commencing|shutdown|Stopping" "$RUN/notification-wsl.log" | tail -8 | cut -c1-240 | sed 's/^/   | /'

say "SMOKE PASSED"
echo "transcript: $TRANSCRIPT"
