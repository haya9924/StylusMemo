#!/usr/bin/env bash
# Wait for the latest GitHub Actions run of this repository to finish.
#
# Why this script exists: an agent/CI loop must never block on one long `sleep`. Long blocking
# shell calls get aborted (tool-level timeout, or an incoming message cancels the running tool),
# which looks like "the command is stuck at running bash" and loses the work in flight.
#
# Instead of one long sleep, poll briefly and repeat. Every call returns within ~60s.
#
#   scripts/wait-ci.sh              # wait for the newest run of the current branch
#   scripts/wait-ci.sh <run-id>     # wait for a specific run
#   WAIT_CI_MAX=1800 scripts/wait-ci.sh
#
# Exit codes: 0 = success, 1 = failed, 2 = timed out / unknown, 3 = no run found.
set -uo pipefail

run_id="${1:-}"
deadline=$(( $(date +%s) + ${WAIT_CI_MAX:-1500} ))

if [ -z "$run_id" ]; then
    run_id=$(gh run list --limit 1 --json databaseId --jq '.[0].databaseId' 2>/dev/null || true)
fi
if [ -z "$run_id" ]; then
    echo "no CI run found" >&2
    exit 3
fi
echo "watching run $run_id"

while :; do
    read -r status conclusion < <(gh run view "$run_id" \
        --json status,conclusion --jq '"\(.status) \(.conclusion)"' 2>/dev/null)
    echo "$(date +%H:%M:%S) status=$status conclusion=${conclusion:-none}"
    case "$status" in
        completed)
            if [ "$conclusion" = "success" ]; then exit 0; else exit 1; fi
            ;;
    esac
    if [ "$(date +%s)" -ge "$deadline" ]; then
        echo "timed out waiting for run $run_id (still $status)" >&2
        exit 2
    fi
    sleep 20
done
