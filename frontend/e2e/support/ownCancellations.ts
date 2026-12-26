import type { BrowserContext, Route } from '@playwright/test'

/*
 * The check before a save that follows a save that was not made (main-application plan,
 * Amendment 8, D166): a form that opens asks the server for this user's saves of its kind that
 * were cancelled in the last 30 minutes (`GET /operations?recentlyAbandoned=true&kind=…`, anchor
 * (e)), and each one arms it, so that its next press of Save first lists what was saved since.
 *
 * The journeys share one stack and its eight logins, and run one after another. Without this, a
 * cancellation made by one test (`concurrent-tabs.spec.ts` makes several, `entry.spec.ts` and
 * `qc.spec.ts` one each) would arm every form of that login and kind that any later test opens for
 * half an hour, in any spec, and its first press of Save would meet a question about saves that
 * test never made: the suite would pass only in a lucky file order. So every test starts knowing
 * of no cancellation but its own. The shared `test` (`support/test.ts`) calls
 * `keepOwnCancellations` on every browser context of a routed test: in the browser, that one list
 * is fetched from the server as it is and answered with only the saves whose keys were issued to a
 * page of the running test. Nothing else is touched: the later saves of an anchor, the list of
 * unresolved saves, the records and every write go to the server and come back as they are. A
 * timing (`@perf`) test is watched, never routed (D26), so it is left alone.
 *
 * One test reads the server's own list: the reload of the waiting window in
 * `concurrent-tabs.spec.ts` (anchor (e)), through `readServerCancellationsIn(context)`.
 */

/** The recently cancelled saves of one kind: the list anchor (e) reads. */
const isRecentlyCancelled = (url: URL) =>
  url.pathname === '/api/v1/operations' && url.searchParams.get('recentlyAbandoned') === 'true'

interface RunningTest {
  /** The keys issued so far to a page of this test (`POST /operations`, 201). */
  issued: Set<string>
  /** Routed (every test but a timing one): only then is the list answered in the browser. */
  routed: boolean
}

let running: RunningTest | null = null
const kept = new WeakSet<BrowserContext>()
const readingServerList = new WeakSet<BrowserContext>()

/** Opened by the shared `test` with the test's D88 mode, before any context of the test exists. */
export function beginOwnCancellations(routed: boolean) {
  running = { issued: new Set(), routed }
}

/** Closed by the shared `test` after the test. */
export function endOwnCancellations() {
  running = null
}

/** The keys issued so far to a page of the running test. */
export function keysIssuedInThisTest(): ReadonlySet<string> {
  if (running === null) throw new Error('No test is running.')
  return running.issued
}

/**
 * From now on `context` reads the server's own list of recently cancelled saves, unanswered: for
 * the one test that proves anchor (e) against the real endpoint.
 */
export function readServerCancellationsIn(context: BrowserContext) {
  readingServerList.add(context)
}

/**
 * Record the keys issued to `context`'s pages, and, in a routed test, answer its list of recently
 * cancelled saves with this test's own (once per context; nothing outside a test).
 */
export async function keepOwnCancellations(context: BrowserContext) {
  const current = running
  if (current === null || kept.has(context)) return
  kept.add(context)
  context.on('response', (response) => {
    const request = response.request()
    if (request.method() !== 'POST' || response.status() !== 201) return
    if (new URL(response.url()).pathname !== '/api/v1/operations') return
    void response.json().then(
      (body: { key?: unknown }) => {
        if (typeof body.key === 'string') current.issued.add(body.key)
      },
      () => {},
    )
  })
  if (!current.routed) return
  await context.route(isRecentlyCancelled, async (route: Route) => {
    if (route.request().method() !== 'GET' || readingServerList.has(context)) {
      return route.fallback()
    }
    try {
      const response = await route.fetch()
      if (response.status() !== 200) return await route.fulfill({ response })
      const listed = (await response.json()) as { key: string }[]
      return await route.fulfill({
        response,
        json: listed.filter((operation) => current.issued.has(operation.key)),
      })
    } catch {
      // The page went away meanwhile; a failure the form must see is answered as one.
      return route.abort('failed').catch(() => {})
    }
  })
}
