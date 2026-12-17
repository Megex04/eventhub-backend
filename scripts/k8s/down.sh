#!/usr/bin/env bash
# Destroys the local kind cluster (data and secrets included).
set -euo pipefail
cd "$(dirname "$0")/../.."
cluster=eventhub
if [ -n "${KIND:-}" ]; then kind_bin=$KIND
elif command -v kind > /dev/null; then kind_bin=kind
elif [ -x .tools/kind.exe ]; then kind_bin=.tools/kind.exe
else echo "kind not found: see k8s/README.md" >&2; exit 2
fi
"$kind_bin" delete cluster --name "$cluster"
