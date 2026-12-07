#!/usr/bin/env bash
# AI assistance was used for implementation support.
#
# Exits 0 only when every check on the CURRENT head of a pull request has finished and passed.
# Used before approving or commenting on a review, and before marking a draft ready.
#
# Usage: pr-gate.sh <pr-number> [owner/repo]
set -euo pipefail

pr="${1:?usage: pr-gate.sh <pr-number> [owner/repo]}"
repo="${2:-}"

# An empty array breaks `set -u` on bash 3.2 (macOS), so pass the repository through ${repo:+...}.
json="$(gh pr view "$pr" ${repo:+-R "$repo"} --json headRefOid,statusCheckRollup,isDraft)"

python3 -I - "$json" <<'PY'
import json, sys

data = json.loads(sys.argv[1])
head = data["headRefOid"]
rollup = data.get("statusCheckRollup") or []

# A check run reports a status and a conclusion; a commit status reports a state.
GOOD = {"SUCCESS", "NEUTRAL", "SKIPPED"}
bad, pending = [], []
for item in rollup:
    name = item.get("name") or item.get("context") or "?"
    if item.get("__typename") == "StatusContext":
        outcome = item.get("state")
        done = outcome not in ("PENDING", "EXPECTED")
    else:
        outcome = item.get("conclusion")
        done = item.get("status") == "COMPLETED"
    if not done:
        pending.append(name)
    elif outcome not in GOOD:
        bad.append(f"{name} ({outcome})")

print(f"head {head[:8]}  draft={data['isDraft']}  checks={len(rollup)}")
if not rollup:
    print("NOT READY: no checks have reported on this head yet")
    sys.exit(1)
if pending:
    print("NOT READY: still running: " + ", ".join(pending))
if bad:
    print("NOT READY: failing: " + ", ".join(bad))
if pending or bad:
    sys.exit(1)
print("READY: every check passed on this head")
PY
