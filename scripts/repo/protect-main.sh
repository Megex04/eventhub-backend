#!/usr/bin/env bash
# Configures the repository settings that CLAUDE.md asks for. It is run by the OWNER, not by CI nor by an agent:
# it needs a token with admin rights on the repository (`gh auth login` as the owner).
#
# Usage: scripts/repo/protect-main.sh            show what it will send and ask before applying
#        DRY_RUN=1 scripts/repo/protect-main.sh  show only, change nothing
#        YES=1 scripts/repo/protect-main.sh      apply without asking
#   REQUIRED_CHECKS  space-separated job names (default: verify contracts images lint-workflows k8s-e2e)
#
# Idempotent: it updates the ruleset called "main" if it exists and creates it otherwise. It never prints a token.
set -euo pipefail

repo=$(gh repo view --json nameWithOwner --jq .nameWithOwner)
visibility=$(gh repo view --json visibility --jq .visibility)
[ "$visibility" = "PUBLIC" ] || { echo "The repository is $visibility: CLAUDE.md requires it public (cost 0). Stopping." >&2; exit 1; }

checks=""
for name in ${REQUIRED_CHECKS:-verify contracts images lint-workflows k8s-e2e}; do
  checks="${checks:+$checks,}{\"context\":\"${name}\"}"
done

ruleset=$(cat <<JSON
{
  "name": "main",
  "target": "branch",
  "enforcement": "active",
  "conditions": { "ref_name": { "include": ["~DEFAULT_BRANCH"], "exclude": [] } },
  "bypass_actors": [],
  "rules": [
    { "type": "deletion" },
    { "type": "non_fast_forward" },
    { "type": "pull_request", "parameters": {
        "required_approving_review_count": 0,
        "dismiss_stale_reviews_on_push": false,
        "require_code_owner_review": false,
        "require_last_push_approval": false,
        "required_review_thread_resolution": false,
        "allowed_merge_methods": ["merge"] } },
    { "type": "required_status_checks", "parameters": {
        "strict_required_status_checks_policy": false,
        "required_status_checks": [${checks}] } }
  ]
}
JSON
)

echo "Repository: ${repo} (${visibility})"
echo "1. Ruleset 'main' (PR required, merge commit only, no force-push, no deletion, required checks: ${REQUIRED_CHECKS:-verify contracts images lint-workflows k8s-e2e})"
echo "2. Actions: default workflow token read-only; Actions cannot approve pull requests"
echo "3. Secret scanning and push protection enabled"
if [ "${DRY_RUN:-0}" = "1" ]; then echo "$ruleset"; exit 0; fi
if [ "${YES:-0}" != "1" ]; then
  read -r -p "Apply to ${repo}? [y/N] " answer
  [ "$answer" = "y" ] || { echo "Nothing changed."; exit 0; }
fi

id=$(gh api "repos/${repo}/rulesets" --jq '.[] | select(.name == "main") | .id' | head -n 1)
if [ -n "$id" ]; then
  echo "$ruleset" | gh api -X PUT "repos/${repo}/rulesets/${id}" --input - --jq '"ruleset updated: id \(.id)"'
else
  echo "$ruleset" | gh api -X POST "repos/${repo}/rulesets" --input - --jq '"ruleset created: id \(.id)"'
fi

gh api -X PUT "repos/${repo}/actions/permissions/workflow" -f default_workflow_permissions=read -F can_approve_pull_request_reviews=false
echo "workflow permissions: read-only"

gh api -X PATCH "repos/${repo}" --input - --jq '"security_and_analysis updated"' <<'JSON'
{ "security_and_analysis": {
    "secret_scanning": { "status": "enabled" },
    "secret_scanning_push_protection": { "status": "enabled" } } }
JSON
echo "Done. Check: Settings > Rules > Rulesets."
