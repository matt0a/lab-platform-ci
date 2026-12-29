import { type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { expectFacilityRow } from './support/facilityRow.ts'

/*
 * A seeded culture's Facility row on its result page (plan S3b.14, row 13),
 * against a running backend with the seeded role logins and synthetic data
 * (see e2e/README.md). Read-only: it never creates anything, and takes no
 * screenshot.
 *
 * Not gated by E2E_ALLOW_REAL_FACILITY_WRITES, so it may run on a database
 * where cultures at real facilities exist (other specs write some). It asserts
 * only on a culture at a made-up facility (DEMO-…), and keeps no trace: a
 * failed run's trace would hold the lookup answers of the rows it passed over
 * (S3b.14 privacy check). Playwright allows the trace option only at the top
 * of a file, so this test has a file of its own; results.spec.ts keeps its
 * traces. Nothing it prints names a facility or an accession number.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the results journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the results journeys.')
test.use({ trace: 'off' })

/** As results.spec.ts: with a fixed seed (E2E_SEED_ANCHOR) the browser's clock is held on its last day. */
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
const FROZEN_NOW = SEED_ANCHOR
  ? new Date(Math.min(Date.parse(`${SEED_ANCHOR}T12:00:00-04:00`), Date.now()))
  : null

/** Rows looked at, at most: the first page of the oldest-first list. */
const ROW_LIMIT = 50

function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

const summary = (page: Page) => page.locator('[data-slot="results-summary"]')
const bodyRows = (page: Page) => page.getByRole('table').locator('tbody tr')

test.beforeEach(async ({ page }) => {
  if (FROZEN_NOW) await page.clock.setFixedTime(FROZEN_NOW)
})

test('a seeded culture at a made-up facility names it as the sample lookup answers it (S3b.14)', async ({
  page,
}) => {
  const consoleProblems = watchConsole(page)
  await page.goto('/login')
  await page.getByLabel('Username').fill('micro.head')
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
  // Followed inside the app, so a held clock stays in force; oldest first: the seeded
  // cultures, away from any written today.
  await page
    .getByRole('navigation', { name: 'Main navigation' })
    .getByRole('link', { name: 'Results', exact: true })
    .click()
  await expect(page.getByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
  await page.goto('/d/micro/results?range=7d&sort=received-asc')
  await expect(summary(page)).toBeVisible()
  const rows = Math.min(await bodyRows(page).count(), ROW_LIMIT)
  expect(rows).toBeGreaterThan(0)

  let found: { code: string; name: string } | null = null
  for (let row = 0; row < rows && !found; row++) {
    // The page's own lookup answer (the accession number goes in its body, never the address).
    const lookedUp = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname === '/api/v1/samples/lookup',
    )
    await bodyRows(page).nth(row).getByRole('link').click()
    const answer = await lookedUp
    expect(answer.status(), `lookup status for row ${row + 1}`).toBe(200)
    const sample = (await answer.json()) as {
      department: string
      facility: { code: string; name: string } | null
    }
    expect(sample.department, `department of row ${row + 1}`).toBe('micro')
    if (sample.facility?.code.startsWith('DEMO-')) {
      found = sample.facility
    } else {
      await page.goBack()
      await expect(page.getByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
      await expect(summary(page)).toBeVisible()
    }
  }
  if (!found) {
    throw new Error(
      `No culture at a made-up facility among the first ${rows} cultures of the last 7 days.`,
    )
  }

  await expect(page.getByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
  await expectFacilityRow(page, `${found.code} – ${found.name}`)
  // Only the result's internal id in the address, never the facility.
  expect(page.url()).not.toContain(found.code)
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
  expect(consoleProblems).toEqual([])
})
