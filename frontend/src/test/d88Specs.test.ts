// @vitest-environment node
// D88 across the browser tests (plan S3b.13, acceptance row 38; Codex review of U7): an
// allow-list that fails closed. Every spec uses the shared, guarded `test`; results are saved
// through the API only by the checked helper; requests, susceptibility payloads and module
// loading are written in forms the check reads; a case that records letters asserts a made-up
// facility before saving.
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

import { d88Scan, DEFAULT_TEST_MATCH, EXEMPT, SOURCE_FILE, testRoots } from './d88Specs'

const frontendDir = fileURLToPath(new URL('../..', import.meta.url))

function readRepo(file: string): string | null {
  const path = join(frontendDir, file)
  return existsSync(path) && statSync(path).isFile() ? readFileSync(path, 'utf8') : null
}

/** Stand-ins for the two support files the in-memory specs import. */
const SUPPORT: Record<string, string> = {
  'e2e/support/test.ts': `import { test as base } from '@playwright/test'
export const test = base`,
  'e2e/support/d88.ts': 'export {}',
}

/** The report over in-memory files (paths relative to `frontend/`), with the support stand-ins. */
const scan = (files: Record<string, string>, loaded: Record<string, string> = {}) =>
  d88Scan(Object.keys(files), (file) => files[file] ?? loaded[file] ?? SUPPORT[file] ?? null)

const FIXTURE_IMPORT = `import { expect, test } from './support/test.ts'
import { expectDemoFacility, saveResultChecked } from './support/d88.ts'`

/** A spec around one test body, importing the shared test. */
const spec = (body: string, outside = '', imports = FIXTURE_IMPORT) => `
${imports}
${outside}
test('a case', async ({ page }) => {
${body}
})
`

/** The problems of one in-memory spec. */
const problemsOf = (body: string, outside = '', imports = FIXTURE_IMPORT) =>
  scan({ 'e2e/x.spec.ts': spec(body, outside, imports) }).problems

const chooseLetter = `await page.getByRole('radio', { name: 'R', exact: true }).check()`
const save = `await page.getByRole('button', { name: 'Save result' }).click()`
const noDemo = "e2e/x.spec.ts: 'a case' saves letters without expectDemoFacility before the save"
const payload = `{ accessionNo: a, attributes: { isolates: [{ organism: 'X', susceptibility: { CIP: 'R' } }] } }`

describe('the D88 check finds what it must (row 38)', () => {
  it('passes a case that asserts the facility before saving letters', () => {
    const report = scan({
      'e2e/x.spec.ts': spec(`${chooseLetter}
  await expectDemoFacility(page, accessionNo)
  ${save}`),
    })
    expect(report.problems).toEqual([])
    expect(report.cases).toEqual([{ file: 'e2e/x.spec.ts', title: 'a case' }])
  })

  it('refuses a save of letters without the facility assertion, or with it only after', () => {
    expect(problemsOf(`${chooseLetter}\n${save}`)).toEqual([noDemo])
    expect(problemsOf(`${chooseLetter}\n${save}\nawait expectDemoFacility(page, a)`)).toEqual([
      noDemo,
    ])
  })

  it('ties an inline payload to its own save: the assertion must come before that call', () => {
    const inline = `await saveResultChecked(page.request, { headers, data: ${payload} })`
    expect(problemsOf(inline)).toEqual([noDemo])
    expect(problemsOf(`${inline}\nawait expectDemoFacility(page, a)`)).toEqual([noDemo])
    expect(problemsOf(`await expectDemoFacility(page, a)\n${inline}`)).toEqual([])
  })

  describe('requests: only addresses it can read', () => {
    it('refuses a results save other than through saveResultChecked', () => {
      for (const call of [
        `await page.request.post('/api/v1/results', { data: ${payload} })`,
        `await request.fetch('/api/v1/results/', { method: 'POST' })`,
        'await request.put(`/api/v1/results`, { data })',
        "await page.evaluate(() => fetch('/api/v1/results', { method: 'POST' }))",
      ]) {
        expect(problemsOf(`await expectDemoFacility(page, a)\n  ${call}`), call).toContain(
          'e2e/x.spec.ts:7: saves a result through the API; use saveResultChecked (support/d88.ts)',
        )
      }
    })

    it('refuses an address with a substitution it cannot place, a variable or a constant', () => {
      for (const call of [
        'await request.post(`${endpoint}`, { data: body })',
        'await request.post(`${base}/api/v1/results`, { data: body })',
        'await request.post(`/api/v1/${kind}`, { data: body })',
        'await request.put(address, { data })',
        'await request.delete(RESULTS, {})',
        'await route.fetch({ url: target })',
      ]) {
        expect(problemsOf(call), call).toEqual([
          `e2e/x.spec.ts:6: a ${/\.(\w+)\(/.exec(call)![1]} request whose address cannot be read`,
        ])
      }
    })

    it('accepts literal addresses and templates whose first segment is fixed and not results', () => {
      for (const call of [
        "await page.request.post('/api/v1/operations', { data })",
        'await page.request.post(`/api/v1/operations/${key}/abandon`, { headers })',
        'await page.request.get(address)',
        'await route.fetch()',
        "await route.fetch({ headers: { a: 'b' } })",
      ]) {
        expect(problemsOf(call), call).toEqual([])
      }
    })

    it('refuses a computed call, a request method taken without calling it, and XMLHttpRequest', () => {
      expect(problemsOf("await request['post']('/api/v1/operations', { data })")).toEqual([
        'e2e/x.spec.ts:6: a computed call; call the method by its name',
      ])
      expect(problemsOf('const send = page.request.post')).toEqual([
        'e2e/x.spec.ts:6: a request method taken without calling it',
      ])
      expect(problemsOf('await page.evaluate(() => new XMLHttpRequest())')).toEqual([
        'e2e/x.spec.ts:6: XMLHttpRequest is not supported here',
      ])
      expect(problemsOf("navigator.sendBeacon('/api/v1/operations', body)")).toEqual([
        'e2e/x.spec.ts:6: sendBeacon is not supported here',
      ])
    })
  })

  describe('susceptibility: only written-out letters, or inside the checked helper', () => {
    it('refuses a variable, a call, a spread, an assignment, a string or a computed key', () => {
      for (const [body, problem] of [
        [
          'const isolate = { organism: o, susceptibility: letters }',
          'a susceptibility value that cannot be read; write the letters out',
        ],
        [
          "const isolate = { organism: o, susceptibility: lettersFor('X') }",
          'a susceptibility value that cannot be read; write the letters out',
        ],
        [
          "const isolate = { organism: o, susceptibility: { ...base, CIP: 'R' } }",
          'a susceptibility value that cannot be read; write the letters out',
        ],
        [
          'isolate.susceptibility = letters',
          'susceptibility set by assignment; write the letters out',
        ],
        [
          "isolate['susceptibility'] = letters",
          'susceptibility set by assignment; write the letters out',
        ],
        [
          'const body = \'{"isolates":[{"susceptibility":{"CIP":"R"}}]}\'',
          'a susceptibility member inside a string; write it as an object',
        ],
        [
          "const isolate = { ['susceptibility']: { CIP: 'R' } }",
          'a computed key; write the key out',
        ],
        ["const isolate = { [key]: { CIP: 'R' } }", 'a computed key; write the key out'],
      ]) {
        expect(problemsOf(body!), body).toEqual([`e2e/x.spec.ts:6: ${problem}`])
      }
    })

    it('refuses a shorthand member', () => {
      expect(problemsOf('const isolate = { organism: o, susceptibility }')).toEqual([
        'e2e/x.spec.ts:6: a shorthand susceptibility member; write the letters out',
      ])
    })

    it('lets an unreadable payload through only inside the checked helper, which checks it', () => {
      expect(
        problemsOf(`await expectDemoFacility(page, a)
  await saveResultChecked(page.request, { data: { accessionNo: a, attributes: { isolates: [{ organism: o, susceptibility }] } } })
  await saveResultChecked(page.request, { data: { accessionNo: a, attributes: { isolates: [{ organism: o, susceptibility: letters }] } } })`),
      ).toEqual([])
    })
  })

  describe('modules: what loads what', () => {
    const helper = `export async function send(request) {
  await request.post('/api/v1/results', { data: body })
}`
    const helperProblem =
      'src/test/sendHelper.ts:2: saves a result through the API; use saveResultChecked (support/d88.ts)'

    it('follows an external helper by every literal form of loading, and finds its save', () => {
      for (const load of [
        "import { send } from '../src/test/sendHelper.ts'",
        "export { send } from '../src/test/sendHelper.ts'",
        "export * from '../src/test/sendHelper'",
        "import sendHelper = require('../src/test/sendHelper.ts')",
        "const sendHelper = await import('../src/test/sendHelper.ts')",
        "const sendHelper = require('../src/test/sendHelper.ts')",
      ]) {
        const report = scan(
          { 'e2e/x.spec.ts': spec('await send(request)', load) },
          { 'src/test/sendHelper.ts': helper },
        )
        expect(report.files, load).toContain('src/test/sendHelper.ts')
        expect(report.problems, load).toEqual([helperProblem])
      }
    })

    it('refuses loading it cannot read, and Playwright or network packages', () => {
      for (const [load, problem] of [
        ['const helper = await import(name)', 'loads a module whose name cannot be read'],
        ['const helper = require(`../src/${name}`)', 'loads a module whose name cannot be read'],
        [
          "import { request } from 'playwright-core'",
          'loads playwright-core; only types and expect from @playwright/test',
        ],
        ["import http from 'node:http'", 'loads node:http, which can send requests unchecked'],
        ["import { fetch } from 'undici'", 'loads undici, which can send requests unchecked'],
        [
          "import { exec } from 'child_process'",
          'loads child_process, which can send requests unchecked',
        ],
        [
          "import { request } from '@playwright/test'",
          'imports request from @playwright/test; only types and expect',
        ],
      ]) {
        expect(problemsOf('', load), load).toEqual([`e2e/x.spec.ts:4: ${problem}`])
      }
    })

    it('requires the shared test under its own name, and Playwright only for types and expect', () => {
      expect(problemsOf('', '', "import { expect } from './support/test.ts'")).toEqual([
        'e2e/x.spec.ts: does not import `test` from support/test.ts',
      ])
      expect(problemsOf('', '', "import { test as it } from './support/test.ts'")).toEqual([
        'e2e/x.spec.ts:2: imports the shared `test` under another name',
        'e2e/x.spec.ts: does not import `test` from support/test.ts',
      ])
      expect(problemsOf('', "import * as pw from '@playwright/test'")).toEqual([
        'e2e/x.spec.ts:4: imports the whole of @playwright/test; import `test` from support/test.ts',
      ])
      expect(
        problemsOf('', '', "import { expect, test } from '@playwright/test'").filter((p) =>
          p.includes('@playwright/test'),
        ),
      ).toEqual([
        'e2e/x.spec.ts: imports `test` from @playwright/test; import it from support/test.ts',
      ])
      expect(
        scan({
          'e2e/support/helper.ts': "import { test } from '@playwright/test'\ntest.skip(true)",
        }).problems,
      ).toEqual([
        'e2e/support/helper.ts: imports `test` from @playwright/test; import it from support/test.ts',
      ])
      expect(
        problemsOf('', "import { expect as check, type Page } from '@playwright/test'"),
      ).toEqual(['e2e/x.spec.ts:4: imports expect from @playwright/test; only types and expect'])
      expect(problemsOf('', "import { type Page } from '@playwright/test'")).toEqual([])
    })

    it('holds every test file Playwright takes to the rules, .tsx and .test.ts included', () => {
      for (const file of ['e2e/x.spec.tsx', 'e2e/deep/x.test.ts', 'e2e/x.spec.mjs']) {
        const report = scan({
          [file]: `import { expect, test } from '@playwright/test'
test('a case', async ({ page }) => {
  ${chooseLetter}
  ${save}
})`,
        })
        expect(report.problems, file).toEqual([
          `${file}: imports \`test\` from @playwright/test; import it from support/test.ts`,
          `${file}: does not import \`test\` from support/test.ts`,
          `${file}: 'a case' saves letters without expectDemoFacility before the save`,
        ])
      }
      const tsx = scan({
        'e2e/x.spec.tsx': `${FIXTURE_IMPORT}
const view = <div>made up</div>
test('a case', async ({ page }) => {
  ${chooseLetter}
  ${save}
})`,
      })
      expect(tsx.problems).toEqual([
        "e2e/x.spec.tsx: 'a case' saves letters without expectDemoFacility before the save",
      ])
    })
  })

  describe('letters', () => {
    it('keyboard-only choices: unseen by the source, so every spec must use the guarded test', () => {
      const keyboard = `await page.getByRole('radio', { name: 'Not tested' }).focus()
  await page.keyboard.press('ArrowUp')
  ${save}`
      expect(problemsOf(keyboard)).toEqual([])
      expect(problemsOf(keyboard, '', "import { expect, test } from '@playwright/test'")).toEqual([
        'e2e/x.spec.ts: imports `test` from @playwright/test; import it from support/test.ts',
        'e2e/x.spec.ts: does not import `test` from support/test.ts',
      ])
    })

    it('a regular expression for the radio name that matches S, I or R', () => {
      for (const name of ['/^R$/', '/^[SIR]$/', '/s/i', '/R/g']) {
        expect(
          problemsOf(`await page.getByRole('radio', { name: ${name} }).check()\n${save}`),
          name,
        ).toEqual([noDemo])
      }
      expect(
        problemsOf(`await page.getByRole('radio', { name: /^Urine$/ }).check()\n${save}`),
      ).toEqual([])
    })

    it('refuses letters in a helper or a hook, and in a timing (@perf) case', () => {
      const helper = `async function chooseR(page) {\n  ${chooseLetter}\n}`
      expect(problemsOf('await chooseR(page)', helper)[0]).toMatch(
        /^e2e\/x\.spec\.ts:\d+: a letter is recorded outside a test case/,
      )
      const hook = `test.beforeEach(async ({ page }) => {\n  ${chooseLetter}\n})`
      expect(problemsOf('', hook)).toHaveLength(1)
      const perf = `${FIXTURE_IMPORT}
test('page load', { tag: '@perf' }, async ({ page }) => {
  ${chooseLetter}
})`
      expect(scan({ 'e2e/x.spec.ts': perf }).problems).toEqual([
        "e2e/x.spec.ts: 'page load' is a timing (@perf) test and records letters",
      ])
      const stepped = scan({
        'e2e/x.spec.ts': spec(`await test.step('letters', async () => {
    ${chooseLetter}
    await expectDemoFacility(page, a)
    ${save}
  })`),
      })
      expect(stepped.problems).toEqual([])
      expect(stepped.cases).toEqual([{ file: 'e2e/x.spec.ts', title: 'a case' }])
    })

    it('ignores what records no letter', () => {
      for (const body of [
        `await page.getByRole('radio', { name: 'Female', exact: true }).check()`,
        `await page.getByRole('radio', { name: sex, exact: true }).check()`,
        `await page.getByRole('checkbox', { name: 'R' }).check()`,
        `expect(body).toEqual({ isolates: [{ organism: 'X', susceptibility: {} }] })`,
        `// await page.getByRole('radio', { name: 'S' }).check()`,
        `const text = "getByRole('radio', { name: 'S' })"`,
        `expect(cell).toEqual({ susceptible: 3, tested: 4 })`,
        `const letters = isolate.susceptibility`,
        `test.info().annotations.push({ type: 'note', description: 'susceptibility results: 3' })`,
        save,
      ]) {
        const report = scan({ 'e2e/x.spec.ts': spec(body) })
        expect(report.problems, body).toEqual([])
        expect(report.cases, body).toEqual([])
      }
    })
  })

  describe('round 3: base-relative addresses, hooks and other browsers are refused', () => {
    it('refuses a write to a base-relative address, and accepts rooted and absolute ones', () => {
      for (const [call, method] of [
        ["await own.post('results', { data: body })", 'post'],
        ["await own.fetch('./results', { method: 'POST', data: body })", 'fetch'],
        ["await own.put('../v1/results', { data: body })", 'put'],
        ["await own.delete('operations/1')", 'delete'],
      ]) {
        expect(problemsOf(call!), call).toEqual([
          `e2e/x.spec.ts:6: a ${method} request to a base-relative address; start it with / or write the absolute URL`,
        ])
      }
      expect(
        problemsOf("await own.post('http://127.0.0.1:9/api/v1/results', { data: body })"),
      ).toEqual([
        'e2e/x.spec.ts:6: saves a result through the API; use saveResultChecked (support/d88.ts)',
      ])
      expect(
        problemsOf("await own.post('http://127.0.0.1:9/api/v1/operations', { data })"),
      ).toEqual([])
      expect(problemsOf("await own.get('results')")).toEqual([])
    })

    it('refuses a browser context or browser page opened in a hook', () => {
      for (const hook of ['beforeAll', 'afterAll', 'beforeEach', 'afterEach']) {
        for (const call of ['browser.newContext()', 'browser.newPage()']) {
          const outside = `test.${hook}(async ({ browser }) => {
  await ${call}
})`
          expect(problemsOf('', outside), `${hook} ${call}`).toEqual([
            'e2e/x.spec.ts:5: opens a browser context in a hook; open it inside the test',
          ])
        }
      }
      // A page of the test's own context, in a beforeEach, is the test's.
      const ownPage = `test.beforeEach(async ({ context }) => {
  await context.newPage()
})`
      expect(problemsOf('', ownPage)).toEqual([])
      // In the test itself, a context is fine (the run-time guard protects it).
      expect(problemsOf('const opened = await browser.newContext()')).toEqual([])
    })

    it('refuses every way to a browser but the shared fixture', () => {
      expect(problemsOf('const other = await playwright.chromium.launch()')).toEqual([
        'e2e/x.spec.ts:6: launch is refused; use the `browser` fixture',
        'e2e/x.spec.ts:6: chromium is refused; use the `browser` fixture',
      ])
      expect(problemsOf('const { webkit } = playwright')).toEqual([
        'e2e/x.spec.ts:6: webkit is refused; use the `browser` fixture',
      ])
      expect(problemsOf("const type = playwright['firefox']")).toEqual([
        'e2e/x.spec.ts:6: a browser type is refused; use the `browser` fixture',
      ])
      expect(problemsOf('const app = await playwright._electron.launch()')).toEqual([
        'e2e/x.spec.ts:6: launch is refused; use the `browser` fixture',
        'e2e/x.spec.ts:6: _electron is refused; use the `browser` fixture',
      ])
      expect(problemsOf("const remote = await type.connectOverCDP('http://127.0.0.1:9')")).toEqual([
        'e2e/x.spec.ts:6: connectOverCDP is refused; use the `browser` fixture',
      ])
      expect(problemsOf('', "import { chromium } from '@playwright/test'")).toEqual([
        'e2e/x.spec.ts:4: imports chromium from @playwright/test; only types and expect',
        'e2e/x.spec.ts:4: chromium is refused; use the `browser` fixture',
      ])
    })
  })

  describe('the test roots come from playwright.config.ts', () => {
    it('reads a literal testDir and Playwright’s default testMatch', () => {
      const roots = testRoots("export default defineConfig({ testDir: './e2e', workers: 1 })")
      expect(roots).toEqual({ testDir: 'e2e', testMatch: DEFAULT_TEST_MATCH, problems: [] })
    })

    it('refuses a config it cannot follow', () => {
      expect(testRoots('export default defineConfig({ testDir: dir })').problems).toEqual([
        'playwright.config.ts: testDir is not a string literal',
      ])
      expect(
        testRoots("export default defineConfig({ testDir: './e2e', testMatch: /x/ })").problems,
      ).toEqual([
        'playwright.config.ts: testMatch where the check cannot follow it; extend src/test/d88Specs.ts',
      ])
      expect(
        testRoots(
          "export default defineConfig({ testDir: './e2e', projects: [{ name: 'a', testDir: './other' }] })",
        ).problems,
      ).toEqual([
        'playwright.config.ts: testDir where the check cannot follow it; extend src/test/d88Specs.ts',
      ])
      expect(testRoots('export default {}').problems).toEqual([
        'playwright.config.ts: no defineConfig({ … }) object',
      ])
    })
  })

  it('names the three files that implement or test the guard, and nothing else', () => {
    expect(Object.keys(EXEMPT).sort()).toEqual([
      'e2e/d88-guard.spec.ts',
      'e2e/support/d88.ts',
      'e2e/support/test.ts',
    ])
  })
})

describe('the browser tests keep D88 for susceptibility letters (row 38)', () => {
  const roots = testRoots(readRepo('playwright.config.ts')!)
  const entries = readdirSync(join(frontendDir, roots.testDir), {
    recursive: true,
    encoding: 'utf8',
  })
    .map((file) => `${roots.testDir}/${file.replaceAll('\\', '/')}`)
    .filter((file) => SOURCE_FILE.test(file))
    .sort()
  const report = d88Scan(entries, readRepo, roots.testMatch)

  it("takes its roots from Playwright's configuration, which it can follow", () => {
    expect(roots.problems).toEqual([])
    expect(roots.testDir).toBe('e2e')
    // Every test file Playwright would run is among the files read, and is a test file here.
    const testFiles = entries.filter((file) => roots.testMatch.test(file))
    expect(testFiles).toEqual(
      expect.arrayContaining(['e2e/culture-form.spec.ts', 'e2e/d88-guard.spec.ts']),
    )
    expect(report.files).toEqual(expect.arrayContaining([...entries, 'src/test/d51.ts']))
  })

  it('finds no problem', () => {
    expect(report.problems).toEqual([])
  })

  it('finds exactly the cases that record letters today, both at a made-up facility', () => {
    // A new case that records letters is added here on purpose, after it passes the check.
    expect(report.cases).toEqual([
      {
        file: 'e2e/culture-form.spec.ts',
        title:
          'micro.entry records susceptibility results on three isolates at a made-up facility (D88)',
      },
      {
        file: 'e2e/micro-entry.spec.ts',
        title:
          'micro.entry saves susceptibility results at a made-up facility, and the result page lists them in panel order',
      },
    ])
  })
})
