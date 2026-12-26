import {
  test as base,
  type Browser,
  type BrowserContext,
  type BrowserType,
  type PlaywrightWorkerArgs,
} from '@playwright/test'

import {
  assertTestActive,
  beginTest,
  endTest,
  letterGuardOf,
  protectContext,
  protectionOf,
  protectRequest,
  protectRequestFactory,
  type LetterGuard,
} from './d88.ts'
import {
  beginOwnCancellations,
  endOwnCancellations,
  keepOwnCancellations,
} from './ownCancellations.ts'

export { expect } from '@playwright/test'
export { letterGuardOf, type LetterGuard }

/*
 * The browser tests' own `test` (plan S3b.13, D88; Codex review of U7). Every spec imports
 * `test` from here, never from `@playwright/test` (src/test/d88Specs.test.ts enforces it), so
 * every way a test sends a request out of the test process is protected by `support/d88.ts`:
 *  - `d88Mode` (automatic, test-scoped, set up before any other fixture of the test) opens the
 *    test's registry before any browser context exists: watched for a `@perf` test (routing
 *    turns the HTTP cache off and would change its timing, D26), routed for every other test.
 *    Every context created while the test runs is protected in that mode and recorded; at the
 *    end it inspects every one of them, closed ones too, and fails the test if a watched context
 *    sent a result save with letters. A context opened outside a test (beforeAll, afterAll,
 *    module scope) is refused: there is no test to account for it;
 *  - `browser` (worker): launched here with Playwright's own launch, as Playwright's fixture
 *    does (a remote browser through `connectOptions` is refused); `newContext()` and `newPage()`
 *    protect each context they open; Playwright's `context` fixture opens the test's this way;
 *  - `playwright` (worker): every API request context it opens checks a result save with
 *    letters before sending, and every other way to a browser (`chromium`, `firefox`, `webkit`:
 *    `launch`, `launchPersistentContext`, `launchServer`, `connect`, `connectOverCDP`; Electron;
 *    Android) is refused: use the `browser` fixture;
 *  - `context`: protects the test's context if that has not happened yet, and fails the test if
 *    its protection is not the decided mode (so an ordering change cannot pass silently);
 *  - `request`: protected; `context.request` is protected with its context.
 * `letterGuard` is the record of the test's own context. For a context a spec opened itself,
 * `letterGuardOf(context)`.
 *
 * The same places start each test knowing of no cancelled save but its own (main-application
 * plan Amendment 8, M1.6f): every context, the test's own and any opened with
 * `browser.newContext()` or `browser.newPage()`, has its list of recently cancelled saves answered
 * in the browser with only the saves issued in this test (`support/ownCancellations.ts`);
 * everything else reaches the server as it is. Not for a timing (`@perf`) test, which is watched.
 *
 * Every context a test opens with `browser.newContext()` or `browser.newPage()` is closed when the
 * test ends, after the checks above have read what they need (M1.6f follow-up): the shared
 * `browser` lives as long as the worker, so a context left open would otherwise keep its pages,
 * their timers and their memory until the whole suite ends. No spec keeps one across tests (a
 * context opened outside a test is refused); one a test closed itself is closed again harmlessly.
 */

const BROWSER_TYPES = ['chromium', 'firefox', 'webkit'] as const
const REFUSED_LAUNCHES = [
  'launch',
  'launchPersistentContext',
  'launchServer',
  'connect',
  'connectOverCDP',
] as const

const REFUSED_BROWSER =
  'D88: a browser launched or connected outside the shared `browser` fixture is not guarded; use the `browser` fixture.'

/** Playwright's own `launch` of each browser type, kept before the entry points are refused. */
const originalLaunches = new WeakMap<object, BrowserType['launch']>()

const refusedModules = new WeakSet<object>()

/** Refuses every way to a browser but the shared fixture, and protects the request factory. */
function protectPlaywright(playwright: PlaywrightWorkerArgs['playwright']) {
  if (refusedModules.has(playwright)) return
  refusedModules.add(playwright)
  protectRequestFactory(playwright.request)
  const refuse = () => {
    throw new Error(REFUSED_BROWSER)
  }
  for (const name of BROWSER_TYPES) {
    const type: BrowserType = playwright[name]
    originalLaunches.set(type, type.launch.bind(type))
    Object.assign(type, Object.fromEntries(REFUSED_LAUNCHES.map((method) => [method, refuse])))
  }
  for (const name of ['_electron', '_android']) {
    const entry = (playwright as unknown as Record<string, Record<string, unknown> | undefined>)[
      name
    ]
    if (entry === undefined) continue
    const methods = ['launch', 'connect', 'devices', 'launchServer'].filter(
      (method) => typeof entry[method] === 'function',
    )
    Object.assign(entry, Object.fromEntries(methods.map((method) => [method, refuse])))
  }
}

/** The contexts the running test opened through the shared `browser`; null outside a test. */
let openedInTest: BrowserContext[] | null = null

/** Close the contexts a test opened (closed ones included: closing again does nothing). */
async function closeOpened(contexts: readonly BrowserContext[]) {
  await Promise.all(contexts.map((context) => context.close().catch(() => {})))
}

const protectedBrowsers = new WeakSet<Browser>()

/** Makes `browser.newContext()` and `browser.newPage()` return protected contexts and pages. */
function protectBrowser(browser: Browser) {
  if (protectedBrowsers.has(browser)) return
  protectedBrowsers.add(browser)
  const newContext = browser.newContext.bind(browser)
  const newPage = browser.newPage.bind(browser)
  Object.assign(browser, {
    newContext: async (...options: Parameters<Browser['newContext']>) => {
      assertTestActive()
      const context = await newContext(...options)
      openedInTest?.push(context)
      await protectContext(context)
      await keepOwnCancellations(context)
      return context
    },
    newPage: async (...options: Parameters<Browser['newPage']>) => {
      assertTestActive()
      const page = await newPage(...options)
      openedInTest?.push(page.context())
      await protectContext(page.context())
      await keepOwnCancellations(page.context())
      return page
    },
  })
}

const isPerf = (tags: readonly string[]) => tags.includes('@perf')

export const test = base.extend<{ letterGuard: LetterGuard; d88Mode: 'route' | 'watch' }>({
  playwright: [
    async ({ playwright }, provide) => {
      protectPlaywright(playwright)
      await provide(playwright)
    },
    { scope: 'worker' },
  ],
  browser: [
    async ({ playwright, browserName, connectOptions }, provide) => {
      if (connectOptions) throw new Error(REFUSED_BROWSER)
      const launch = originalLaunches.get(playwright[browserName])
      if (!launch) throw new Error(REFUSED_BROWSER)
      // As Playwright's own fixture: the launch options come from its `_browserOptions`.
      const browser = await launch()
      protectBrowser(browser)
      await provide(browser)
      await browser.close({ reason: 'Test ended.' })
    },
    { scope: 'worker', timeout: 0 },
  ],
  d88Mode: [
    // No fixture is needed here; the test's tags decide (Playwright requires the pattern).
    // eslint-disable-next-line no-empty-pattern
    async ({}, provide, testInfo) => {
      const mode = isPerf(testInfo.tags) ? 'watch' : 'route'
      openedInTest = []
      beginTest(mode)
      beginOwnCancellations(mode === 'route')
      await provide(mode)
      endOwnCancellations()
      const opened = openedInTest ?? []
      openedInTest = null
      try {
        // The guard's records are read first; the contexts are closed only after.
        const sent = endTest().filter(
          (protection) => !protection.routed && protection.guard.refused.length > 0,
        )
        if (sent.length > 0) {
          throw new Error('D88: a timing test sent a result save with susceptibility results.')
        }
      } finally {
        await closeOpened(opened)
      }
    },
    { auto: true },
  ],
  context: async ({ context, d88Mode }, provide) => {
    await protectContext(context)
    const routed = protectionOf(context)?.routed
    if (routed !== (d88Mode === 'route')) {
      throw new Error(`D88: this test's context should be ${d88Mode}d, but it is not.`)
    }
    await keepOwnCancellations(context)
    await provide(context)
  },
  request: async ({ request }, provide) => {
    protectRequest(request)
    await provide(request)
  },
  letterGuard: async ({ context }, provide) => {
    await provide(letterGuardOf(context))
  },
})
