#!/usr/bin/env bash
# Redacts anything shaped like a JWT in the text files under the given directories, then scans again.
# Exits 1 if a match survives: the caller must not upload those files.
#
# The pattern wants three dot-separated segments and no letter in front of `eyJ`. A bare `eyJ[A-Za-z0-9_-]{10,}`
# also matches class names such as `SingleKeyJWSKeySelector` in the JaCoCo pages ("Key" + "J..."), which blocked
# the first real CI run.
#
#   scripts/ci/redact-jwt.sh <dir>...
set -euo pipefail

JWT_RE='(^|[^A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]*'

[ "$#" -gt 0 ] || exit 0

while IFS= read -r file; do
  sed -E -i "s/${JWT_RE}/\1[REDACTED-JWT]/g" "$file"
  echo "redacted a token-like string in: $file"
done < <(grep -rIlE "$JWT_RE" "$@" || true)

left=$(grep -rIlE "$JWT_RE" "$@" || true)
if [ -n "$left" ]; then
  echo "::error::A token-like string survived redaction; these files will not be uploaded:"
  echo "$left"
  exit 1
fi
