import { readFileSync } from 'node:fs'
import path from 'node:path'

import { type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { expectDemoFacility } from './support/d88.ts'
import { expectFacilityRow } from './support/facilityRow.ts'
import { IDENTIFIER_PATTERNS } from './support/identifiers.ts'
import { openNavGroup } from './support/navigation.ts'
import { requireRealFacilityWrites } from './support/realFacilityWrites.ts'

/*
 * Registration to culture, end to end (plan S3b.6), against a running backend
 * with the seeded role logins (see e2e/README.md). `micro.entry` registers a
 * sample from Georgetown Public Hospital, saves a blood culture growing a
 * CRE-positive Klebsiella pneumoniae and finds it in the Microbiology results
 * table, whose detail page lists the isolate and names the facility (S3b.14;
 * no screenshot of it, D66). The Director opens the same
 * culture from the navigation; the Admin (whose grant leaves out the restricted
 * Microbiology department, D54) and a Haem/Chem user get "Page not found", see
 * no Microbiology anywhere and are refused by the API.
 *
 * The form's mechanics (kept phenotypes, error summary, keyboard entry) are
 * culture-form.spec.ts (S3b.5); this spec is the journey across users.
 * Serial: the later journeys open the culture the first one saved, and the
 * server allows one unresolved save per user, department and kind.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the Microbiology journey in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the backend to run the Microbiology journey.')
// Every test here writes the culture, or opens the one the first test wrote, at a real facility (D66).
requireRealFacilityWrites()
test.describe.configure({ mode: 'serial' })

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.6')
/** The S3b.13 result-page screen (row 40): a made-up facility and no CRE, so it may be shot (D66). */
const SCREENSHOTS_S3B13 = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.13')

/**
 * The reference names by code (plan S3b.13, "Reference names"), read from the repository's
 * antibiotics.json until the API serves the list; never taken from the page under test.
 */
const REFERENCE_NAMES: Readonly<Record<string, string>> = Object.fromEntries(
  (
    JSON.parse(
      readFileSync(
        path.resolve(
          import.meta.dirname,
          '../../backend/src/main/resources/config/antibiotics.json',
        ),
        'utf8',
      ),
    ) as { antibiotics: { code: string; name: string }[] }
  ).antibiotics.map(({ code, name }) => [code, name]),
)

/** Console errors and warnings, from the moment it is called. */
function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

/**
 * Every address the page asks for or shows, from the moment it is called. The
 * app puts internal ids in addresses (a result's id), never a patient code or
 * an accession number (D37).
 */
function watchAddresses(page: Page) {
  const addresses: string[] = []
  page.on('request', (request) => addresses.push(request.url()))
  page.on('framenavigated', (frame) => {
    if (frame === page.mainFrame()) addresses.push(frame.url())
  })
  return addresses
}

function identifiersIn(addresses: readonly string[], known: readonly string[]) {
  const patterns = IDENTIFIER_PATTERNS.filter(([name]) =>
    ['patient code', 'accession number'].includes(name),
  )
  return addresses.flatMap((address) => {
    const text = decodeURIComponent(address)
    return [
      ...patterns.flatMap(([name, pattern]) => (pattern.test(text) ? [`${name}: ${address}`] : [])),
      ...known.filter((value) => value && text.includes(value)).map((v) => `${v}: ${address}`),
    ]
  })
}

async function signIn(page: Page, login: string) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible()
}

/** The signed-in tab's bearer token, for the direct API reads. */
async function bearer(page: Page) {
  const token = await page.evaluate(
    () =>
      (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
        .accessToken,
  )
  return { Authorization: `Bearer ${token}` }
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

async function shoot(page: Page, name: string, directory = SCREENSHOTS) {
  if (!process.env.E2E_SCREENSHOTS) return
  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    await page.setViewportSize(viewport)
    await page.screenshot({
      path: path.join(directory, `${name}-${viewport.width}x${viewport.height}.png`),
      fullPage: true,
    })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

const nav = (page: Page) => page.getByRole('navigation', { name: 'Main navigation' })
const summary = (page: Page) => page.locator('[data-slot="results-summary"]')
const isPost = (suffix: string) => (response: { url(): string; request(): { method(): string } }) =>
  response.request().method() === 'POST' && response.url().endsWith(suffix)

/**
 * The culture's row in the results table (filtered to cultures in the last
 * 7 days), on whichever page it is: other journeys' cultures can be newer.
 */
async function openFromResults(page: Page, accession: string) {
  await expect(page.getByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
  await page.getByRole('combobox', { name: 'Test' }).selectOption('culture')
  await expect(page).toHaveURL(/[?&]test=culture/)
  await page.getByRole('button', { name: '7 days' }).click()
  await expect(page).toHaveURL(/[?&]range=7d/)
  const link = page.getByRole('link', { name: `${accession}, Culture`, exact: true })
  const pages = page.getByRole('navigation', { name: 'Pages' })
  for (;;) {
    await expect(summary(page)).toBeVisible()
    await expect(summary(page)).not.toContainText('Updating')
    if ((await link.count()) > 0) break
    const next = pages.getByRole('link', { name: 'Next' })
    // On the last page Next page is shown unavailable (M1.16a, Amendment 10): no address to follow.
    if ((await next.count()) === 0 || (await next.getAttribute('aria-disabled')) === 'true') {
      throw new Error(`Accession ${accession} is on no page of the Microbiology results table.`)
    }
    const shown = await summary(page).textContent()
    await next.click()
    await expect(summary(page)).not.toHaveText(shown ?? '')
  }
  await expectNoBannedStyles(page)
  await link.click()
}

/**
 * The culture's detail page: the result, the specimen and the isolate, as
 * saved, and the facility that sent the sample (S3b.14).
 */
async function expectCultureDetail(page: Page, accession: string, resultId: string) {
  await expect(page).toHaveURL(new RegExp(`/d/micro/results/${resultId}(\\?|$)`))
  await expect(page.getByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
  await expect(page.getByText(`Accession number ${accession}, received `)).toBeVisible()
  await expect(page.getByRole('region', { name: 'Result', exact: true })).toContainText(
    'Organism isolated',
  )
  // The culture result is shown once, above; the form's other field is the specimen.
  const entered = page.getByRole('region', { name: 'Entered on the form' })
  await expect(entered.locator('dt')).toHaveText(['Specimen type'])
  await expect(entered.locator('dd')).toHaveText(['Blood'])
  const table = page.getByRole('table', { name: 'Isolates' })
  await expect(table.getByRole('columnheader')).toHaveText([
    'Isolate',
    'Organism',
    'Resistance screen complete',
    'Resistance phenotypes detected',
  ])
  await expect(table.getByRole('rowheader')).toHaveText(['1'])
  await expect(table.getByRole('cell')).toHaveText(['Klebsiella pneumoniae', 'Yes', 'CRE'])
  // S3b.13: this culture records no susceptibility result (a real facility, D88), and says so.
  const letters = page.getByRole('region', { name: 'Susceptibility results' })
  await expect(letters.getByRole('heading', { level: 3 })).toHaveText([
    'Isolate 1: Klebsiella pneumoniae',
  ])
  await expect(letters).toContainText('No susceptibility results recorded.')
  await expect(letters.getByRole('table')).toHaveCount(0)
  // The Sample section's Facility row, once the sample's answer is in.
  await expectFacilityRow(page, 'GPH – Georgetown Public Hospital')
  await expectNoBannedStyles(page)
}

/** Set by the first journey, read by the others. */
let accession = ''
let patientCode = ''
let resultId = ''

test.describe('registration to culture, end to end', () => {
  test('micro.entry registers a blood sample with a facility, saves a CRE-positive Klebsiella pneumoniae culture and finds its isolate', async ({
    page,
    letterGuard,
  }) => {
    await signIn(page, 'micro.entry')
    const consoleProblems = watchConsole(page)
    const addresses = watchAddresses(page)

    await test.step('register a sample from Georgetown Public Hospital', async () => {
      await nav(page).getByRole('link', { name: 'Register sample' }).click()
      await expect(page).toHaveURL(/\/d\/micro\/samples\/new$/)
      await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
      await page.getByRole('radio', { name: 'Female', exact: true }).check()
      await page.getByRole('combobox', { name: 'Age band' }).selectOption('65+')
      await page.getByRole('combobox', { name: 'Region' }).selectOption('4')
      await page.getByRole('combobox', { name: 'Facility' }).selectOption('GPH')
      // Received now (the form's default, Guyana time); one minute back keeps it out of the future.
      const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
      const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
      const total = Math.max(0, hours! * 60 + minutes! - 1)
      await time.fill(
        `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
      )
      await expectNoBannedStyles(page)

      const response = page.waitForResponse(isPost('/api/v1/samples'))
      await page.getByRole('button', { name: 'Register sample' }).click()
      const saved = await response
      expect(saved.status()).toBe(201)
      expect(saved.request().postDataJSON()).toMatchObject({
        department: 'micro',
        facilityCode: 'GPH',
      })
      const sample = (await saved.json()) as {
        accessionNo: string
        patientCode: string
        facility: { code: string; name: string } | null
      }
      expect(sample.accessionNo).toMatch(/^NPHRL-\d{6}-\d{4}$/)
      expect(sample.patientCode).toMatch(/^P-[0-9A-Z]{6}$/)
      expect(sample.facility).toEqual({ code: 'GPH', name: 'Georgetown Public Hospital' })
      accession = sample.accessionNo
      patientCode = sample.patientCode
      const registered = page.getByRole('group', { name: 'Registered sample' })
      await expect(registered).toContainText(`Sample registered: ${accession}`)
      await expect(registered).toContainText('Facility: GPH – Georgetown Public Hospital.')
      await expectNoBannedStyles(page)
      await shoot(page, 'micro-registered')
    })

    await test.step('save a blood culture: Klebsiella pneumoniae, CRE detected', async () => {
      await page.getByRole('link', { name: `Enter a result for ${accession}` }).click()
      await expect(page).toHaveURL(/\/d\/micro\/results\/new/)
      await page.getByRole('combobox', { name: 'Test' }).selectOption('culture')
      await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
      await page.getByRole('radio', { name: 'Blood' }).check()
      await page.getByRole('radio', { name: 'Organism isolated' }).check()
      const first = page
        .getByRole('region', { name: 'Isolates' })
        .getByRole('group', { name: 'Isolate 1' })
      await first.getByRole('combobox', { name: 'Organism' }).selectOption('KLEBSIELLA_PNEUMONIAE')
      await first.getByRole('checkbox', { name: 'Resistance screen complete' }).check()
      await first
        .getByRole('group', { name: 'Resistance phenotypes detected' })
        .getByRole('checkbox', { name: /^CRE/ })
        .check()
      await expectNoBannedStyles(page)

      const response = page.waitForResponse(isPost('/api/v1/results'))
      await page.getByRole('button', { name: 'Save result' }).click()
      const saved = await response
      expect(saved.status()).toBe(201)
      expect(saved.request().postDataJSON()).toMatchObject({
        department: 'micro',
        accessionNo: accession,
        test: 'culture',
        attributes: {
          specimen: 'BLOOD',
          category: 'ORGANISM_ISOLATED',
          isolates: [
            { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['CRE'] },
          ],
        },
      })
      const body = (await saved.json()) as {
        id: string
        accessionNo: string
        interpretation: string | null
        attributes: { isolates?: unknown[] }
      }
      expect(body.accessionNo).toBe(accession)
      expect(body.interpretation).toBe('ORGANISM_ISOLATED')
      expect(body.attributes.isolates).toEqual([
        { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['CRE'] },
      ])
      resultId = body.id

      // The saved notice lists the isolate as the server stored it.
      await expect(page.getByText(`Result saved: Culture for ${accession}`)).toBeVisible()
      await expect(page.locator('[data-slot="saved-entries"] li')).toHaveText([
        'Isolate 1: Klebsiella pneumoniae, resistance screen complete; detected: CRE.',
      ])
      // The shared test's guard (support/test.ts) saw no save with susceptibility results from
      // this real facility (D88).
      expect(letterGuard).toEqual({ checked: [], refused: [] })
      await expectNoBannedStyles(page)
      await shoot(page, 'micro-culture-saved')
    })

    await test.step('find it in the results table and open it: the Isolates table', async () => {
      await nav(page).getByRole('link', { name: 'Results' }).click()
      await openFromResults(page, accession)
      await expectCultureDetail(page, accession, resultId)
      // The entering user sees the sample's coded patient (the detail page's sample section).
      await expect(page.getByRole('region', { name: 'Sample', exact: true })).toContainText(
        patientCode,
      )
      // No screenshot: the page now names Georgetown Public Hospital beside CRE (D66, S3b.14).
    })

    // The watch saw the journey (the detail page is addressed by the result's internal id) …
    expect(
      addresses.filter((address) => address.includes(`/d/micro/results/${resultId}`)),
    ).not.toEqual([])
    // … and no address carried the accession number or the patient code.
    expect(identifiersIn(addresses, [accession, patientCode])).toEqual([])
    expect(consoleProblems).toEqual([])
  })

  test('the Director opens the culture from the Microbiology navigation', async ({ page }) => {
    expect(resultId, 'the first journey saved a culture').not.toBe('')
    await signIn(page, 'director')
    const consoleProblems = watchConsole(page)
    const addresses = watchAddresses(page)
    await expect(nav(page).getByRole('heading', { name: 'Microbiology' })).toBeVisible()
    // S3.6a: the Director's Microbiology group is closed on the hub until opened.
    await (await openNavGroup(page, 'Microbiology')).getByRole('link', { name: 'Results' }).click()
    await expect(page).toHaveURL(/\/d\/micro\/results(\?|$)/)
    await openFromResults(page, accession)
    await expectCultureDetail(page, accession, resultId)
    // No screenshot: the page now names Georgetown Public Hospital beside CRE (D66, S3b.14).

    const one = await page.request.get(`/api/v1/results/${resultId}`, {
      headers: await bearer(page),
    })
    expect(one.status()).toBe(200)
    expect(await one.json()).toMatchObject({
      department: 'micro',
      accessionNo: accession,
      attributes: {
        isolates: [
          { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['CRE'] },
        ],
      },
    })
    // The watch saw the journey (the detail page is addressed by the result's internal id) …
    expect(
      addresses.filter((address) => address.includes(`/d/micro/results/${resultId}`)),
    ).not.toEqual([])
    // … and no address carried the accession number or the patient code.
    expect(identifiersIn(addresses, [accession, patientCode])).toEqual([])
    expect(consoleProblems).toEqual([])
  })

  const outsiders = [
    {
      login: 'admin',
      who: 'the Admin',
      groups: ['Overview', 'Haematology/Chemistry', 'Serology', 'Administration'],
      own: 'haem-chem',
      // The restricted department is withheld from the Admin's grant (403); a department the
      // user has no part in answers as if it did not exist (404). Both return no rows.
      listStatus: 403,
    },
    {
      login: 'haemchem.entry',
      who: 'a Haem/Chem user',
      groups: ['Haematology/Chemistry'],
      own: 'haem-chem',
      listStatus: 404,
    },
  ] as const

  for (const { login, who, groups, own, listStatus } of outsiders) {
    test(`${who} (${login}) cannot open the culture: not found, no Microbiology, refused by the API`, async ({
      page,
    }) => {
      expect(resultId, 'the first journey saved a culture').not.toBe('')
      await signIn(page, login)
      const consoleProblems = watchConsole(page)
      // Every refusal the browser itself received: only the expected one may appear.
      const refusals: string[] = []
      page.on('response', (response) => {
        if (response.status() >= 400) {
          refusals.push(`${response.status()} ${new URL(response.url()).pathname}`)
        }
      })

      await test.step('no Microbiology in the navigation', async () => {
        await expect(nav(page).getByRole('heading')).toHaveText([...groups])
        await expect(page.getByText('Microbiology')).toHaveCount(0)
        await expectNoBannedStyles(page)
      })

      const addresses = [
        '/d/micro',
        '/d/micro/results',
        `/d/micro/results/${resultId}`,
        '/d/micro/samples/new',
        '/d/micro/results/new?test=culture',
        // The same culture through a department the user does have.
        `/d/${own}/results/${resultId}`,
      ]
      for (const address of addresses) {
        await test.step(`not found: ${address.replace(resultId, '<the culture>')}`, async () => {
          await page.goto(address)
          await expect(
            page.getByRole('heading', { level: 1, name: 'Page not found' }),
          ).toBeVisible()
          await expect(page.getByText(accession)).toHaveCount(0)
          await expect(page.getByText(/Microbiology|Klebsiella/)).toHaveCount(0)
          // Still signed in, inside the shell.
          await expect(nav(page).getByRole('heading')).toHaveText([...groups])
          await expectNoBannedStyles(page)
        })
      }
      await shoot(page, `micro-culture-not-found-${login}`)

      await test.step('the API refuses it and returns nothing of it', async () => {
        const headers = await bearer(page)
        const one = await page.request.get(`/api/v1/results/${resultId}`, { headers })
        expect(one.status()).toBe(404)
        const list = await page.request.get('/api/v1/results?department=micro', { headers })
        expect(list.status()).toBe(listStatus)
        const lookup = await page.request.post('/api/v1/samples/lookup', {
          headers,
          data: { accessionNo: accession },
        })
        expect(lookup.status()).toBe(404)
        for (const refused of [one, list, lookup]) {
          const text = await refused.text()
          expect(text).not.toContain(accession)
          expect(text).not.toContain(patientCode)
          expect(text).not.toContain('KLEBSIELLA')
        }
      })

      // The culture asked for through the user's own department is refused as unknown (404), and
      // the browser logs that refusal; nothing else is refused or logged.
      expect(refusals).toEqual([`404 /api/v1/results/${resultId}`])
      expect(consoleProblems).toEqual([
        'Failed to load resource: the server responded with a status of 404 (Not Found)',
      ])
    })
  }

  /*
   * Plan S3b.13 (rows 8 and 38, D88): a culture with susceptibility results, on a sample from a
   * made-up facility (asserted before saving, support/d88.ts; the save sent only for a DEMO-
   * sample by the shared test's guard, support/test.ts), and its result page listing them in panel order
   * with the illustrative line. Letters only, no phenotype: the seed's stories do not change.
   */
  test('micro.entry saves susceptibility results at a made-up facility, and the result page lists them in panel order', async ({
    page,
    letterGuard,
  }) => {
    await signIn(page, 'micro.entry')
    const consoleProblems = watchConsole(page)
    const addresses = watchAddresses(page)
    let letterAccession = ''
    let letterPatient = ''
    let letterId = ''

    await test.step('register a urine sample from Demo Hospital B (made-up)', async () => {
      await nav(page).getByRole('link', { name: 'Register sample' }).click()
      await expect(page).toHaveURL(/\/d\/micro\/samples\/new$/)
      await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
      const facilities = page.getByRole('combobox', { name: 'Facility' })
      test.skip(
        (await facilities.locator('option[value="DEMO-B"]').count()) === 0,
        "Needs the seed's made-up facility DEMO-B (D66, D88): start a seeded throwaway stack.",
      )
      await page.getByRole('radio', { name: 'Female', exact: true }).check()
      await page.getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
      await page.getByRole('combobox', { name: 'Region' }).selectOption('4')
      await facilities.selectOption('DEMO-B')
      // Received now (the form's default, Guyana time); one minute back keeps it out of the future.
      const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
      const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
      const total = Math.max(0, hours! * 60 + minutes! - 1)
      await time.fill(
        `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
      )
      const response = page.waitForResponse(isPost('/api/v1/samples'))
      await page.getByRole('button', { name: 'Register sample' }).click()
      const saved = await response
      expect(saved.status()).toBe(201)
      const sample = (await saved.json()) as {
        accessionNo: string
        patientCode: string
        facility: { code: string; name: string } | null
      }
      expect(sample.facility).toEqual({ code: 'DEMO-B', name: 'Demo Hospital B (made-up)' })
      letterAccession = sample.accessionNo
      letterPatient = sample.patientCode
    })

    await test.step('save a urine Escherichia coli with four susceptibility results', async () => {
      await page.getByRole('link', { name: `Enter a result for ${letterAccession}` }).click()
      await expect(page).toHaveURL(/\/d\/micro\/results\/new/)
      await page.getByRole('combobox', { name: 'Test' }).selectOption('culture')
      await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(letterAccession)
      await page.getByRole('radio', { name: 'Urine' }).check()
      await page.getByRole('radio', { name: 'Organism isolated' }).check()
      const first = page
        .getByRole('region', { name: 'Isolates' })
        .getByRole('group', { name: 'Isolate 1' })
      await first.getByRole('combobox', { name: 'Organism' }).selectOption('ESCHERICHIA_COLI')
      const letters = first.getByRole('group', { name: 'Susceptibility results' })
      // Chosen out of panel order; the page lists them in panel order.
      for (const [name, letter] of [
        ['Nitrofurantoin, NIT (urine isolates)', 'S'],
        ['Ciprofloxacin, CIP', 'S'],
        ['Ampicillin, AMP', 'R'],
        ['Gentamicin, GEN', 'I'],
      ] as const) {
        await letters
          .getByRole('radiogroup', { name, exact: true })
          .getByRole('radio', { name: letter, exact: true })
          .check()
      }

      // D88: the sample these letters are saved on is from a made-up facility.
      await expectDemoFacility(page, letterAccession)

      const response = page.waitForResponse(isPost('/api/v1/results'))
      await page.getByRole('button', { name: 'Save result' }).click()
      const saved = await response
      expect(saved.status()).toBe(201)
      const expected = {
        specimen: 'URINE',
        category: 'ORGANISM_ISOLATED',
        isolates: [
          {
            organism: 'ESCHERICHIA_COLI',
            screen_complete: false,
            susceptibility: { NIT: 'S', CIP: 'S', AMP: 'R', GEN: 'I' },
          },
        ],
      }
      expect((saved.request().postDataJSON() as { attributes: unknown }).attributes).toEqual(
        expected,
      )
      const body = (await saved.json()) as { id: string; attributes: unknown }
      expect(body.attributes).toEqual(expected)
      letterId = body.id
      await expect(page.locator('[data-slot="saved-entries"] li')).toHaveText([
        'Isolate 1: Escherichia coli, resistance screen not complete; susceptibility results recorded: 4.',
      ])
      // The guard saw this save and sent it, on the made-up facility's sample.
      expect(letterGuard).toEqual({ checked: [letterAccession], refused: [] })
    })

    await test.step('the result page lists them in panel order, the name alone in its slot', async () => {
      await nav(page).getByRole('link', { name: 'Results' }).click()
      await openFromResults(page, letterAccession)
      await expect(page).toHaveURL(new RegExp(`/d/micro/results/${letterId}(\\?|$)`))
      await expect(page.getByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
      await expectFacilityRow(page, 'DEMO-B – Demo Hospital B (made-up)')
      const letters = page.getByRole('region', { name: 'Susceptibility results' })
      await expect(letters.locator('[data-slot="illustrative-panel"]')).toHaveText(
        'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.',
      )
      const table = letters.getByRole('table', { name: 'Isolate 1: Escherichia coli' })
      await expect(table.getByRole('columnheader')).toHaveText(['Antibiotic', 'Result'])
      const codes = ['AMP', 'GEN', 'CIP', 'NIT']
      await expect(table.getByRole('rowheader')).toHaveText([
        `${REFERENCE_NAMES.AMP} AMP`,
        `${REFERENCE_NAMES.GEN} GEN`,
        `${REFERENCE_NAMES.CIP} CIP`,
        `${REFERENCE_NAMES.NIT} NIT (urine isolates)`,
      ])
      await expect(table.getByRole('cell')).toHaveText([
        'Resistant (R)',
        'Intermediate (I)',
        'Susceptible (S)',
        'Susceptible (S)',
      ])
      // Each slot holds exactly its code's reference name; the code and the note are outside it.
      await expect(table.locator('[data-slot="antibiogram-agent-name"]')).toHaveText(
        codes.map((code) => REFERENCE_NAMES[code]!),
      )
      await expectNoBannedStyles(page)
      await shoot(page, 'micro-culture-susceptibility-result', SCREENSHOTS_S3B13)
    })

    expect(identifiersIn(addresses, [letterAccession, letterPatient])).toEqual([])
    expect(consoleProblems).toEqual([])
  })
})
