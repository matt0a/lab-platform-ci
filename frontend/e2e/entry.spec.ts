import path from 'node:path'

import { type Locator, type Page, type Request, type Response } from '@playwright/test'
import { saveResultChecked } from './support/d88.ts'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { openAllNavGroups } from './support/navigation.ts'

/*
 * Sample registration and result entry (plan S1.13, S1.13b) against a running
 * backend with the seeded role logins (see e2e/README.md: profile ci, fake
 * JWT_SECRET and SEED_USER_PASSWORD, Testcontainers database). The password is
 * never in the repo: E2E_PASSWORD holds the fake, test-only value.
 *
 * Serial: the server allows one unresolved save per user, department and
 * kind, and a form that finds another one settles it (S1.13b), so journeys
 * that share a login must not overlap.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the entry journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the backend to run the entry journeys.')
test.describe.configure({ mode: 'serial' })

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage1-s1.13b')
const SCREENSHOTS_S215 = path.resolve(import.meta.dirname, '../../.verification/stage2-s2.15b')

/** Console errors and warnings. */
function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

/** The browser's own reports of connections a test drops on purpose. */
const DROPPED = /ERR_CONNECTION_RESET|ERR_FAILED|ERR_ABORTED/

async function signIn(page: Page, login: string) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  // Department users land on their dashboard (plan §2.9, S2.8a).
  await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

function saveStatus(page: Page) {
  return page.locator('[data-slot="save-status"] [role="status"]')
}

function nav(page: Page) {
  return page.getByRole('navigation', { name: 'Main navigation' })
}

const isCreate = (kind: 'samples' | 'results') => (request: Request) =>
  request.method() === 'POST' && request.url().endsWith(`/api/v1/${kind}`)

/** Wait until the recovery gate has unlocked the sample form. */
async function sampleFormReady(page: Page) {
  await expect(page.getByRole('heading', { level: 1, name: 'Register sample' })).toBeVisible()
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
}

/** Fill the sample form (patient code left empty: the server creates one). */
async function fillSample(page: Page, sex: 'Female' | 'Male' = 'Female') {
  await page.getByRole('radio', { name: sex, exact: true }).check()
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

/** Register a sample from the nav link; returns its generated accession number. */
async function registerSample(page: Page, sex: 'Female' | 'Male' = 'Female'): Promise<string> {
  await nav(page).getByRole('link', { name: 'Register sample' }).click()
  await sampleFormReady(page)
  await fillSample(page, sex)
  const response = page.waitForResponse((r) => isCreate('samples')(r.request()))
  await page.getByRole('button', { name: 'Register sample' }).click()
  expect((await response).status()).toBe(201)
  const notice = page.getByText(/^Sample registered: NPHRL-\d{6}-\d{4}$/)
  await expect(notice).toBeVisible()
  await expect(page.getByText(/^Patient P-[2-9A-HJKMNP-Z]{6}, received/)).toBeVisible()
  await expect(saveStatus(page)).toContainText('Saved at')
  await expect(page.getByRole('textbox', { name: 'Accession number' })).toBeFocused()
  return (await notice.textContent())!.replace('Sample registered: ', '')
}

/** Open the glucose form with a sample found. */
async function glucoseFor(page: Page, accession: string) {
  await page.goto('/d/haem-chem/results/new?test=glucose')
  await expect(page.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeEnabled()
  await page.getByRole('textbox', { name: 'Accession number' }).fill(accession)
  await page.getByRole('button', { name: 'Find sample' }).click()
  await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
}

/**
 * Tab from `start` through the form to its submit button. At every stop the
 * focused element must not be under the sticky action bar (WCAG 2.2 SC 2.4.11):
 * the element at the centre of the focused control is not inside the bar.
 */
async function expectFocusNeverObscured(page: Page, start: string, stopAt: string) {
  await page.locator(start).focus()
  for (let stop = 0; stop < 40; stop++) {
    const check = await page.evaluate(() => {
      const focused = document.activeElement as HTMLElement | null
      if (!focused || focused === document.body)
        return { name: 'body', obscured: false, done: false }
      const bar = document.querySelector('[data-slot="form-actions"]')
      const name = focused.getAttribute('id') ?? focused.textContent?.trim() ?? focused.tagName
      if (bar?.contains(focused)) return { name, obscured: false, done: true }
      const box = focused.getBoundingClientRect()
      const hit = document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2)
      return { name, obscured: !!hit && !!bar?.contains(hit), done: false }
    })
    expect(check.obscured, `focus on ${check.name} is under the action bar`).toBe(false)
    if (check.done) {
      await expect(page.locator(':focus')).toHaveText(stopAt)
      return
    }
    await page.keyboard.press('Tab')
  }
  throw new Error('Tabbing never reached the form actions.')
}

/**
 * Scroll the signed-in shell's scroller (`#main-content`) to the bottom, where
 * the submit button is, as someone filling a long form at 1366×768 is. The
 * premise is checked: the button in view, the page heading out of it.
 */
async function scrolledDownTo(page: Page, button: Locator, heading: Locator) {
  await page.locator('#main-content').evaluate((main) => {
    main.scrollTop = main.scrollHeight
  })
  await expect(button).toBeInViewport()
  await expect(heading).not.toBeInViewport()
}

/**
 * From now on, at every frame the browser renders (in `requestAnimationFrame`,
 * just before it paints): the page scroller's position and whether `shown`
 * matches an element. Returns a reader for the frames so far.
 */
async function recordFrames(page: Page, shown: string) {
  await page.evaluate((selector) => {
    const frames: { top: number; shown: boolean }[] = []
    Object.assign(window, { e2eFrames: frames })
    const main = document.getElementById('main-content')
    const tick = () => {
      frames.push({ top: main?.scrollTop ?? -1, shown: document.querySelector(selector) !== null })
      if (frames.length < 1_200) requestAnimationFrame(tick)
    }
    requestAnimationFrame(tick)
  }, shown)
  return () =>
    page.evaluate(
      () => (window as unknown as { e2eFrames: { top: number; shown: boolean }[] }).e2eFrames,
    )
}

/**
 * After the save: the page heading in view, and the page back at the top
 * (M1.6), not only scrolled as far as the browser's own scroll on focus takes
 * it, which can bring the heading into view by itself.
 */
async function expectBackAtTop(page: Page, heading: Locator) {
  await expect(heading).toBeInViewport()
  await expect.poll(() => page.locator('#main-content').evaluate((main) => main.scrollTop)).toBe(0)
}

test.describe('sample registration and result entry', () => {
  test('haemchem.entry registers a sample and enters a glucose result above the range', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    const accession = await registerSample(page)
    await expectNoBannedStyles(page)
    // Save, then press again (S2.16): nothing is sent (no create and no new key), the registered
    // sample takes focus and a line says it is registered; nothing reads "Not saved".
    const creates: string[] = []
    const keysIssued: string[] = []
    page.on('request', (request) => {
      if (isCreate('samples')(request) || isCreate('results')(request)) creates.push(request.url())
      if (request.method() === 'POST' && new URL(request.url()).pathname === '/api/v1/operations') {
        keysIssued.push(request.url())
      }
    })
    await page.getByRole('button', { name: 'Register sample' }).click()
    await expect(page.getByRole('group', { name: 'Registered sample' })).toBeFocused()
    await expect(page.locator('[data-slot="already-registered"]')).toHaveText(
      `${accession} is registered. Fill in the form to register another sample.`,
    )
    await expect(saveStatus(page)).not.toContainText('Not saved')
    await expect(page.getByRole('region', { name: 'There is a problem' })).toHaveCount(0)
    expect(creates).toEqual([])
    expect(keysIssued).toEqual([])

    await page.getByRole('link', { name: `Enter a result for ${accession}` }).click()
    await expect(page.getByRole('heading', { level: 1, name: 'Enter result' })).toBeVisible()
    await page.getByRole('combobox', { name: 'Test' }).selectOption('glucose')
    await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
    await expect(page.getByText('Reference range 3.9 to 6.1 mmol/L')).toBeVisible()
    // The accession number never reaches the address or the browser history.
    expect(page.url()).not.toContain('NPHRL')
    expect(JSON.stringify(await page.evaluate(() => window.history.state))).not.toContain('NPHRL')

    const glucose = page.getByRole('textbox', { name: 'Glucose (mmol/L)' })
    await expect(glucose).toBeFocused()
    const issued = page.waitForResponse(
      (r) => r.url().endsWith('/api/v1/operations') && r.request().method() === 'POST',
    )
    const response = page.waitForResponse((r) => isCreate('results')(r.request()))
    // Keyboard only: type the value and press Enter to save.
    await glucose.pressSequentially('7.2')
    await expect(page.getByText('Above reference range')).toBeVisible()
    await glucose.press('Enter')
    const key = ((await (await issued).json()) as { key: string }).key
    const saved = await response
    expect(saved.status()).toBe(201)
    expect(await saved.json()).toMatchObject({
      test: 'glucose',
      accessionNo: accession,
      flags: ['HIGH'],
    })
    expect(saved.request().headers()['idempotency-key']).toBe(key)
    expect(saved.request().postDataJSON()).toEqual({
      department: 'haem-chem',
      accessionNo: accession,
      test: 'glucose',
      formSchemaVersion: 1,
      attributes: { value: 7.2 },
    })

    await expect(page.getByText(`Result saved: Glucose for ${accession}`)).toBeVisible()
    await expect(saveStatus(page)).toContainText(`: Glucose for ${accession}.`)
    await expect(page.locator('[data-slot="badge"]', { hasText: 'High' })).toBeVisible()
    await expect(page.getByRole('textbox', { name: 'Accession number' })).toBeFocused()
    await expectNoBannedStyles(page)

    // Save, then press again (S2.16): nothing is sent, the saved result takes focus and a line
    // says it is saved; the status line still names the result saved, never "Not saved".
    await expect(page.getByRole('button', { name: 'Save result' })).toBeEnabled()
    await page.getByRole('button', { name: 'Save result' }).click()
    await expect(page.getByRole('group', { name: 'Saved result' })).toBeFocused()
    await expect(page.locator('[data-slot="already-saved"]')).toHaveText(
      `Glucose for ${accession} is saved. Fill in the form to enter another result.`,
    )
    await expect(saveStatus(page)).toContainText(`: Glucose for ${accession}.`)
    await expect(saveStatus(page)).not.toContainText('Not saved')
    await expect(page.getByRole('region', { name: 'There is a problem' })).toHaveCount(0)
    // Only the first press's key and create: the second press asked for no key.
    expect(creates).toHaveLength(1)
    expect(keysIssued).toHaveLength(1)
    expect(consoleProblems).toEqual([])
  })

  test('serology.entry enters a Dengue IgM ELISA result; only the tests in use are offered (S2.15)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry')
    const accession = await registerSample(page, 'Male')

    await nav(page).getByRole('link', { name: 'Enter result' }).click()
    const testList = page.getByRole('combobox', { name: 'Test' })
    // Dengue NS1 and HIV screen are retired (D60, D61): never offered for a new result.
    await expect(testList.getByRole('option')).toHaveText([
      'Choose a test',
      'Dengue IgM ELISA',
      'HIV Ag/Ab ELISA',
      'HIV rapid test',
      'Syphilis RPR',
    ])
    await testList.selectOption('dengue_igm')
    const accessionInput = page.getByRole('textbox', { name: 'Accession number' })
    await expect(accessionInput).toBeEnabled()
    await accessionInput.fill(accession)
    await accessionInput.press('Enter')
    await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
    // Positive or negative only: an equivocal reading is repeated, never reported.
    const result = page.getByRole('group', { name: 'Result (required)' })
    await expect(result.getByRole('radio')).toHaveCount(2)
    await result.getByRole('radio', { name: 'Positive' }).check()
    await page.getByRole('textbox', { name: 'Optical density (OD)' }).fill('1.25')
    await page.getByRole('textbox', { name: 'Kit lot number' }).pressSequentially('igm-2611-a')
    await expect(page.getByRole('textbox', { name: 'Kit lot number' })).toHaveValue('IGM-2611-A')
    // Save stays reachable in the bar at the bottom at 1366×768.
    await expect(page.getByRole('button', { name: 'Save result' })).toBeInViewport()
    await expectNoBannedStyles(page)

    const response = page.waitForResponse((r) => isCreate('results')(r.request()))
    await page.getByRole('button', { name: 'Save result' }).click()
    const saved = await response
    expect(saved.status()).toBe(201)
    expect(saved.request().postDataJSON()).toMatchObject({
      test: 'dengue_igm',
      formSchemaVersion: 1,
      attributes: { result: 'POSITIVE', od_value: 1.25, kit_lot: 'IGM-2611-A' },
    })
    expect(await saved.json()).toMatchObject({
      test: 'dengue_igm',
      interpretation: 'POSITIVE',
      valueNumeric: 1.25,
    })
    await expect(page.getByText(`Result saved: Dengue IgM ELISA for ${accession}`)).toBeVisible()
    await expect(
      page.getByText(/Dengue IgM ELISA: Positive, optical density 1\.250\./),
    ).toBeVisible()
    // The kit lot is kept for the next sample of this test; the result is not.
    await expect(page.getByRole('textbox', { name: 'Kit lot number' })).toHaveValue('IGM-2611-A')
    await expect(page.getByRole('radio', { name: 'Positive' })).not.toBeChecked()
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('an address naming a retired test says it is no longer offered, and the API refuses it (S2.15)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry')
    const accession = await registerSample(page)

    await page.goto('/d/serology/results/new?test=dengue_ns1')
    await expect(page.getByText('This test is no longer offered.')).toBeVisible()
    await expect(page.getByText(/has no test with that code/)).toHaveCount(0)
    // No form, nothing to save; the way back is the list of tests in use and the earlier results.
    await expect(page.getByRole('textbox', { name: 'Accession number' })).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Save result' })).toHaveCount(0)
    await expect(page.getByRole('link', { name: 'results list' })).toHaveAttribute(
      'href',
      '/d/serology/results?test=dengue_ns1&range=year',
    )
    await expectNoBannedStyles(page)
    if (process.env.E2E_SCREENSHOTS) {
      for (const [width, height] of [
        [1366, 768],
        [1920, 1080],
      ] as const) {
        await page.setViewportSize({ width, height })
        await page.screenshot({
          path: path.resolve(SCREENSHOTS_S215, `entry-retired-test-${width}x${height}.png`),
          fullPage: true,
        })
      }
      await page.setViewportSize({ width: 1366, height: 768 })
    }
    const testList = page.getByRole('combobox', { name: 'Test' })
    await expect(testList).toBeEnabled()
    await testList.selectOption('hiv_rapid')
    await expect(page).toHaveURL(/\/d\/serology\/results\/new\?test=hiv_rapid$/)
    await expect(page.getByRole('group', { name: 'Result (required)' })).toBeVisible()
    await expect(page.getByText('This test is no longer offered.')).toHaveCount(0)

    // A direct save for the retired test: 409, and the test list leaves it out.
    const token = await page.evaluate(
      () =>
        (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
          .accessToken,
    )
    const headers = { Authorization: `Bearer ${token}` }
    const issued = await page.request.post('/api/v1/operations', {
      headers,
      data: { kind: 'result', department: 'serology' },
    })
    expect(issued.status()).toBe(201)
    const { key } = (await issued.json()) as { key: string }
    const refused = await saveResultChecked(page.request, {
      headers: { ...headers, 'Idempotency-Key': key },
      data: {
        accessionNo: accession,
        department: 'serology',
        test: 'dengue_ns1',
        formSchemaVersion: 2,
        attributes: { method: 'RDT', result: 'NEG', kit_lot: 'RDT-0425' },
      },
    })
    expect(refused.status()).toBe(409)
    expect(await refused.json()).toMatchObject({ detail: 'This test is no longer offered.' })
    // Settle the key the refusal left open, so later journeys of this login start clean.
    await page.request.post(`/api/v1/operations/${key}/abandon`, { headers })
    const tests = await page.request.get('/api/v1/departments/serology/tests', { headers })
    expect(((await tests.json()) as { code: string }[]).map((test) => test.code)).toEqual([
      'dengue_igm',
      'hiv_elisa',
      'hiv_rapid',
      'syphilis_rpr',
    ])
    expect(consoleProblems).toEqual([])
  })

  test('invalid values show field errors and send nothing', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    const accession = await registerSample(page)
    const creates: Request[] = []
    page.on('request', (request) => {
      if (isCreate('results')(request)) creates.push(request)
    })

    await glucoseFor(page, accession)
    await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('7,2')
    await page.getByRole('textbox', { name: 'Comment' }).fill('x'.repeat(501))
    await page.getByRole('button', { name: 'Save result' }).click()

    const summary = page.getByRole('region', { name: 'There is a problem' })
    await expect(summary).toBeFocused()
    await expect(summary.getByRole('link')).toHaveText([
      'Glucose: use a full stop for decimals, for example 5.4.',
      'Comment must be 500 characters or fewer.',
    ])
    await expect(page.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveAttribute(
      'aria-invalid',
      'true',
    )
    await expect(saveStatus(page)).toContainText(
      'Not saved: fix the problems listed at the top of the form.',
    )
    // Not found in this department, without saying more.
    await page.getByRole('textbox', { name: 'Accession number' }).fill('NPHRL-990101-0001')
    await page.getByRole('button', { name: 'Find sample' }).click()
    await expect(summary).toContainText(
      'No sample with that accession number in Haematology/Chemistry.',
    )
    await expectNoBannedStyles(page)
    expect(creates).toEqual([])
    // The browser reports the deliberate 404 of the lookup; nothing else may be logged.
    expect(consoleProblems.filter((text) => !/status of 404/.test(text))).toEqual([])
  })

  test('lost answer: "Save status unknown" at the top; checking again saves with the same key', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    const accession = await registerSample(page)
    await glucoseFor(page, accession)
    await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('5.4')

    const keys: string[] = []
    let lose = true
    await page.route('**/api/v1/results', async (route) => {
      keys.push(route.request().headers()['idempotency-key'] ?? '')
      // The first attempt reaches the server and commits, then its answer is lost.
      const response = await route.fetch()
      if (lose) {
        lose = false
        await route.abort('connectionreset')
      } else {
        await route.fulfill({ response })
      }
    })
    await page.getByRole('button', { name: 'Save result' }).click()
    const panel = page.getByRole('region', { name: 'Save status unknown' })
    await expect(panel).toBeFocused()
    await expect(panel).toContainText(
      `We could not confirm whether Glucose for ${accession} was saved.`,
    )
    await expect(page.getByRole('button', { name: 'Save result' })).toBeDisabled()
    await expect(page.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeDisabled()
    await expect(page.getByRole('combobox', { name: 'Test' })).toBeDisabled()
    await expectNoBannedStyles(page)

    await panel.getByRole('button', { name: 'Check now' }).click()
    await expect(page.getByText(`Result saved: Glucose for ${accession}`)).toBeVisible()
    expect(keys).toHaveLength(2)
    expect(keys[1]).toBe(keys[0])
    await page.unroute('**/api/v1/results')
    expect(consoleProblems.filter((text) => !DROPPED.test(text))).toEqual([])
  })

  test('lost answer, then reload: "Saved earlier", with no new key and no new create', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    const accession = await registerSample(page)
    await glucoseFor(page, accession)
    await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('6.0')
    await page.route('**/api/v1/results', async (route) => {
      await route.fetch()
      await route.abort('connectionreset')
    })
    await page.getByRole('button', { name: 'Save result' }).click()
    await expect(page.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
    await page.unroute('**/api/v1/results')

    const afterReload: string[] = []
    page.on('request', (request) => {
      const url = request.url()
      if (request.method() === 'POST' && /\/api\/v1\/(operations|results)$/.test(url)) {
        afterReload.push(url)
      }
    })
    await page.reload()
    await expect(page.getByText(`Saved earlier: Glucose for ${accession}`)).toBeVisible()
    await expect(page.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeEnabled()
    // At 1366×768 the outcome is on screen and has the focus (ui review round 2).
    const outcomes = page.getByRole('group', { name: 'Earlier saves' })
    await expect(outcomes).toBeFocused()
    await expect(outcomes).toBeInViewport()
    await expectNoBannedStyles(page)
    // Only the acknowledgement: no new key, no create.
    expect(afterReload).toEqual([])
    expect(consoleProblems.filter((text) => !DROPPED.test(text))).toEqual([])
  })

  test('lost request, then reload: "did not go through", and the original request is refused', async ({
    page,
  }) => {
    // M1.5d, M1.5e: the save was being retried, so its lease was kept until the reload. The
    // reloaded form no longer holds it and waits until the server stops hearing from the old
    // page (the lease, 20 s, plus a 2 s check), then cancels it: a longer wait, the same outcome.
    test.setTimeout(90_000)
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    const accession = await registerSample(page)
    await glucoseFor(page, accession)
    await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('6.2')
    let original: { key: string; body: unknown } | null = null
    await page.route('**/api/v1/results', async (route) => {
      // The request never reaches the server.
      original = {
        key: route.request().headers()['idempotency-key'] ?? '',
        body: route.request().postDataJSON(),
      }
      await route.abort('connectionreset')
    })
    await page.getByRole('button', { name: 'Save result' }).click()
    await expect(page.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
    await page.unroute('**/api/v1/results')

    // Every abandon the reloaded form sends, with whether it was conditional and its answer.
    const abandons: { conditional: boolean; status: Promise<string | null> }[] = []
    page.on('request', (request) => {
      const url = new URL(request.url())
      if (request.method() !== 'POST') return
      if (!/^\/api\/v1\/operations\/[^/]+\/abandon$/.test(url.pathname)) return
      abandons.push({
        conditional: url.searchParams.get('ifInactive') === 'true',
        status: request
          .response()
          .then(async (response) =>
            response?.ok() ? ((await response.json()) as { status: string }).status : null,
          )
          .catch(() => null),
      })
    })
    await page.reload()
    // First the wait, while the old page's lease runs.
    await expect(
      page.getByText(
        /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/,
      ),
    ).toBeVisible({ timeout: 15_000 })
    await expect(
      page.getByText(
        // The reloaded tab no longer holds the values; the old one may (Amendment 7).
        /^Your result save started at \d{2}:\d{2} did not go through\. If another window still shows it, save it there\. Otherwise enter it again\.$/,
      ),
    ).toBeVisible({ timeout: 40_000 })
    await expect(page.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeEnabled()
    // Settled by the conditional abandon once the lease lapsed; never the unconditional one.
    const sent = await Promise.all(
      abandons.map(async ({ conditional, status }) => ({ conditional, status: await status })),
    )
    expect(sent.filter((abandon) => !abandon.conditional)).toEqual([])
    expect(sent.at(-1)).toEqual({ conditional: true, status: 'ABANDONED' })

    // The delayed original, arriving now, is refused and writes nothing.
    const token = await page.evaluate(
      () =>
        (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
          .accessToken,
    )
    const late = await saveResultChecked(page.request, {
      headers: { Authorization: `Bearer ${token}`, 'Idempotency-Key': original!.key },
      data: original!.body,
    })
    expect(late.status()).toBe(409)
    expect(await late.json()).toMatchObject({ title: 'Save cancelled' })
    expect(consoleProblems.filter((text) => !DROPPED.test(text))).toEqual([])
  })

  test('generated accession, lost answer, reload: recovered, a result entered, exactly one sample', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    const sampleKeys: string[] = []
    const issuedSampleKeys: string[] = []
    page.on('response', async (response: Response) => {
      const request = response.request()
      if (
        request.method() === 'POST' &&
        response.url().endsWith('/api/v1/operations') &&
        (request.postDataJSON() as { kind: string }).kind === 'sample' &&
        response.status() === 201
      ) {
        issuedSampleKeys.push(((await response.json()) as { key: string }).key)
      }
    })
    await nav(page).getByRole('link', { name: 'Register sample' }).click()
    await sampleFormReady(page)
    await fillSample(page)
    await page.route('**/api/v1/samples', async (route) => {
      sampleKeys.push(route.request().headers()['idempotency-key'] ?? '')
      await route.fetch()
      await route.abort('connectionreset')
    })
    await page.getByRole('button', { name: 'Register sample' }).click()
    await expect(page.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
    await page.unroute('**/api/v1/samples')

    await page.reload()
    const recovered = page.getByText(/^Saved earlier: sample NPHRL-\d{6}-\d{4}$/)
    await expect(recovered).toBeVisible()
    await expect(page.getByRole('group', { name: 'Earlier saves' })).toBeFocused()
    await expect(recovered).toBeInViewport()
    const accession = (await recovered.textContent())!.replace('Saved earlier: sample ', '')
    await page.getByRole('link', { name: `Enter a result for ${accession}` }).click()
    await page.getByRole('combobox', { name: 'Test' }).selectOption('glucose')
    await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
    await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('5.2')
    await page.getByRole('button', { name: 'Save result' }).click()
    await expect(page.getByText(`Result saved: Glucose for ${accession}`)).toBeVisible()

    // Exactly one sample: one key issued for it, one create sent, and the
    // sample the result went to is the one that create committed.
    expect(issuedSampleKeys).toHaveLength(1)
    expect(sampleKeys).toEqual(issuedSampleKeys)
    const token = await page.evaluate(
      () =>
        (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
          .accessToken,
    )
    const operation = await page.request.get(`/api/v1/operations/${issuedSampleKeys[0]}`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    const { status, resource } = (await operation.json()) as {
      status: string
      resource: { id: string } | null
    }
    expect(status).toBe('COMPLETED')
    const sample = await page.request.get(`/api/v1/samples/${resource!.id}`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    expect(((await sample.json()) as { accessionNo: string }).accessionNo).toBe(accession)
    expect(consoleProblems.filter((text) => !DROPPED.test(text))).toEqual([])
  })

  test('at 1366×768 the Save bar never hides the focused field while tabbing', async ({ page }) => {
    await signIn(page, 'serology.entry')
    await page.goto('/d/serology/samples/new')
    await sampleFormReady(page)
    await expectFocusNeverObscured(page, '#field-accessionNo', 'Register sample')

    // The longest Serology form in use (S2.15): Dengue IgM, with its OD value.
    await page.goto('/d/serology/results/new?test=dengue_igm')
    await expect(page.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled()
    await page.getByRole('radio', { name: 'Positive' }).check()
    await page.evaluate(() => document.getElementById('main-content')?.scrollTo(0, 0))
    await expectFocusNeverObscured(page, '#field-accessionNo', 'Save result')
  })

  /*
   * M1.6 in a real browser (M1-U2b review round 1, Codex 3): a save made while
   * scrolled down to the submit button brings the page back to the top. JSDOM
   * cannot show what the browser's own scroll on focus does; this can.
   */
  test('sample registration at 1366×768: after a save made scrolled down to the button, the heading is in view and focus is on the accession number (M1.6)', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1366, height: 768 })
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    await nav(page).getByRole('link', { name: 'Register sample' }).click()
    await sampleFormReady(page)
    await fillSample(page)
    const heading = page.getByRole('heading', { level: 1, name: 'Register sample' })
    const button = page.getByRole('button', { name: 'Register sample' })
    await scrolledDownTo(page, button, heading)

    const response = page.waitForResponse((r) => isCreate('samples')(r.request()))
    await button.click()
    expect((await response).status()).toBe(201)
    await expect(page.getByText(/^Sample registered: NPHRL-\d{6}-\d{4}$/)).toBeVisible()
    await expect(page.getByRole('textbox', { name: 'Accession number' })).toBeFocused()
    await expectBackAtTop(page, heading)
    expect(consoleProblems).toEqual([])
  })

  test('result entry at 1366×768: after a save made scrolled down to the button, the heading is in view and focus is on the accession number (M1.6)', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1366, height: 768 })
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry')
    const accession = await registerSample(page, 'Male')
    // The longest Serology form in use (S2.15): Dengue IgM, with its OD value.
    await page.goto('/d/serology/results/new?test=dengue_igm')
    const accessionInput = page.getByRole('textbox', { name: 'Accession number' })
    await expect(accessionInput).toBeEnabled()
    await accessionInput.fill(accession)
    await accessionInput.press('Enter')
    await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
    await page
      .getByRole('group', { name: 'Result (required)' })
      .getByRole('radio', { name: 'Negative' })
      .check()
    await page.getByRole('textbox', { name: 'Optical density (OD)' }).fill('0.25')
    await page.getByRole('textbox', { name: 'Kit lot number' }).fill('IGM-2611-A')
    const heading = page.getByRole('heading', { level: 1, name: 'Enter result' })
    const button = page.getByRole('button', { name: 'Save result' })
    await scrolledDownTo(page, button, heading)
    const frames = await recordFrames(page, '[aria-label="Saved result"]')

    const response = page.waitForResponse((r) => isCreate('results')(r.request()))
    await button.click()
    expect((await response).status()).toBe(201)
    await expect(page.getByText(`Result saved: Dengue IgM ELISA for ${accession}`)).toBeVisible()
    await expect(accessionInput).toBeFocused()
    await expectBackAtTop(page, heading)
    // Frame by frame (UI review of 8 Dec, note 6): every frame that shows the saved result is
    // already at the top, so none is painted scrolled elsewhere first.
    const shown = (await frames()).filter((frame) => frame.shown)
    expect(shown.length).toBeGreaterThan(0)
    expect(shown.filter((frame) => frame.top !== 0)).toEqual([])
    expect(consoleProblems).toEqual([])
  })

  test('Admin and Director see no entry links (D36)', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    const departmentsOf: Record<string, string[]> = {
      admin: ['Haematology/Chemistry', 'Serology'],
      director: ['Haematology/Chemistry', 'Microbiology', 'Serology'],
    }
    for (const login of ['admin', 'director']) {
      await page.goto('/login')
      await page.getByLabel('Username').fill(login)
      await page.getByLabel('Password').fill(PASSWORD)
      await page.getByRole('button', { name: 'Sign in' }).click()
      await expect(page.getByRole('heading', { level: 1, name: 'Director hub' })).toBeVisible()
      // S3.6a: every department group open first, so a closed group never proves an absence.
      await openAllNavGroups(page)
      for (const department of departmentsOf[login]!) {
        await expect(nav(page).getByRole('list', { name: department, exact: true })).toBeVisible()
      }
      await expect(nav(page).getByRole('link', { name: 'Register sample' })).toHaveCount(0)
      await expect(nav(page).getByRole('link', { name: 'Enter result' })).toHaveCount(0)
      await page.goto('/d/haem-chem/results/new')
      await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      await page.getByRole('button', { name: 'Sign out' }).click()
    }
    expect(consoleProblems).toEqual([])
  })
})

/*
 * Screenshots for verify-ui (1366×768 and 1920×1080), only when asked for:
 * E2E_SCREENSHOTS=1. Written to .verification/stage1-s1.13b/ (gitignored).
 */
test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`entry pages at ${size}`, async ({ browser }) => {
      const context = await browser.newContext({ viewport })
      const page = await context.newPage()
      const shot = async (name: string) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({ path: path.join(SCREENSHOTS, `${name}-${size}.png`) })
      }

      await signIn(page, 'haemchem.entry')
      await shot('dashboard-landing')
      await page.goto('/d/haem-chem/samples/new')
      await sampleFormReady(page)
      await shot('sample-form')
      await page.getByRole('textbox', { name: 'Patient code' }).fill('P-7F3K9O')
      await page
        .getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
        .fill('25:70')
      await page.getByRole('button', { name: 'Register sample' }).click()
      await expect(page.getByRole('region', { name: 'There is a problem' })).toBeVisible()
      await shot('sample-errors')
      await page.goto('/d/haem-chem/results')
      // "Saved earlier" for a sample after a lost answer and a reload.
      await nav(page).getByRole('link', { name: 'Register sample' }).click()
      await sampleFormReady(page)
      await fillSample(page)
      await page.route('**/api/v1/samples', async (route) => {
        await route.fetch()
        await route.abort('connectionreset')
      })
      await page.getByRole('button', { name: 'Register sample' }).click()
      await expect(page.getByRole('region', { name: 'Save status unknown' })).toBeFocused()
      await shot('sample-save-status-unknown')
      await page.unroute('**/api/v1/samples')
      await page.reload()
      await expect(page.getByRole('group', { name: 'Earlier saves' })).toBeFocused()
      await shot('sample-saved-earlier')
      await page.goto('/d/haem-chem/results')
      const accession = await registerSample(page)
      await page.evaluate(() => document.getElementById('main-content')?.scrollTo(0, 0))
      await shot('sample-saved')

      await glucoseFor(page, accession)
      await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('7.2')
      await shot('result-form-haem-chem-glucose')
      await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('75')
      await page.getByRole('button', { name: 'Save result' }).click()
      await expect(page.getByRole('region', { name: 'There is a problem' })).toBeVisible()
      await shot('result-errors')
      await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('7.2')
      await page.getByRole('button', { name: 'Save result' }).click()
      await expect(page.getByText(`Result saved: Glucose for ${accession}`)).toBeVisible()
      await page.evaluate(() => document.getElementById('main-content')?.scrollTo(0, 0))
      await shot('result-saved')

      for (const test of ['haemoglobin', 'wbc', 'creatinine']) {
        await page.goto(`/d/haem-chem/results/new?test=${test}`)
        await expect(page.getByRole('button', { name: 'Save result' })).toBeEnabled()
        await shot(`result-form-haem-chem-${test}`)
      }

      // Save status unknown: the answer is lost.
      await page.goto('/d/haem-chem/results')
      const second = await registerSample(page)
      await glucoseFor(page, second)
      await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('5.4')
      await page.route('**/api/v1/results', async (route) => {
        await route.fetch()
        await route.abort('connectionreset')
      })
      await page.getByRole('button', { name: 'Save result' }).click()
      await expect(page.getByRole('region', { name: 'Save status unknown' })).toBeFocused()
      await shot('result-save-status-unknown')
      await page.unroute('**/api/v1/results')
      await page.reload()
      await expect(page.getByText(`Saved earlier: Glucose for ${second}`)).toBeVisible()
      await shot('result-saved-earlier')

      await page.getByRole('button', { name: 'Sign out' }).click()
      await signIn(page, 'serology.entry')
      for (const test of ['dengue_igm', 'hiv_rapid', 'syphilis_rpr']) {
        await page.goto(`/d/serology/results/new?test=${test}`)
        await expect(page.getByRole('button', { name: 'Save result' })).toBeEnabled()
        await shot(`result-form-serology-${test}`)
      }
      await page.getByRole('radio', { name: 'Reactive', exact: true }).check()
      await page.getByRole('button', { name: 'Save result' }).click()
      await expect(page.getByRole('region', { name: 'There is a problem' })).toBeVisible()
      await shot('result-errors-serology-syphilis_rpr')

      await context.close()
    })
  }
})
