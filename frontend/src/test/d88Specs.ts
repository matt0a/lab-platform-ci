import { posix } from 'node:path'

import ts from 'typescript'

/*
 * D88 across the browser tests (plan S3b.13, acceptance row 38; Codex review of U7): no browser
 * test saves susceptibility letters (S, I or R) on a sample from a real facility.
 *
 * Threat model (main session): an accidental slip by a contributor, human or AI, writing a
 * browser test, not deliberate evasion. So this is an allow-list that fails closed: for anything
 * that touches the results endpoint, a `susceptibility` member or module loading, it accepts only
 * the forms below and reports everything else, to be rewritten in a supported form. The run-time
 * guard (`e2e/support/test.ts`, `e2e/support/d88.ts`) covers what a source cannot show, such as
 * letters chosen with the keyboard.
 *
 * The files: every file under Playwright's `testDir` (read from `playwright.config.ts`; a config
 * this cannot read is a problem), and every file they load by a relative path, inside or outside
 * that directory. Test files are those Playwright's default `testMatch` takes.
 *
 * Supported, and nothing else:
 *  (a) modules. A test file imports `test` from `support/test.ts` under its own name. From
 *      `@playwright/test`, only types and `expect`. No other Playwright package, and no module
 *      that opens a connection or a process (http, https, http2, net, tls, dgram, undici, ws,
 *      node-fetch, axios, got, child_process, worker_threads, cluster). Static `import`,
 *      `export … from`, `import x = require(…)`, `import(…)` and `require(…)` with a string
 *      literal are followed when relative; any other module loading is a problem;
 *  (b) requests. A call to `post`, `put`, `patch`, `delete` or `fetch` (as a method, or `fetch`
 *      itself) names its address as a string literal, a template without substitutions, or a
 *      template whose literal start fixes the first path segment under `/api/v1/` to something
 *      other than `results`; or passes route options (an object literal whose `url`, if any, is
 *      such an address); or nothing. The results endpoint itself only through
 *      `saveResultChecked`. No computed call (`request['post'](…)`), no request method taken
 *      without calling it (`const send = request.post`), no XMLHttpRequest, sendBeacon or
 *      createRequire;
 *  (c) susceptibility. A `susceptibility` member is an object literal of `CODE: 'X'` members,
 *      or sits in a call to `saveResultChecked` (which checks at run time). No shorthand, no
 *      computed key (any computed key is refused), no assignment to `.susceptibility` or
 *      `['susceptibility']`, no `"susceptibility":` inside a string;
 *  (d) letters (a radio named S, I or R by a string, by a regular expression matching one of them,
 *      or by a variable called `letter`; a written-out `susceptibility` object with a member)
 *      only in a test case (`test('…', fn)`), never in a `@perf` one, and with
 *      `expectDemoFacility` before the save that sends them (the enclosing save call when the
 *      letters are its payload, else the first "Save result" or save call after them);
 *  (e) browsers: the shared `browser` fixture only. `chromium`, `firefox`, `webkit`, `_electron`
 *      and `_android` (by name or by a literal key) and every `launch`, `launchPersistentContext`,
 *      `launchServer`, `connect` and `connectOverCDP` call are refused;
 *  (f) hooks: no `newContext()` and no `browser.newPage()` in `beforeAll`, `afterAll`,
 *      `beforeEach` or `afterEach`; contexts are opened inside the test.
 * Write addresses in (b) are rooted: a string literal must start with `/` or be an absolute URL
 * (a base-relative `results` would resolve against the base URL's path); the run-time guard
 * refuses the same.
 * Three files implement or test the guard and are exempt from (b) to (f) and from the network
 * modules of (a): `EXEMPT` below.
 */

/** The files that implement or test the guard, and why they may do what others may not. */
export const EXEMPT: Readonly<Record<string, string>> = {
  'e2e/support/d88.ts': 'implements the guard and the checked helper',
  'e2e/support/test.ts': "defines the shared test from Playwright's",
  'e2e/d88-guard.spec.ts': 'tries prohibited saves against its own stub server',
}

/** Playwright's default `testMatch` (`**\/*.@(spec|test).?(c|m)[jt]s?(x)`). */
export const DEFAULT_TEST_MATCH = /\.(spec|test)\.(c|m)?[jt]sx?$/

/** Files the check reads under the test directory. */
export const SOURCE_FILE = /\.(c|m)?[jt]sx?$/

/** One test case that records letters: its file and title. */
export interface LetterCase {
  file: string
  title: string
}

export interface D88Report {
  /** Every file read, relative to `frontend/`, in the order read. */
  files: string[]
  cases: LetterCase[]
  problems: string[]
}

const FIXTURE = 'e2e/support/test.ts'
const CHECKED_HELPER = 'saveResultChecked'
const LETTERS = ['S', 'I', 'R']
const CASE_MODIFIERS = new Set(['only', 'skip', 'fixme', 'fail', 'slow'])
const WRITE_METHODS = new Set(['post', 'put', 'patch', 'delete', 'fetch'])
const PLAYWRIGHT = '@playwright/test'
const OTHER_PLAYWRIGHT = /^(playwright|playwright-core|@playwright\/.+)$/
const NETWORK_MODULES = new Set([
  'http',
  'https',
  'http2',
  'net',
  'tls',
  'dgram',
  'child_process',
  'worker_threads',
  'cluster',
  'undici',
  'ws',
  'node-fetch',
  'axios',
  'got',
])
const REFUSED_NAMES = new Set(['XMLHttpRequest', 'sendBeacon', 'createRequire'])
/** Ways to a browser other than the shared `browser` fixture (refused, with their launchers). */
const BROWSER_ENTRIES = new Set(['chromium', 'firefox', 'webkit', '_electron', '_android'])
const LAUNCHERS = new Set([
  'launch',
  'launchPersistentContext',
  'launchServer',
  'connect',
  'connectOverCDP',
])
const HOOKS = new Set(['beforeAll', 'afterAll', 'beforeEach', 'afterEach'])

function stringValue(node: ts.Node | undefined): string | null {
  if (node && (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node))) {
    return node.text
  }
  return null
}

function propertyName(name: ts.PropertyName): string | null {
  if (
    ts.isIdentifier(name) ||
    ts.isStringLiteral(name) ||
    ts.isNoSubstitutionTemplateLiteral(name)
  ) {
    return name.text
  }
  return null
}

function isResultsPath(address: string): boolean {
  try {
    return new URL(address, 'http://localhost').pathname.replace(/\/+$/, '') === '/api/v1/results'
  } catch {
    return true
  }
}

/** How an address reads: the results endpoint, another address, or unreadable. */
function addressOf(node: ts.Expression): 'results' | 'other' | 'unreadable' | 'base-relative' {
  const text = stringValue(node)
  if (text !== null) {
    if (!text.startsWith('/') && !/^[a-z][a-z0-9+.-]*:\/\//i.test(text)) return 'base-relative'
    return isResultsPath(text) ? 'results' : 'other'
  }
  if (ts.isTemplateExpression(node)) {
    const segment = /^\/api\/v1\/([A-Za-z0-9_-]+)\//.exec(node.head.text)?.[1]
    if (segment === undefined) return 'unreadable'
    return segment === 'results' ? 'results' : 'other'
  }
  return 'unreadable'
}

/** The name a call is made by: `x.post(…)` and `fetch(…)`; null for anything else. */
function calleeName(call: ts.CallExpression): string | null {
  const callee = call.expression
  if (ts.isIdentifier(callee)) return callee.text
  if (ts.isPropertyAccessExpression(callee)) return callee.name.text
  return null
}

function isModuleName(name: string, set: Set<string>) {
  return set.has(name.replace(/^node:/, ''))
}

/** `getByRole('radio', { name: 'S' | /…/ matching S, I or R | letter, … })`. */
function isLetterRadio(node: ts.Node): boolean {
  if (!ts.isCallExpression(node)) return false
  const callee = node.expression
  if (!ts.isPropertyAccessExpression(callee) || callee.name.text !== 'getByRole') return false
  if (stringValue(node.arguments[0]) !== 'radio') return false
  const options = node.arguments[1]
  if (!options || !ts.isObjectLiteralExpression(options)) return false
  return options.properties.some((property) => {
    if (!ts.isPropertyAssignment(property) || propertyName(property.name) !== 'name') return false
    const value = property.initializer
    const text = stringValue(value)
    if (text !== null) return LETTERS.includes(text)
    if (ts.isRegularExpressionLiteral(value)) {
      const literal = value.text
      const end = literal.lastIndexOf('/')
      try {
        const pattern = new RegExp(
          literal.slice(1, end),
          literal.slice(end + 1).replace(/[gy]/g, ''),
        )
        return LETTERS.some((letter) => pattern.test(letter))
      } catch {
        return true
      }
    }
    return ts.isIdentifier(value) && /letter/i.test(value.text)
  })
}

/** A `susceptibility` object literal of plain `CODE: 'X'` members (null: not readable). */
function readableLetters(value: ts.Expression): number | null {
  if (!ts.isObjectLiteralExpression(value)) return null
  for (const member of value.properties) {
    if (!ts.isPropertyAssignment(member)) return null
    if (propertyName(member.name) === null || stringValue(member.initializer) === null) return null
  }
  return value.properties.length
}

function isCheckedHelperCall(node: ts.Node): node is ts.CallExpression {
  return ts.isCallExpression(node) && calleeName(node) === CHECKED_HELPER
}

function insideCheckedHelper(node: ts.Node): boolean {
  for (let current = node.parent; current; current = current.parent) {
    if (isCheckedHelperCall(current)) return true
  }
  return false
}

/** A call that sends a result save: the checked helper, or a write call to the results address. */
function isSaveCall(node: ts.Node): boolean {
  if (isCheckedHelperCall(node)) return true
  if (!ts.isCallExpression(node)) return false
  const name = calleeName(node)
  return (
    name !== null &&
    WRITE_METHODS.has(name) &&
    node.arguments[0] !== undefined &&
    addressOf(node.arguments[0]) === 'results'
  )
}

function enclosingSave(node: ts.Node): ts.Node | null {
  for (let current = node.parent; current; current = current.parent) {
    if (isSaveCall(current)) return current
  }
  return null
}

/** `test('title', [details,] fn)`, or with a modifier (`test.only`, `test.skip`, …). */
function caseOf(node: ts.Node): { title: string; perf: boolean } | null {
  if (!ts.isCallExpression(node)) return null
  const callee = node.expression
  const isTest =
    (ts.isIdentifier(callee) && callee.text === 'test') ||
    (ts.isPropertyAccessExpression(callee) &&
      ts.isIdentifier(callee.expression) &&
      callee.expression.text === 'test' &&
      CASE_MODIFIERS.has(callee.name.text))
  if (!isTest || node.arguments.length < 2) return null
  const title = stringValue(node.arguments[0])
  const body = node.arguments[node.arguments.length - 1]!
  if (title === null || !(ts.isArrowFunction(body) || ts.isFunctionExpression(body))) return null
  const details = node.arguments.length === 3 ? node.arguments[1]!.getText() : ''
  return { title, perf: /@perf\b/.test(title) || /@perf\b/.test(details) }
}

/** Inside the callback of `test.beforeAll`, `afterAll`, `beforeEach` or `afterEach`. */
function insideHook(node: ts.Node): boolean {
  for (let current = node.parent; current; current = current.parent) {
    if (
      ts.isCallExpression(current) &&
      ts.isPropertyAccessExpression(current.expression) &&
      HOOKS.has(current.expression.name.text)
    ) {
      return true
    }
  }
  return false
}

function enclosingCase(node: ts.Node): ts.CallExpression | null {
  for (let current = node.parent; current; current = current.parent) {
    if (caseOf(current) !== null) return current as ts.CallExpression
  }
  return null
}

function positions(root: ts.Node, matches: (node: ts.Node) => boolean): number[] {
  const found: number[] = []
  const visit = (node: ts.Node) => {
    if (matches(node)) found.push(node.getStart())
    ts.forEachChild(node, visit)
  }
  visit(root)
  return found.sort((a, b) => a - b)
}

const isDemoCall = (node: ts.Node) =>
  ts.isCallExpression(node) && calleeName(node) === 'expectDemoFacility'
const isSaveButton = (node: ts.Node) => stringValue(node) === 'Save result'

interface FileFindings {
  loads: string[]
  cases: LetterCase[]
  problems: string[]
}

const resolve = (file: string, from: string) =>
  posix.normalize(posix.join(posix.dirname(file), from))

/** The findings for one file's source (`file` relative to `frontend/`). */
export function d88File(
  file: string,
  text: string,
  testMatch: RegExp = DEFAULT_TEST_MATCH,
): FileFindings {
  const kind = /\.[cm]?[jt]sx$/.test(file) ? ts.ScriptKind.TSX : ts.ScriptKind.TS
  const source = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true, kind)
  const problems: string[] = []
  const loads: string[] = []
  const at = (node: ts.Node) =>
    `${file}:${source.getLineAndCharacterOfPosition(node.getStart()).line + 1}`
  const exempt = file in EXEMPT
  const isTestFile = testMatch.test(file)

  /** Records a module a file loads: followed when relative, refused when not allowed. */
  const load = (specifier: string, node: ts.Node) => {
    if (specifier.startsWith('.')) {
      loads.push(resolve(file, specifier))
    } else if (OTHER_PLAYWRIGHT.test(specifier) && specifier !== PLAYWRIGHT) {
      problems.push(`${at(node)}: loads ${specifier}; only types and expect from ${PLAYWRIGHT}`)
    } else if (!exempt && isModuleName(specifier, NETWORK_MODULES)) {
      problems.push(`${at(node)}: loads ${specifier}, which can send requests unchecked`)
    }
  }

  // (a) where `test` comes from, and every module loaded.
  let fixtureTest = false
  for (const statement of source.statements) {
    if (ts.isImportEqualsDeclaration(statement)) {
      const reference = statement.moduleReference
      const specifier = ts.isExternalModuleReference(reference)
        ? stringValue(reference.expression)
        : null
      if (specifier === null) {
        if (ts.isExternalModuleReference(reference)) {
          problems.push(`${at(statement)}: loads a module whose name cannot be read`)
        }
      } else {
        load(specifier, statement)
        if (specifier === PLAYWRIGHT && file !== FIXTURE) {
          problems.push(
            `${at(statement)}: loads the whole of ${PLAYWRIGHT}; import \`test\` from support/test.ts`,
          )
        }
      }
      continue
    }
    if (ts.isExportDeclaration(statement) && statement.moduleSpecifier) {
      const specifier = stringValue(statement.moduleSpecifier)!
      load(specifier, statement)
      if (specifier === PLAYWRIGHT && !statement.isTypeOnly && file !== FIXTURE) {
        const names =
          statement.exportClause && ts.isNamedExports(statement.exportClause)
            ? statement.exportClause.elements.filter((element) => !element.isTypeOnly)
            : null
        if (
          names === null ||
          names.some((element) => (element.propertyName ?? element.name).text !== 'expect')
        ) {
          problems.push(
            `${at(statement)}: re-exports from ${PLAYWRIGHT} more than types and expect`,
          )
        }
      }
      continue
    }
    if (!ts.isImportDeclaration(statement)) continue
    const specifier = stringValue(statement.moduleSpecifier)!
    load(specifier, statement)
    const clause = statement.importClause
    if (!clause || clause.isTypeOnly) continue
    const named = clause.namedBindings
    const values =
      named && ts.isNamedImports(named)
        ? named.elements.filter((element) => !element.isTypeOnly)
        : []
    if (specifier === PLAYWRIGHT && file !== FIXTURE) {
      if (clause.name || (named && ts.isNamespaceImport(named))) {
        problems.push(
          `${at(statement)}: imports the whole of ${PLAYWRIGHT}; import \`test\` from support/test.ts`,
        )
      }
      for (const element of values) {
        const imported = (element.propertyName ?? element.name).text
        if (imported === 'test') {
          problems.push(
            `${file}: imports \`test\` from ${PLAYWRIGHT}; import it from support/test.ts`,
          )
        } else if (imported !== 'expect' || element.propertyName) {
          problems.push(
            `${at(statement)}: imports ${imported} from ${PLAYWRIGHT}; only types and expect`,
          )
        }
      }
    }
    if (
      specifier.startsWith('.') &&
      [FIXTURE, FIXTURE.replace(/\.ts$/, '')].includes(resolve(file, specifier))
    ) {
      for (const element of values) {
        if ((element.propertyName ?? element.name).text !== 'test') continue
        if (element.propertyName) {
          problems.push(`${at(statement)}: imports the shared \`test\` under another name`)
        } else {
          fixtureTest = true
        }
      }
    }
  }
  if (isTestFile && !fixtureTest) {
    problems.push(`${file}: does not import \`test\` from support/test.ts`)
  }

  // (a) dynamic loading, (b), (c) and the letters of (d).
  const letters = new Map<ts.CallExpression, ts.Node[]>()
  const visit = (node: ts.Node) => {
    if (ts.isCallExpression(node)) {
      const isImport = node.expression.kind === ts.SyntaxKind.ImportKeyword
      const isRequire = ts.isIdentifier(node.expression) && node.expression.text === 'require'
      if (isImport || isRequire) {
        const specifier = stringValue(node.arguments[0])
        if (specifier === null) {
          problems.push(`${at(node)}: loads a module whose name cannot be read`)
        } else {
          load(specifier, node)
          if (specifier === PLAYWRIGHT && file !== FIXTURE) {
            problems.push(
              `${at(node)}: loads the whole of ${PLAYWRIGHT}; import \`test\` from support/test.ts`,
            )
          }
        }
      }
      if (ts.isElementAccessExpression(node.expression)) {
        problems.push(`${at(node)}: a computed call; call the method by its name`)
      }
      const name = calleeName(node)
      if (!exempt && name !== null && WRITE_METHODS.has(name) && node.arguments[0]) {
        const first = node.arguments[0]
        let address: ReturnType<typeof addressOf>
        if (ts.isObjectLiteralExpression(first)) {
          const url = first.properties.find(
            (member) =>
              member.name !== undefined &&
              ts.isIdentifier(member.name) &&
              member.name.text === 'url',
          )
          address =
            url === undefined
              ? 'other'
              : ts.isPropertyAssignment(url)
                ? addressOf(url.initializer)
                : 'unreadable'
        } else {
          address = addressOf(first)
        }
        if (address === 'results') {
          problems.push(
            `${at(node)}: saves a result through the API; use saveResultChecked (support/d88.ts)`,
          )
        } else if (address === 'unreadable') {
          problems.push(`${at(node)}: a ${name} request whose address cannot be read`)
        } else if (address === 'base-relative' && !insideCheckedHelper(node)) {
          problems.push(
            `${at(node)}: a ${name} request to a base-relative address; start it with / or write the absolute URL`,
          )
        }
      }
    }
    if (
      !exempt &&
      ts.isPropertyAccessExpression(node) &&
      WRITE_METHODS.has(node.name.text) &&
      !(ts.isCallExpression(node.parent) && node.parent.expression === node)
    ) {
      problems.push(`${at(node)}: a request method taken without calling it`)
    }
    if (!exempt && ts.isIdentifier(node) && REFUSED_NAMES.has(node.text)) {
      problems.push(`${at(node)}: ${node.text} is not supported here`)
    }
    // (e) a browser other than the shared fixture's.
    if (
      !exempt &&
      ((ts.isIdentifier(node) && BROWSER_ENTRIES.has(node.text)) ||
        (ts.isElementAccessExpression(node) &&
          BROWSER_ENTRIES.has(stringValue(node.argumentExpression) ?? '')))
    ) {
      problems.push(
        `${at(node)}: ${ts.isIdentifier(node) ? node.text : 'a browser type'} is refused; use the \`browser\` fixture`,
      )
    }
    if (!exempt && ts.isCallExpression(node) && LAUNCHERS.has(calleeName(node) ?? '')) {
      problems.push(`${at(node)}: ${calleeName(node)} is refused; use the \`browser\` fixture`)
    }
    // (f) a browser context or page opened in a hook.
    if (
      !exempt &&
      ts.isCallExpression(node) &&
      ts.isPropertyAccessExpression(node.expression) &&
      (node.expression.name.text === 'newContext' ||
        (node.expression.name.text === 'newPage' &&
          /\bbrowser$/.test(node.expression.expression.getText()))) &&
      insideHook(node)
    ) {
      problems.push(`${at(node)}: opens a browser context in a hook; open it inside the test`)
    }
    if (ts.isComputedPropertyName(node)) {
      problems.push(`${at(node)}: a computed key; write the key out`)
    }
    let letterNode: ts.Node | null = null
    if (!exempt) {
      if (ts.isPropertyAssignment(node) && propertyName(node.name) === 'susceptibility') {
        const count = readableLetters(node.initializer)
        if (count === null) {
          if (!insideCheckedHelper(node)) {
            problems.push(
              `${at(node)}: a susceptibility value that cannot be read; write the letters out`,
            )
          }
        } else if (count > 0) {
          letterNode = node
        }
      } else if (ts.isShorthandPropertyAssignment(node) && node.name.text === 'susceptibility') {
        if (!insideCheckedHelper(node)) {
          problems.push(`${at(node)}: a shorthand susceptibility member; write the letters out`)
        }
      } else if (
        ts.isBinaryExpression(node) &&
        node.operatorToken.kind === ts.SyntaxKind.EqualsToken &&
        ((ts.isPropertyAccessExpression(node.left) && node.left.name.text === 'susceptibility') ||
          (ts.isElementAccessExpression(node.left) &&
            stringValue(node.left.argumentExpression) === 'susceptibility'))
      ) {
        problems.push(`${at(node)}: susceptibility set by assignment; write the letters out`)
      } else if (
        (ts.isStringLiteral(node) ||
          ts.isNoSubstitutionTemplateLiteral(node) ||
          ts.isTemplateHead(node) ||
          ts.isTemplateMiddle(node) ||
          ts.isTemplateTail(node)) &&
        /["']?susceptibility["']\s*:/.test(node.text) &&
        /["']susceptibility/.test(node.text)
      ) {
        problems.push(`${at(node)}: a susceptibility member inside a string; write it as an object`)
      } else if (isLetterRadio(node)) {
        letterNode = node
      }
    }
    if (letterNode !== null) {
      const testCase = enclosingCase(letterNode)
      if (testCase === null) {
        problems.push(
          `${at(letterNode)}: a letter is recorded outside a test case (in a helper or hook), so no case can be checked for D88`,
        )
      } else {
        letters.set(testCase, [...(letters.get(testCase) ?? []), letterNode])
      }
    }
    ts.forEachChild(node, visit)
  }
  visit(source)

  const cases: LetterCase[] = []
  for (const [testCase, nodes] of letters) {
    const { title, perf } = caseOf(testCase)!
    cases.push({ file, title })
    const where = `${file}: '${title}'`
    if (perf) problems.push(`${where} is a timing (@perf) test and records letters`)
    const saves = [...positions(testCase, isSaveButton), ...positions(testCase, isSaveCall)].sort(
      (a, b) => a - b,
    )
    const demo = positions(testCase, isDemoCall)
    const sends = nodes
      .map((node) => enclosingSave(node)?.getStart() ?? saves.find((p) => p > node.getStart()))
      .filter((position): position is number => position !== undefined)
    if (sends.length > 0 && !demo.some((position) => position < Math.min(...sends))) {
      problems.push(`${where} saves letters without expectDemoFacility before the save`)
    }
  }
  return { loads, cases, problems }
}

/** The test roots in `playwright.config.ts`: its `testDir`, and the default `testMatch`. */
export interface TestRoots {
  testDir: string
  testMatch: RegExp
  problems: string[]
}

/**
 * Reads `testDir` (a string literal, relative to `frontend/`) from the config's `defineConfig`
 * object, and refuses what it cannot follow: a `testMatch`, `testIgnore` or `testDir` anywhere
 * else (in a project, say), or a config without that object.
 */
export function testRoots(configText: string): TestRoots {
  const source = ts.createSourceFile(
    'playwright.config.ts',
    configText,
    ts.ScriptTarget.Latest,
    true,
  )
  const problems: string[] = []
  let testDir: string | null = null
  let sawTestDir = false
  let config: ts.ObjectLiteralExpression | null = null
  const visit = (node: ts.Node) => {
    if (
      ts.isCallExpression(node) &&
      ts.isIdentifier(node.expression) &&
      node.expression.text === 'defineConfig' &&
      node.arguments[0] &&
      ts.isObjectLiteralExpression(node.arguments[0])
    ) {
      config = node.arguments[0]
    }
    if (ts.isPropertyAssignment(node) || ts.isShorthandPropertyAssignment(node)) {
      const name = ts.isPropertyAssignment(node) ? propertyName(node.name) : node.name.text
      if (name === 'testDir' && node.parent === config && ts.isPropertyAssignment(node)) {
        testDir = stringValue(node.initializer)
        sawTestDir = true
        if (testDir === null) problems.push('playwright.config.ts: testDir is not a string literal')
      } else if (name === 'testDir' || name === 'testMatch' || name === 'testIgnore') {
        problems.push(
          `playwright.config.ts: ${name} where the check cannot follow it; extend src/test/d88Specs.ts`,
        )
      }
    }
    ts.forEachChild(node, visit)
  }
  visit(source)
  if (config === null) problems.push('playwright.config.ts: no defineConfig({ … }) object')
  const dir =
    testDir === null ? 'e2e' : posix.normalize(testDir).replace(/^\.\//, '').replace(/\/$/, '')
  if (!sawTestDir && config !== null) {
    problems.push('playwright.config.ts: no testDir; the check expects one')
  }
  return { testDir: dir, testMatch: DEFAULT_TEST_MATCH, problems }
}

/**
 * The D88 report over `entries` (paths relative to `frontend/`) and every file they load by a
 * relative path, read with `read` (null: no such file).
 */
export function d88Scan(
  entries: string[],
  read: (file: string) => string | null,
  testMatch: RegExp = DEFAULT_TEST_MATCH,
): D88Report {
  const files: string[] = []
  const cases: LetterCase[] = []
  const problems: string[] = []
  const seen = new Set<string>()
  const queue = [...entries]
  while (queue.length > 0) {
    const wanted = queue.shift()!
    const candidates = SOURCE_FILE.test(wanted)
      ? [wanted]
      : ['.ts', '.tsx', '.js', '.mjs', '/index.ts', '/index.js'].map((end) => `${wanted}${end}`)
    const file = candidates.find((candidate) => seen.has(candidate) || read(candidate) !== null)
    if (file === undefined) {
      if (!/\.(json|css|svg|png)$/.test(wanted)) problems.push(`${wanted}: loaded, but not found`)
      continue
    }
    if (seen.has(file)) continue
    seen.add(file)
    files.push(file)
    const found = d88File(file, read(file)!, testMatch)
    cases.push(...found.cases)
    problems.push(...found.problems)
    queue.push(...found.loads)
  }
  return { files, cases, problems }
}
