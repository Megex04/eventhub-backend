#!/usr/bin/env bash
# Proves that the services validate the token issuer (`iss`) and not only its signature.
# Needs docker-compose.full.yml up. Tokens never leave the shell variables / the container: only `iss` and HTTP codes are printed.
#   A) token requested from the host (iss = http://localhost:8080/...)       -> 200
#   B) token requested inside the network (iss = http://keycloak:8080/...)   -> 401 (valid signature, wrong issuer)
set -uo pipefail
cd "$(dirname "$0")/../.."
export MSYS_NO_PATHCONV=1
COMPOSE=(docker compose -f docker-compose.full.yml)
REALM=/realms/eventhub/protocol/openid-connect/token
USER_NAME=${SMOKE_USER:-customer1}
USER_PASS=${SMOKE_PASS:-customer1_dev}
failures=0
check() { # name expected actual
  if [ "$2" = "$3" ]; then echo "ok:   $1 -> HTTP $3"; else echo "FAIL: $1 -> HTTP $3 (expected $2)" >&2; failures=$((failures + 1)); fi
}
claim_iss() { cut -d. -f2 | tr '_-' '/+' | { base64 -d 2>/dev/null || true; } | sed -n 's/.*"iss":"\([^"]*\)".*/\1/p'; }

# A) token from outside the network.
outside=$(curl -sf -X POST "http://localhost:8080${REALM}" -d grant_type=password -d client_id=eventhub-web \
  -d "username=${USER_NAME}" -d "password=${USER_PASS}" | sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p')
[ -n "$outside" ] || { echo "FAIL: no token from the host" >&2; exit 1; }
echo "iss of the outside token: $(printf '%s' "$outside" | claim_iss)"
for target in "notification 8084 /api/v1/notifications/unread-count"; do
  set -- $target
  code=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer ${outside}" "http://localhost:$2$3")
  check "outside token on $1" 200 "$code"
done
code=$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:8084/api/v1/notifications/unread-count")
check "no token on notification" 401 "$code"

# B) token requested inside the network, used from inside as well (it never reaches the host).
inside=$("${COMPOSE[@]}" exec -T notification sh -c '
  token=$(curl -sf -X POST "http://keycloak:8080'"${REALM}"'" -d grant_type=password -d client_id=eventhub-web \
    -d "username='"${USER_NAME}"'" -d "password='"${USER_PASS}"'" | sed -n "s/.*\"access_token\":\"\([^\"]*\)\".*/\1/p")
  [ -n "$token" ] || { echo "NOTOKEN"; exit 0; }
  iss=$(printf "%s" "$token" | cut -d. -f2 | tr "_-" "/+" | { base64 -d 2>/dev/null || true; } | sed -n "s/.*\"iss\":\"\([^\"]*\)\".*/\1/p")
  code=$(curl -s -o /dev/null -w "%{http_code}" -H "Authorization: Bearer $token" http://localhost:8084/api/v1/notifications/unread-count)
  echo "$iss $code"')
[ "$inside" != "NOTOKEN" ] || { echo "FAIL: no token from inside the network" >&2; exit 1; }
echo "iss of the inside token:  ${inside% *}"
check "inside token on notification" 401 "${inside##* }"

[ "$failures" -eq 0 ] && echo "ISS CHECK PASSED" || { echo "ISS CHECK FAILED ($failures)" >&2; exit 1; }
