import path from 'node:path'

import { type Page, type Request } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { expectDemoFacility } from './support/d88.ts'
import { requireRealFacilityWrites } from './support/realFacilityWrites.ts'

/*
 * The culture form (plan S3b.5), a short check against a running backend with
 * the seeded role logins (see e2e/README.md): `micro.entry` registers a
 * Microbiology sample from a facility and enters a culture with two isolates;
 * then a three-isolate culture is entered with the keyboard alone. The full
 * registration-to-culture journey is S3b.6 (micro-entry.spec.ts).
 * Serial: the server allows one unresolved save per user, department and kind.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the culture journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the backend to run the culture journeys.')
// Every test here writes, or opens, a resistant culture at a real facility (D66).
requireRealFacilityWrites()
test.describe.configure({ mode: 'serial' })

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.5')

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

/** The S3b.13 susceptibility screens (row 40), at the made-up facility only (D66, D88). */
const SCREENSHOTS_S3B13 = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.13')

async function shoot(page: Page, name: string, directory = SCREENSHOTS) {
  if (!process.env.E2E_SCREENSHOTS) return
  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    await page.setViewportSize(viewport)
    await page.screenshot({
      path: path.join(directory, `${name}-micro.entry-${viewport.width}x${viewport.height}.png`),
      fullPage: true,
    })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

const isSampleCreate = (request: Request) =>
  request.method() === 'POST' && request.url().endsWith('/api/v1/samples')
const isResultCreate = (request: Request) =>
  request.method() === 'POST' && request.url().endsWith('/api/v1/results')

const FACILITY_NAMES: Readonly<Record<string, string>> = {
  NARH: 'New Amsterdam Regional Hospital',
  // The seed's made-up facility (D66); every case that records susceptibility results uses it (D88).
  'DEMO-B': 'Demo Hospital B (made-up)',
}

/** Register a sample from a facility (New Amsterdam unless named); its accession number. */
async function registerSample(page: Page, facility = 'NARH'): Promise<string> {
  await page
    .getByRole('navigation', { name: 'Main navigation' })
    .getByRole('link', { name: 'Register sample' })
    .click()
  await expect(page).toHaveURL(/\/d\/micro\/samples\/new$/)
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
  const facilities = page.getByRole('combobox', { name: 'Facility' })
  if (facility.startsWith('DEMO-')) {
    test.skip(
      (await facilities.locator(`option[value="${facility}"]`).count()) === 0,
      `Needs the seed's made-up facility ${facility} (D66, D88): start a seeded throwaway stack.`,
    )
  }
  await page.getByRole('radio', { name: 'Male', exact: true }).check()
  await page.getByRole('combobox', { name: 'Age band' }).selectOption('45-54')
  await page.getByRole('combobox', { name: 'Region' }).selectOption('6')
  await facilities.selectOption(facility)
  // Received now (the form's default, Guyana time); one minute back keeps it out of the future.
  const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
  const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
  const total = Math.max(0, hours! * 60 + minutes! - 1)
  await time.fill(
    `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
  )
  const response = page.waitForResponse((r) => isSampleCreate(r.request()))
  await page.getByRole('button', { name: 'Register sample' }).click()
  const saved = await response
  expect(saved.status()).toBe(201)
  const sample = (await saved.json()) as {
    accessionNo: string
    facility: { code: string; name: string } | null
  }
  expect(sample.facility).toEqual({ code: facility, name: FACILITY_NAMES[facility] })
  return sample.accessionNo
}

/** From the registered sample to the culture form, the sample found. */
async function openCulture(page: Page, accessionNo: string) {
  await page.getByRole('link', { name: `Enter a result for ${accessionNo}` }).click()
  await expect(page).toHaveURL(/\/d\/micro\/results\/new/)
  await page.getByRole('combobox', { name: 'Test' }).selectOption('culture')
  await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accessionNo)
}

/** The isolates section, named by its heading. */
const isolates = (page: Page) => page.getByRole('region', { name: 'Isolates' })
const isolate = (page: Page, n: number) =>
  isolates(page).getByRole('group', { name: `Isolate ${n}` })
/** An isolate's susceptibility results (S3b.13): the fieldset, its rows, one row by code. */
const susceptibility = (page: Page, n: number) =>
  isolate(page, n).getByRole('group', { name: 'Susceptibility results' })
const letterRows = (page: Page, n: number) => susceptibility(page, n).getByRole('radiogroup')
const rowCodes = (page: Page, n: number) =>
  letterRows(page, n).locator('[data-slot="susceptibility-label"] > span:nth-child(2)')
const letterRow = (page: Page, n: number, code: string) =>
  letterRows(page, n).filter({
    has: page.locator('[data-slot="susceptibility-label"] > span:nth-child(2)', {
      hasText: new RegExp(`^${code}$`),
    }),
  })

test.describe('culture form', () => {
  test('micro.entry registers a sample with a facility, then enters a culture with two isolates', async ({
    page,
    letterGuard,
  }) => {
    await signIn(page, 'micro.entry')
    const consoleProblems = watchConsole(page)
    const accessionNo = await registerSample(page)
    await openCulture(page, accessionNo)
    await expect(page.getByRole('radio', { name: 'Blood' })).toBeFocused()
    await expect(isolates(page)).toContainText(
      'Only when the culture result is “Organism isolated”.',
    )
    await expectNoBannedStyles(page)
    await shoot(page, 'culture-empty')

    await page.getByRole('radio', { name: 'Blood' }).check()
    await page.getByRole('radio', { name: 'Organism isolated' }).check()
    const first = isolate(page, 1)
    await first.getByRole('combobox', { name: 'Organism' }).selectOption('ESCHERICHIA_COLI')
    await first.getByRole('checkbox', { name: 'Resistance screen complete' }).check()
    const firstPhenotypes = first.getByRole('group', { name: 'Resistance phenotypes detected' })
    await expect(firstPhenotypes.getByRole('checkbox')).toHaveCount(3)
    await firstPhenotypes.getByRole('checkbox', { name: /^ESBL/ }).check()
    await firstPhenotypes.getByRole('checkbox', { name: /^MRSA/ }).waitFor({ state: 'detached' })

    // Organism changed: a phenotype that does not apply is kept, not saved, with a note.
    const keptNote = first.locator('[data-slot="kept-note"]')
    await first.getByRole('combobox', { name: 'Organism' }).selectOption('STAPHYLOCOCCUS_AUREUS')
    await expect(keptNote).toHaveText(
      'ESBL does not apply to Staphylococcus aureus and will not be saved. Choose Escherichia coli again to keep it.',
    )
    await shoot(page, 'culture-organism-changed')
    // Back to the demo's organism, Klebsiella pneumoniae: ESBL is ticked again; add CRE.
    await first.getByRole('combobox', { name: 'Organism' }).selectOption('KLEBSIELLA_PNEUMONIAE')
    await expect(firstPhenotypes.getByRole('checkbox', { name: /^ESBL/ })).toBeChecked()
    await expect(keptNote).toHaveText('')
    await firstPhenotypes.getByRole('checkbox', { name: /^CRE/ }).check()

    // A wrong culture result hides the isolate but keeps it; choosing "Organism isolated" again
    // brings it back as it was.
    await page.getByRole('radio', { name: 'No growth' }).check()
    // Said in the group's status region, so it is announced.
    const groupStatus = isolates(page).locator('[data-slot="group-status"]')
    await expect(groupStatus).toHaveAttribute('role', 'status')
    await expect(groupStatus).toHaveText(
      'This isolate will not be saved with this culture result. Choose “Organism isolated” to use it.',
    )
    await expect(first).toHaveCount(0)
    await shoot(page, 'culture-isolates-kept')
    await page.getByRole('radio', { name: 'Organism isolated' }).check()
    await expect(first.getByRole('combobox', { name: 'Organism' })).toHaveValue(
      'KLEBSIELLA_PNEUMONIAE',
    )
    await expect(firstPhenotypes.getByRole('checkbox', { name: /^ESBL/ })).toBeChecked()
    await expect(firstPhenotypes.getByRole('checkbox', { name: /^CRE/ })).toBeChecked()

    await page.getByRole('button', { name: 'Add isolate' }).click()
    const second = isolate(page, 2)
    await expect(second.getByRole('combobox', { name: 'Organism' })).toBeFocused()

    // Saved without the second isolate's organism: refused in the browser, nothing sent.
    const creates: Request[] = []
    page.on('request', (request) => {
      if (isResultCreate(request)) creates.push(request)
    })
    await page.getByRole('button', { name: 'Save result' }).click()
    const summary = page.getByRole('region', { name: 'There is a problem' })
    await expect(summary).toBeFocused()
    await expect(summary.getByRole('link')).toHaveText(['Isolate 2: choose the organism.'])
    await shoot(page, 'culture-error-summary')
    await summary.getByRole('link').click()
    await expect(second.getByRole('combobox', { name: 'Organism' })).toBeFocused()
    expect(creates).toHaveLength(0)

    await second.getByRole('combobox', { name: 'Organism' }).selectOption('STAPHYLOCOCCUS_AUREUS')
    await second.getByRole('checkbox', { name: 'Resistance screen complete' }).check()
    await second
      .getByRole('group', { name: 'Resistance phenotypes detected' })
      .getByRole('checkbox', { name: /^MRSA/ })
      .check()
    await shoot(page, 'culture-two-isolates')

    const response = page.waitForResponse((r) => isResultCreate(r.request()))
    await page.getByRole('button', { name: 'Save result' }).click()
    const saved = await response
    expect(saved.status()).toBe(201)
    expect(saved.request().postDataJSON()).toMatchObject({
      department: 'micro',
      accessionNo,
      test: 'culture',
      attributes: {
        specimen: 'BLOOD',
        category: 'ORGANISM_ISOLATED',
        isolates: [
          { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['ESBL', 'CRE'] },
          { organism: 'STAPHYLOCOCCUS_AUREUS', screen_complete: true, phenotypes: ['MRSA'] },
        ],
      },
    })
    await expect(page.getByText(`Result saved: Culture for ${accessionNo}`)).toBeVisible()
    await expect(page.locator('[data-slot="saved-entries"] li')).toHaveText([
      'Isolate 1: Klebsiella pneumoniae, resistance screen complete; detected: ESBL, CRE.',
      'Isolate 2: Staphylococcus aureus, resistance screen complete; detected: MRSA.',
    ])
    await expectNoBannedStyles(page)
    await shoot(page, 'culture-saved')
    // The shared test's guard (support/test.ts) saw no save with susceptibility results from
    // this real facility (D88).
    expect(letterGuard).toEqual({ checked: [], refused: [] })
    expect(consoleProblems).toEqual([])
  })

  test('a three-isolate culture is entered with the keyboard alone', async ({
    page,
    letterGuard,
  }) => {
    await signIn(page, 'micro.entry')
    const consoleProblems = watchConsole(page)
    const accessionNo = await registerSample(page)
    await openCulture(page, accessionNo)
    const keys = page.keyboard
    await expect(page.getByRole('radio', { name: 'Blood' })).toBeFocused()
    await keys.press('ArrowDown') // Urine
    await expect(page.getByRole('radio', { name: 'Urine' })).toBeChecked()
    await keys.press('Tab') // into the culture results (the other specimen type is off for urine)
    await expect(page.getByRole('radio', { name: 'No growth' })).toBeFocused()
    for (let i = 0; i < 4; i += 1) await keys.press('ArrowDown')
    await expect(page.getByRole('radio', { name: 'Organism isolated' })).toBeChecked()

    const entries: [string, string, string[]][] = [
      ['Escherichia', 'ESCHERICHIA_COLI', ['ESBL']],
      ['Staphylococcus aureus', 'STAPHYLOCOCCUS_AUREUS', ['MRSA', 'ICR']],
      ['Enterococcus faecium', 'ENTEROCOCCUS_FAECIUM', ['VRE']],
    ]
    for (const [index, [typed, code, ticked]] of entries.entries()) {
      const n = index + 1
      if (n > 1) {
        await keys.press('Tab')
        await expect(page.getByRole('button', { name: 'Add isolate' })).toBeFocused()
        await keys.press('Enter')
      } else {
        // The first entry's organism list appears a render or two after "Organism isolated" is
        // checked; wait for it, so the Tab under load does not land before it exists.
        await expect(isolate(page, 1).getByRole('combobox', { name: 'Organism' })).toBeEnabled()
        await keys.press('Tab')
      }
      const entry = isolate(page, n)
      const select = entry.getByRole('combobox', { name: 'Organism' })
      await expect(select).toBeEnabled()
      await expect(select).toBeFocused()
      await keys.type(typed) // the browser's type-ahead in a closed list
      await expect(select).toHaveValue(code)
      await keys.press('Tab')
      await expect(
        entry.getByRole('checkbox', { name: 'Resistance screen complete' }),
      ).toBeFocused()
      await keys.press('Space')
      await expect(
        entry.getByRole('checkbox', { name: 'Resistance screen complete' }),
      ).toBeChecked()
      const list = entry.getByRole('group', { name: 'Resistance phenotypes detected' })
      // The list appears once the screen is ticked (the next render), before Tab moves on.
      await expect(list).toBeVisible()
      const boxes = list.getByRole('checkbox')
      for (let position = 0; position < (await boxes.count()); position += 1) {
        await keys.press('Tab')
        const box = boxes.nth(position)
        await expect(box).toBeFocused()
        if (ticked.includes((await box.getAttribute('value'))!)) await keys.press('Space')
      }
      // S3b.13: then one stop per antibiotic of the organism's panel, on "Not tested", left as it
      // is (this sample is from a real facility, so no letter is recorded here, D88).
      const rows = letterRows(page, n)
      await expect(rows.first()).toBeVisible()
      for (let row = 0; row < (await rows.count()); row += 1) {
        await keys.press('Tab')
        await expect(rows.nth(row).getByRole('radio', { name: 'Not tested' })).toBeFocused()
      }
      if (n > 1) {
        await keys.press('Tab')
        await expect(entry.getByRole('button', { name: `Remove isolate ${n}` })).toBeFocused()
      }
    }
    await expect(isolates(page)).toContainText('3 isolates entered. A result can have up to 3.')
    await shoot(page, 'culture-three-isolates')
    await keys.press('Tab')
    await expect(page.getByRole('button', { name: 'Save result' })).toBeFocused()
    const response = page.waitForResponse((r) => isResultCreate(r.request()))
    await keys.press('Enter')
    const saved = await response
    expect(saved.status()).toBe(201)
    expect(saved.request().postDataJSON()).toMatchObject({
      attributes: {
        specimen: 'URINE',
        category: 'ORGANISM_ISOLATED',
        isolates: [
          { organism: 'ESCHERICHIA_COLI', screen_complete: true, phenotypes: ['ESBL'] },
          { organism: 'STAPHYLOCOCCUS_AUREUS', screen_complete: true, phenotypes: ['MRSA', 'ICR'] },
          { organism: 'ENTEROCOCCUS_FAECIUM', screen_complete: true, phenotypes: ['VRE'] },
        ],
      },
    })
    await expect(page.getByText(`Result saved: Culture for ${accessionNo}`)).toBeVisible()
    expect(letterGuard).toEqual({ checked: [], refused: [] })
    expect(consoleProblems).toEqual([])
  })

  /*
   * Plan S3b.13 (rows 7 and 38, D88): susceptibility results are recorded only on a sample from
   * a made-up facility, asserted before saving (support/d88.ts), and sent only for a DEMO- sample
   * by the shared test's guard (support/test.ts). Letters only, no phenotype, so none of the
   * seed's stories at that facility changes (CRE at DEMO-B, D66).
   */
  test('micro.entry records susceptibility results on three isolates at a made-up facility (D88)', async ({
    page,
    letterGuard,
  }) => {
    await signIn(page, 'micro.entry')
    const consoleProblems = watchConsole(page)
    const accessionNo = await registerSample(page, 'DEMO-B')
    await openCulture(page, accessionNo)
    await page.getByRole('radio', { name: 'Urine' }).check()
    await page.getByRole('radio', { name: 'Organism isolated' }).check()

    // Isolate 1, Escherichia coli: the Enterobacterales panel in its fixed order.
    const first = isolate(page, 1)
    await expect(susceptibility(page, 1)).toContainText('Choose the organism first.')
    await first.getByRole('combobox', { name: 'Organism' }).selectOption('ESCHERICHIA_COLI')
    await expect(susceptibility(page, 1).locator('[data-slot="illustrative-panel"]')).toHaveText(
      'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.',
    )
    await expect(rowCodes(page, 1)).toHaveText([
      'AMP',
      'CXM',
      'CAZ',
      'IPM',
      'GEN',
      'AMK',
      'CIP',
      'NOR',
      'SXT',
      'NIT',
      'FOS',
    ])
    // The row label: the name alone in its slot, then the code, then "(urine isolates)".
    const fos = susceptibility(page, 1).getByRole('radiogroup', {
      name: 'Fosfomycin (oral), FOS (urine isolates)',
      exact: true,
    })
    await expect(fos.locator('[data-slot="susceptibility-label"] > span')).toHaveText([
      'Fosfomycin (oral)',
      'FOS',
      '(urine isolates)',
    ])
    await expect(fos.locator('[data-slot="antibiogram-agent-name"]')).toHaveText([
      'Fosfomycin (oral)',
    ])
    await expect(fos.getByRole('radio', { name: 'Not tested' })).toBeChecked()
    for (const [code, letter] of [
      ['AMP', 'R'],
      ['CIP', 'S'],
      ['NIT', 'S'],
    ] as const) {
      await letterRow(page, 1, code).getByRole('radio', { name: letter, exact: true }).check()
    }

    // Klebsiella pneumoniae leaves out AMP and FOS: AMP's letter is cleared, with a note.
    await first.getByRole('combobox', { name: 'Organism' }).selectOption('KLEBSIELLA_PNEUMONIAE')
    const cleared = susceptibility(page, 1).locator('[data-slot="cleared-note"]')
    await expect(cleared).toHaveAttribute('role', 'status')
    await expect(cleared).toHaveText(
      "Susceptibility results for antibiotics not on this organism's panel were cleared.",
    )
    await expect(rowCodes(page, 1)).toHaveText([
      'CXM',
      'CAZ',
      'IPM',
      'GEN',
      'AMK',
      'CIP',
      'NOR',
      'SXT',
      'NIT',
    ])
    await expect(
      letterRow(page, 1, 'CIP').getByRole('radio', { name: 'S', exact: true }),
    ).toBeChecked()

    // By keyboard: on GEN's "Not tested", ArrowUp twice reaches I; Tab goes on to the next row.
    const gen = letterRow(page, 1, 'GEN')
    await gen.getByRole('radio', { name: 'Not tested' }).focus()
    await page.keyboard.press('ArrowUp')
    await page.keyboard.press('ArrowUp')
    await expect(gen.getByRole('radio', { name: 'I', exact: true })).toBeChecked()
    await expect(gen.getByRole('radio', { name: 'I', exact: true })).toBeFocused()
    await page.keyboard.press('Tab')
    await expect(letterRow(page, 1, 'AMK').getByRole('radio', { name: 'Not tested' })).toBeFocused()
    // A letter set by hand ends the note.
    await expect(cleared).toHaveText('')

    // Isolate 2, Staphylococcus aureus; isolate 3, Candida albicans (no panel).
    await page.getByRole('button', { name: 'Add isolate' }).click()
    await isolate(page, 2)
      .getByRole('combobox', { name: 'Organism' })
      .selectOption('STAPHYLOCOCCUS_AUREUS')
    await expect(rowCodes(page, 2)).toHaveText(['OXA', 'CIP', 'SXT', 'ERY', 'CLI', 'VAN', 'LNZ'])
    await letterRow(page, 2, 'OXA').getByRole('radio', { name: 'R', exact: true }).check()
    await letterRow(page, 2, 'VAN').getByRole('radio', { name: 'S', exact: true }).check()
    await page.getByRole('button', { name: 'Add isolate' }).click()
    await isolate(page, 3)
      .getByRole('combobox', { name: 'Organism' })
      .selectOption('CANDIDA_ALBICANS')
    await expect(susceptibility(page, 3)).toContainText(
      'There is no antibiotic panel for this organism.',
    )
    await expect(letterRows(page, 3)).toHaveCount(0)
    await expectNoBannedStyles(page)
    await shoot(page, 'culture-susceptibility-three-isolates', SCREENSHOTS_S3B13)

    // D88: the sample these letters are saved on is from a made-up facility.
    await expectDemoFacility(page, accessionNo)

    const expected = {
      specimen: 'URINE',
      category: 'ORGANISM_ISOLATED',
      isolates: [
        {
          organism: 'KLEBSIELLA_PNEUMONIAE',
          screen_complete: false,
          susceptibility: { CIP: 'S', NIT: 'S', GEN: 'I' },
        },
        {
          organism: 'STAPHYLOCOCCUS_AUREUS',
          screen_complete: false,
          susceptibility: { OXA: 'R', VAN: 'S' },
        },
        // No panel: no susceptibility key, never {}.
        { organism: 'CANDIDA_ALBICANS', screen_complete: false },
      ],
    }
    const response = page.waitForResponse((r) => isResultCreate(r.request()))
    await page.getByRole('button', { name: 'Save result' }).click()
    const saved = await response
    expect(saved.status()).toBe(201)
    expect((saved.request().postDataJSON() as { attributes: unknown }).attributes).toEqual(expected)
    expect(((await saved.json()) as { attributes: unknown }).attributes).toEqual(expected)
    await expect(page.getByText(`Result saved: Culture for ${accessionNo}`)).toBeVisible()
    // Counted, never named: no antibiotic name outside its row label.
    await expect(page.locator('[data-slot="saved-entries"] li')).toHaveText([
      'Isolate 1: Klebsiella pneumoniae, resistance screen not complete; susceptibility results recorded: 3.',
      'Isolate 2: Staphylococcus aureus, resistance screen not complete; susceptibility results recorded: 2.',
      'Isolate 3: Candida albicans, resistance screen not complete.',
    ])
    await expectNoBannedStyles(page)
    // The guard saw this save and sent it, on the made-up facility's sample.
    expect(letterGuard).toEqual({ checked: [accessionNo], refused: [] })
    expect(consoleProblems).toEqual([])
  })
})
