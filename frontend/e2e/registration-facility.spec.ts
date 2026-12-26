import path from 'node:path'

import { type Page, type Request } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'

/*
 * Sample registration with a facility (plan S3b.3) against a running backend
 * with the seeded role logins (see e2e/README.md). `micro.entry` registers a
 * Microbiology sample, where a facility is required (S3b.2), and the saved
 * sample names it; Haem/Chem registration, where it is optional, sends none.
 * Serial: the server allows one unresolved save per user, department and kind.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the registration journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the backend to run the registration journeys.')
test.describe.configure({ mode: 'serial' })

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.3')

function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

async function signIn(page: Page, login: string) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible()
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const saveStatus = (page: Page) => page.locator('[data-slot="save-status"] [role="status"]')
const isCreate = (request: Request) =>
  request.method() === 'POST' && request.url().endsWith('/api/v1/samples')

async function openForm(page: Page, department: string) {
  await page
    .getByRole('navigation', { name: 'Main navigation' })
    .getByRole('link', { name: 'Register sample' })
    .click()
  await expect(page).toHaveURL(new RegExp(`/d/${department}/samples/new$`))
  await expect(page.getByRole('heading', { level: 1, name: 'Register sample' })).toBeVisible()
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
  await expect(page.getByRole('textbox', { name: 'Accession number' })).toBeFocused()
}

/** The patient and receipt (patient code left empty: the server creates one). */
async function fillSample(page: Page) {
  await page.getByRole('radio', { name: 'Female', exact: true }).check()
  await page.getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
  await page.getByRole('combobox', { name: 'Region' }).selectOption('6')
  // Received now (the form's default, Guyana time); one minute back keeps it out of the future.
  const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
  const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
  const total = Math.max(0, hours! * 60 + minutes! - 1)
  await time.fill(
    `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
  )
}

async function shoot(page: Page, name: string) {
  if (!process.env.E2E_SCREENSHOTS) return
  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    await page.setViewportSize(viewport)
    await page.screenshot({
      path: path.join(SCREENSHOTS, `${name}-${viewport.width}x${viewport.height}.png`),
    })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

test.describe('sample registration with a facility', () => {
  test('micro.entry registers a Microbiology sample with a facility; the saved sample names it', async ({
    page,
  }) => {
    await signIn(page, 'micro.entry')
    // From the registration page on: the landing dashboard is not under test here, and right after
    // a fresh seed its QC figures may still be "being prepared" (a 503 the browser logs).
    const consoleProblems = watchConsole(page)
    await openForm(page, 'micro')
    const facility = page.getByRole('combobox', { name: 'Facility' })
    await expect(facility).toHaveAttribute('aria-required', 'true')
    await expectNoBannedStyles(page)
    await shoot(page, 'micro-register-empty')

    // Required: a press without one is refused in the browser, nothing sent.
    const creates: Request[] = []
    page.on('request', (request) => {
      if (isCreate(request)) creates.push(request)
    })
    await fillSample(page)
    await page.getByRole('button', { name: 'Register sample' }).click()
    const summary = page.getByRole('region', { name: 'There is a problem' })
    await expect(summary).toBeFocused()
    await expect(summary.getByRole('link')).toHaveText([
      'Choose the facility that sent the sample.',
    ])
    await expect(saveStatus(page)).toHaveText(
      'Not saved: fix the problems listed at the top of the form.',
    )
    await shoot(page, 'micro-register-facility-required')
    expect(creates).toHaveLength(0)

    // One list, by name, each read "CODE – Name": exactly the active facilities of GET /facilities.
    // The summary link leads to it, and typing a code chooses it (the browser's type-ahead).
    const listToken = await page.evaluate(
      () =>
        (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
          .accessToken,
    )
    const listed = await page.request.get('/api/v1/facilities', {
      headers: { Authorization: `Bearer ${listToken}` },
    })
    expect(listed.status()).toBe(200)
    const active = ((await listed.json()) as { code: string; name: string; active: boolean }[]).map(
      (f) => `${f.code} – ${f.name}`,
    )
    await expect(facility.getByRole('option')).toHaveText(['Choose the facility', ...active])
    // Every facility of facilities.json is offered; on a seeded stack the only others are the seed's
    // three made-up facilities (D66), none elsewhere.
    const fromFile = [
      'BRH – Bartica Regional Hospital',
      'FWH – Fort Wellington Hospital',
      'GPH – Georgetown Public Hospital',
      'LRH – Lethem Regional Hospital',
      'LHC – Linden Hospital Complex',
      'MRH – Mabaruma Regional Hospital',
      'MDRH – Mahdia Regional Hospital',
      'NARH – New Amsterdam Regional Hospital',
      'SRH – Suddie Regional Hospital',
      'WDRH – West Demerara Regional Hospital',
    ]
    expect(active).toEqual(expect.arrayContaining(fromFile))
    const others = active.filter((option) => !fromFile.includes(option))
    if (others.length > 0) {
      expect(others).toEqual([
        'DEMO-C – Demo Health Centre C (made-up)',
        'DEMO-A – Demo Hospital A (made-up)',
        'DEMO-B – Demo Hospital B (made-up)',
      ])
    }
    await summary.getByRole('link').click()
    await expect(facility).toBeFocused()
    await page.keyboard.type('NARH')
    await expect(facility).toHaveValue('NARH')
    await expect(summary).toHaveCount(0)
    expect(creates).toHaveLength(0)

    const response = page.waitForResponse((r) => isCreate(r.request()))
    await page.getByRole('button', { name: 'Register sample' }).click()
    const saved = await response
    expect(saved.status()).toBe(201)
    expect(saved.request().postDataJSON()).toMatchObject({
      department: 'micro',
      facilityCode: 'NARH',
    })
    const sample = (await saved.json()) as {
      accessionNo: string
      facility: { code: string; name: string } | null
    }
    expect(sample.facility).toEqual({ code: 'NARH', name: 'New Amsterdam Regional Hospital' })

    const registered = page.getByRole('group', { name: 'Registered sample' })
    await expect(registered).toContainText(`Sample registered: ${sample.accessionNo}`)
    await expect(registered).toContainText('Facility: NARH – New Amsterdam Regional Hospital.')
    // Microbiology has its culture test from S3b.4: entering a result is offered.
    await expect(registered.getByRole('link')).toHaveCount(1)
    await expect(
      registered.getByRole('link', { name: `Enter a result for ${sample.accessionNo}` }),
    ).toBeVisible()
    await expect(
      page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', {
        name: 'Enter result',
      }),
    ).toHaveCount(1)
    await expect(saveStatus(page)).toContainText(`: sample ${sample.accessionNo}.`)
    await expect(page.getByRole('textbox', { name: 'Accession number' })).toBeFocused()
    await expect(facility).toHaveValue('')
    await expectNoBannedStyles(page)
    await shoot(page, 'micro-register-saved')

    // The server keeps the facility with the sample.
    const token = await page.evaluate(
      () =>
        (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
          .accessToken,
    )
    const lookup = await page.request.post('/api/v1/samples/lookup', {
      headers: { Authorization: `Bearer ${token}` },
      data: { accessionNo: sample.accessionNo },
    })
    expect(lookup.status()).toBe(200)
    expect(await lookup.json()).toMatchObject({
      department: 'micro',
      facility: { code: 'NARH', name: 'New Amsterdam Regional Hospital' },
    })

    // Save, then press again: nothing is sent, the registered sample takes focus, a line says so.
    await page.getByRole('button', { name: 'Register sample' }).click()
    await expect(registered).toBeFocused()
    const already = page.locator('[data-slot="already-registered"]')
    await expect(already).toHaveAttribute('role', 'status')
    await expect(already).toHaveText(
      `${sample.accessionNo} is registered. Fill in the form to register another sample.`,
    )
    await expect(summary).toHaveCount(0)
    await expect(saveStatus(page)).not.toContainText('Not saved')
    await shoot(page, 'micro-register-pressed-again')
    expect(creates).toHaveLength(1)
    expect(consoleProblems).toEqual([])
  })

  test('Haem/Chem registration is unchanged: the facility is optional and none is sent', async ({
    page,
  }) => {
    await signIn(page, 'haemchem.entry')
    // From the registration page on: the landing dashboard is not under test here, and right after
    // a fresh seed its QC figures may still be "being prepared" (a 503 the browser logs).
    const consoleProblems = watchConsole(page)
    await openForm(page, 'haem-chem')
    const facility = page.getByRole('combobox', { name: 'Facility' })
    await expect(facility).not.toHaveAttribute('aria-required', 'true')
    await expect(facility).toHaveValue('')
    await shoot(page, 'haemchem-register-empty')

    await fillSample(page)
    const response = page.waitForResponse((r) => isCreate(r.request()))
    await page.getByRole('button', { name: 'Register sample' }).click()
    const saved = await response
    expect(saved.status()).toBe(201)
    expect(saved.request().postDataJSON()).not.toHaveProperty('facilityCode')
    const sample = (await saved.json()) as { accessionNo: string; facility: unknown }
    expect(sample.facility).toBeNull()
    const registered = page.getByRole('group', { name: 'Registered sample' })
    await expect(registered).toContainText(`Sample registered: ${sample.accessionNo}`)
    await expect(registered).toContainText('Facility: not recorded.')
    await expect(
      page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', {
        name: 'Enter result',
      }),
    ).toBeVisible()
    await shoot(page, 'haemchem-register-saved')
    await expect(
      page.getByRole('link', { name: `Enter a result for ${sample.accessionNo}` }),
    ).toBeVisible()
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })
})
