#!/usr/bin/env python3
# AI assistance was used for implementation support.
"""Refuses shell commands that break the team's agent rules.

Claude Code runs this before every Bash command and passes the call as JSON on stdin. Exit code 2
refuses the command and shows the message on stderr to the agent. Anything else lets it run.
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys

SECRET_FILES = r"(google-services\.json|local\.properties|firebase\.local\.json|\.env\b|serviceAccount[^ ]*\.json)"

RULES = [
    (
        r"\bgit\s+push\b[^\n;&|]*\b(origin\s+)?(\+?HEAD:)?(refs/heads/)?(main|master)\b(?!\S)",
        "Do not push to main. Work on a branch and open a pull request.",
    ),
    (
        r"\bgit\s+push\b[^\n;&|]*(--force\b|\s-f\b)(?!-with-lease)",
        "Do not force-push with --force. Use --force-with-lease on your own branch only.",
    ),
    (
        r"\bgit\s+add\b[^\n;&|]*" + SECRET_FILES,
        "Never commit credentials or local configuration (google-services.json, local.properties, firebase.local.json, .env, service accounts).",
    ),
    (
        r"\bgh\s+pr\s+(edit|create)\b[^\n]*(--add-label|--label)[^\n]*\bP[012]\b",
        "Do not set priority labels. The PR priority check copies them from the linked issue.",
    ),
    (
        r"claude\.ai/code/session_",
        "Do not put a coding-session link in commits, pull requests, issues or comments.",
    ),
    (
        r"\bgh\s+pr\s+(close|merge|reopen)\b",
        "Do not close, merge or reopen pull requests unless the user explicitly asked for exactly that.",
    ),
]


APPROVE = re.compile(r"\bgh\s+pr\s+review\s+(\d+)\b[^\n]*(--approve|\s-a\b)")


def approval_blocked(command: str) -> str | None:
    """Returns a refusal message when the command approves a pull request that is not green."""
    match = APPROVE.search(command)
    if not match:
        return None
    script = os.path.join(os.path.dirname(__file__), "..", "..", ".github", "scripts", "pr-gate.sh")
    result = subprocess.run(["bash", script, match.group(1)], capture_output=True, text=True)
    if result.returncode == 0:
        return None
    return (
        "Approve only when every check passes on the current head, and re-check right before approving.\n"
        + result.stdout.strip()
        + result.stderr.strip()
    )


def main() -> int:
    try:
        call = json.load(sys.stdin)
    except json.JSONDecodeError:
        return 0
    command = (call.get("tool_input") or {}).get("command", "")
    refusal = approval_blocked(command)
    if refusal:
        print(f"Refused by .claude/hooks/guard.py: {refusal}", file=sys.stderr)
        return 2
    for pattern, message in RULES:
        if re.search(pattern, command):
            print(f"Refused by .claude/hooks/guard.py: {message}", file=sys.stderr)
            return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
