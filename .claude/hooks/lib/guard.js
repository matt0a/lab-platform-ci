// guard.js: decision logic for .claude/hooks/guard-bash.sh (PreToolUse on Bash).
//
// Reads the hook JSON from the GUARD_INPUT environment variable. Exits 2 with a
// reason on stderr to block, 0 to allow. Fails closed on bad input.
//
// Blocks:
//   1. rm with recursive + force flags, wherever `rm` appears as an unquoted word
//      (after wrappers, shell keywords like then/do, find -exec, xargs, ...)
//   2. git push --force / -f / --force-with-lease / +refspec
//   3. git reset --hard; git clean -f with -d/-x
//   4. docker volume rm/prune, docker compose down -v/--volumes (incl. grouped -vt),
//      docker system prune --volumes
//   5. DROP DATABASE / DROP SCHEMA sent to a SQL client; dropdb
//   6. any command that touches a protected folder (backend/src/main/resources/data,
//      or a seed / seeds / seed-data folder inside the repo), through an operand or by
//      running from inside it (following `cd`), AND mentions anything outside the
//      repository (an outside path, URL, host:path, or unresolved $VAR / ~ / %VAR%).
//      Deliberately coarse, so pipes, redirects and implicit download names can't
//      slip real data in.
//
// The shell parsing is deliberately conservative: quoted text is never treated as a
// command word, and anything ambiguous that targets a protected folder is blocked.
'use strict';
const path = require('path').posix;

function block(reason) {
  process.stderr.write('Blocked by .claude/hooks/guard-bash.sh: ' + reason +
    '\nIf this is really needed, ask Matthias to run it himself.\n');
  process.exit(2);
}

let input;
try {
  input = JSON.parse(process.env.GUARD_INPUT || '');
} catch (e) {
  block('could not parse the hook input, so the command could not be checked.');
}
const cmd = String((input.tool_input && input.tool_input.command) || '');
const projectDir = String(process.env.CLAUDE_PROJECT_DIR || input.cwd || '').trim();

// ---------- paths ----------
const toPosix = (p) => String(p).replace(/\\/g, '/').replace(/^([a-zA-Z]):\//, (_, d) => '/' + d.toLowerCase() + '/');
const norm = (p) => path.normalize(toPosix(p)).replace(/(.)\/+$/, '$1').toLowerCase();
const repo = norm(projectDir);
const insideRepo = (abs) => repo !== '' && (abs === repo || abs.startsWith(repo + '/'));
const isAbs = (p) => /^([a-zA-Z]:[\\/]|[\\/])/.test(p);
const unresolvable = (p) => /[$~%`]/.test(p) || /^[a-z][a-z0-9+.-]*:\/\//i.test(p) || /^[^/\\:]+:[^\\]/.test(p) && !/^[a-zA-Z]:[\\/]/.test(p);
const resolve = (cwd, p) => (isAbs(p) ? norm(p) : norm(path.join(cwd, toPosix(p))));
function isProtected(abs) {
  if (!insideRepo(abs)) return false;
  const rel = abs.slice(repo.length);
  return /\/src\/main\/resources\/data(\/|$)/.test(rel) || /\/(seed|seeds|seed-data)(\/|$)/.test(rel);
}

// ---------- tokenizer ----------
// Returns segments (simple commands); each is an array of tokens {v, quoted, op}.
function lex(s) {
  const segs = []; let toks = []; let cur = null;
  const pushTok = () => { if (cur) { toks.push(cur); cur = null; } };
  // An empty pending segment is kept (not replaced) so a pipe's `piped` mark survives a
  // line break after `|` (bash continues the pipeline on the next line).
  const endSeg = () => { pushTok(); if (toks.length) { segs.push(toks); toks = []; } };
  const add = (ch, quoted) => { if (!cur) cur = { v: '', quoted: false }; cur.v += ch; if (quoted) cur.quoted = true; };
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '$' && s[i + 1] === "'") {
      // ANSI-C quoting $'...': escapes are not decoded here, so the token is flagged and
      // treated as uncheckable if it ends up in command position.
      let j = i + 2; let v = '';
      for (; j < s.length && s[j] !== "'"; j++) { if (s[j] === '\\' && j + 1 < s.length) { v += s[j]; j++; } v += s[j]; }
      if (!cur) cur = { v: '', quoted: true }; cur.v += v; cur.quoted = true; cur.ansi = true;
      i = j; continue;
    }
    if (c === "'") { const j = s.indexOf("'", i + 1); const e = j < 0 ? s.length : j; if (!cur) cur = { v: '', quoted: true }; cur.v += s.slice(i + 1, e); cur.quoted = true; i = e; continue; }
    if (c === '"') {
      if (!cur) cur = { v: '', quoted: true }; cur.quoted = true;
      let j = i + 1;
      // Inside double quotes bash only removes a backslash before $ ` " \ or a newline.
      for (; j < s.length && s[j] !== '"'; j++) {
        if (s[j] === '\\' && s[j + 1] === '\n') { j++; continue; } // line continuation
        if (s[j] === '\\' && j + 1 < s.length && '$`"\\'.includes(s[j + 1])) { j++; }
        cur.v += s[j];
      }
      i = j; continue;
    }
    // Unquoted comment at the start of a word: skip to the end of the line (the newline
    // itself is still processed, so a pending pipeline continues on the next line).
    if (c === '#' && !cur) { const e = s.indexOf('\n', i); i = (e < 0 ? s.length : e) - 1; continue; }
    if (c === '\\' && s[i + 1] === '\n') { i++; continue; } // line continuation: both removed
    if (c === '\\' && i + 1 < s.length) { add(s[i + 1], true); i++; continue; }
    if (c === '$' && s[i + 1] === '(') { endSeg(); i++; continue; }
    if (c === '`' || c === ')' || c === '(') { endSeg(); continue; }
    if (c === ';' || c === '\n' || c === '|' || c === '&') {
      // `2>&1` style: & directly after > is part of a redirect, not a separator.
      if (c === '&' && cur && /^\d*>$/.test(cur.v)) { add(c, false); continue; }
      const pipe = c === '|' && s[i + 1] !== '|' && s[i - 1] !== '|';
      endSeg();
      if (pipe) toks.piped = true; // the next simple command reads this one's output
      continue;
    }
    if (c === '<' && s[i + 1] === '<' && s[i + 2] !== '<') {
      // Heredoc: `<<EOF`, `<<'EOF'`, `<<-EOF`. The body is data, not commands, so it is
      // captured as one quoted token (still visible to the protected-folder rule as data).
      pushTok();
      let j = i + 2; const dash = s[j] === '-'; if (dash) j++;
      while (s[j] === ' ' || s[j] === '\t') j++;
      const m = /^(['"]?)([A-Za-z0-9_.-]+)\1/.exec(s.slice(j));
      if (m) {
        const delim = m[2];
        const lineEnd = s.indexOf('\n', j);
        // Rest of the heredoc line (e.g. `> file`, `| cmd`) is still parsed normally.
        const restOfLine = lineEnd < 0 ? s.slice(j + m[0].length) : s.slice(j + m[0].length, lineEnd);
        let k = lineEnd < 0 ? s.length : lineEnd + 1; let body = '';
        while (k < s.length) {
          const e = s.indexOf('\n', k); const line = e < 0 ? s.slice(k) : s.slice(k, e);
          if ((dash ? line.replace(/^\t+/, '') : line).trim() === delim) { k = e < 0 ? s.length : e + 1; break; }
          body += line + '\n'; k = e < 0 ? s.length : e + 1;
        }
        toks.push({ v: '<<', op: true }); toks.push({ v: '', quoted: true, heredoc: body });
        // Re-lex the rest of the heredoc's first line in place, then continue after the body.
        // The loop's i++ skips the inserted space and resumes at the rest of the line.
        s = s.slice(0, i) + ' ' + restOfLine + '\n' + s.slice(k);
        continue;
      }
    }
    if (c === '>' || c === '<') {
      pushTok();
      let op = c; if (s[i + 1] === c) { op += c; i++; }
      if (op === '<<' && s[i + 1] === '<') { op += '<'; i++; }
      toks.push({ v: op, op: true }); continue;
    }
    if (/\s/.test(c)) { pushTok(); continue; }
    add(c, false);
  }
  endSeg();
  return segs;
}

const WRAPPERS = {
  command: [], builtin: [], exec: ['-a'], nohup: [], time: ['-f', '-o'], nice: ['-n'],
  sudo: ['-u', '-g', '-h', '-p', '-C', '-D', '-r', '-t', '-U'], doas: ['-u', '-C'],
  env: ['-u', '-C', '-S', '--unset', '--chdir', '--split-string'],
  xargs: ['-I', '-i', '-n', '-P', '-d', '-L', '-l', '-s', '-E', '-e', '-a', '--arg-file', '--delimiter', '--max-args', '--max-procs', '--replace'],
  timeout: ['-s', '-k', '--signal', '--kill-after'], stdbuf: ['-i', '-o', '-e'],
};
// Returns the command words of a segment (after wrappers, assignments and redirects).
function commandWords(seg) {
  const words = [];
  for (let i = 0; i < seg.length; i++) {
    const t = seg[i];
    if (t.op) { i++; continue; } // skip redirect target
    words.push(t);
  }
  let i = 0;
  for (;;) {
    while (i < words.length && !words[i].quoted && /^[A-Za-z_][A-Za-z0-9_]*=/.test(words[i].v)) i++;
    if (i >= words.length) return [];
    const w = words[i];
    const base = w.v.split('/').pop();
    if (!w.quoted && Object.prototype.hasOwnProperty.call(WRAPPERS, base)) {
      const withArg = WRAPPERS[base]; i++;
      while (i < words.length && /^-/.test(words[i].v) && words[i].v !== '--') {
        const f = words[i].v; i++;
        if (withArg.includes(f)) i++;               // option with a separate value
      }
      if (i < words.length && words[i].v === '--') i++;
      if (base === 'timeout' && i < words.length && /^\d/.test(words[i].v)) i++; // duration
      continue;
    }
    return words.slice(i);
  }
}
const redirectTargets = (seg) => seg.flatMap((t, i) => (t.op && t.v.startsWith('>') && seg[i + 1] ? [seg[i + 1].v] : []));
const shortFlags = (ws) => ws.filter((w) => /^-[^-]/.test(w.v)).map((w) => w.v.slice(1)).join('');

// ---------- checks ----------
// Destructive programs are detected ANYWHERE among a command's unquoted words, not just
// as the first word, so shell keywords (`then rm -rf x`), wrappers (`xargs -0 rm -rf`)
// and nesting (`find ... -exec rm -rf {} +`) can't hide them. Quoted text (commit
// messages, grep patterns) is never treated as a command word.
// Inline scripts passed to shells/interpreters are lexed again and checked like top-level
// commands: bash/sh/zsh/dash/ksh -c "...", pwsh/powershell -Command "...", cmd /c "...",
// eval "...". Nesting is followed up to 3 levels; deeper nesting is blocked.
const SHELLS = /^(bash|sh|zsh|dash|ksh|busybox)$/;
// Words that may precede a command in the same simple command: control keywords and
// wrappers. Used to decide whether a word like `eval` is actually being invoked.
const PRECEDERS = new Set(['then', 'do', 'else', 'elif', 'if', 'while', 'until', '!', '{', 'time',
  'command', 'builtin', 'sudo', 'env', 'exec', 'nice', 'nohup', 'xargs', 'doas', 'timeout', 'stdbuf']);
const progName = (v) => v.split(/[\\/]/).pop().replace(/\.exe$/i, '').toLowerCase();
// True when words[k] is in command position: everything before it is a control keyword,
// wrapper, VAR=value assignment, flag, number or {} placeholder. Quoting doesn't matter
// here, because bash runs "rm" and rm alike.
function atCommandPosition(words, k) {
  return words.slice(0, k).every((w) => PRECEDERS.has(w.v) || /^[A-Za-z_][A-Za-z0-9_]*=/.test(w.v) ||
    /^-/.test(w.v) || /^\d+$/.test(w.v) || w.v === '{}');
}
// Text of a token that will be run as a script. $'...' tokens are decoded for the common
// escapes (\n \t \r \\ \' \" \a \b \e \f \v); anything else (\x, \u, octal, \c) can't be
// decoded safely here, so the command is blocked.
function scriptText(tok) {
  if (!tok.ansi) return tok.v;
  const map = { n: '\n', t: '\t', r: '\r', '\\': '\\', "'": "'", '"': '"', a: '', b: '', e: '', E: '', f: '', v: '' };
  return tok.v.replace(/\\(.)/g, (m, ch) => {
    if (Object.prototype.hasOwnProperty.call(map, ch)) return map[ch];
    block("an ANSI-C quoted ($'...') script with escapes that could not be decoded.");
    return m;
  });
}
// The script a command receives on stdin from a heredoc or a here-string (<<<), or null.
function stdinScriptOf(seg) {
  const heredoc = seg.find((t) => t.heredoc !== undefined);
  if (heredoc) return heredoc.heredoc;
  const hs = seg.findIndex((t) => t.op && t.v === '<<<');
  if (hs >= 0 && seg[hs + 1]) return scriptText(seg[hs + 1]);
  return null;
}
// Returns entries {seg} | {enter} | {exit}: a child shell's segments are wrapped in
// enter/exit markers so directory changes inside it don't leak into the parent; eval runs
// in the same shell, so it has no markers.
function expand(segments, depth) {
  const out = [];
  for (const seg of segments) {
    out.push({ seg });
    const words = seg.filter((t) => !t.op);
    for (let k = 0; k < words.length; k++) {
      // Interpreter names and options may be quoted ("bash" "-c" ...), so quoting is ignored here.
      const p = progName(words[k].v);
      const atCmd = atCommandPosition(words, k);
      // $'...' words in command position can't be decoded reliably: refuse them.
      if (atCmd && words[k].ansi && !/^[A-Za-z_][A-Za-z0-9_]*=/.test(words[k].v)) block("an ANSI-C quoted ($'...') command name could not be checked.");
      let script = null; let child = true;
      if (SHELLS.test(p)) {
        const ci = words.findIndex((w, i) => i > k && /^-[a-zA-Z]*c[a-zA-Z]*$/.test(w.v));
        if (ci > 0) {
          let si = ci + 1;
          if (words[si] && words[si].v === '--') si++;
          if (words[si]) script = scriptText(words[si]);
        } else if (atCmd) {
          // No -c: the shell reads a script file, or commands from stdin. Heredoc bodies and
          // here-strings are checked like any script; piped or redirected stdin (or -s)
          // can't be seen, so block.
          const stdinScript = stdinScriptOf(seg);
          const stdinFlag = words.slice(k + 1).some((w) => /^-[a-zA-Z]*s[a-zA-Z]*$/.test(w.v));
          if (stdinScript !== null) script = stdinScript;
          else if (seg.piped || stdinFlag || seg.some((t) => t.op && t.v === '<')) {
            block('a shell reading commands from stdin (a pipe, < redirect or -s) could not be checked.');
          }
        }
      } else if (p === 'pwsh' || p === 'powershell') {
        // PowerShell accepts any unambiguous prefix of a parameter name, with - or /.
        if (words.some((w, i) => i > k && /^[-/]-?(e|ec|en(c(o(d(e(d(c(o(m(m(a(n(d)?)?)?)?)?)?)?)?)?)?)?)?)$/i.test(w.v))) {
          block('PowerShell -EncodedCommand could not be checked.');
        }
        const ci = words.findIndex((w, i) => i > k && /^[-/]-?c(o(m(m(a(n(d)?)?)?)?)?)?$/i.test(w.v));
        const fromStdin = ci < 0 || (words[ci + 1] && words[ci + 1].v === '-');
        if (!fromStdin) script = words.slice(ci + 1).map(scriptText).join(' ');
        else if (atCmd || ci > 0) {
          // `-Command -` (or no -Command) reads the script from stdin.
          const stdinScript = stdinScriptOf(seg);
          if (stdinScript !== null) script = stdinScript;
          else if (ci > 0 || seg.piped || seg.some((t) => t.op && t.v === '<')) {
            block('PowerShell reading commands from stdin could not be checked.');
          }
        }
      } else if (p === 'cmd') {
        const ci = words.findIndex((w, i) => i > k && /^\/[ck]$/i.test(w.v));
        if (ci > 0) script = words.slice(ci + 1).map(scriptText).join(' ');
      } else if (p === 'eval' && atCommandPosition(words, k)) {
        script = words.slice(k + 1).map(scriptText).join(' ');
        child = false;
      }
      if (script !== null) {
        if (depth >= 3) block('deeply nested shell invocation could not be checked.');
        if (child) out.push({ enter: true });
        out.push(...expand(lex(script), depth + 1));
        if (child) out.push({ exit: true });
      }
    }
  }
  return out;
}
const entries = expand(lex(cmd), 0);
const segs = entries.filter((e) => e.seg).map((e) => e.seg);
const startCwd = norm(String(input.cwd || projectDir).trim());
const SQL_CLIENTS = /^(psql|pgcli|flyway)(\.exe)?$/;
let sqlClientUsed = false;
const base = progName;

// Track cd so relative paths are resolved where they are used; child shells start in
// the parent's directory and their cd does not affect the parent.
let cwd = startCwd;
const cwdStack = [];
const segCwds = [];
for (const e of entries) {
  if (e.enter) { cwdStack.push(cwd); continue; }
  if (e.exit) { cwd = cwdStack.pop(); continue; }
  segCwds.push(cwd);
  const words = commandWords(e.seg);
  if (words.length && base(words[0].v) === 'cd' && words[1] && !unresolvable(words[1].v)) cwd = resolve(cwd, words[1].v);
}

segs.forEach((seg) => {
  const words = seg.filter((t) => !t.op);
  for (let k = 0; k < words.length; k++) {
    const w = words[k];
    // Quoted words are data, except in command position ("rm" -rf runs rm).
    if (w.quoted && !atCommandPosition(words, k)) continue;
    const prog = base(w.v);
    const args = words.slice(k + 1);
    const vals = args.map((a) => a.v);

    // 1. rm -rf (recursive + force, any flag spelling; quoted flags count too).
    if (prog === 'rm') {
      const f = shortFlags(args);
      if ((/[rR]/.test(f) || vals.includes('--recursive')) && (/f/.test(f) || vals.includes('--force'))) {
        block('recursive force delete (rm -rf).');
      }
    }
    if (prog === 'remove-item' && vals.some((v) => /^-recurse$/i.test(v)) && vals.some((v) => /^-force$/i.test(v))) {
      block('Remove-Item -Recurse -Force.');
    }

    // 2/3. git: the real subcommand comes after global options.
    if (prog === 'git') {
      let i = 0;
      while (i < args.length && /^-/.test(args[i].v)) { const f = args[i].v; i++; if (['-C', '-c', '--git-dir', '--work-tree', '--namespace'].includes(f)) i++; }
      const sub = args[i] && !args[i].quoted ? args[i].v : '';
      const subArgs = args.slice(i + 1).filter((a) => !a.quoted);
      const sv = subArgs.map((a) => a.v);
      if (sub === 'push' && subArgs.some((a) => /^--force(-with-lease)?(=|$)/.test(a.v) || /^-[a-zA-Z]*f[a-zA-Z]*$/.test(a.v) || /^\+/.test(a.v))) block('force push.');
      if (sub === 'reset' && sv.includes('--hard')) block('git reset --hard discards work.');
      if (sub === 'clean') { const f = shortFlags(subArgs); if ((/f/.test(f) || sv.includes('--force')) && /[dxX]/.test(f)) block('git clean -fd/-fx deletes untracked files.'); }
    }

    // 4. docker.
    if (prog === 'docker' || prog === 'docker-compose') {
      const uv = args.filter((a) => !a.quoted).map((a) => a.v);
      const joined = uv.join(' ');
      if (/(^| )volume (rm|remove|prune)( |$)/.test(joined)) block('docker volume removal deletes the database.');
      if (/(^| )system prune( |$)/.test(joined) && uv.includes('--volumes')) block('docker system prune --volumes.');
      const d = uv.indexOf('down');
      if (d >= 0 && uv.slice(d + 1).some((v) => v === '--volumes' || /^--volumes=/.test(v) || /^-[a-zA-Z]*v[a-zA-Z]*$/.test(v))) {
        block('docker compose down -v deletes the database volume.');
      }
    }

    // Maven: `./mvnw *` is pre-approved in settings, so block goals that run arbitrary
    // programs or scripts (exec, antrun, groovy, scripting) and -Dexec.* properties.
    if (prog === 'mvnw' || prog === 'mvnw.cmd' || prog === 'mvn') {
      // Goals may carry an execution id (exec:exec@default-cli); properties may be given as
      // -Dk=v, -D k=v, --define k=v or --define=k=v.
      // Maven's own rule: everything after the first @ is the execution id.
      const goals = args.filter((a) => !/^-/.test(a.v)).map((a) => a.v.split('@')[0]);
      // Any plugin goal (prefix:goal or group:artifact[:version]:goal), whatever its shape,
      // whose prefix or coordinates name a code-running plugin is blocked.
      const CODE_RUNNERS = /(^|[^a-z0-9])(exec|antrun|groovy|gmaven|gmavenplus|scripting|beanshell|jruby|jython|nashorn|rhino|script)([^a-z0-9]|$)/i;
      const badGoal = goals.some((g) => g.includes(':') && CODE_RUNNERS.test(g.split(':').slice(0, -1).join(':')));
      // MAVEN_ARGS / MAVEN_CONFIG can inject goals; never needed here. Any mention of them
      // in a command that runs Maven (assignment, export of several variables, $env:, set)
      // is blocked.
      if (/\bMAVEN_(ARGS|CONFIG)\b/i.test(cmd)) {
        block('setting MAVEN_ARGS / MAVEN_CONFIG for a pre-approved ./mvnw command is not allowed.');
      }
      const props = [];
      args.forEach((a, i) => {
        const v = a.v;
        if (v === '-D' || v === '--define') { if (args[i + 1]) props.push(args[i + 1].v); }
        else if (/^-D./.test(v)) props.push(v.slice(2));
        else if (/^--define=/.test(v)) props.push(v.slice(9));
      });
      if (badGoal || props.some((p) => /^exec\./.test(p))) {
        block('Maven goals that run arbitrary programs (exec:, antrun:, script plugins) are not pre-approved.');
      }
    }

    // 5. SQL clients and dropping databases.
    if (SQL_CLIENTS.test(prog)) sqlClientUsed = true;
    if (prog === 'dropdb') block('dropdb deletes a database.');
  }
});
if (sqlClientUsed && /\bdrop\s+(database|schema)\b/i.test(cmd)) block('DROP DATABASE / DROP SCHEMA sent to a SQL client.');

// 6. Protected data/seed folders. Deliberately coarse: if a command touches a protected
// folder at all (an operand inside it, or running from inside it) AND mentions anything
// from outside the repository (an outside path, a URL, host:path, or an unresolved
// $VAR / ~ / %VAR%), it is blocked, whatever the command structure (pipes, redirects,
// -exec, implicit download names). Copying synthetic fixtures OUT to /tmp is also
// blocked by this rule; copy them within the repo instead.
let touchesProtected = false;
let mentionsOutside = false;
segs.forEach((seg, idx) => {
  const here = segCwds[idx];
  if (isProtected(here)) touchesProtected = true;
  const all = seg.map((t, i) => ({ t, i }));
  for (const { t, i } of all) {
    if (t.op) continue;
    if (i === 0 && !t.quoted) continue; // the program name itself
    const v = t.v;
    if (!v || /^-/.test(v)) {
      // option with attached value, e.g. --output=/tmp/x or -o/tmp/x
      const m = /^--?[A-Za-z-]+=(.+)$/.exec(v || '');
      if (!m) continue;
      checkOperand(m[1], here);
      continue;
    }
    checkOperand(v, here);
  }
});
function checkOperand(v, here) {
  if (/^https?:\/\//i.test(v) || /^[a-z][a-z0-9+.-]*:\/\//i.test(v)) { mentionsOutside = true; return; }
  if (unresolvable(v)) { mentionsOutside = true; return; }
  const looksLikePath = /[\\/]/.test(v) || /^\.\.?$/.test(v) || /\.[A-Za-z0-9]{1,5}$/.test(v);
  if (!looksLikePath) return;
  if (v === '/dev/null' || /^\d*>&\d$/.test(v)) return;
  const abs = resolve(here, v);
  if (isProtected(abs)) touchesProtected = true;
  if (!insideRepo(abs)) mentionsOutside = true;
}
if (touchesProtected && mentionsOutside) {
  block('a command that touches a data/seed folder also refers to something outside the repository. ' +
        'Only synthetic data generated by the seed generator may live there; copy fixtures within the repo.');
}

process.exit(0);
