#!/usr/bin/env bash
# guard-bash.sh: PreToolUse hook for the Bash tool.
#
# Blocks (exit 2, reason on stderr) destructive commands (rm -rf, force pushes,
# git reset --hard, deleting Docker volumes or databases) and anything that copies,
# downloads or redirects data from outside the repository into the seed/data folders
# (real patient data must never enter the repo). The rules and the quote-aware shell
# parsing live in lib/guard.js; regression cases in tests/guard-cases.tsv.
#
# Node is a project prerequisite (jq is not guaranteed on Windows). The guard FAILS
# CLOSED: if Node is missing or the input can't be evaluated, the command is blocked.

set -u
input="$(cat)"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if ! command -v node >/dev/null 2>&1; then
  echo "guard-bash: Node.js is required to check Bash commands and was not found on PATH. Install Node 22 or fix PATH; the command was blocked." >&2
  exit 2
fi

GUARD_INPUT="$input" node "$here/lib/guard.js"
status=$?
if [ "$status" -eq 0 ]; then exit 0; fi
if [ "$status" -ne 2 ]; then
  echo "guard-bash: the safety check failed unexpectedly (node exit $status), so the command was blocked. Fix .claude/hooks/lib/guard.js." >&2
fi
exit 2
