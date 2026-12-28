// Checks that spotless-regex.js matches only the exact touched file.
// Usage: node .claude/hooks/tests/spotless-regex.test.js
const { execFileSync } = require('child_process');
const path = require('path');
const script = path.join(__dirname, '..', 'lib', 'spotless-regex.js');
const rel = 'src/main/java/gy/gov/moh/nphrl/labplatform/qc/package-info.java';
const re = new RegExp('^' + execFileSync(process.execPath, [script, rel]).toString() + '$');
const cases = [
  ['C:\\Users\\x\\lab-platform\\backend\\src\\main\\java\\gy\\gov\\moh\\nphrl\\labplatform\\qc\\package-info.java', true],
  ['/home/runner/work/r/backend/src/main/java/gy/gov/moh/nphrl/labplatform/qc/package-info.java', true],
  ['C:\\Users\\x\\lab-platform\\backend\\src\\main\\java\\gy\\gov\\moh\\nphrl\\labplatform\\results\\package-info.java', false],
  ['/home/runner/work/r/backend/src/main/java/gy/gov/moh/nphrl/labplatform/qcx/package-info.java', false],
  ['/home/runner/work/r/backend/src/main/java/gy/gov/moh/nphrl/labplatform/qc/package-infoXjava', false],
];
let fail = 0;
for (const [p, want] of cases) {
  if (re.test(p) !== want) { fail++; console.log('MISMATCH', want, p); }
}
console.log(`spotless regex tests: pass=${cases.length - fail} fail=${fail}`);
process.exit(fail ? 1 : 0);
