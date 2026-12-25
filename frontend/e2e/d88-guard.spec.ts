import { createServer, type IncomingMessage, type Server } from 'node:http'
import type { AddressInfo } from 'node:net'

import { type APIRequestContext, type Page } from '@playwright/test'

import { isRouted, protectionOf, saveResultChecked } from './support/d88.ts'
import { expect, letterGuardOf, test } from './support/test.ts'

/*
 * The D88 letter-save guard itself (plan S3b.13; Codex review of U7), against a stub server
 * started here on 127.0.0.1, never the application's backend or database: it answers the sample
 * lookup (NPHRL-STUB-DEMO at DEMO-B, NPHRL-STUB-REAL at GPH), records every result save that
 * reaches it, and serves an empty page for the browser. Each case tries a save with letters on
 * the real-facility sample through one way out of the test process and proves it never reached
 * the server, and that the made-up facility's save does. The `@perf` cases do not run in CI
 * (`--grep-invert @perf`); `npx playwright test e2e/d88-guard.spec.ts` runs them all.
 *
 * This file is named in the static check (src/test/d88Specs.ts) as the one spec allowed to send
 * result saves directly and to start a server: that is what it tests.
 */

interface Stub {
  origin: string
  /** Accession numbers of the result saves that reached the stub, in order. */
  received: string[]
}

const FACILITY: Readonly<Record<string, string>> = {
  'NPHRL-STUB-DEMO': 'DEMO-B',
  'NPHRL-STUB-REAL': 'GPH',
}

async function bodyOf(message: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = []
  for await (const chunk of message) chunks.push(chunk as Buffer)
  return Buffer.concat(chunks).toString('utf8')
}

const guarded = test.extend<object, { stub: Stub }>({
  stub: [
    // eslint-disable-next-line no-empty-pattern
    async ({}, provide) => {
      const received: string[] = []
      const server: Server = createServer((request, response) => {
        void bodyOf(request).then((text) => {
          const path = new URL(request.url ?? '/', 'http://localhost').pathname
          const json = text ? (JSON.parse(text) as { accessionNo?: string }) : {}
          if (path === '/api/v1/samples/lookup') {
            const code = FACILITY[json.accessionNo ?? '']
            response.writeHead(code ? 200 : 404, { 'content-type': 'application/json' })
            response.end(JSON.stringify(code ? { facility: { code } } : {}))
            return
          }
          if (path === '/api/v1/results' && request.method === 'POST') {
            received.push(json.accessionNo ?? '')
            response.writeHead(201, { 'content-type': 'application/json' })
            response.end('{}')
            return
          }
          response.writeHead(200, { 'content-type': 'text/html' })
          response.end('<!doctype html><title>stub</title>')
        })
      })
      await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
      const { port } = server.address() as AddressInfo
      await provide({ origin: `http://127.0.0.1:${port}`, received })
      await new Promise<void>((resolve) => server.close(() => resolve()))
    },
    { scope: 'worker' },
  ],
  baseURL: async ({ stub }, provide) => {
    await provide(stub.origin)
  },
})

guarded.describe.configure({ mode: 'serial' })

/** A culture save with one letter on the given sample. */
const withLetters = (accessionNo: string) => ({
  accessionNo,
  attributes: { isolates: [{ organism: 'ESCHERICHIA_COLI', susceptibility: { CIP: 'R' } }] },
})

/** The same save without letters. */
const withoutLetters = (accessionNo: string) => ({
  accessionNo,
  attributes: { isolates: [{ organism: 'ESCHERICHIA_COLI' }] },
})

/** A result save from the page (the browser's own fetch); its status. */
async function saveFromPage(page: Page, body: unknown): Promise<number> {
  return page.evaluate(async (payload) => {
    const response = await fetch('/api/v1/results', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(payload),
    })
    return response.status
  }, body)
}

guarded(
  'the page sends a save with letters only for a made-up facility',
  async ({ page, context, letterGuard, stub }) => {
    stub.received.length = 0
    await page.goto('/')
    expect(isRouted(context)).toBe(true)
    expect(await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))).toBe(400)
    expect(await saveFromPage(page, withoutLetters('NPHRL-STUB-REAL'))).toBe(201)
    expect(await saveFromPage(page, withLetters('NPHRL-STUB-DEMO'))).toBe(201)
    expect(stub.received).toEqual(['NPHRL-STUB-REAL', 'NPHRL-STUB-DEMO'])
    expect(letterGuard).toEqual({ checked: ['NPHRL-STUB-DEMO'], refused: ['NPHRL-STUB-REAL'] })
  },
)

guarded(
  'unrouteAll on the context and the page leaves the guard in place',
  async ({ page, context, stub }) => {
    stub.received.length = 0
    await page.goto('/')
    await context.unrouteAll()
    await page.unrouteAll()
    expect(isRouted(context)).toBe(true)
    expect(await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))).toBe(400)
    expect(stub.received).toEqual([])
  },
)

guarded("a spec's own route that continues or fetches is checked first", async ({ page, stub }) => {
  stub.received.length = 0
  await page.goto('/')
  await page.route('**/api/v1/results', (route) => route.continue())
  expect(await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))).toBe(400)
  await page.unroute('**/api/v1/results')
  let fetchError = ''
  await page.route('**/api/v1/results', async (route) => {
    try {
      await route.fetch()
    } catch (error) {
      fetchError = String(error)
    }
    await route.fulfill({ status: 418 })
  })
  expect(await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))).toBe(418)
  expect(fetchError).toContain('D88')
  expect(stub.received).toEqual([])
})

guarded('a context the spec opens itself is guarded too', async ({ browser, stub }) => {
  stub.received.length = 0
  const context = await browser.newContext({ baseURL: stub.origin })
  try {
    const page = await context.newPage()
    await page.goto('/')
    expect(isRouted(context)).toBe(true)
    expect(await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))).toBe(400)
    expect(letterGuardOf(context).refused).toEqual(['NPHRL-STUB-REAL'])
  } finally {
    await context.close()
  }
  expect(stub.received).toEqual([])
})

/** Every API request context refuses before sending: nothing reaches the stub. */
async function expectRefusedBeforeSending(request: APIRequestContext, stub: Stub) {
  await expect(
    request.post('/api/v1/results', { data: withLetters('NPHRL-STUB-REAL') }),
  ).rejects.toThrow(/D88/)
  await expect(
    request.fetch('/api/v1/results', { method: 'POST', data: withLetters('NPHRL-STUB-REAL') }),
  ).rejects.toThrow(/D88/)
  await expect(
    request.post('/api/v1/results', { data: JSON.stringify(withLetters('NPHRL-STUB-REAL')) }),
  ).rejects.toThrow(/D88/)
  await expect(
    saveResultChecked(request, { data: withLetters('NPHRL-STUB-REAL') }),
  ).rejects.toThrow(/D88/)
  expect(stub.received).toEqual([])
  expect(
    (await request.post('/api/v1/results', { data: withLetters('NPHRL-STUB-DEMO') })).status(),
  ).toBe(201)
  expect(stub.received).toEqual(['NPHRL-STUB-DEMO'])
}

guarded(
  'API request contexts refuse a save with letters before sending it',
  async ({ request, context, playwright, stub }) => {
    stub.received.length = 0
    await expectRefusedBeforeSending(request, stub)
    stub.received.length = 0
    await expectRefusedBeforeSending(context.request, stub)
    stub.received.length = 0
    const own = await playwright.request.newContext({ baseURL: stub.origin })
    try {
      await expectRefusedBeforeSending(own, stub)
    } finally {
      await own.dispose()
    }
  },
)

guarded(
  'a timing test: its context is watched, not routed, and a save without letters goes out',
  { tag: '@perf' },
  async ({ page, context, browser, stub }) => {
    stub.received.length = 0
    expect(isRouted(context)).toBe(false)
    expect(protectionOf(context)?.routed).toBe(false)
    const opened = await browser.newContext({ baseURL: stub.origin })
    try {
      expect(isRouted(opened)).toBe(false)
    } finally {
      await opened.close()
    }
    await page.goto('/')
    expect(await saveFromPage(page, withoutLetters('NPHRL-STUB-REAL'))).toBe(201)
    expect(stub.received).toEqual(['NPHRL-STUB-REAL'])
  },
)

guarded(
  'a timing test that sends a save with letters fails at teardown',
  { tag: '@perf' },
  async ({ page }) => {
    // The fixture's teardown throws; test.fail() turns that expected failure into a pass. The
    // body asserts nothing, so the failure can only come from the teardown.
    guarded.fail()
    await page.goto('/')
    await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))
  },
)

guarded(
  'a timing test that sends a save with letters from a context it opened fails at teardown',
  { tag: '@perf' },
  async ({ browser, stub }) => {
    // As above: the failure can only come from the teardown, which inspects every context the
    // test created, closed ones included, not only the test's own.
    guarded.fail()
    const opened = await browser.newContext({ baseURL: stub.origin })
    const page = await opened.newPage()
    await page.goto('/')
    await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))
    await opened.close()
  },
)

guarded(
  'a timing test that sends a save with letters from a page it opened fails at teardown',
  { tag: '@perf' },
  async ({ browser, stub }) => {
    guarded.fail()
    const page = await browser.newPage({ baseURL: stub.origin })
    await page.goto('/')
    await saveFromPage(page, withLetters('NPHRL-STUB-REAL'))
    await page.close()
  },
)

guarded.describe('outside a test', () => {
  const refusals: string[] = []
  guarded.beforeAll(async ({ browser }) => {
    for (const open of [() => browser.newContext(), () => browser.newPage()]) {
      try {
        await open()
        refusals.push('opened')
      } catch (error) {
        refusals.push(String(error))
      }
    }
  })

  guarded('a browser context or page opened in beforeAll is refused', () => {
    expect(refusals).toHaveLength(2)
    for (const refusal of refusals)
      expect(refusal).toContain('create browser contexts and pages inside a test')
  })
})

guarded(
  'an API write to a base-relative address is refused before sending',
  async ({ playwright, stub }) => {
    stub.received.length = 0
    // A base URL with a path: `results` would resolve to the results endpoint.
    const own = await playwright.request.newContext({ baseURL: `${stub.origin}/api/v1/` })
    try {
      for (const send of [
        () => own.post('results', { data: withLetters('NPHRL-STUB-REAL') }),
        () => own.post('./results', { data: withoutLetters('NPHRL-STUB-DEMO') }),
        () => own.fetch('results', { method: 'POST', data: withLetters('NPHRL-STUB-REAL') }),
        () => own.put('results', { data: withoutLetters('NPHRL-STUB-DEMO') }),
        () => own.delete('results'),
      ]) {
        await expect(send()).rejects.toThrow(/base-relative address/)
      }
      // From the root it resolves against the origin, whatever the base path, and is checked.
      await expect(
        own.post('/api/v1/results', { data: withLetters('NPHRL-STUB-REAL') }),
      ).rejects.toThrow(/D88/)
      expect(stub.received).toEqual([])
    } finally {
      await own.dispose()
    }
  },
)

guarded('a separately launched or connected browser cannot be obtained', async ({ playwright }) => {
  const message = /use the `browser` fixture/
  for (const type of [playwright.chromium, playwright.firefox, playwright.webkit]) {
    expect(() => type.launch()).toThrow(message)
    expect(() => type.launchPersistentContext('')).toThrow(message)
    expect(() => type.launchServer()).toThrow(message)
    expect(() => type.connect('ws://127.0.0.1:9')).toThrow(message)
    expect(() => type.connectOverCDP('http://127.0.0.1:9')).toThrow(message)
  }
  const electron = (playwright as unknown as { _electron?: { launch: () => unknown } })._electron
  if (electron) expect(() => electron.launch()).toThrow(message)
})
