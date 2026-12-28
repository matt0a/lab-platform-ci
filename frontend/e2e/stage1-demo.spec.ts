import { type Page, type Response } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'

/*
 * The Friday demo (plan S1.15): haemchem.entry registers a sample, enters a
 * glucose above the reference range and finds it in the results table with the
 * High flag; serology.entry cannot reach Haem/Chem, not even that very result.
 *
 * Runs against a seeded backend on any day: the row is found by the accession
 * number the server returned, on whichever page of the table it falls, and
 * nothing depends on the seed anchor or on what other journeys have entered.
 * The password is never in the repo: E2E_PASSWORD holds the fake, test-only value.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the demo journey in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the demo journey.')
// The second journey opens the result the first one saved.
test.describe.configure({ mode: 'serial' })

/** Glucose reference range 3.9 to 6.1 mmol/L: this value is above it, and not critical. */
const HIGH_GLUCOSE = '7.2'

/** Console errors and warnings. */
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
  // Department users land on their dashboard (plan §2.9, S2.8a).
  await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const nav = (page: Page) => page.getByRole('navigation', { name: 'Main navigation' })
const summary = (page: Page) => page.locator('[data-slot="results-summary"]')

const isCreate = (kind: 'samples' | 'results') => (response: Response) =>
  response.request().method() === 'POST' && response.url().endsWith(`/api/v1/${kind}`)

/**
 * The table row of this result, on whichever page it is. Seeded rows and other
 * journeys' rows can be newer, so its position says nothing.
 */
async function findResultRow(page: Page, accession: string) {
  const link = page.getByRole('link', { name: `${accession}, Glucose`, exact: true })
  const pages = page.getByRole('navigation', { name: 'Pages' })
  for (;;) {
    await expect(summary(page)).toBeVisible()
    await expect(summary(page)).not.toContainText('Updating')
    if ((await link.count()) > 0) {
      return page.getByRole('row').filter({ has: link })
    }
    const next = pages.getByRole('link', { name: 'Next' })
    // On the last page Next page is shown unavailable (M1.16a, Amendment 10): no address to follow.
    if ((await next.count()) === 0 || (await next.getAttribute('aria-disabled')) === 'true') {
      throw new Error(`Accession ${accession} is on no page of the results table.`)
    }
    const shown = await summary(page).textContent()
    await next.click()
    await expect(summary(page)).not.toHaveText(shown ?? '')
  }
}

let accession = ''
let resultId = ''

test.describe('the Friday demo', () => {
  test('haemchem.entry registers a sample, enters a high glucose and sees it flagged', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    await expect(page).toHaveURL('/d/haem-chem')
    await expectNoBannedStyles(page)

    await test.step('register a sample', async () => {
      await nav(page).getByRole('link', { name: 'Register sample' }).click()
      await expect(page.getByRole('heading', { level: 1, name: 'Register sample' })).toBeVisible()
      await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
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

      const registered = page.waitForResponse(isCreate('samples'))
      await page.getByRole('button', { name: 'Register sample' }).click()
      const response = await registered
      expect(response.status()).toBe(201)
      accession = ((await response.json()) as { accessionNo: string }).accessionNo
      expect(accession).toMatch(/^NPHRL-\d{6}-\d{4}$/)
      await expect(page.getByText(`Sample registered: ${accession}`, { exact: true })).toBeVisible()
      await expectNoBannedStyles(page)
    })

    await test.step('enter a glucose above the reference range', async () => {
      await page.getByRole('link', { name: `Enter a result for ${accession}` }).click()
      await expect(page.getByRole('heading', { level: 1, name: 'Enter result' })).toBeVisible()
      await page.getByRole('combobox', { name: 'Test' }).selectOption('glucose')
      await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accession)
      await expect(page.getByText('Reference range 3.9 to 6.1 mmol/L')).toBeVisible()
      await page.getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill(HIGH_GLUCOSE)
      await expect(page.getByText('Above reference range')).toBeVisible()

      const saved = page.waitForResponse(isCreate('results'))
      await page.getByRole('button', { name: 'Save result' }).click()
      const response = await saved
      expect(response.status()).toBe(201)
      const body = (await response.json()) as { id: string; accessionNo: string; flags: string[] }
      expect(body.accessionNo).toBe(accession)
      expect(body.flags).toEqual(['HIGH'])
      resultId = body.id
      await expect(page.getByText(`Result saved: Glucose for ${accession}`)).toBeVisible()
      await expectNoBannedStyles(page)
    })

    await test.step('find it in the results table with the High flag', async () => {
      await nav(page).getByRole('link', { name: 'Results' }).click()
      await expect(page.getByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
      await page.getByRole('combobox', { name: 'Test' }).selectOption({ label: 'Glucose (mmol/L)' })
      await expect(page).toHaveURL(/[?&]test=glucose/)
      await page.getByRole('button', { name: '7 days' }).click()
      await expect(page).toHaveURL(/[?&]range=7d/)

      const row = await findResultRow(page, accession)
      await expect(row).toHaveCount(1)
      // Columns with one test in view: test, value, flags, received, released, status.
      const cells = row.getByRole('cell')
      await expect(cells.nth(0)).toHaveText('Glucose')
      await expect(cells.nth(1)).toHaveText(HIGH_GLUCOSE)
      await expect(cells.nth(2)).toHaveText('High')
      await expect(cells.nth(2).locator('[data-slot="badge"]')).toHaveText('High')
      // Entry is release in the MVP (plan D8): the released time is shown, in Guyana time. The
      // date keeps its parts together with no-break spaces (S2.8a UI review), hence \s.
      await expect(cells.nth(4)).toHaveText(/^\d{1,2}\s[A-Z][a-z]{2}\s\d{4}, \d{2}:\d{2}$/)
      await expect(cells.nth(5)).toHaveText('Entered')
      await expectNoBannedStyles(page)
    })

    expect(consoleProblems).toEqual([])
  })

  test('serology.entry cannot see or open Haem/Chem', async ({ page }) => {
    expect(resultId, 'the first journey saved a result').not.toBe('')
    await signIn(page, 'serology.entry')
    await expect(page).toHaveURL('/d/serology')

    await test.step('no Haem/Chem in the navigation', async () => {
      await expect(nav(page).getByRole('heading')).toHaveText(['Serology'])
      await expect(page.getByRole('link', { name: /Haematology|Chemistry/ })).toHaveCount(0)
      await expectNoBannedStyles(page)
    })

    const addresses = [
      '/d/haem-chem/results',
      `/d/haem-chem/results/${resultId}`,
      // The same result through the user's own department.
      `/d/serology/results/${resultId}`,
    ]
    for (const address of addresses) {
      await test.step(`not found: ${address.replace(resultId, '<the saved result>')}`, async () => {
        await page.goto(address)
        await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
        await expect(page.getByText(accession)).toHaveCount(0)
        await expect(page.getByText(/Haematology|Chemistry/)).toHaveCount(0)
        // Still signed in, inside the shell.
        await expect(nav(page).getByRole('heading')).toHaveText(['Serology'])
        await expectNoBannedStyles(page)
      })
    }

    await test.step('the API answers not found too, and returns no rows', async () => {
      const token = await page.evaluate(
        () =>
          (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
            .accessToken,
      )
      const headers = { Authorization: `Bearer ${token}` }
      // 404, the same answer as for a department or result that does not exist.
      const list = await page.request.get('/api/v1/results?department=haem-chem', { headers })
      expect(list.status()).toBe(404)
      expect(await list.text()).not.toContain(accession)
      const one = await page.request.get(`/api/v1/results/${resultId}`, { headers })
      expect(one.status()).toBe(404)
      expect(await one.text()).not.toContain(accession)
    })
  })
})
