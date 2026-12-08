---
name: review-teammate-pr
description: Use to review a teammate's Roamigo pull request. Enforces the green-CI gate on the current head, reviews with the team checklist and posts comments in English.
---
<!-- AI assistance was used for implementation support. -->
# Review a teammate's pull request

Prepare the review, but the person who approves owns it. Only post when the user asked for a review to be posted.

1. **Gate first.** Run `.github/scripts/pr-gate.sh <pr>`. If it exits non-zero, stop: do not approve and do not comment until every check passes on the current head. Tell the user which check is red or pending.
2. Note the head SHA from the script. Right before posting, run the gate again; if the head changed, restart, because the earlier review is stale.
3. Read the linked issue, then the diff **and the code around it**. Check each claim in the description and each acceptance criterion. Use [docs/review-checklist.md](../../../docs/review-checklist.md).
4. For anything the UI restricts, check the backend refuses it too (rules, callables).
5. Run the changed tests locally if they are cheap, and say which.
6. Write in English, about the code and not the author. Prefix each remark **Important**, **Question** or **Nitpick**, and put it on the line it concerns. Keep the summary to the verdict.
7. Approve only when you understand the change and nothing **Important** remains. Otherwise request changes.
8. Never push to, retarget, close or edit the teammate's pull request.
9. After posting, re-run the gate: if a new push arrived, say the review applies to the earlier head.
