#!/usr/bin/env bash
# AI assistance was used for implementation support.
#
# Reads the paths a pull request changes (one per line, on stdin) and prints "false" only when every
# one of them is documentation or agent tooling that no app test depends on. Anything else, or no
# paths at all, prints "true", so a doubt always runs the full CI. CI uses the answer to skip the
# emulator tests, the coverage report and the Gradle build for a documentation-only change; the fast
# "Checks" job still runs its script and hook tests.
#
# Workflow files and actions (.github/workflows, .github/actions) and the CI scripts are NOT
# documentation: changing them can change what CI does, so they run everything.
set -euo pipefail

seen=0
# `|| [ -n "$path" ]` keeps a last path that has no trailing newline.
while IFS= read -r path || [ -n "$path" ]; do
  [ -n "$path" ] || continue
  seen=1
  case "$path" in
    # Code folders first: a Markdown file under app/ can be a packaged raw resource.
    app/* | functions/* | tests/* | gradle/*)
      echo true
      exit 0
      ;;
    docs/* | *.md | .claude/* | .github/ISSUE_TEMPLATE/* | LICENSE) ;;
    *)
      echo true
      exit 0
      ;;
  esac
done

if [ "$seen" -eq 1 ]; then echo false; else echo true; fi
