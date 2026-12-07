#!/usr/bin/env python3
# AI assistance was used for implementation support.
"""Refuses shell commands that break the team's agent rules.

Claude Code runs this before every Bash command and passes the call as JSON on stdin. Exit code 2
refuses the command and shows the message on stderr to the agent. Anything else lets it run.

This is a precaution against accidental agent actions, not a security boundary. It does not replace
branch protection, secret scanning or the permission settings, and it is not a full shell parser:
it splits a command on `;`, `&&`, `||`, `|` and newlines, and reads each part like a shell would.
Where a command takes its target from repository state (`git push` on the current branch,
`git add -A`, `git commit`, `gh pr review` of the current branch's pull request) it looks at that
state instead of trusting the words alone.
"""
from __future__ import annotations

import json
import os
import re
import shlex
import subprocess
import sys

PROTECTED = ("main", "master")
SECRET_FILE = re.compile(
    r"(^|/)(google-services\.json|local\.properties|firebase\.local\.json|\.env(\..*)?|"
    r"serviceAccount[^/]*\.json)$"
)
SESSION_LINK = re.compile(r"claude\.ai/code/session_")
PRIORITY_LABEL = re.compile(r"\bP[012]\b")
BROAD_ADD = {".", ":/", "*", "-A", "--all", "-u", "--update", ":/*"}
SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".github", "scripts", "pr-gate.sh")


def git(cwd: str, *args: str) -> list[str] | None:
    """Runs a read-only git query and returns its output lines, or None when it cannot answer."""
    try:
        result = subprocess.run(["git", "-C", cwd, *args], capture_output=True, text=True, timeout=20)
    except (OSError, subprocess.SubprocessError):
        return None
    if result.returncode != 0:
        return None
    return [line for line in result.stdout.splitlines() if line]


def current_branch(cwd: str) -> str | None:
    lines = git(cwd, "rev-parse", "--abbrev-ref", "HEAD")
    return lines[0] if lines else None


def run_gate(selector: str, repo: str, cwd: str) -> tuple[int, str]:
    """Runs pr-gate.sh for the pull request the approval targets."""
    args = ["bash", SCRIPT, selector] + ([repo] if repo else [])
    result = subprocess.run(args, capture_output=True, text=True, cwd=cwd)
    return result.returncode, (result.stdout + result.stderr).strip()


def segments(command: str) -> list[list[str]]:
    """Splits a command line into the token lists of its simple commands."""
    parts = re.split(r"\n|;|&&|\|\||\|", command)
    result = []
    for part in parts:
        try:
            tokens = shlex.split(part)
        except ValueError:
            tokens = part.split()
        if tokens:
            result.append(tokens)
    return result


def git_subcommand(tokens: list[str], cwd: str) -> tuple[str, list[str], str] | None:
    """Returns (subcommand, arguments, working directory) of a `git` command, or None."""
    if not tokens or os.path.basename(tokens[0]) != "git":
        return None
    i = 1
    while i < len(tokens) and tokens[i].startswith("-"):
        if tokens[i] == "-C" and i + 1 < len(tokens):
            cwd = os.path.join(cwd, tokens[i + 1])
            i += 2
        elif tokens[i] == "-c" and i + 1 < len(tokens):
            i += 2
        else:
            i += 1
    if i >= len(tokens):
        return None
    return tokens[i], tokens[i + 1:], cwd


def is_secret(path: str) -> bool:
    return bool(SECRET_FILE.search(path.replace("\\", "/")))


def check_push(args: list[str], cwd: str) -> str | None:
    force = any(a in ("-f", "--force") or a.startswith("--force=") for a in args)
    if force:
        return "Do not force-push with --force. Use --force-with-lease on your own branch only."
    if any(a in ("--all", "--mirror") for a in args):
        return "Do not push every branch with --all or --mirror."
    positional = [a for a in args if not a.startswith("-")]
    refspecs = positional[1:]  # the first positional is the remote
    branch = current_branch(cwd)
    if not refspecs:
        if branch in PROTECTED:
            return f"The current branch is {branch}: `git push` would push to it. Work on a branch and open a pull request."
        return None
    for spec in refspecs:
        target = spec.lstrip("+").split(":")[-1]
        target = target.removeprefix("refs/heads/")
        source = spec.lstrip("+").split(":")[0].removeprefix("refs/heads/")
        if target in PROTECTED or (source == "HEAD" and ":" not in spec and branch in PROTECTED):
            return "Do not push to main. Work on a branch and open a pull request."
    return None


def secrets_in(paths: list[str] | None) -> list[str]:
    return [p for p in (paths or []) if is_secret(p)]


def check_add(args: list[str], cwd: str) -> str | None:
    paths = [a for a in args if not a.startswith("-") or a in BROAD_ADD]
    named = secrets_in(paths)
    if not named and any(p in BROAD_ADD for p in paths):
        # A broad add stages whatever git does not ignore: modified tracked and untracked files.
        named = secrets_in(git(cwd, "ls-files", "--modified", "--others", "--exclude-standard"))
    if named:
        return (
            "Never commit credentials or local configuration: this would stage "
            + ", ".join(named)
            + ". Add them to .gitignore or stage files by name."
        )
    return None


def check_commit(args: list[str], cwd: str) -> str | None:
    staged = secrets_in(git(cwd, "diff", "--cached", "--name-only"))
    if any(a in ("-a", "--all") or (a.startswith("-") and not a.startswith("--") and "a" in a[1:]) for a in args):
        staged += secrets_in(git(cwd, "diff", "--name-only"))
    if staged:
        return "Never commit credentials or local configuration: this commit includes " + ", ".join(sorted(set(staged))) + "."
    return None


def option_value(tokens: list[str], names: tuple[str, ...]) -> str:
    for i, token in enumerate(tokens):
        if token in names and i + 1 < len(tokens):
            return tokens[i + 1]
        for name in names:
            if name.startswith("--") and token.startswith(name + "="):
                return token.split("=", 1)[1]
    return ""


def check_gh(tokens: list[str], cwd: str) -> str | None:
    if len(tokens) < 3 or os.path.basename(tokens[0]) != "gh" or tokens[1] != "pr":
        return None
    action = tokens[2]
    rest = tokens[3:]
    if action in ("edit", "create") and any(
        PRIORITY_LABEL.fullmatch(v) for v in re.split(r"[,\s]", " ".join(rest))
    ) and any(t in ("--add-label", "--label") or t.startswith(("--add-label=", "--label=")) for t in rest):
        return "Do not set priority labels. The PR priority check copies them from the linked issue."
    if action in ("close", "merge", "reopen"):
        return "Do not close, merge or reopen pull requests unless the user explicitly asked for exactly that."
    if action == "review" and any(t in ("-a", "--approve") for t in rest):
        repo = option_value(rest, ("-R", "--repo"))
        value_options = {"-R", "--repo", "-b", "--body", "-F", "--body-file"}
        selector = ""
        skip = False
        for t in rest:
            if skip:
                skip = False
            elif t in value_options:
                skip = True
            elif not t.startswith("-"):
                selector = t
                break
        code, output = run_gate(selector or "--current", repo, cwd)
        if code != 0:
            return (
                "Approve only when every required check passes on the current head, and re-check right before approving.\n"
                + output
            )
    return None


def check(command: str, cwd: str) -> str | None:
    if SESSION_LINK.search(command):
        return "Do not put a coding-session link in commits, pull requests, issues or comments."
    for tokens in segments(command):
        found = git_subcommand(tokens, cwd)
        if found:
            sub, args, where = found
            refusal = {"push": check_push, "add": check_add, "commit": check_commit}.get(sub)
            message = refusal(args, where) if refusal else None
        else:
            message = check_gh(tokens, cwd)
        if message:
            return message
    return None


def main() -> int:
    try:
        call = json.load(sys.stdin)
    except json.JSONDecodeError:
        return 0
    command = (call.get("tool_input") or {}).get("command", "")
    cwd = call.get("cwd") or os.getcwd()
    message = check(command, cwd)
    if message:
        print(f"Refused by .claude/hooks/guard.py: {message}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
