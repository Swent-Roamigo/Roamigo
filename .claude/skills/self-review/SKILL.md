---
name: self-review
description: Use after finishing a change and before opening a pull request. Reviews the diff against the Roamigo review checklist with the code-reviewer agent, then fixes real findings and re-verifies.
---
<!-- AI assistance was used for implementation support. -->
# Self-review before the pull request

1. Make sure the diff is committed or staged and `git diff origin/main...HEAD` shows only this task.
2. Start the **`code-reviewer`** agent on that diff. Give it the issue's acceptance criteria. It reads [docs/review-checklist.md](../../../docs/review-checklist.md) and returns findings ranked by severity: *blocking*, *non-blocking*, *nit*.
3. For each finding, verify it against the code before acting. Fix the real ones; for a finding you reject, note why in one line.
4. After any fix, run the narrowest tests that cover it, then `./gradlew check` once at the end. A fix that is not re-tested counts as unreviewed.
5. Check the **coverage of new code** will reach 95%: every new branch (failure, cancellation, empty, refusal) has a test.
6. Write the summary for the pull request: what changed, why, the commands you ran, what you could not run, and anything that needs a deploy or a follow-up.

Continue with the `open-pr` skill.
