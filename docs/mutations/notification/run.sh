#!/usr/bin/env bash
# Applies each mutation patch of this folder to notification-service (or to the libs/contract-testing
# it uses), runs its test suite and the library's, reports which tests broke, and puts the code back. A mutation that breaks nothing means the suite cannot
# see that bug: the script then exits 1. Same idea as docs/mutations/run.sh (booking-service).
#
#   docs/mutations/notification/run.sh            # every mutation
#   docs/mutations/notification/run.sh 01         # only the one whose file name starts with 01
#   docs/mutations/notification/run.sh --check    # only checks that every patch still applies
#
# A mutation with a line in families.conf runs only its family of tests (unit | integration); one
# without runs the whole module. A measurement that exceeds MUTATION_TIMEOUT (900 s) is reported as
# CUELGUE and counts as a survivor.
#
# --check is cheap (no build) and fails loudly if a patch no longer applies, which happens when
# the code around it changes. Run it when closing each milestone.
#
# Needs Docker (the integration tests added in later milestones use Testcontainers) and a clean
# working tree: it refuses to start otherwise, so it can never swallow your changes.
set -uo pipefail

cd "$(dirname "$0")/../../.." || exit 1

if [ "${1:-}" = "--check" ]; then
  broken=0
  total=0
  for patch in docs/mutations/notification/*.patch; do
    total=$((total + 1))
    if ! git apply --check "$patch" 2>/dev/null; then
      echo "BROKEN: $patch does not apply to the current code" >&2
      broken=$((broken + 1))
    fi
  done
  if [ "$broken" -ne 0 ]; then
    echo "$broken of $total mutation patches do not apply: regenerate them before closing the milestone." >&2
    exit 1
  fi
  echo "All $total mutation patches apply."
  exit 0
fi

SERVICE=services/notification-service
REPORTS=$SERVICE/target
# The patches of the conformance check live in this library: its tests count too.
LIB_REPORTS=libs/contract-testing/target
FAMILIES=docs/mutations/notification/families.conf
# Seconds one measurement may take before it is called a hang (CUELGUE) and stopped.
MEASURE_TIMEOUT=${MUTATION_TIMEOUT:-900}

if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "The working tree has uncommitted changes; commit or stash them first." >&2
  exit 2
fi

survivors=0
applied=""

# Always put the code back, whatever happens: the suite failing, Ctrl+C, kill, or an error here.
restore() {
  if [ -n "$applied" ]; then
    # Only ever undo the patch itself. There is no fallback to git checkout: it would throw away
    # every uncommitted change of the files it names, which is how a hand-reverted patch once took
    # a milestone's work with it. If the patch is not (or no longer) applied, say so and stop there.
    if git apply -R --check "$applied" 2>/dev/null; then
      git apply -R "$applied"
    else
      echo "WARNING: $applied is not applied, or the code around it changed: nothing was reverted. Look at git status." >&2
    fi
    applied=""
  fi
}
trap restore EXIT
trap 'restore; exit 130' INT TERM
printf '| Mutation | Failing tests | Test classes that notice |\n|---|---|---|\n'

for patch in docs/mutations/notification/${1:-}*.patch; do
  name=$(basename "$patch" .patch)
  git apply "$patch" && applied="$patch" || { echo "| $name | patch does not apply | |"; survivors=$((survivors + 1)); continue; }

  rm -rf "$REPORTS/surefire-reports" "$REPORTS/failsafe-reports" \
         "$LIB_REPORTS/surefire-reports" "$LIB_REPORTS/failsafe-reports"
  # Only the family of tests that can see this mutation (families.conf), when it has one: a full
  # suite per mutation is slow and, on a tight machine, how a measurement turns into a hang.
  family=()
  family_line=$(grep -E "^${name%%-*}[[:space:]]" "$FAMILIES" 2>/dev/null | head -1 || true)
  if [ -n "$family_line" ]; then
    unit=$(echo "$family_line" | awk -F'|' '{print $1}' | sed -E 's/^[0-9]+[[:space:]]+//; s/[[:space:]]+$//')
    it=$(echo "$family_line" | awk -F'|' '{print $2}' | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//')
    # MoneyTest keeps the domain-tests execution of the pom, which fails when it finds no test.
    family=("-Dtest=MoneyTest,${unit}" "-Dit.test=${it:-NoSuchIT}"
            -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false)
  fi

  # Two ceilings: the forked test JVM is killed by Maven after 10 minutes (so no JVM is left behind),
  # and the whole measurement by timeout after 15. A mutation that makes a test wait for ever is a
  # finding to follow up, not a reason to keep the machine busy for an hour.
  log=$(timeout -k 30 "$MEASURE_TIMEOUT" ./mvnw -B -pl $SERVICE -am verify "${family[@]}" \
        -Dsurefire.timeout=600 -Dfailsafe.timeout=600 \
        -Dmaven.test.failure.ignore=true -Dspotless.check.skip=true -Djacoco.skip=true 2>&1)
  status=$?

  if [ "$status" -eq 124 ] || [ "$status" -eq 137 ] || grep -q "There was a timeout or other error in the fork" <<<"$log"; then
    echo "| $name | CUELGUE | the measurement exceeded its time limit: follow it up, and look for java processes left behind |"
    survivors=$((survivors + 1))
  elif grep -q "COMPILATION ERROR" <<<"$log"; then
    echo "| $name | does not compile | |"
    survivors=$((survivors + 1))
  else
    failing=$(cat "$REPORTS"/surefire-reports/*.txt "$REPORTS"/failsafe-reports/*.txt \
        "$LIB_REPORTS"/surefire-reports/*.txt 2>/dev/null \
      | grep -E '^Tests run:.*(Failures|Errors)' \
      | sed -E 's/.*Failures: ([0-9]+), Errors: ([0-9]+).*/\1 \2/' \
      | awk '{ n += $1 + $2 } END { print n + 0 }')
    classes=$(grep -lE 'Failures: [1-9]|Errors: [1-9]' "$REPORTS"/surefire-reports/*.txt \
      "$REPORTS"/failsafe-reports/*.txt "$LIB_REPORTS"/surefire-reports/*.txt 2>/dev/null \
      | xargs -n1 basename 2>/dev/null | sed -E 's/\.txt$//; s/.*\.//' | sort -u | paste -sd, -)
    echo "| $name | $failing | ${classes:-none} |"
    [ "$failing" -eq 0 ] && survivors=$((survivors + 1))
  fi

  restore
done

if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "WARNING: the tree is not clean after the run." >&2
fi
[ "$survivors" -eq 0 ] || { echo "$survivors mutation(s) survived." >&2; exit 1; }
