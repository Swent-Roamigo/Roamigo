---
name: open-pr
description: Use to open a Roamigo pull request. Pushes the branch, fills the PR template, links the issue and keeps the PR a draft until CI and Sonar are green on the current head.
---
<!-- AI assistance was used for implementation support. -->
# Open a pull request

Only when the user has asked for a pull request. Never open, edit or close one otherwise.

1. Confirm `./gradlew check` passed on this exact head, and that `self-review` ran.
2. Find the issue. If none fits, ask the user whether to create one. The first line of the description is `Closes #n` (completes the issue) or `Part of #n`.
3. Fill [`.github/pull_request_template.md`](../../../.github/pull_request_template.md): what and why, the changes, the tests and the exact commands run, screenshots for visible changes. State limitations and deploy steps (for example "deploy the function before merging").
4. Screenshots: redact names, emails and other personal data first.
5. **Do not set priority labels.** The `PR priority` check copies them from the issue. If the issue has no priority, comment on the issue asking the team to set it, and tell the user.
6. **Do not paste a coding-session link** or any credential into the title, body, comments or commit messages.
7. End commit messages with the `Co-Authored-By` trailer for the model, and acknowledge AI assistance in the description.
8. Target `main`. Create it as a **draft** (`gh pr create --draft --base main`).
9. **Check the coverage requirement before marking ready.** If the pull request changes Kotlin production code, Sonar's coverage on new code must be at least 95%. A documentation-only or non-Kotlin tooling pull request has no measurable percentage; it still needs the quality gate and the tests that apply.
10. Watch CI with `.github/scripts/pr-gate.sh <pr>`. When it exits 0 (the required checks `CI`, `Priority label` and `SonarCloud Code Analysis` have all reported and passed on the current head), mark the PR ready (`gh pr ready <pr>`). After merging `main` into the branch, wait for green again.
11. If a check is red, fix the cause; do not mark the PR ready.
