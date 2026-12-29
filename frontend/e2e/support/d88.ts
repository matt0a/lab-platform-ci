import {
  expect,
  type APIRequest,
  type APIRequestContext,
  type APIResponse,
  type BrowserContext,
  type Page,
  type Request,
  type Route,
} from '@playwright/test'

/*
 * D88 for susceptibility results (plan S3b.13, acceptance row 38): no browser test saves S, I or
 * R letters on a sample from a real facility of facilities.json, only at the seed's made-up
 * facilities (`DEMO-…`). A made-up resistance pattern beside a real hospital's name could be
 * taken for a real one.
 *
 * Threat model (main session, Codex review of U7): an accidental slip by a contributor, human or
 * AI, writing a browser test; not someone deliberately evading the guard. So it fails closed at
 * the few places a request leaves the test process, and the static check in
 * `src/test/d88Specs.ts` accepts only the constructs it fully understands.
 *
 * Where a result save is checked (all installed by the shared `test` of `support/test.ts`):
 *  - browser contexts (`protectContext`): the test's own context and any a spec opens itself.
 *    Routed contexts (every test but `@perf`) hold each `POST /api/v1/results` whose body
 *    carries a `susceptibility` member anywhere until the sample's facility is looked up, and
 *    answer it in the browser with a 400, never sent, unless the facility is `DEMO-`. A spec's
 *    own route handler that sends a request itself (`route.continue()`, `route.fetch()`) is
 *    checked first; `unrouteAll()` puts the guard back at once. Timing (`@perf`) contexts are
 *    watched instead, because routing turns the HTTP cache off (D26): a save with letters is
 *    recorded as refused and fails the test at teardown;
 *  - API request contexts (`protectRequest`): `context.request` (and so `page.request`), the
 *    `request` fixture and every `playwright.request.newContext()`: their `post` and `fetch`
 *    refuse (throw) before sending a save with letters unless the sample is at a `DEMO-` facility;
 *  - `saveResultChecked`, the one way a spec writes a result through the API (the static check
 *    requires it), which checks the same before calling `post`.
 * A test that records letters also calls `expectDemoFacility` before saving.
 */

const RESULTS_PATH = '/api/v1/results'

/** The signed-in tab's bearer token, for a direct API lookup. */
async function bearer(page: Page) {
  const token = await page.evaluate(
    () =>
      (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
        .accessToken,
  )
  return { Authorization: `Bearer ${token}` }
}

type Post = APIRequestContext['post']

/** The original `post` of each protected API request context: lookups never re-enter a guard. */
const originalPosts = new WeakMap<APIRequestContext, Post>()

/** The facility code of a sample, by its accession number (`POST /samples/lookup`). */
async function facilityOf(
  request: APIRequestContext,
  accessionNo: string,
  headers: Record<string, string>,
): Promise<{ status: number; code: string | null }> {
  const post = originalPosts.get(request) ?? request.post.bind(request)
  const response = await post('/api/v1/samples/lookup', { headers, data: { accessionNo } })
  if (response.status() !== 200) return { status: response.status(), code: null }
  const sample = (await response.json()) as { facility: { code: string } | null }
  return { status: 200, code: sample.facility?.code ?? null }
}

/** D88, before saving letters: the sample is at one of the seed's made-up facilities. */
export async function expectDemoFacility(page: Page, accessionNo: string) {
  const sample = await facilityOf(page.request, accessionNo, await bearer(page))
  expect(sample.status, 'the sample is found').toBe(200)
  expect(sample.code, 'D88: letters only at a made-up facility').toMatch(/^DEMO-/)
}

/** A request body as a value, whatever form it was given in; undefined when it is not JSON. */
function parsed(body: unknown): unknown {
  try {
    if (typeof body === 'string') return JSON.parse(body) as unknown
    if (body instanceof Uint8Array) return JSON.parse(Buffer.from(body).toString('utf8'))
    return body
  } catch {
    return undefined
  }
}

function hasSusceptibility(value: unknown): boolean {
  if (Array.isArray(value)) return value.some(hasSusceptibility)
  if (typeof value !== 'object' || value === null) return false
  return Object.entries(value).some(
    ([key, member]) => key === 'susceptibility' || hasSusceptibility(member),
  )
}

/**
 * True when the body carries a `susceptibility` member anywhere, empty or not, and also when a
 * body is given that cannot be read as JSON (the closed side).
 */
export function carriesLetters(body: unknown): boolean {
  if (body === undefined || body === null) return false
  const value = parsed(body)
  if (value === undefined) return true
  return hasSusceptibility(value)
}

/** Whether an address (absolute, or relative to the base URL) is the results endpoint. */
function isResultsAddress(address: string): boolean {
  try {
    return new URL(address, 'http://localhost').pathname.replace(/\/+$/, '') === RESULTS_PATH
  } catch {
    return true
  }
}

function accessionOf(body: unknown): string {
  const value = parsed(body) as { accessionNo?: unknown } | undefined
  return typeof value?.accessionNo === 'string' ? value.accessionNo : ''
}

/** What a context's guard saw: accession numbers of result saves with letters. */
export interface LetterGuard {
  /** Saves with letters on a sample at a `DEMO-` facility, sent on. */
  readonly checked: string[]
  /** Saves with letters elsewhere (or not found, or unreadable): never sent when routed. */
  readonly refused: string[]
}

interface Save {
  method: string
  url: string
  body: unknown
  authorization: string
}

/**
 * Decides one request: sent on when it is not a result save with letters, or when its sample is
 * at a `DEMO-` facility (recorded as checked). Anything else is recorded as refused.
 */
async function allowed(
  request: APIRequestContext,
  guard: LetterGuard,
  save: Save,
): Promise<boolean> {
  if (save.method.toUpperCase() !== 'POST' || !isResultsAddress(save.url)) return true
  if (!carriesLetters(save.body)) return true
  const accessionNo = accessionOf(save.body)
  const sample = accessionNo
    ? await facilityOf(request, accessionNo, { Authorization: save.authorization })
    : { status: 0, code: null }
  if (sample.code?.startsWith('DEMO-')) {
    guard.checked.push(accessionNo)
    return true
  }
  guard.refused.push(accessionNo)
  return false
}

const REFUSED = {
  status: 400,
  contentType: 'application/problem+json',
  body: JSON.stringify({
    type: 'about:blank',
    title: 'Not sent by the browser test (D88)',
    status: 400,
    detail:
      'Susceptibility results are saved in browser tests only on a sample from a made-up facility (DEMO-).',
  }),
}

const REFUSAL_MESSAGE =
  'D88: a result save with susceptibility results on a sample that is not at a made-up (DEMO-) facility; nothing was sent.'

async function saveOf(
  route: Route,
  override?: { url?: string; method?: string; postData?: unknown },
): Promise<Save> {
  const request: Request = route.request()
  return {
    method: override?.method ?? request.method(),
    url: override?.url ?? request.url(),
    body: override?.postData ?? request.postData(),
    authorization: (await request.allHeaders())['authorization'] ?? '',
  }
}

/** A spec's route whose `continue()` and `fetch()` are checked before a request is sent. */
function checkedRoute(route: Route, request: APIRequestContext, guard: LetterGuard): Route {
  return new Proxy(route, {
    get(target, property) {
      if (property === 'continue') {
        return async (options?: Parameters<Route['continue']>[0]) => {
          if (await allowed(request, guard, await saveOf(target, options))) {
            return target.continue(options)
          }
          return target.fulfill(REFUSED)
        }
      }
      if (property === 'fetch') {
        return async (options?: Parameters<Route['fetch']>[0]): Promise<APIResponse> => {
          if (await allowed(request, guard, await saveOf(target, options))) {
            return target.fetch(options)
          }
          throw new Error(REFUSAL_MESSAGE)
        }
      }
      const value: unknown = Reflect.get(target, property, target)
      return typeof value === 'function'
        ? (value as (...a: unknown[]) => unknown).bind(target)
        : value
    },
  })
}

type RouteHandler = (route: Route, request: Request) => unknown

export interface Protection {
  guard: LetterGuard
  routed: boolean
}

const protections = new WeakMap<BrowserContext, Protection>()
const routeInstalled = new WeakSet<BrowserContext>()
const routedPages = new WeakSet<Page>()
const wrappedHandlers = new WeakMap<object, object>()

/** Makes every `route(...)` handler later registered on the page or context a checked one. */
function checkRoutes(
  target: Page | BrowserContext,
  request: APIRequestContext,
  guard: LetterGuard,
) {
  const route = target.route.bind(target) as unknown as (
    url: unknown,
    handler: RouteHandler,
    options?: unknown,
  ) => Promise<unknown>
  const unroute = target.unroute.bind(target) as unknown as (
    url: unknown,
    handler?: unknown,
  ) => Promise<unknown>
  const replacement = (url: unknown, handler: RouteHandler, options?: unknown) => {
    const inner: RouteHandler = (r, req) => handler(checkedRoute(r, request, guard), req)
    wrappedHandlers.set(handler, inner)
    return route(url, inner, options)
  }
  const unrouteReplacement = (url: unknown, handler?: unknown) =>
    unroute(
      url,
      handler === undefined ? undefined : (wrappedHandlers.get(handler as object) ?? handler),
    )
  Object.assign(target, { route: replacement, unroute: unrouteReplacement })
}

function checkPage(page: Page, context: BrowserContext, guard: LetterGuard) {
  if (routedPages.has(page)) return
  routedPages.add(page)
  checkRoutes(page, context.request, guard)
}

/** The guard's own route on a context (installed again after any `unrouteAll`). */
async function installGuardRoute(
  context: BrowserContext,
  guard: LetterGuard,
  route: BrowserContext['route'],
) {
  await route(
    (url) => url.pathname.replace(/\/+$/, '') === RESULTS_PATH,
    async (r) => {
      if (await allowed(context.request, guard, await saveOf(r))) return r.fallback()
      return r.fulfill(REFUSED)
    },
  )
  routeInstalled.add(context)
}

/** Whether the guard's route is installed on the context now. */
export function isRouted(context: BrowserContext): boolean {
  return routeInstalled.has(context)
}

/** The running test: its mode, and every guard created while it runs (closed contexts too). */
interface ActiveTest {
  mode: 'route' | 'watch'
  protections: Protection[]
}

let activeTest: ActiveTest | null = null

const OUTSIDE_A_TEST =
  'D88: create browser contexts and pages inside a test (or its beforeEach), not in beforeAll, afterAll or at module scope, so the shared test can guard them.'

/** Opened by the shared `test` before any context of a test exists (`support/test.ts`). */
export function beginTest(mode: 'route' | 'watch') {
  activeTest = { mode, protections: [] }
}

/** Closed by the shared `test` after the test: every guard created while it ran. */
export function endTest(): Protection[] {
  const ended = activeTest?.protections ?? []
  activeTest = null
  return ended
}

/** Throws unless a test is running (contexts are refused outside one). */
export function assertTestActive() {
  if (activeTest === null) throw new Error(OUTSIDE_A_TEST)
}

/**
 * Protects a browser context once, as the current test's mode says (later calls return the same
 * record): routed (the guard route, checked spec routes, `unrouteAll` re-installing it) or
 * watched; its API request context is protected either way.
 */
export async function protectContext(context: BrowserContext): Promise<LetterGuard> {
  const existing = protections.get(context)
  if (existing) return existing.guard
  if (activeTest === null) {
    await context.close()
    throw new Error(OUTSIDE_A_TEST)
  }
  const guard: LetterGuard = { checked: [], refused: [] }
  const routed = activeTest.mode === 'route'
  const protection: Protection = { guard, routed }
  protections.set(context, protection)
  activeTest.protections.push(protection)
  protectRequest(context.request, guard)
  if (!routed) {
    context.on('request', (request) => {
      if (request.method() !== 'POST' || !isResultsAddress(request.url())) return
      if (!carriesLetters(request.postData())) return
      guard.refused.push(accessionOf(request.postData()))
    })
    return guard
  }
  const route = context.route.bind(context)
  const unrouteAll = context.unrouteAll.bind(context)
  await installGuardRoute(context, guard, route)
  checkRoutes(context, context.request, guard)
  Object.assign(context, {
    unrouteAll: async (...options: Parameters<BrowserContext['unrouteAll']>) => {
      routeInstalled.delete(context)
      await unrouteAll(...options)
      await installGuardRoute(context, guard, route)
    },
  })
  for (const page of context.pages()) checkPage(page, context, guard)
  context.on('page', (page) => checkPage(page, context, guard))
  const newPage = context.newPage.bind(context)
  Object.assign(context, {
    newPage: async () => {
      const page = await newPage()
      checkPage(page, context, guard)
      return page
    },
  })
  return guard
}

/** Whether a context is protected, and how. */
export function protectionOf(context: BrowserContext): Protection | undefined {
  return protections.get(context)
}

/** The guard's record of a context the shared `test` protected. */
export function letterGuardOf(context: BrowserContext): LetterGuard {
  const protection = protections.get(context)
  if (!protection) throw new Error('This browser context has no D88 letter-save guard.')
  return protection.guard
}

const protectedRequests = new WeakSet<APIRequestContext>()

function headerValue(headers: unknown, name: string): string {
  if (typeof headers !== 'object' || headers === null) return ''
  const entry = Object.entries(headers).find(([key]) => key.toLowerCase() === name)
  return typeof entry?.[1] === 'string' ? entry[1] : ''
}

/**
 * An API write's address must not depend on the base URL's path: an absolute URL, or a path from
 * the root (`/api/v1/…`), which resolves against the origin whatever the base path is. A bare
 * relative address (`results`, `./results`, `../v1/results`) is refused before sending.
 */
function assertRootedAddress(address: string) {
  if (/^[a-z][a-z0-9+.-]*:\/\//i.test(address) || address.startsWith('/')) return
  throw new Error(
    `D88: a write to the base-relative address "${address}"; write it from the root ("/api/v1/…") or as an absolute URL.`,
  )
}

/** The body an API request would send; the closed side for forms and multipart bodies. */
function apiBody(options: unknown): unknown {
  if (typeof options !== 'object' || options === null) return undefined
  const given = options as { data?: unknown; form?: unknown; multipart?: unknown }
  if (given.form !== undefined || given.multipart !== undefined) return 'form or multipart body'
  return given.data
}

/**
 * Protects an API request context once: its `post` and `fetch` throw, sending nothing, for a
 * result save with letters unless the sample is at a `DEMO-` facility.
 */
export function protectRequest(request: APIRequestContext, guard?: LetterGuard) {
  if (protectedRequests.has(request)) return
  protectedRequests.add(request)
  const record = guard ?? { checked: [], refused: [] }
  const post = request.post.bind(request)
  const fetch = request.fetch.bind(request)
  originalPosts.set(request, post)
  const check = async (method: string, url: string, options: unknown) => {
    const save: Save = {
      method,
      url,
      body: apiBody(options),
      authorization: headerValue(
        (options as { headers?: unknown } | undefined)?.headers,
        'authorization',
      ),
    }
    if (!(await allowed(request, record, save))) throw new Error(REFUSAL_MESSAGE)
  }
  type Write = (
    url: string,
    options?: Parameters<APIRequestContext['put']>[1],
  ) => Promise<APIResponse>
  const write =
    (method: 'PUT' | 'PATCH' | 'DELETE', send: Write): Write =>
    async (url, options) => {
      assertRootedAddress(url)
      await check(method, url, options)
      return send(url, options)
    }
  Object.assign(request, {
    post: async (url: string, options?: Parameters<Post>[1]) => {
      assertRootedAddress(url)
      await check('POST', url, options)
      return post(url, options)
    },
    put: write('PUT', request.put.bind(request)),
    patch: write('PATCH', request.patch.bind(request)),
    delete: write('DELETE', request.delete.bind(request)),
    fetch: async (
      urlOrRequest: Parameters<APIRequestContext['fetch']>[0],
      options?: Parameters<APIRequestContext['fetch']>[1],
    ) => {
      const given = typeof urlOrRequest === 'string' ? null : urlOrRequest
      const method = options?.method ?? given?.method() ?? 'GET'
      const url = given ? given.url() : (urlOrRequest as string)
      const hasBody = options?.data !== undefined || options?.form || options?.multipart
      const body = hasBody ? options : { data: given?.postData() ?? undefined }
      if (!['GET', 'HEAD'].includes(method.toUpperCase()) || hasBody) assertRootedAddress(url)
      await check(method, url, body)
      return fetch(urlOrRequest, options)
    },
  })
}

const protectedFactories = new WeakSet<APIRequest>()

/** Makes every API request context the factory opens a protected one. */
export function protectRequestFactory(factory: APIRequest) {
  if (protectedFactories.has(factory)) return
  protectedFactories.add(factory)
  const newContext = factory.newContext.bind(factory)
  Object.assign(factory, {
    newContext: async (...options: Parameters<APIRequest['newContext']>) => {
      const request = await newContext(...options)
      protectRequest(request)
      return request
    },
  })
}

/**
 * The one way a spec saves a result through the API (`POST /api/v1/results`); the static check
 * refuses any other. With a `susceptibility` member it looks the sample up and throws, sending
 * nothing, unless the sample is at a `DEMO-` facility (D88).
 */
export async function saveResultChecked(
  request: APIRequestContext,
  options: { headers?: Record<string, string>; data: unknown },
): Promise<APIResponse> {
  if (carriesLetters(options.data)) {
    const accessionNo = accessionOf(options.data)
    const sample = accessionNo
      ? await facilityOf(request, accessionNo, options.headers ?? {})
      : { status: 0, code: null }
    if (!sample.code?.startsWith('DEMO-')) throw new Error(REFUSAL_MESSAGE)
  }
  return request.post(RESULTS_PATH, options)
}
