<!-- AI assistance was used for implementation support. -->
# Agentic development workflow

The team builds Roamigo with AI coding agents next to people. This page is the pipeline: who does what, in which order, what must be true before a change moves on, and where the agent's instructions come from. It is written so that a newcomer or a fresh agent session can follow it without asking anyone.

The rule behind everything: **a person owns every line that is merged**, whoever or whatever wrote it. The developer reads the diff, can explain it, and answers for it in review.

## Where an agent gets its instructions

An agent should read these before it changes anything, in this order:

1. [AGENTS.md](../AGENTS.md): product scope, architecture, Kotlin conventions, testing, Git and pull request rules, privacy.
2. A nested `AGENTS.md` in the directory it is working in. Today these exist in `app/src/main/java/com/swent/roamigo/model/trip` (trip data and repositories) and `app/src/main/java/com/swent/roamigo/ui/trip/creation` (trip creation). Their rules apply to that directory and add to the root file. When a change reveals a rule that holds for one area, add a nested `AGENTS.md` there rather than growing the root file.
3. The linked issue and its acceptance criteria, and the existing code around the change.
4. [architecture.md](architecture.md), [testing.md](testing.md) and [review-checklist.md](review-checklist.md).

## The pipeline

```mermaid
flowchart LR
  A[Issue with acceptance criteria] --> B[Plan and read the code]
  B --> C[Implement with tests]
  C --> D[Verify locally]
  D --> E[Self-review with the checklist]
  E --> F[Draft pull request]
  F --> G{CI and Sonar green?}
  G -- no --> C
  G -- yes --> H[Ready for review]
  H --> I[Teammate review]
  I -- changes --> C
  I -- approved --> J[Merge into main]
```

### 1. Issue

Work starts from an issue on the [Scrum board](https://github.com/orgs/Swent-Roamigo/projects/1). The issue says what done means (acceptance criteria) and carries the `Priority` field. There is no work without an issue (issues labelled `good first issue` are the place to start): if you want to contribute something that has none (for example a missing test for a date edge), propose it in a new issue first, with acceptance criteria and a priority on the board. If it is unclear or a decision is missing (who may remove a member, what happens to a removed member's votes), settle that with the team *before* writing code, and record the decision in the pull request.

**Asking questions.** Everything goes through GitHub so that anyone can follow it, including a newcomer who is not in the team's chats: comment on the issue about *what* to build, on the pull request about *how*, and open a draft pull request early to get feedback on code. A decision made in a private chat is written back to the issue.

### 2. Plan and read

Read the issue, the code it touches, the tests around it, and the files that depend on it. List the acceptance criteria and check each one against the plan. Decide the smallest change that satisfies them; do not add features, refactors or abstractions the issue does not ask for.

### 3. Implement with tests

- One task, one branch, one focused pull request of roughly 300 production lines. If it is larger, split it into steps that are each useful on their own. Do not drop tests or validation to hit a size.
- Follow the architecture in [AGENTS.md](../AGENTS.md): `FeatureRoute -> FeatureScreen`, repositories behind interfaces, user-facing text in string resources.
- Write the test for the behaviour, including a failure case, with the code. See [testing.md](testing.md).
- If the backend must refuse something, the rule or callable is part of the change, not a follow-up.

### 4. Verify locally

Run `./gradlew check`. For rules or functions, run the emulator tests. Run the app on an emulator or device for anything visible and look at it, including landscape and a small display. Only claim what you ran, and say what you could not run.

### 5. Self-review

Before opening the pull request, review your own diff with [review-checklist.md](review-checklist.md). An agent should do this as a separate pass over the finished diff with fresh eyes, at a high level of effort, and report findings by severity. Fix real problems, then re-run the checks. A fix can change behaviour, so a fix that is not re-tested counts as unreviewed.

What this pass has repeatedly caught, and is worth looking for specifically:

- a rule the UI enforces but the backend does not (for example, a removed member who can rejoin through an old invite link);
- a message or label that is only true in some states;
- an action that stays enabled while it is already running;
- state that is stale after a failure or a cancellation;
- a test that passes even when the change is removed.

### 6. Pull request

Use [`.github/pull_request_template.md`](../.github/pull_request_template.md).

- First line `Closes #123` if the pull request completes the issue, otherwise `Part of #123`. The `PR priority` check copies the issue's priority into a `P0`/`P1`/`P2` label. **Never set or guess a priority label by hand**; if the issue has no priority, say so in a comment on the issue and wait for the team to set it.
- Explain what changed and why, list the tests and the commands you ran, state limitations and anything that needs a follow-up (for example "the function must be deployed before this works").
- Add screenshots for visible changes, with Figma next to the app when a frame exists. Redact names, emails and other personal data first.
- Acknowledge AI assistance in the description and, in the commit trailer, as `Co-Authored-By`. Do not paste private session links or credentials.
- Target `main`. Prefer independent pull requests over stacks of pull requests that build on each other; if two touch the same lines, say so in both descriptions so whoever merges second knows to merge `main` in.
- Open the pull request as a **draft** while CI is running or failing. Mark it ready for review only when every check, including the Sonar quality gate and 95% coverage on new code, is green on the current head. After pulling `main` into the branch, wait for CI again.

### 7. Review

Reviewing a teammate's pull request follows [review-checklist.md](review-checklist.md). In short:

- Do not review or approve until all checks pass on the current head; check again right before approving and after any new push.
- Read the diff and the code around it. Check each claim in the description against the code, and each acceptance criterion against the issue.
- Mark remarks blocking or non-blocking, comment on the line, write in English, and stay respectful.
- Review within a day. Approve only what you understand.

An agent may prepare a review, but the person who approves owns it.

### 8. Merge

At least one teammate approves and the required checks pass. Merging goes through GitHub's merge queue: **Merge when ready** adds the pull request to the queue, which runs `CI` again on the pull request combined with the current `main` and the pull requests ahead of it, then merges it if that run passes. The branch does not need to be up to date with `main` first; merge `main` in only to resolve a conflict. Closed issues move to their completion sprint automatically (`sync-done-sprint.yml`).

## The tooling behind the pipeline

The steps above are not only advice. The repository carries the tooling, so any Claude Code session that opens it follows the same pipeline.

| Piece | Where | What it does |
|---|---|---|
| Entry point | `CLAUDE.md` | Loads `AGENTS.md` and tells the agent which skill to use for which task. |
| `implement-task` | `.claude/skills/implement-task` | Steps 1 to 4: read, settle open decisions, implement the smallest change with tests, verify. |
| `self-review` | `.claude/skills/self-review` | Step 5: runs the `code-reviewer` agent on the diff, verifies each finding, re-tests fixes, checks coverage of new code. |
| `open-pr` | `.claude/skills/open-pr` | Step 6: template, issue link, no priority labels, no session links, draft until green. |
| `review-teammate-pr` | `.claude/skills/review-teammate-pr` | Step 7: gate first, checklist, comment prefixes, stale-review check. |
| `add-callable` | `.claude/skills/add-callable` | The recipe for a Cloud Function: function, rules, Android service, emulator tests for the allowed *and* refused case, deploy note. |
| `code-reviewer` | `.claude/agents/code-reviewer.md` | A reviewer with fresh context that is told never to edit, push or post. Returns findings with a concrete failing scenario, ranked by severity. Read-only is an **instruction**, not an enforced permission: the agent keeps `Bash` for `git` inspection and running tests. |
| `pr-gate.sh` | `.github/scripts/pr-gate.sh` | `pr-gate.sh <pr \| url \| branch \| --current> [owner/repo]` exits 0 only when the **required** checks (`CI`, `Priority label`, `SonarCloud Code Analysis`) have all reported, finished and passed on the current head. A rollup holding only the checks that registered first is not ready. |
| `guard.py` | `.claude/hooks/guard.py`, wired in `.claude/settings.json` | Runs before every shell command and refuses the rules that must never be broken (below). |

### What the guard refuses

| Command | Why |
|---|---|
| `git push` to `main`, including a bare `git push` or `git push origin HEAD` while `main` is checked out, `--all`, `--mirror`, or plain `--force` | All changes go through reviewed pull requests; use `--force-with-lease` on your own branch. |
| `git add` of `google-services.json`, `local.properties`, `firebase.local.json`, `.env`, service accounts, by name or through `git add .`, `-A` or `-u` when they are not git-ignored; and `git commit` with one staged | Secrets and local setup never enter the repository. The guard reads the real repository state, not only the words of the command. |
| `gh pr edit/create` with `P0`, `P1` or `P2` labels | The `PR priority` check sets them from the issue. |
| Any command containing a coding-session link | Private links stay out of commits, pull requests and comments. |
| `gh pr review --approve` while a required check is missing, pending or failing on the current head | The review gate, enforced by running `pr-gate.sh` for the exact pull request: the number, URL or branch you name, the `-R` repository, or the current branch's pull request when none is named. A green pull request goes through. |
| `gh pr close`, `merge`, `reopen` | Only a person decides this, and only when asked. |

The guard is a precaution against accidental agent actions. It is **not** a security boundary and does not replace branch protection, secret scanning or permission settings, and it does not parse every possible shell construct. It has its own tests, which run against temporary Git repositories: `python3 -m unittest discover -s .claude/hooks`. The gate has `bash .github/scripts/pr-gate.test.sh`. Both run in CI.

### Using it with another agent (Codex and others)

The pipeline is agent-independent in what matters; only the automation is Claude Code specific.

| | Any agent | Claude Code only |
|---|---|---|
| Rules | `AGENTS.md` (the file Codex and most agents read), nested `AGENTS.md` files | `CLAUDE.md` imports `AGENTS.md` |
| Procedure | This page and `docs/review-checklist.md`, followed step by step; the skills' Markdown (`.claude/skills/*/SKILL.md`) reads as a plain runbook | Skills are discovered and offered automatically; the `code-reviewer` agent runs as a subagent |
| Review gate | `.github/scripts/pr-gate.sh` is a plain script: run it yourself before approving | Run for you by the hook |
| Guard against forbidden commands | **Not enforced.** The agent and its operator must follow the list above by hand | `.claude/hooks/guard.py` refuses them |

With another agent: tell it to read `AGENTS.md` and `docs/agentic-workflow.md` first, to use the matching `SKILL.md` as its checklist for the task, to run `pr-gate.sh` before any approval, and to run `./gradlew check` and the script tests itself. Branch protection and CI remain the real enforcement for everyone.

### Using it

Open the repository in Claude Code and describe the task ("implement #123"). The agent reads `CLAUDE.md`, picks `implement-task`, hands over to `self-review`, and uses `open-pr` when you ask for a pull request. To review a teammate's pull request say "review #456": the agent runs the gate first and stops if CI is not green. Other agent tools can read the same rules from `AGENTS.md`, `docs/review-checklist.md` and the skills' Markdown.

## Rules that apply to every step

- **Scope.** Do not introduce unrelated features. Do not refactor beyond the task.
- **Privacy.** Trip data, locations and photos stay available to trip members only. Location sharing stays optional and visible.
- **No live billable calls by default.** Tests use fakes or emulators.
- **Never commit** `google-services.json`, `local.properties`, tokens, a `firebase.local.json` port override, or a personal email.
- **Backend changes need deploys.** A new or changed Cloud Function does nothing until `firebase deploy --only functions`; say so in the pull request.
- **Check before you push.** `git status` should show only the files the change is about.
- **Stay in your lane on others' work.** Do not push to, retarget, close or edit a teammate's pull request.

## Keeping this pipeline honest

If a step above stops matching what the team does, change this page in the same pull request that changes the practice. A rule that agents learn from review (a repeated mistake, a convention nobody wrote down) belongs in `AGENTS.md`, a nested `AGENTS.md`, or the [review checklist](review-checklist.md), so that the next change gets it right the first time.
