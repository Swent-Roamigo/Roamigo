#!/usr/bin/env bash
# AI assistance was used for implementation support.
#
# Tests for changed-code.sh, which decides whether CI may skip the emulator tests.
#   bash .github/scripts/changed-code.test.sh
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/changed-code.sh"
failures=0

# check <description> <expected output> <paths, one per line>
check() {
  local description=$1 want=$2 paths=$3 got
  got="$(printf '%s' "$paths" | bash "$script")"
  if [ "$got" = "$want" ]; then
    echo "ok   $description"
  else
    echo "FAIL $description: expected $want, got $got"
    failures=$((failures + 1))
  fi
}

check "a documentation page alone is not code" false "docs/architecture.md"
check "a Markdown file outside the code folders is not code" false "README.md
CONTRIBUTING.md"
check "agent tooling is not code" false ".claude/skills/open-pr/SKILL.md
.claude/hooks/guard.py"
check "an issue template is not code" false ".github/ISSUE_TEMPLATE/bug.md"
check "documentation mixed with Kotlin is code" true "docs/architecture.md
app/src/main/java/com/swent/roamigo/Foo.kt"
check "a test alone is code" true "app/src/test/java/com/swent/roamigo/FooTest.kt"
check "a Gradle file is code" true "gradle/libs.versions.toml"
check "the Firestore rules are code" true "firestore.rules"
check "a Cloud Function is code" true "functions/src/index.ts"
check "the backend tests are code" true "tests/firestore/trip.test.mjs"
check "a workflow change runs everything" true ".github/workflows/ci.yml"
check "a custom action change runs everything" true ".github/actions/run-connected-tests/action.yml"
check "a CI script change runs everything" true ".github/scripts/connected-test-summary.py"
check "no paths at all is treated as code" true ""
check "a blank line is ignored but the rest still counts" true "docs/a.md

app/build.gradle.kts"
check "Markdown inside app/ can be a packaged resource, so it is code" true "app/src/main/res/raw/notes.md"
check "Markdown inside functions/ is code" true "functions/README.md"
check "a last path with no trailing newline still counts" true "docs/a.md
app/build.gradle.kts"
check "a last documentation path with no trailing newline is read" false "docs/a.md
docs/b.md"
check "a markdown-looking suffix on a code file is code" true "app/src/main/java/Foo.md.kt"

if [ "$failures" -ne 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "all changed-code tests passed"
