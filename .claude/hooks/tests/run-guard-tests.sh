#!/usr/bin/env bash
# Regression tests for guard-bash.sh and format.sh.
# Usage (from the repo root): bash .claude/hooks/tests/run-guard-tests.sh
# guard-cases.tsv: TAB-separated expected verdict (BLOCK/ALLOW), command, and an optional
# working directory (relative to the repo root, or @ROOT@-based). @ROOT@ = repo root.
set -u
here="$(cd "$(dirname "$0")" && pwd)"
hook="$here/../guard-bash.sh"
root="$(cd "$here/../../.." && pwd)"
cr="$(printf '\r')"
pass=0; fail=0
while IFS=$'\t' read -r want c wd; do
  [ -z "${want:-}" ] && continue
  c="${c%"$cr"}"; wd="${wd%"$cr"}"   # tolerate CRLF checkouts
  c="${c//@ROOT@/$root}"
  wd="${wd:-.}"; wd="${wd//@ROOT@/$root}"
  case "$wd" in /*) cwd="$wd" ;; *) cwd="$root/$wd" ;; esac
  json=$(node -e 'process.stdout.write(JSON.stringify({cwd: process.argv[2], tool_input:{command:process.argv[1]}}))' "$c" "$cwd")
  echo "$json" | CLAUDE_PROJECT_DIR="$root" bash "$hook" 2>/dev/null; rc=$?
  if [ $rc -eq 2 ]; then got=BLOCK; else got=ALLOW; fi
  if [ "$got" = "$want" ]; then pass=$((pass+1)); else fail=$((fail+1)); echo "MISMATCH want=$want got=$got :: $c (cwd $cwd)"; fi
done < "$here/guard-cases.tsv"

# Multi-line cases (heredocs): body text is data, the commands around it are still checked.
multi() { # $1 = expected, $2 = command with real newlines
  json=$(node -e 'process.stdout.write(JSON.stringify({cwd: process.argv[2], tool_input:{command:process.argv[1]}}))' "$2" "$root")
  echo "$json" | CLAUDE_PROJECT_DIR="$root" bash "$hook" 2>/dev/null; rc=$?
  if [ $rc -eq 2 ]; then got=BLOCK; else got=ALLOW; fi
  if [ "$got" = "$1" ]; then pass=$((pass+1)); else fail=$((fail+1)); echo "MISMATCH want=$1 got=$got :: $2"; fi
}
multi ALLOW "$(printf 'cat > notes.md <<%sEOF%s\nthen rm -rf target and git reset --hard\nEOF\necho done' "'" "'")"
multi ALLOW "$(printf 'git commit -F - <<EOF\nfix: block rm -rf in guard\nEOF')"
multi BLOCK "$(printf 'cat > notes.md <<EOF\ntext\nEOF\nrm -rf target')"
multi BLOCK "$(printf 'cat <<EOF > backend/src/main/resources/data/x.csv\nrow\nEOF\ncp /tmp/p.csv backend/src/main/resources/data/')"
multi BLOCK "$(printf "powershell -Command - <<'PS'\nRemove-Item -Recurse -Force target\nPS")"
multi BLOCK "$(printf "printf '%%s\\\\n' 'rm -rf target' |\nbash")"
multi BLOCK "$(printf "bash <<'SH'\nrm -rf target\nSH")"
multi ALLOW "$(printf "bash <<'SH'\nls backend\nSH")"
multi ALLOW "$(printf 'git log --oneline |\nhead -5')"
multi BLOCK "$(printf 'bash -c "rm \\\nnn-rf target"' | sed 's/nn-rf/-rf/')"
multi BLOCK "$(printf 'rm \\\n-rf target')"
multi BLOCK "$(printf 'git reset \\\n--hard')"
multi ALLOW "$(printf './mvnw -B \\\nverify')"
multi BLOCK "$(printf "printf '%%s' 'rm -rf backend/target' | # clean build artifacts\nbash")"
multi ALLOW "$(printf "while IFS=\$'\\\\t' read -r a b; do echo \"\$a\"; done < cases.tsv")"

# Fail-closed check: malformed JSON must block.
echo 'not json' | CLAUDE_PROJECT_DIR="$root" bash "$hook" 2>/dev/null
if [ $? -eq 2 ]; then pass=$((pass+1)); else fail=$((fail+1)); echo "MISMATCH malformed JSON was allowed"; fi

# format.sh must never fail an edit, even for files it doesn't handle.
echo '{"tool_input":{"file_path":"/nowhere/frontend/x.ts"}}' | CLAUDE_PROJECT_DIR="$root" bash "$here/../format.sh"
if [ $? -eq 0 ]; then pass=$((pass+1)); else fail=$((fail+1)); echo "MISMATCH format.sh failed"; fi

echo "guard tests: pass=$pass fail=$fail"
[ "$fail" -eq 0 ]
