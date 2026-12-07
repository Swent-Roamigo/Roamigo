#!/usr/bin/env bash
# AI assistance was used for implementation support.
#
# Tests for pr-gate.sh, the gate that decides whether a pull request may be approved or marked ready.
# A fake `gh` answers with canned JSON, so nothing touches GitHub. Run with:
#   bash .github/scripts/pr-gate.test.sh
set -euo pipefail

gate="$(cd "$(dirname "$0")" && pwd)/pr-gate.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# The fake `gh` prints $FAKE_GH_JSON, or fails when $FAKE_GH_FAIL is set, and records its arguments.
mkdir "$work/bin"
cat > "$work/bin/gh" <<'FAKE'
#!/usr/bin/env bash
echo "$*" > "$FAKE_GH_ARGS"
if [ -n "${FAKE_GH_FAIL:-}" ]; then echo "gh: not found" >&2; exit 1; fi
printf '%s' "$FAKE_GH_JSON"
FAKE
chmod +x "$work/bin/gh"
export FAKE_GH_ARGS="$work/args"
export PATH="$work/bin:$PATH"

failures=0
output=""
status=0
# run_gate <json> [gate arguments...]: runs the gate against a canned answer from `gh`.
run_gate() {
  export FAKE_GH_JSON=$1
  shift
  status=0
  output="$("$gate" "$@" 2>&1)" || status=$?
}
expect() {
  local description=$1 want_status=$2 want_text=$3
  if [ "$status" -eq "$want_status" ] && [[ "$output" == *"$want_text"* ]]; then
    echo "ok   $description"
  else
    echo "FAIL $description: expected status $want_status and '$want_text', got status $status: $output"
    failures=$((failures + 1))
  fi
}

run() { echo "{\"__typename\":\"CheckRun\",\"name\":\"$1\",\"status\":\"$2\",\"conclusion\":\"$3\"}"; }
pr() { echo "{\"headRefOid\":\"0123456789abcdef\",\"isDraft\":false,\"statusCheckRollup\":[$1]}"; }

run_gate "$(pr "$(run build COMPLETED SUCCESS),$(run lint COMPLETED NEUTRAL),$(run sonar COMPLETED SKIPPED)")" 7
expect "success, neutral and skipped checks are ready" 0 "READY: every check passed on this head"

run_gate "$(pr "$(run build COMPLETED SUCCESS),$(run sonar IN_PROGRESS '')")" 7
expect "a running check is not ready" 1 "still running: sonar"

run_gate "$(pr "$(run build COMPLETED FAILURE)")" 7
expect "a failed check is not ready" 1 "failing: build (FAILURE)"

run_gate "$(pr "$(run build COMPLETED CANCELLED)")" 7
expect "a cancelled check is not ready" 1 "failing: build (CANCELLED)"

run_gate "$(pr "$(run build COMPLETED TIMED_OUT)")" 7
expect "a timed-out check is not ready" 1 "failing: build (TIMED_OUT)"

run_gate "$(pr "$(run build IN_PROGRESS ''),$(run lint COMPLETED FAILURE)")" 7
expect "a pending and a failing check are both reported" 1 "still running: build"
expect "the failing check is reported next to the pending one" 1 "failing: lint (FAILURE)"

run_gate "$(pr "")" 7
expect "no checks yet is not ready" 1 "no checks have reported on this head yet"

run_gate '{"headRefOid":"0123456789abcdef","isDraft":true,"statusCheckRollup":null}' 7
expect "a missing check rollup is treated as no checks" 1 "no checks have reported"

status_context() { echo "{\"__typename\":\"StatusContext\",\"context\":\"$1\",\"state\":\"$2\"}"; }
run_gate "$(pr "$(run build COMPLETED SUCCESS),$(status_context ci/legacy SUCCESS)")" 7
expect "a successful commit status is ready" 0 "READY"

run_gate "$(pr "$(status_context ci/legacy PENDING)")" 7
expect "a pending commit status is not ready" 1 "still running: ci/legacy"

run_gate "$(pr "$(status_context ci/legacy EXPECTED)")" 7
expect "an expected commit status is not ready" 1 "still running: ci/legacy"

run_gate "$(pr "$(status_context ci/legacy FAILURE)")" 7
expect "a failed commit status is not ready" 1 "failing: ci/legacy (FAILURE)"

run_gate "$(pr "$(run build COMPLETED SUCCESS)")" 7
expect "the head commit is printed, shortened" 0 "head 01234567"

run_gate "$(pr "$(run build COMPLETED SUCCESS)")" 7 some-org/some-repo
if grep -q -- "-R some-org/some-repo" "$FAKE_GH_ARGS"; then
  echo "ok   an explicit repository is passed to gh"
else
  echo "FAIL an explicit repository is passed to gh: $(cat "$FAKE_GH_ARGS")"
  failures=$((failures + 1))
fi

run_gate "$(pr "$(run build COMPLETED SUCCESS)")" 7
if grep -q -- "-R" "$FAKE_GH_ARGS"; then
  echo "FAIL gh is not given -R without a repository: $(cat "$FAKE_GH_ARGS")"
  failures=$((failures + 1))
else
  echo "ok   gh is not given -R without a repository"
fi

FAKE_GH_FAIL=1 run_gate "" 7
expect "a failing gh never reads as ready" 1 "not found"
if [[ "$output" == *READY* ]]; then
  echo "FAIL a failing gh printed READY"
  failures=$((failures + 1))
fi

run_gate ""
expect "a missing pull request number is refused" 1 "usage: pr-gate.sh"

if [ "$failures" -ne 0 ]; then
  echo "$failures failure(s)"
  exit 1
fi
echo "all pr-gate tests passed"
