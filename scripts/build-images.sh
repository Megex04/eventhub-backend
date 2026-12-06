#!/usr/bin/env bash
# Builds the jars once with Maven and packages the three services as images (local use, Git Bash or Linux).
# Usage: scripts/build-images.sh [catalog booking notification]
set -euo pipefail
cd "$(dirname "$0")/.."

services=("$@")
[ ${#services[@]} -eq 0 ] && services=(catalog booking notification)

./mvnw -B -ntp -q -DskipTests package

revision=$(git rev-parse --short=12 HEAD)
created=$(date -u +%Y-%m-%dT%H:%M:%SZ)
source_url=${IMAGE_SOURCE:-$(git config --get remote.origin.url || echo unknown)}
version=${IMAGE_VERSION:-0.1.0-SNAPSHOT}

for svc in "${services[@]}"; do
  jar=$(cd "services/${svc}-service" && ls target/"${svc}"-service-*.jar | grep -v -e '-sources' -e '\.original' | head -n 1)
  docker build \
    --build-arg "JAR_FILE=${jar}" \
    --build-arg "IMAGE_SOURCE=${source_url}" \
    --build-arg "IMAGE_REVISION=${revision}" \
    --build-arg "IMAGE_VERSION=${version}" \
    --build-arg "IMAGE_CREATED=${created}" \
    -t "eventhub-${svc}:${IMAGE_TAG:-local}" \
    "services/${svc}-service"
done
