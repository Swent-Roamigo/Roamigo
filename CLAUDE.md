<!-- AI assistance was used for implementation support. -->
@AGENTS.md

# Claude Code in this repository

The rules (`AGENTS.md`), the procedures (`docs/agentic-workflow.md`, the skills' Markdown) and the gate script (`.github/scripts/pr-gate.sh`) work with any coding agent. Skill discovery, the `code-reviewer` subagent and the guard hook are Claude Code specific; with another agent the same steps are followed by hand, see [Using it with another agent](docs/agentic-workflow.md#using-it-with-another-agent-codex-and-others).

`AGENTS.md` above holds the rules every agent and contributor follows. This file only adds how Claude Code finds the project's pipeline. The full description is in [docs/agentic-workflow.md](docs/agentic-workflow.md).

| Task | Use |
|---|---|
| Build a feature or fix from an issue | skill `implement-task` |
| Review your own finished diff before a PR | skill `self-review` (runs the `code-reviewer` agent) |
| Open a pull request | skill `open-pr` |
| Review a teammate's pull request | skill `review-teammate-pr` |
| Add or change a Cloud Function | skill `add-callable` |

Hooks in `.claude/settings.json` run `.claude/hooks/guard.py` before every shell command and refuse the actions the team has ruled out (see the file for the list). Do not work around a refused action; ask the user.
