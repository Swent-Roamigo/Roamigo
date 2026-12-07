<!-- AI assistance was used for implementation support. -->
@AGENTS.md

# Claude Code in this repository

`AGENTS.md` above holds the rules every agent and contributor follows. This file only adds how Claude Code finds the project's pipeline. The full description is in [docs/agentic-workflow.md](docs/agentic-workflow.md).

| Task | Use |
|---|---|
| Build a feature or fix from an issue | skill `implement-task` |
| Review your own finished diff before a PR | skill `self-review` (runs the `code-reviewer` agent) |
| Open a pull request | skill `open-pr` |
| Review a teammate's pull request | skill `review-teammate-pr` |
| Add or change a Cloud Function | skill `add-callable` |

Hooks in `.claude/settings.json` run `.claude/hooks/guard.py` before every shell command and refuse the actions the team has ruled out (see the file for the list). Do not work around a refused action; ask the user.
