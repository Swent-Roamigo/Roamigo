#!/usr/bin/env bash
# AI assistance was used for implementation support.
#
# Exits 0 only when the expected checks have all reported, finished and passed on the CURRENT head
# of a pull request. Used before approving, and before marking a draft ready.
#
# A rollup that holds only the checks that happened to register first (for example the priority
# label) is NOT ready: the required checks must be present, not just free of failures.
#
# Usage: pr-gate.sh <pr-number | url | branch | --current> [owner/repo]
#   --current   the pull request of the checked-out branch
#
# Environment: PR_GATE_REQUIRED, a comma-separated list of check names that must be present and
# conclude SUCCESS (default: CI,Priority label,SonarCloud Code Analysis). Other checks may also be
# neutral or skipped. The "CI" job in ci.yml fails when any of
# the build, test and coverage jobs fails, so requiring it covers them.
set -euo pipefail

pr="${1:?usage: pr-gate.sh <pr-number | url | branch | --current> [owner/repo]}"
repo="${2:-}"
if [ "$pr" = "--current" ]; then pr=""; fi

# An empty array breaks `set -u` on bash 3.2 (macOS), so pass optional arguments through ${var:+...}.
json="$(gh pr view ${pr:+"$pr"} ${repo:+-R "$repo"} --json headRefOid,statusCheckRollup,isDraft,number)"

PR_GATE_REQUIRED="${PR_GATE_REQUIRED:-CI,Priority label,SonarCloud Code Analysis}" \
python3 -I - "$json" <<'PY'
import json, os, sys

data = json.loads(sys.argv[1])
head = data["headRefOid"]
rollup = data.get("statusCheckRollup") or []
required = [name.strip() for name in os.environ["PR_GATE_REQUIRED"].split(",") if name.strip()]

# A check run reports a status and a conclusion; a commit status reports a state. A required check
# must be SUCCESS: a skipped or neutral required check proves nothing, so it cannot open the gate.
# Optional checks may also be neutral or skipped.
GOOD = {"SUCCESS", "NEUTRAL", "SKIPPED"}
PASSED = {"SUCCESS"}
bad, pending, reported = [], [], set()
for item in rollup:
    name = item.get("name") or item.get("context") or "?"
    reported.add(name)
    if item.get("__typename") == "StatusContext":
        outcome = item.get("state")
        done = outcome not in ("PENDING", "EXPECTED")
    else:
        outcome = item.get("conclusion")
        done = item.get("status") == "COMPLETED"
    if not done:
        pending.append(name)
    elif outcome not in (PASSED if name in required else GOOD):
        bad.append(f"{name} ({outcome})")

missing = [name for name in required if name not in reported]

print(f"PR #{data.get('number', '?')}  head {head[:8]}  draft={data['isDraft']}  checks={len(rollup)}")
if not rollup:
    print("NOT READY: no checks have reported on this head yet")
    sys.exit(1)
if missing:
    print("NOT READY: required checks have not reported: " + ", ".join(missing))
if pending:
    print("NOT READY: still running: " + ", ".join(pending))
if bad:
    print("NOT READY: failing: " + ", ".join(bad))
if missing or pending or bad:
    sys.exit(1)
print("READY: every required check passed on this head")
PY
