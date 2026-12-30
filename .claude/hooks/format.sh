#!/usr/bin/env bash
# format.sh: PostToolUse hook for Edit|Write.
#
# Formats the file Claude just touched:
#   frontend/**/*.{ts,tsx,css,json}  -> Prettier (from frontend/node_modules)
#   backend/**/*.java                -> Spotless apply, scoped to that one file
#
# It never fails the edit: if a formatter isn't installed yet (no
# frontend/node_modules, no Spotless plugin in pom.xml) it does nothing, and
# formatter errors are reported on stderr but the hook still exits 0.

set -u
input="$(cat)"

file="$(HOOK_INPUT="$input" node -e '
  const i = JSON.parse(process.env.HOOK_INPUT || "{}");
  const t = i.tool_input || {};
  process.stdout.write(String(t.file_path || t.path || ""));
' 2>/dev/null)" || exit 0
[ -z "$file" ] && exit 0

root="${CLAUDE_PROJECT_DIR:-$(pwd)}"
# Normalise to forward slashes for matching.
file_fwd="${file//\\//}"
root_fwd="${root//\\//}"

case "$file_fwd" in
  */frontend/*.ts|*/frontend/*.tsx|*/frontend/*.css|*/frontend/*.json)
    case "$file_fwd" in */node_modules/*|*/dist/*) exit 0 ;; esac
    prettier="$root_fwd/frontend/node_modules/.bin/prettier"
    if [ -x "$prettier" ] || [ -f "$prettier" ]; then
      (cd "$root_fwd/frontend" && "$prettier" --write --log-level warn "$file_fwd") >&2 \
        || echo "format.sh: prettier failed on $file_fwd (edit kept)" >&2
    fi
    ;;
  */backend/*.java)
    if grep -q "spotless-maven-plugin" "$root_fwd/backend/pom.xml" 2>/dev/null; then
      # Spotless takes regexes matched against absolute paths (OS separators). Build a
      # regex for the full path below backend/ so only this exact file is formatted:
      # each path segment is regex-escaped and segments are joined by [\\/].
      rel="${file_fwd#*/backend/}"
      regex="$(node "$root_fwd/.claude/hooks/lib/spotless-regex.js" "$rel")"
      (cd "$root_fwd/backend" && ./mvnw -q -o spotless:apply "-DspotlessFiles=$regex") >/dev/null 2>&1 \
        || (cd "$root_fwd/backend" && ./mvnw -q spotless:apply "-DspotlessFiles=$regex") >&2 \
        || echo "format.sh: spotless failed on $file_fwd (edit kept)" >&2
    fi
    ;;
esac
exit 0
