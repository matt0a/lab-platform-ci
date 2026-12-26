import { type Browser, type Locator, type Page, type Response, type Route } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { allCursorPages, type CursorPage } from './support/cursorPages.ts'
import { keysIssuedInThisTest, readServerCancellationsIn } from './support/ownCancellations.ts'

/*
 * One user, two browser sessions (plan S1.13b): the server allows one
 * unresolved save per user, department and kind, so while session A's save is
 * in flight, session B is refused a key (409) and goes back to recovery.
 * Separate browser contexts share nothing but the server, unlike two forms in
 * one page. A's save is held or failed by route interception, so the overlap
 * is exact.
 *
 * Since M1.5d (Amendment 4, D158, D159) B waits while A's window still tells
 * the server it is trying the save (its lease), and cancels it only once the
 * server stops hearing from A, at the 45 s cap, or when B's user presses
 * "Cancel the earlier save" (M1.5e).
 *
 * What must hold whichever way the race goes: every save the user pressed has
 * a stated outcome, a save reported as saved exists exactly once, one reported
 * as not saved does not exist and can be entered again, and nothing is left
 * unresolved. The password is never in the repo: E2E_PASSWORD holds the fake,
 * test-only value.
 *
 * Since M1.6f (Amendment 8, D166) a window that knows of an earlier save of
 * its user that was not made (an anchor: its own save cancelled from another
 * window, an earlier save it settled as cancelled or as not gone through, or
 * one the server lists as cancelled in the last 30 minutes) asks before its
 * next save what was saved since, and lists it with three choices. The tests
 * at the end follow the reported fault (one sample registered twice) through
 * it. The earlier tests in which a window saves again after a cancellation,
 * and something was saved since, now meet that list: each makes the one
 * choice a person would ("This is a different result, save it"), and keeps
 * every assertion it had. Like every test of the suite, each test here sees
 * only the cancellations it made itself (the shared `test`,
 * `support/ownCancellations.ts`): without that, one test's cancellation would
 * arm the forms of every later test for half an hour. The reload of the
 * waiting window (anchor (e)) is the one test that reads the server's own list.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the concurrent session journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the backend to run the concurrent sessions.')

const LOGIN = 'haemchem.entry'
const DEPARTMENT = 'haem-chem'
const VALUE_A = '7.2'
const VALUE_B = '5.0'

const nav = (page: Page) => page.getByRole('navigation', { name: 'Main navigation' })
const glucoseInput = (page: Page) => page.getByRole('textbox', { name: 'Glucose (mmol/L)' })
const saveButton = (page: Page) => page.getByRole('button', { name: 'Save result' })
const saveStatus = (page: Page) => page.locator('[data-slot="save-status"] [role="status"]')

async function openSession(browser: Browser): Promise<Page> {
  const context = await browser.newContext()
  const page = await context.newPage()
  await page.goto('/login')
  await page.getByLabel('Username').fill(LOGIN)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
  return page
}

async function authHeaders(page: Page) {
  const token = await page.evaluate(
    () =>
      (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
        .accessToken,
  )
  return { Authorization: `Bearer ${token}` }
}

/** Open the sample form and fill it (patient code left for the server to create). */
async function fillSample(page: Page) {
  await nav(page).getByRole('link', { name: 'Register sample' }).click()
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
  await fillSampleFields(page)
}

/** Fill the sample form already open (accession number and patient code left to the server). */
async function fillSampleFields(page: Page) {
  await page.getByRole('radio', { name: 'Female', exact: true }).check()
  await page.getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
  await page.getByRole('combobox', { name: 'Region' }).selectOption('4')
  // Received now (the form's default, Guyana time); one minute back keeps it out of the future.
  const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
  const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
  const total = Math.max(0, hours! * 60 + minutes! - 1)
  await time.fill(
    `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
  )
}

/** Register a sample through the form; returns the accession number the server generated. */
async function registerSample(page: Page): Promise<string> {
  await fillSample(page)
  const created = page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/samples'),
  )
  await page.getByRole('button', { name: 'Register sample' }).click()
  const response = await created
  expect(response.status()).toBe(201)
  const { accessionNo } = (await response.json()) as { accessionNo: string }
  await expect(page.getByText(`Sample registered: ${accessionNo}`, { exact: true })).toBeVisible()
  return accessionNo
}

/** Open the glucose form with the sample found and the value typed, ready to save. */
async function prepareGlucose(page: Page, accession: string, value: string) {
  await page.goto(`/d/${DEPARTMENT}/results/new?test=glucose`)
  await expect(glucoseInput(page)).toBeEnabled()
  await fillGlucose(page, accession, value)
}

/** On the glucose form already open: find the sample and type the value, ready to save. */
async function fillGlucose(page: Page, accession: string, value: string) {
  await page.getByRole('textbox', { name: 'Accession number' }).fill(accession)
  await page.getByRole('button', { name: 'Find sample' }).click()
  await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
  await glucoseInput(page).fill(value)
  await expect(saveButton(page)).toBeEnabled()
}

/**
 * How many glucose results the server holds for this accession number: every page of the list,
 * by cursor (M1.17), at most 40 pages of 200 as a safety stop.
 */
async function resultCount(page: Page, accession: string): Promise<number> {
  const headers = await authHeaders(page)
  const from = new Date(Date.now() - 2 * 24 * 3_600_000).toISOString()
  const to = new Date(Date.now() + 24 * 3_600_000).toISOString()
  const items = await allCursorPages(async (cursor) => {
    const params: Record<string, string | number> = {
      department: DEPARTMENT,
      test: 'glucose',
      from,
      to,
      size: 200,
    }
    if (cursor !== undefined) params.cursor = cursor
    const response = await page.request.get('/api/v1/results', { headers, params })
    expect(response.status()).toBe(200)
    return (await response.json()) as CursorPage<{ accessionNo: string }>
  }, 40)
  return items.filter((item) => item.accessionNo === accession).length
}

/** The user's saves that still have no acknowledged outcome. */
async function unresolvedSaves(page: Page): Promise<unknown[]> {
  const response = await page.request.get('/api/v1/operations', {
    headers: await authHeaders(page),
    params: { department: DEPARTMENT, unacknowledged: true },
  })
  expect(response.status()).toBe(200)
  return (await response.json()) as unknown[]
}

/**
 * The press of Save that was refused has an outcome of its own, in the words
 * every other refused save uses, and the value is still there to save again.
 * Soft, so the journey goes on to check the other session and the server.
 */
async function expectOwnSaveReportedNotSaved(page: Page, accession: string, value: string) {
  await expect
    .soft(page.getByRole('main').getByText(`Not saved (Glucose for ${accession})`).first())
    .toBeVisible()
  await expect(glucoseInput(page)).toHaveValue(value)
}

/** Window A's words for its save cancelled from another window (UI review of 8 Dec). */
const CANCELLED_HERE =
  'this save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.'

const REASON =
  'Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.'
/** The reason after an earlier save that was saved, or whose outcome was not confirmed (Amendment 7). */
const REASON_SAVED =
  'Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.'
const REASON_UNCONFIRMED =
  'Another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.'

/**
 * At 1366×768 this sample's outcome is on screen without scrolling, has the
 * focus, and carries the other save's outcome and the reason as its accessible
 * description. Nothing else announces the same news, and nothing on the other
 * save's notice can take this form to the other sample.
 */
async function expectRefusalSeenAndSeparate(page: Page, accession: string, description: RegExp) {
  const summary = page.getByRole('region', { name: `Not saved (Glucose for ${accession})` })
  await expect(summary).toBeFocused()
  await expect(summary).toBeInViewport({ ratio: 1 })
  await expect(summary).toHaveAccessibleDescription(description)
  await expect(saveStatus(page)).toHaveAttribute('aria-live', 'off')
  await expect(page.getByRole('button', { name: /^Enter another test/ })).toHaveCount(0)
  await expect(page.getByRole('textbox', { name: 'Accession number' })).toHaveValue(accession)
  const earlier = page.getByRole('group', { name: 'Earlier saves' })
  if ((await earlier.count()) === 0) return
  await expect(earlier).toBeInViewport()
  await expect(earlier).not.toContainText(accession)
  await expect(earlier.getByRole('status')).toHaveCount(0)
}

/** A regular expression that matches this text literally, to the end of the description. */
const endsWithReason = (start: string, reason = REASON) =>
  new RegExp(`^${start}${reason.replace(/[.]/g, '\\.')}$`)

/** Press Save and return the answer to the request for a new key. */
async function pressSaveExpectingRefusedKey(page: Page) {
  const issued = page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/operations'),
  )
  await saveButton(page).click()
  const response = await issued
  expect(response.status()).toBe(409)
  expect(await response.json()).toMatchObject({ title: 'Previous save not finished' })
}

/** Save the form as it stands and expect it to be stored. */
async function saveAgain(page: Page, accession: string) {
  const created = page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/results'),
  )
  await saveButton(page).click()
  expect((await created).status()).toBe(201)
  await expect(page.getByText(`Result saved: Glucose for ${accession}`)).toBeVisible()
  await expect(saveButton(page)).toBeEnabled()
}

/**
 * The waiting state (M1.5d, Amendment 4): the earlier save is still being sent by the window
 * that holds it, so this form waits, locked, and offers to cancel it.
 */
const WAITING =
  /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/
const waitingLine = (page: Page) => page.getByRole('status').filter({ hasText: WAITING })
const cancelEarlierButton = (page: Page) =>
  page.getByRole('button', { name: 'Cancel the earlier save', exact: true })

/** The form waits for the earlier save: the line, the cancel button, the form locked. */
async function expectWaiting(page: Page) {
  await expect(waitingLine(page)).toBeVisible({ timeout: 15_000 })
  await expect(cancelEarlierButton(page)).toBeEnabled()
  await expect(
    page.getByText(
      'Cancelling stops the earlier save unless it has already gone through. You will be told here what happened to it.',
      { exact: true },
    ),
  ).toBeVisible()
  await expect(saveButton(page)).toBeDisabled()
  await expect(glucoseInput(page)).toBeDisabled()
}

/** One abandon request a session sent: conditional (`ifInactive=true`) or not, and its answer. */
interface Abandon {
  conditional: boolean
  /** When the test process saw the request (ms). */
  sentAt: number
  /** The operation's status in the answer; null when there was no answer or it failed. */
  status: Promise<string | null>
}

/** Every abandon request the page sends from now on. */
function watchAbandons(page: Page): Abandon[] {
  const abandons: Abandon[] = []
  page.on('request', (request) => {
    const url = new URL(request.url())
    if (request.method() !== 'POST') return
    if (!/^\/api\/v1\/operations\/[^/]+\/abandon$/.test(url.pathname)) return
    abandons.push({
      conditional: url.searchParams.get('ifInactive') === 'true',
      sentAt: Date.now(),
      status: request
        .response()
        .then(async (response) =>
          response?.ok() ? ((await response.json()) as { status: string }).status : null,
        )
        .catch(() => null),
    })
  })
  return abandons
}

/** The abandons sent so far, with their answers. */
async function answered(abandons: Abandon[]) {
  return Promise.all(
    abandons.map(async ({ conditional, sentAt, status }) => ({
      conditional,
      sentAt,
      status: await status,
    })),
  )
}

/** Every create of session A fails as a network failure: nothing reaches the server. */
async function failCreates(page: Page) {
  await page.route('**/api/v1/results', (route: Route) =>
    route.request().method() === 'POST' ? route.abort('connectionreset') : route.fallback(),
  )
}

/**
 * Session A, whose creates were failing, sends its save again with "Check now": it reaches the
 * server, which refuses it as cancelled (409), and A says "Not saved" with its value kept.
 */
async function checkNowFindsCancelled(page: Page, accession: string, value: string) {
  const panel = page.getByRole('region', { name: 'Save status unknown' })
  await expect(panel).toBeVisible()
  const create = page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/results'),
  )
  await page.unroute('**/api/v1/results')
  await panel.getByRole('button', { name: 'Check now' }).click()
  const response = await create
  expect(response.status()).toBe(409)
  expect(await response.json()).toMatchObject({ title: 'Save cancelled' })
  await expect(saveStatus(page)).toContainText(`Not saved (Glucose for ${accession})`)
  // It points at the window that cancelled it, so the result is not entered twice (UI review of
  // 8 Dec, blocking 1).
  await expect(saveStatus(page)).toContainText(CANCELLED_HERE)
  await expect(saveButton(page)).toBeEnabled()
  await expect(glucoseInput(page)).toHaveValue(value)
}

/** Holds session A's create at the chosen point until `release` is called. */
function holdCreate(page: Page, point: 'before-the-server' | 'after-the-commit') {
  let release = () => {}
  const released = new Promise<void>((resolve) => {
    release = resolve
  })
  let reportHeld = () => {}
  const held = new Promise<void>((resolve) => {
    reportHeld = resolve
  })
  const routed = page.route('**/api/v1/results', async (route: Route) => {
    if (route.request().method() !== 'POST') return route.fallback()
    if (point === 'before-the-server') {
      reportHeld()
      await released
      return route.continue()
    }
    const response = await route.fetch()
    reportHeld()
    await released
    return route.fulfill({ response })
  })
  return { routed, held, release }
}

/*
 * The check before a save that follows an earlier save that was not made (M1.6f, Amendment 8):
 * its words (plan "Texts"), where it is shown, and the requests that prove what was sent.
 */
const RESULT_CHECK = 'Was this result already entered?'
const SAMPLE_CHECK = 'Was this sample already registered?'
const RESULT_INTRO =
  /^Your result save started at \d{2}:\d{2} was not saved\. Since then you entered these results in Haematology\/Chemistry\. Compare them with the one in the form\.$/
const SAMPLE_INTRO =
  /^Your sample registration started at \d{2}:\d{2} was not saved\. Since then you registered these samples in Haematology\/Chemistry\. Compare them with the one in the form\.$/
const SAME_SAMPLE_AND_TEST = 'Same sample and test as the one in the form.'
const SAME_ACCESSION = 'Same accession number as the one in the form.'
const SAMPLE_DISCARDED =
  'Not registered again. Nothing was saved, and the form is empty for the next sample.'
/** What a refused result after a check asks for (Amendment 8, "The result refusal after a check"). */
const COMPARE_FIRST =
  'Compare its value with the one in the form before doing anything else. If they differ, do not enter it again: find out which value is right first.'
/** The waiting window after "Cancel the earlier save" (Amendment 7). */
const SAMPLE_CANCELLED_THERE =
  /^Your sample registration started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, save it there\. Otherwise enter it again\.$/
const RESULT_CANCELLED_THERE =
  /^Your result save started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, save it there\. Otherwise enter it again\.$/

/** The check's choices, by their heading. */
const checkpointOf = (page: Page, heading: string) =>
  page.getByRole('region', { name: heading, exact: true })
const registerButton = (page: Page) =>
  page.getByRole('button', { name: 'Register sample', exact: true })

/** A sample as the server returned it on registration: only what the check's list shows of it. */
interface RegisteredSample {
  id: string
  accessionNo: string
  patientCode: string
}

/** A listed item's text as a person reads it (the dates' no-break spaces as spaces). */
async function itemText(item: Locator): Promise<string> {
  return ((await item.textContent()) ?? '').replace(/\s+/g, ' ')
}

const isLaterSaves = (response: Response) =>
  response.request().method() === 'GET' &&
  /^\/api\/v1\/operations\/[^/]+\/later-saves$/.test(new URL(response.url()).pathname)

/** The answer to the next request for what was saved since an earlier save (the check). */
const laterSavesAnswer = (page: Page) => page.waitForResponse(isLaterSaves, { timeout: 15_000 })

const sampleCreated = (page: Page) =>
  page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/samples'),
  )
const resultCreated = (page: Page) =>
  page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/results'),
  )

/** Every request for a key and every create the page sends from now on (method and path only). */
function watchSaves(page: Page): string[] {
  const sent: string[] = []
  page.on('request', (request) => {
    if (request.method() !== 'POST') return
    const path = new URL(request.url()).pathname
    if (['/api/v1/operations', '/api/v1/samples', '/api/v1/results'].includes(path)) {
      sent.push(`POST ${path}`)
    }
  })
  return sent
}

/**
 * The one result listed by the check: `listed`'s sample, test and value, and when it was entered;
 * "Same sample and test as the one in the form." only when `same`. No accession number or
 * patient code reaches a failure message: the item's text is compared here, not printed.
 * Returns the time it was entered (HH:MM).
 */
async function expectListedResult(
  region: Locator,
  listed: { accession: string; value: string },
  same: boolean,
): Promise<string> {
  const items = region.getByRole('listitem')
  await expect(items).toHaveCount(1)
  const text = await itemText(items.first())
  expect(
    text.startsWith(`Glucose for ${listed.accession}: ${listed.value} mmol/L. Entered at `),
    'the item names the result saved since: its test, sample and value',
  ).toBe(true)
  const at = /\. Entered at (\d{2}:\d{2})\./.exec(text)?.[1]
  expect(at, 'the item says when the result was entered').toBeDefined()
  await expect(region.getByText(SAME_SAMPLE_AND_TEST, { exact: true })).toHaveCount(same ? 1 : 0)
  return at!
}

/**
 * Amendment 8 (M1.6f), the one press added to the earlier tests: this window knows of an earlier
 * save that was not made, and `listed` (another sample's result) has been saved since. Its press
 * of Save first lists that result, with "Back to the form" focused and no fact marked; "This is a
 * different result, save it", the choice a person makes for another sample, then saves it, and it
 * is stored exactly as `saveAgain` expects.
 */
async function saveAgainAfterTheCheck(
  page: Page,
  accession: string,
  listed: { accession: string; value: string },
) {
  const asked = laterSavesAnswer(page)
  await saveButton(page).click()
  expect((await asked).status()).toBe(200)
  const region = checkpointOf(page, RESULT_CHECK)
  await expect(region).toBeVisible()
  await expect(region.getByText(RESULT_INTRO)).toBeVisible()
  await expect(region.getByRole('button', { name: 'Back to the form', exact: true })).toBeFocused()
  await expectListedResult(region, listed, false)
  const created = resultCreated(page)
  await region
    .getByRole('button', { name: 'This is a different result, save it', exact: true })
    .click()
  expect((await created).status()).toBe(201)
  await expect(page.getByText(`Result saved: Glucose for ${accession}`)).toBeVisible()
  await expect(saveButton(page)).toBeEnabled()
  await expect(region).toHaveCount(0)
}

/** Window A registers the sample on its form; the create never reaches the server. */
async function sampleUnansweredIn(page: Page) {
  await fillSample(page)
  await page.route('**/api/v1/samples', (route: Route) =>
    route.request().method() === 'POST' ? route.abort('connectionreset') : route.fallback(),
  )
  await registerButton(page).click()
  await expect(page.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
}

/**
 * Window B opens the sample form, waits for A's registration, and cancels it with "Cancel the
 * earlier save" (it settles it as cancelled: anchor (d)). Its form is then empty and unlocked.
 */
async function cancelSampleFrom(page: Page) {
  await nav(page).getByRole('link', { name: 'Register sample' }).click()
  await expect(waitingLine(page)).toBeVisible({ timeout: 15_000 })
  await cancelEarlierButton(page).click()
  await expect(page.getByText(SAMPLE_CANCELLED_THERE)).toBeVisible({ timeout: 15_000 })
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
}

/**
 * Window A, whose create never got through, sends it again with "Check now": the server refuses
 * it as cancelled (409), A says so (anchor (a)) and still shows its values.
 */
async function sampleCheckNowFindsCancelled(page: Page) {
  const panel = page.getByRole('region', { name: 'Save status unknown' })
  await page.unroute('**/api/v1/samples')
  const refused = sampleCreated(page)
  await panel.getByRole('button', { name: 'Check now' }).click()
  const response = await refused
  expect(response.status()).toBe(409)
  expect(await response.json()).toMatchObject({ title: 'Save cancelled' })
  await expect(saveStatus(page)).toContainText(CANCELLED_HERE)
  await expect(page.getByRole('combobox', { name: 'Region' })).toHaveValue('4')
  await expect(page.getByRole('combobox', { name: 'Age band' })).toHaveValue('25-34')
  await expect(registerButton(page)).toBeEnabled()
}

/**
 * Register the filled form in a window that knows of a registration that was not made, when
 * nothing has been registered since: it asks first, the answer is empty, and it registers at
 * once, with no question. Returns the sample the server created.
 */
async function registerAfterAnEmptyCheck(page: Page): Promise<RegisteredSample> {
  const asked = laterSavesAnswer(page)
  const created = sampleCreated(page)
  await registerButton(page).click()
  const answer = await asked
  expect(answer.status()).toBe(200)
  expect(await answer.json()).toEqual({ saves: [], more: false })
  const response = await created
  expect(response.status()).toBe(201)
  const sample = (await response.json()) as RegisteredSample
  await expect(
    page.getByText(`Sample registered: ${sample.accessionNo}`, { exact: true }),
  ).toBeVisible()
  await expect(checkpointOf(page, SAMPLE_CHECK)).toHaveCount(0)
  return sample
}

/**
 * The check lists exactly one sample, `listed`: its number, patient and times, and no fact (the
 * number was left blank in this form). No accession number or patient code reaches a failure
 * message: the item's text is compared here, not printed.
 */
async function expectOnlySampleListed(region: Locator, listed: RegisteredSample) {
  const items = region.getByRole('listitem')
  await expect(items).toHaveCount(1)
  const text = await itemText(items.first())
  expect(
    text.startsWith(`${listed.accessionNo}: patient ${listed.patientCode}, received `),
    'the item names the sample registered since and its patient',
  ).toBe(true)
  expect(
    /, received \d{1,2} \w{3} \d{4}, \d{2}:\d{2}\. Registered at \d{2}:\d{2}\.$/.test(text),
    'the item says when the sample was received and when it was registered',
  ).toBe(true)
  await expect(region.getByText(SAME_ACCESSION, { exact: true })).toHaveCount(0)
}

/**
 * Press Register on the filled form of a window that knows of a registration that was not made,
 * after `listed` was registered: the check lists it (its number, patient and times; no fact, as
 * the number was left blank here), "Back to the form" has the focus and the form is locked.
 * Returns the choices.
 */
async function pressRegisterExpectingChoices(page: Page, listed: RegisteredSample) {
  const asked = laterSavesAnswer(page)
  await registerButton(page).click()
  expect((await asked).status()).toBe(200)
  const region = checkpointOf(page, SAMPLE_CHECK)
  await expect(region).toBeVisible()
  await expect(region.getByText(SAMPLE_INTRO)).toBeVisible()
  await expectOnlySampleListed(region, listed)
  await expect(region.getByRole('button')).toHaveText([
    'Back to the form',
    'This is a different sample, register it',
    'Already registered, discard this one',
  ])
  await expect(region.getByRole('button', { name: 'Back to the form', exact: true })).toBeFocused()
  // The form stays locked while the choices are shown.
  await expect(page.getByRole('combobox', { name: 'Region' })).toBeDisabled()
  await expect(registerButton(page)).toBeDisabled()
  return region
}

/** After "Already registered, discard this one": the notice has the focus, the form is empty. */
async function expectSampleDiscarded(page: Page) {
  const notice = page.locator('[data-slot="save-discarded"]')
  await expect(notice).toHaveText(SAMPLE_DISCARDED)
  await expect(notice).toHaveAttribute('role', 'status')
  await expect(notice).toBeFocused()
  await expect(checkpointOf(page, SAMPLE_CHECK)).toHaveCount(0)
  await expect(page.getByRole('combobox', { name: 'Region' })).toHaveValue('')
  await expect(page.getByRole('combobox', { name: 'Age band' })).toHaveValue('')
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
  await expect(registerButton(page)).toBeEnabled()
}

/**
 * The reported fault (UI review of 8 Dec 2026; Amendment 8): window A's registration gets no
 * answer; window B opens the form, waits, cancels it, and registers the same sample again (its
 * number generated; B asks first, and nothing was registered since); A, told with "Check now"
 * that its own was cancelled, still shows the values. Returns the sample B registered.
 */
async function registeredInBAfterCancelling(a: Page, b: Page): Promise<RegisteredSample> {
  await test.step('A registers a sample; its create gets no answer', () => sampleUnansweredIn(a))
  await test.step('B opens the form, waits, and cancels the earlier save', () =>
    cancelSampleFrom(b))
  const registered =
    await test.step('B registers the sample again: it asks first, and nothing was registered since', async () => {
      await fillSampleFields(b)
      return registerAfterAnEmptyCheck(b)
    })
  await test.step('A learns that its registration was cancelled, and keeps its values', () =>
    sampleCheckNowFindsCancelled(a))
  return registered
}

const MORE_SAMPLES =
  'You registered more samples since then. Only the first 5 are shown; the one you are looking for may not be among them.'

/** A save as the server lists it among the recently cancelled ones (metadata only). */
interface ListedOperation {
  key: string
  kind: string
  status: string
  issuedAt: string
  acknowledgedAt: string | null
}

/*
 * M1.6f, anchor (e) against the real endpoint: the one test of the suite whose window reads the
 * server's own list of recently cancelled saves (every other test, and window A here, is answered
 * with its own cancellations only: support/ownCancellations.ts). First in the file, so that on a
 * stack where no earlier test cancelled a sample registration of this login in the last 30 minutes
 * (a fresh one, as in CI) its own cancellation is the oldest the server lists, and the check that
 * the reloaded window lists exactly the sample registered since runs. On a stack with older
 * cancellations of this login the window asks about the oldest of them, as the rule says, and the
 * test checks that against the server's answer instead (the weak branch). Which branch ran is
 * recorded as the test's `anchor-e` annotation. In CI, which always starts from a fresh seed, the
 * strong branch is required: the weak one fails the test. Only locally, on a reused stack, is the
 * weak branch allowed, with its annotation.
 */
test.describe('one user in two sessions: a reload keeps the check (M1.6f, anchor (e))', () => {
  // No retry (CI otherwise retries once): a retry would run on a stack that already holds this
  // test's cancellation from the first attempt, so only a first attempt can prove the strong branch.
  test.describe.configure({ retries: 0 })

  test('anchor (e): the waiting window, reloaded after it acknowledged the cancellation, still lists what was registered since', async ({
    browser,
  }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    await test.step('A registers a sample; its create gets no answer', () => sampleUnansweredIn(a))
    await test.step('B opens the form, waits, cancels the earlier save and acknowledges it', async () => {
      await cancelSampleFrom(b)
      // Acknowledged: nothing of the user's is left unresolved, so no list of earlier saves can
      // bring it back; only the server's list of recent cancellations can.
      expect(await unresolvedSaves(b)).toEqual([])
    })
    const registered =
      await test.step('A learns it was cancelled and registers the sample', async () => {
        await sampleCheckNowFindsCancelled(a)
        return registerAfterAnEmptyCheck(a)
      })

    // From here B reads the server's own list, unanswered in the browser.
    readServerCancellationsIn(b.context())

    const { ours, oldest } =
      await test.step('B reloads: the form forgets what it knew, and the server lists the cancelled registration as cancelled and acknowledged', async () => {
        const recent = b.waitForResponse((response) => {
          const url = new URL(response.url())
          return (
            response.request().method() === 'GET' &&
            url.pathname === '/api/v1/operations' &&
            url.searchParams.get('recentlyAbandoned') === 'true' &&
            url.searchParams.get('kind') === 'sample'
          )
        })
        await b.reload()
        const answer = await recent
        expect(answer.status()).toBe(200)
        const listed = (await answer.json()) as ListedOperation[]
        const issued = keysIssuedInThisTest()
        const mine = listed.filter((operation) => issued.has(operation.key))
        expect(mine.map(({ kind, status }) => ({ kind, status }))).toEqual([
          { kind: 'sample', status: 'ABANDONED' },
        ])
        expect(mine[0]!.acknowledgedAt).not.toBeNull()
        await expect(b.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
        // The check asks about the oldest anchor: by start time, then key (as the form orders them).
        const sorted = [...listed].sort(
          (x, y) => Date.parse(x.issuedAt) - Date.parse(y.issuedAt) || x.key.localeCompare(y.key),
        )
        return { ours: mine[0]!, oldest: sorted[0]! }
      })

    const sent = watchSaves(b)
    const region =
      await test.step('B enters the sample again: its press asks about the oldest cancellation listed, and lists what A registered', async () => {
        await fillSampleFields(b)
        const asked = laterSavesAnswer(b)
        await registerButton(b).click()
        const answer = await asked
        expect(answer.status()).toBe(200)
        expect(new URL(answer.url()).pathname).toBe(`/api/v1/operations/${oldest.key}/later-saves`)
        const since = (await answer.json()) as {
          saves: { resource: { id: string } | null }[]
          more: boolean
        }
        const choices = checkpointOf(b, SAMPLE_CHECK)
        await expect(choices).toBeVisible()
        await expect(choices.getByText(SAMPLE_INTRO)).toBeVisible()
        await expect(choices.getByRole('listitem')).toHaveCount(since.saves.length)
        await expect(choices.getByText(MORE_SAMPLES, { exact: true })).toHaveCount(
          since.more ? 1 : 0,
        )
        await expect(
          choices.getByRole('button', { name: 'Back to the form', exact: true }),
        ).toBeFocused()
        if (oldest.key === ours.key) {
          // This test's cancellation is the oldest listed: exactly the sample A registered since.
          test.info().annotations.push({ type: 'anchor-e', description: 'strong' })
          expect(since.saves.map((save) => save.resource?.id)).toEqual([registered.id])
          await expectOnlySampleListed(choices, registered)
        } else {
          // An older cancellation of this login is listed: allowed only on a reused local stack,
          // never in CI, which always starts from a fresh seed.
          test.info().annotations.push({
            type: 'anchor-e',
            description: 'weak: older cancellations of this login are listed',
          })
          expect(
            process.env.CI ?? '',
            'an earlier test cancelled a save of this login before the reload test: the reload test must run first among them',
          ).toBe('')
          // A's sample, registered after the oldest cancellation, is among the five shown or
          // beyond them.
          expect(
            since.saves.some((save) => save.resource?.id === registered.id) || since.more,
            'the sample A registered is listed, or the list says there are more',
          ).toBe(true)
        }
        return choices
      })

    await test.step('B discards it: nothing is sent, nothing is left unresolved', async () => {
      await region
        .getByRole('button', { name: 'Already registered, discard this one', exact: true })
        .click()
      await expectSampleDiscarded(b)
      expect(await unresolvedSaves(b)).toEqual([])
      expect(sent).toEqual([])
    })
  })
})

test.describe('one user in two sessions', () => {
  /*
   * M1.5e (Amendment 4): A's creates fail as network failures instead of being held. Under the
   * lease rule a held create would outlive A's own 30 s save time-out inside B's 45 s wait, so
   * the case "a save that keeps failing past the wait" is made by failing it: A stays "Save
   * status unknown", retrying, and keeps its lease; B waits for the 45 s cap, then cancels it.
   */
  test('a save that keeps failing past the wait: the other session cancels it, and both say so', async ({
    browser,
  }) => {
    test.setTimeout(150_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    const accessionB = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await prepareGlucose(b, accessionB, VALUE_B)

    await failCreates(a)
    await saveButton(a).click()
    await expect(a.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
    const abandons = watchAbandons(b)

    await test.step('session B is refused a key and recovers', async () => {
      await pressSaveExpectingRefusedKey(b)
      // A is still trying, so B waits for it, until the cap.
      await expectWaiting(b)
      // Ended by the cap: it points at the window that may still show it (UI review of 8 Dec).
      await expect(
        b.getByText(
          /^Your result save started at \d{2}:\d{2} in another tab or window did not go through\.$/,
        ),
      ).toBeVisible({ timeout: 60_000 })
      await expect(saveButton(b)).toBeEnabled()
      // Settled by the cap: the unconditional abandon, sent once, 45 s after the wait began.
      const sent = await answered(abandons)
      const first = sent[0]!
      const unconditional = sent.filter((abandon) => !abandon.conditional)
      expect(first).toMatchObject({ conditional: true, status: 'ISSUED' })
      expect(unconditional).toHaveLength(1)
      expect(unconditional[0]!.status).toBe('ABANDONED')
      expect(unconditional[0]!.sentAt - first.sentAt).toBeGreaterThanOrEqual(44_000)
    })

    await test.step('session B says its own save was not made and keeps the value', async () => {
      await expectOwnSaveReportedNotSaved(b, accessionB, VALUE_B)
      await expectRefusalSeenAndSeparate(
        b,
        accessionB,
        endsWithReason(
          'Your result save started at \\d{2}:\\d{2} in another tab or window did not go through\\. ',
        ),
      )
    })

    await test.step('session A learns its save was cancelled and keeps the value', async () => {
      // The late create after the abandon is refused (A's retry, sent with "Check now").
      await checkNowFindsCancelled(a, accessionA, VALUE_A)
      await expect(saveStatus(a)).toContainText(`Not saved (Glucose for ${accessionA})`)
      await expect(saveButton(a)).toBeEnabled()
      await expect(glucoseInput(a)).toHaveValue(VALUE_A)
    })

    await test.step('neither result exists, and both can be entered again exactly once', async () => {
      expect(await resultCount(a, accessionA)).toBe(0)
      expect(await resultCount(a, accessionB)).toBe(0)
      await a.unroute('**/api/v1/results')
      // A asks first (its save was cancelled from B); nothing was entered since, so it saves.
      await saveAgain(a, accessionA)
      // M1.6f (Amendment 8): B settled A's save as not gone through, and A's result has been
      // entered since, so B's press first lists it; B's own sample is another one.
      await saveAgainAfterTheCheck(b, accessionB, { accession: accessionA, value: VALUE_A })
      expect(await resultCount(a, accessionA)).toBe(1)
      expect(await resultCount(a, accessionB)).toBe(1)
      expect(await unresolvedSaves(a)).toEqual([])
    })
  })

  test('a save still on its way: the other window waits, and the first save completes', async ({
    browser,
  }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    const accessionB = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await prepareGlucose(b, accessionB, VALUE_B)
    const abandons = watchAbandons(b)

    const hold = holdCreate(a, 'before-the-server')
    await hold.routed
    try {
      await saveButton(a).click()
      await hold.held

      await test.step('session B is refused a key and waits for the save on its way', async () => {
        await pressSaveExpectingRefusedKey(b)
        await expectWaiting(b)
        // Nothing is cancelled while A is trying: only the conditional abandon, answered ISSUED.
        const sent = await answered(abandons)
        expect(sent.length).toBeGreaterThan(0)
        for (const abandon of sent) expect(abandon).toMatchObject({ conditional: true })
        expect(sent[0]!.status).toBe('ISSUED')
      })
    } finally {
      // Well inside A's 30 s save time-out: the held create goes on to the server.
      hold.release()
    }

    await test.step('session A reports its save', async () => {
      await expect(a.getByText(`Result saved: Glucose for ${accessionA}`)).toBeVisible({
        timeout: 15_000,
      })
      await expect(saveButton(a)).toBeEnabled()
    })

    await test.step('session B reports the earlier save as saved, and its own as not', async () => {
      await expect(b.getByText(`Saved earlier: Glucose for ${accessionA}`)).toBeVisible({
        timeout: 15_000,
      })
      await expect(saveButton(b)).toBeEnabled()
      await expect(waitingLine(b)).toHaveCount(0)
      await expectOwnSaveReportedNotSaved(b, accessionB, VALUE_B)
      await expectRefusalSeenAndSeparate(
        b,
        accessionB,
        endsWithReason(
          `Your result save in another tab or window was saved: Glucose for ${accessionA}\\. `,
          REASON_SAVED,
        ),
      )
      // B never cancelled it.
      expect((await answered(abandons)).filter((abandon) => !abandon.conditional)).toEqual([])
    })

    await test.step('one result for A, none yet for B, and B can be entered once', async () => {
      expect(await resultCount(a, accessionA)).toBe(1)
      expect(await resultCount(a, accessionB)).toBe(0)
      await saveAgain(b, accessionB)
      expect(await resultCount(a, accessionA)).toBe(1)
      expect(await resultCount(a, accessionB)).toBe(1)
      expect(await unresolvedSaves(a)).toEqual([])
    })
  })

  test('a window closed during its save: the other window waits only until the server stops hearing from it', async ({
    browser,
  }) => {
    test.setTimeout(120_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    const accessionB = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await prepareGlucose(b, accessionB, VALUE_B)
    const abandons = watchAbandons(b)

    await test.step('A’s save never reaches the server, then A’s window is closed', async () => {
      await failCreates(a)
      await saveButton(a).click()
      await expect(a.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
      await a.context().close()
    })

    await test.step('session B waits, then the save is cancelled once its lease lapses', async () => {
      await pressSaveExpectingRefusedKey(b)
      await expectWaiting(b)
      // The other window stopped trying: it may still show the values (Amendment 7).
      await expect(
        b.getByText(
          /^Your result save started at \d{2}:\d{2} in another tab or window did not go through\.$/,
        ),
      ).toBeVisible({
        timeout: 40_000,
      })
      await expect(saveButton(b)).toBeEnabled()
      const sent = await answered(abandons)
      // Only conditional abandons: ISSUED while the lease ran, the last one ABANDONED.
      expect(sent.filter((abandon) => !abandon.conditional)).toEqual([])
      expect(sent[0]!.status).toBe('ISSUED')
      expect(sent.at(-1)).toMatchObject({ conditional: true, status: 'ABANDONED' })
    })

    await test.step('session B says its own save was not made and keeps the value', async () => {
      await expectOwnSaveReportedNotSaved(b, accessionB, VALUE_B)
      await expectRefusalSeenAndSeparate(
        b,
        accessionB,
        endsWithReason(
          'Your result save started at \\d{2}:\\d{2} in another tab or window did not go through\\. ',
        ),
      )
    })

    await test.step('neither result exists, and B saves its own once', async () => {
      expect(await resultCount(b, accessionA)).toBe(0)
      expect(await resultCount(b, accessionB)).toBe(0)
      await saveAgain(b, accessionB)
      expect(await resultCount(b, accessionA)).toBe(0)
      expect(await resultCount(b, accessionB)).toBe(1)
      expect(await unresolvedSaves(b)).toEqual([])
    })
  })

  test('the other window cancels the earlier save with the button', async ({ browser }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    const accessionB = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await prepareGlucose(b, accessionB, VALUE_B)
    const abandons = watchAbandons(b)

    await failCreates(a)
    await saveButton(a).click()
    await expect(a.getByRole('region', { name: 'Save status unknown' })).toBeVisible()

    await test.step('session B waits, and cancels the earlier save with the button', async () => {
      await pressSaveExpectingRefusedKey(b)
      await expectWaiting(b)
      // Well inside the wait: A keeps its lease, so only the button can end it this soon.
      expect((await answered(abandons)).filter((abandon) => !abandon.conditional)).toEqual([])
      await cancelEarlierButton(b).click()
      // Cancelled by the button: it points at the window that may still show it (UI review of 8 Dec).
      await expect(
        b.getByText(
          /^Your result save started at \d{2}:\d{2} in another tab or window was cancelled, so it was not saved\.$/,
        ),
      ).toBeVisible({ timeout: 10_000 })
      await expect(saveButton(b)).toBeEnabled()
      const unconditional = (await answered(abandons)).filter((abandon) => !abandon.conditional)
      expect(unconditional).toHaveLength(1)
      expect(unconditional[0]!.status).toBe('ABANDONED')
    })

    await test.step('session B says its own save was not made and keeps the value', async () => {
      await expectOwnSaveReportedNotSaved(b, accessionB, VALUE_B)
      await expectRefusalSeenAndSeparate(
        b,
        accessionB,
        endsWithReason(
          'Your result save started at \\d{2}:\\d{2} in another tab or window was cancelled, so it was not saved\\. ',
        ),
      )
    })

    await test.step('session A learns its save was cancelled and keeps the value', async () => {
      await checkNowFindsCancelled(a, accessionA, VALUE_A)
    })

    await test.step('neither result exists, and each can be entered again exactly once', async () => {
      expect(await resultCount(a, accessionA)).toBe(0)
      expect(await resultCount(a, accessionB)).toBe(0)
      // A asks first (its save was cancelled from B); nothing was entered since, so it saves.
      await saveAgain(a, accessionA)
      // M1.6f (Amendment 8): B cancelled A's save, and A's result has been entered since, so B's
      // press first lists it; B's own sample is another one.
      await saveAgainAfterTheCheck(b, accessionB, { accession: accessionA, value: VALUE_A })
      expect(await resultCount(a, accessionA)).toBe(1)
      expect(await resultCount(a, accessionB)).toBe(1)
      expect(await unresolvedSaves(a)).toEqual([])
      // B pressed once and sent exactly one unconditional abandon.
      expect((await answered(abandons)).filter((abandon) => !abandon.conditional)).toHaveLength(1)
    })
  })

  /*
   * UI review of 8 Dec, blocking 1: after "Cancel the earlier save" both windows point at each
   * other. B says its user's sample registration was cancelled and to save it in the window that
   * still shows it; A, whose values are still on its form, says it was cancelled from another
   * window and to check it was not entered again there. A saves it once; B does not enter it.
   */
  test('a sample registration cancelled from the other window: each window points at the other', async ({
    browser,
  }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const createSample = (page: Page) =>
      page.waitForResponse(
        (r) => r.request().method() === 'POST' && r.url().endsWith('/api/v1/samples'),
      )

    await test.step('session A registers a sample; its create gets no answer', async () => {
      await fillSample(a)
      await a.route('**/api/v1/samples', (route: Route) =>
        route.request().method() === 'POST' ? route.abort('connectionreset') : route.fallback(),
      )
      await a.getByRole('button', { name: 'Register sample' }).click()
      await expect(a.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
    })

    await test.step('session B opens the form, waits, and cancels the earlier save', async () => {
      await nav(b).getByRole('link', { name: 'Register sample' }).click()
      await expect(waitingLine(b)).toBeVisible({ timeout: 15_000 })
      await cancelEarlierButton(b).click()
      await expect(
        b.getByText(
          /^Your sample registration started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, save it there\. Otherwise enter it again\.$/,
        ),
      ).toBeVisible({ timeout: 15_000 })
      await expect(b.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
    })

    await test.step('session A learns it was cancelled there, keeps its values and saves once', async () => {
      const panel = a.getByRole('region', { name: 'Save status unknown' })
      await a.unroute('**/api/v1/samples')
      const refused = createSample(a)
      await panel.getByRole('button', { name: 'Check now' }).click()
      const response = await refused
      expect(response.status()).toBe(409)
      expect(await response.json()).toMatchObject({ title: 'Save cancelled' })
      await expect(saveStatus(a)).toContainText(CANCELLED_HERE)
      await expect(a.getByRole('combobox', { name: 'Region' })).toHaveValue('4')
      await expect(a.getByRole('combobox', { name: 'Age band' })).toHaveValue('25-34')
      const created = createSample(a)
      await a.getByRole('button', { name: 'Register sample' }).click()
      expect((await created).status()).toBe(201)
      await expect(a.getByText(/^Sample registered: NPHRL-\d{6}-\d{4}$/)).toBeVisible()
      expect(await unresolvedSaves(a)).toEqual([])
    })
  })

  /*
   * Amendment 7, plan review round 1, finding 1: a lapsed lease does not prove the other window
   * dropped its values (a window asleep keeps them). A's heartbeats and creates fail, so the
   * server stops hearing from it while it still shows the value; B, opening the form, cancels the
   * save once the lease lapses and says to save it in the other window if it is still shown there;
   * A then learns it was cancelled from another window and is told to check it was not entered
   * again there. Waits for the 20 s lease, as the closed-window test does.
   */
  test('a window the server stopped hearing from: after its lease lapses, each window points at the other', async ({
    browser,
  }) => {
    test.setTimeout(120_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await failCreates(a)
    await a.route('**/api/v1/operations/*/heartbeat', (route: Route) =>
      route.abort('connectionreset'),
    )
    await saveButton(a).click()
    await expect(a.getByRole('region', { name: 'Save status unknown' })).toBeVisible()

    await test.step('session B opens the form and, once the lease lapses, points at A', async () => {
      await b.goto(`/d/${DEPARTMENT}/results/new?test=glucose`)
      await expect(
        b.getByText(
          /^Your result save started at \d{2}:\d{2} did not go through\. If another window still shows it, save it there\. Otherwise enter it again\.$/,
        ),
      ).toBeVisible({ timeout: 45_000 })
      await expect(glucoseInput(b)).toBeEnabled()
    })

    await test.step('session A learns it was cancelled there, keeps its value, and saves once', async () => {
      await a.unroute('**/api/v1/operations/*/heartbeat')
      await checkNowFindsCancelled(a, accessionA, VALUE_A)
      expect(await resultCount(a, accessionA)).toBe(0)
      await saveAgain(a, accessionA)
      expect(await resultCount(a, accessionA)).toBe(1)
      expect(await unresolvedSaves(a)).toEqual([])
    })
  })

  /*
   * Codex M1-U2b round 3, finding 1: "Cancel the earlier save" has the focus when the 45 s cap
   * ends the wait. While the final abandon is held unanswered, the focus is on the status line
   * ("Checking whether the earlier save went through…"), never on the page, in every frame the
   * browser draws; once the abandon is answered the outcome takes it. Waits for the cap.
   */
  test('the cap ends the wait with the cancel button focused: the status line keeps the focus until the outcome', async ({
    browser,
  }) => {
    test.setTimeout(150_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    // A keeps failing, and keeps its lease: B waits until the cap.
    await failCreates(a)
    await saveButton(a).click()
    await expect(a.getByRole('region', { name: 'Save status unknown' })).toBeVisible()

    // B's final (unconditional) abandon is held until released; its conditional ones pass.
    let releaseAbandon = () => {}
    const abandonHeld = new Promise<void>((resolve) => {
      releaseAbandon = resolve
    })
    await b.route('**/api/v1/operations/*/abandon', async (route: Route) => {
      if (new URL(route.request().url()).search !== '') return route.fallback()
      await abandonHeld
      return route.continue()
    })
    await b.goto(`/d/${DEPARTMENT}/results/new?test=glucose`)
    await expect(waitingLine(b)).toBeVisible({ timeout: 15_000 })
    await cancelEarlierButton(b).focus()
    await expect(cancelEarlierButton(b)).toBeFocused()

    // From now on, at every frame the browser draws: what holds the focus, and whether the
    // checking line is shown.
    await b.evaluate(() => {
      const frames: { active: string; checking: boolean }[] = []
      Object.assign(window, { e2eFocusFrames: frames })
      const tick = () => {
        const element = document.activeElement
        frames.push({
          active:
            element === null || element === document.body
              ? 'body'
              : `${element.getAttribute('role') ?? element.tagName.toLowerCase()}: ${(element.textContent ?? '').trim()}`,
          checking: Array.from(document.querySelectorAll('[role="status"]')).some(
            (status) => status.textContent === 'Checking whether the earlier save went through…',
          ),
        })
        if (frames.length < 9_000) requestAnimationFrame(tick)
      }
      requestAnimationFrame(tick)
    })

    const checking = b
      .getByRole('status')
      .filter({ hasText: /^Checking whether the earlier save went through…$/ })
    await expect(checking).toBeVisible({ timeout: 60_000 })
    await expect(checking).toBeFocused()
    await expect(cancelEarlierButton(b)).toHaveCount(0)

    releaseAbandon()
    const outcomes = b.getByRole('group', { name: 'Earlier saves' })
    await expect(outcomes).toHaveText(
      /^Your result save started at \d{2}:\d{2} did not go through\. If another window still shows it, save it there\. Otherwise enter it again\.$/,
      { timeout: 15_000 },
    )
    await expect(outcomes).toBeFocused()

    const frames = await b.evaluate(
      () =>
        (window as unknown as { e2eFocusFrames: { active: string; checking: boolean }[] })
          .e2eFocusFrames,
    )
    const whileChecking = frames.filter((frame) => frame.checking)
    expect(whileChecking.length).toBeGreaterThan(0)
    expect(
      whileChecking.filter(
        (frame) => frame.active !== 'status: Checking whether the earlier save went through…',
      ),
    ).toEqual([])

    // A learns it was cancelled; nothing is left unresolved.
    await b.unroute('**/api/v1/operations/*/abandon')
    await checkNowFindsCancelled(a, accessionA, VALUE_A)
    expect(await unresolvedSaves(a)).toEqual([])
  })

  test('a save committed but unanswered: reported once as saved, in both sessions', async ({
    browser,
  }) => {
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    const accessionB = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await prepareGlucose(b, accessionB, VALUE_B)

    const hold = holdCreate(a, 'after-the-commit')
    await hold.routed
    try {
      await saveButton(a).click()
      await hold.held

      await test.step('session B is refused a key and reports the earlier save', async () => {
        await pressSaveExpectingRefusedKey(b)
        await expect(b.getByText(`Saved earlier: Glucose for ${accessionA}`)).toBeVisible()
        await expect(saveButton(b)).toBeEnabled()
      })

      await test.step('session B says its own save was not made and keeps the value', async () => {
        await expectOwnSaveReportedNotSaved(b, accessionB, VALUE_B)
        await expectRefusalSeenAndSeparate(
          b,
          accessionB,
          endsWithReason(
            `Your result save in another tab or window was saved: Glucose for ${accessionA}\\. `,
            REASON_SAVED,
          ),
        )
      })
    } finally {
      hold.release()
    }

    await test.step('session A reports its save', async () => {
      await expect(a.getByText(`Result saved: Glucose for ${accessionA}`)).toBeVisible()
      await expect(saveButton(a)).toBeEnabled()
    })

    await test.step('one result for A, none yet for B, and B can be entered once', async () => {
      expect(await resultCount(a, accessionA)).toBe(1)
      expect(await resultCount(a, accessionB)).toBe(0)
      await saveAgain(b, accessionB)
      expect(await resultCount(a, accessionA)).toBe(1)
      expect(await resultCount(a, accessionB)).toBe(1)
      expect(await unresolvedSaves(a)).toEqual([])
    })
  })

  test('the check is interrupted: locked until it resolves, then the true outcome is given', async ({
    browser,
  }) => {
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    const accessionB = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await prepareGlucose(b, accessionB, VALUE_B)

    const hold = holdCreate(a, 'after-the-commit')
    await hold.routed
    let lost = false
    await b.route('**/api/v1/operations?*', async (route) => {
      if (route.request().method() !== 'GET' || lost) return route.fallback()
      lost = true
      return route.abort('connectionreset')
    })
    try {
      await saveButton(a).click()
      await hold.held
      await pressSaveExpectingRefusedKey(b)

      const panel = b.getByRole('region', { name: 'Save status unknown' })
      await expect(panel).toBeVisible()
      await expect(panel).not.toContainText(accessionB)
      await expect(saveButton(b)).toBeDisabled()
      await panel.getByRole('button', { name: 'Check now' }).click()

      await expectOwnSaveReportedNotSaved(b, accessionB, VALUE_B)
      await expectRefusalSeenAndSeparate(
        b,
        accessionB,
        endsWithReason(
          `Your result save in another tab or window was saved: Glucose for ${accessionA}\\. `,
          REASON_SAVED,
        ),
      )
    } finally {
      hold.release()
    }
    await expect(a.getByText(`Result saved: Glucose for ${accessionA}`)).toBeVisible()
    await saveAgain(b, accessionB)
    expect(await resultCount(a, accessionB)).toBe(1)
    expect(await unresolvedSaves(a)).toEqual([])
  })

  test('the other outcome is out of reach: the description says it could not be confirmed', async ({
    browser,
  }) => {
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accessionA = await registerSample(a)
    const accessionB = await registerSample(a)
    await prepareGlucose(a, accessionA, VALUE_A)
    await prepareGlucose(b, accessionB, VALUE_B)

    const hold = holdCreate(a, 'after-the-commit')
    await hold.routed
    // Session B's check finds nothing, as when session A settles its save just before the check.
    await b.route('**/api/v1/operations?*', async (route) =>
      route.request().method() === 'GET'
        ? route.fulfill({ status: 200, contentType: 'application/json', body: '[]' })
        : route.fallback(),
    )
    try {
      await saveButton(a).click()
      await hold.held
      await pressSaveExpectingRefusedKey(b)

      await expectOwnSaveReportedNotSaved(b, accessionB, VALUE_B)
      await expectRefusalSeenAndSeparate(
        b,
        accessionB,
        endsWithReason(
          'We could not confirm the outcome of your result save in another tab or window\\. ',
          REASON_UNCONFIRMED,
        ),
      )
    } finally {
      hold.release()
    }
    await expect(a.getByText(`Result saved: Glucose for ${accessionA}`)).toBeVisible()
    await expect(saveButton(a)).toBeEnabled()
    await b.unroute('**/api/v1/operations?*')
    await saveAgain(b, accessionB)
    expect(await resultCount(a, accessionA)).toBe(1)
    expect(await resultCount(a, accessionB)).toBe(1)
    expect(await unresolvedSaves(a)).toEqual([])
  })
})

/*
 * M1.6f (Amendment 8, D166): the check before a save that follows an earlier save that was not
 * made, end to end, on the experiment that registered one sample twice (UI review of 8 Dec 2026):
 * A's registration is cancelled from B, and both windows can enter it again. Each test asserts
 * what is listed, what has the focus, and what the window sends after each choice.
 */
test.describe('one user in two sessions: the check before entering again (M1.6f)', () => {
  test('a sample registration cancelled from another window: the first window lists what was registered since; discarding sends no second registration', async ({
    browser,
  }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const registered = await registeredInBAfterCancelling(a, b)
    const sent = watchSaves(a)

    const region =
      await test.step('A presses Register again: the sample B registered is listed, and "Back to the form" has the focus', () =>
        pressRegisterExpectingChoices(a, registered))

    await test.step('"Already registered, discard this one": nothing is sent, the form is empty and its notice has the focus', async () => {
      await region
        .getByRole('button', { name: 'Already registered, discard this one', exact: true })
        .click()
      await expectSampleDiscarded(a)
      expect(await unresolvedSaves(a)).toEqual([])
      // No key and no create after the discard (nor before it, since the press only asked).
      expect(sent).toEqual([])
    })
  })

  test('the same with "Back to the form" first: nothing is sent, the values stay, the next press asks again, and discarding then sends no second registration', async ({
    browser,
  }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const registered = await registeredInBAfterCancelling(a, b)
    const sent = watchSaves(a)

    const first =
      await test.step('A presses Register again: the sample B registered is listed', () =>
        pressRegisterExpectingChoices(a, registered))

    await test.step('"Back to the form": the choices go, the values stay, Register sample has the focus, nothing is sent', async () => {
      await first.getByRole('button', { name: 'Back to the form', exact: true }).click()
      await expect(first).toHaveCount(0)
      await expect(registerButton(a)).toBeFocused()
      await expect(a.getByRole('radio', { name: 'Female', exact: true })).toBeChecked()
      await expect(a.getByRole('combobox', { name: 'Age band' })).toHaveValue('25-34')
      await expect(a.getByRole('combobox', { name: 'Region' })).toHaveValue('4')
      await expect(a.getByRole('combobox', { name: 'Region' })).toBeEnabled()
      expect(sent).toEqual([])
    })

    const again =
      await test.step('the next press asks again: going back did not use the earlier save up', () =>
        pressRegisterExpectingChoices(a, registered))

    await test.step('"Already registered, discard this one": nothing is sent, the form is empty and its notice has the focus', async () => {
      await again
        .getByRole('button', { name: 'Already registered, discard this one', exact: true })
        .click()
      await expectSampleDiscarded(a)
      expect(await unresolvedSaves(a)).toEqual([])
      expect(sent).toEqual([])
    })
  })

  test('a result cancelled from another window and entered there: the first window lists it as the same sample and test, and saving it anyway is refused with when it was entered', async ({
    browser,
  }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    const accession = await registerSample(a)
    await prepareGlucose(a, accession, VALUE_A)
    await failCreates(a)
    await saveButton(a).click()
    await expect(a.getByRole('region', { name: 'Save status unknown' })).toBeVisible()

    await test.step('B opens the form, waits, cancels the earlier save and enters the same result: it asks first, and nothing was entered since', async () => {
      await b.goto(`/d/${DEPARTMENT}/results/new?test=glucose`)
      await expect(waitingLine(b)).toBeVisible({ timeout: 15_000 })
      await cancelEarlierButton(b).click()
      await expect(b.getByText(RESULT_CANCELLED_THERE)).toBeVisible({ timeout: 15_000 })
      await expect(glucoseInput(b)).toBeEnabled()
      await fillGlucose(b, accession, VALUE_A)
      const asked = laterSavesAnswer(b)
      await saveAgain(b, accession)
      const answer = await asked
      expect(answer.status()).toBe(200)
      expect(await answer.json()).toEqual({ saves: [], more: false })
      expect(await resultCount(b, accession)).toBe(1)
    })

    await test.step('A learns that its save was cancelled, and keeps the value', () =>
      checkNowFindsCancelled(a, accession, VALUE_A))

    const enteredAt =
      await test.step('A presses Save again: the result B entered is listed, marked as the same sample and test', async () => {
        const asked = laterSavesAnswer(a)
        await saveButton(a).click()
        expect((await asked).status()).toBe(200)
        const region = checkpointOf(a, RESULT_CHECK)
        await expect(region).toBeVisible()
        await expect(region.getByText(RESULT_INTRO)).toBeVisible()
        const at = await expectListedResult(region, { accession, value: VALUE_A }, true)
        await expect(region.getByRole('button')).toHaveText([
          'Back to the form',
          'This is a different result, save it',
          'Already entered, discard this one',
        ])
        await expect(
          region.getByRole('button', { name: 'Back to the form', exact: true }),
        ).toBeFocused()
        await expect(glucoseInput(a)).toBeDisabled()
        return at
      })

    await test.step('"This is a different result, save it": refused by the server, in words that say when the stored one was entered and to compare the values', async () => {
      const created = resultCreated(a)
      await checkpointOf(a, RESULT_CHECK)
        .getByRole('button', { name: 'This is a different result, save it', exact: true })
        .click()
      const response = await created
      expect(response.status()).toBe(409)
      expect(await response.json()).toMatchObject({ title: 'Result already recorded' })
      const summary = a.getByRole('main').getByRole('region', { name: 'There is a problem' })
      await expect(summary).toContainText(
        `This sample already has a glucose result, entered at ${enteredAt} after the earlier save was not made. ${COMPARE_FIRST}`,
      )
      // Never the text that blames correct input.
      await expect(summary).not.toContainText('Check the accession number and test.')
      await expect(saveStatus(a)).toContainText(`Not saved (Glucose for ${accession})`)
      await expect(saveStatus(a)).toContainText(
        `this sample already has a glucose result, entered at ${enteredAt} after the earlier save was not made.`,
      )
      await expect(saveButton(a)).toBeEnabled()
      await expect(glucoseInput(a)).toHaveValue(VALUE_A)
    })

    await test.step('one result for the sample, the one B entered; nothing left unresolved', async () => {
      expect(await resultCount(a, accession)).toBe(1)
      expect(await unresolvedSaves(a)).toEqual([])
    })
  })

  test('rule (d): the cancelled window registers first, and the waiting window then lists that registration when the sample is entered there again', async ({
    browser,
  }) => {
    test.setTimeout(90_000)
    const a = await openSession(browser)
    const b = await openSession(browser)
    await test.step('A registers a sample; its create gets no answer', () => sampleUnansweredIn(a))
    await test.step('B opens the form, waits, and cancels the earlier save', () =>
      cancelSampleFrom(b))
    const registered =
      await test.step('A learns it was cancelled and registers the sample: it asks first, and nothing was registered since', async () => {
        await sampleCheckNowFindsCancelled(a)
        return registerAfterAnEmptyCheck(a)
      })
    const sent = watchSaves(b)

    const region =
      await test.step('B, which settled the cancelled registration, enters the sample again: its press lists what A registered', async () => {
        await fillSampleFields(b)
        return pressRegisterExpectingChoices(b, registered)
      })

    await test.step('B discards it: nothing is sent, nothing is left unresolved', async () => {
      await region
        .getByRole('button', { name: 'Already registered, discard this one', exact: true })
        .click()
      await expectSampleDiscarded(b)
      expect(await unresolvedSaves(b)).toEqual([])
      expect(sent).toEqual([])
    })
  })
})
