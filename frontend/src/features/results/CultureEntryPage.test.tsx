import { readFileSync } from 'node:fs'
import { join } from 'node:path'

import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import {
  afterEach,
  beforeAll,
  beforeEach,
  describe,
  expect,
  it,
  vi,
  type MockInstance,
} from 'vitest'

import { clearEntryMemory } from '@/features/forms/entryMemory'
import type { FakeAnswer } from '@/test/fakeOperations'
import type { Me } from '@/api/auth'
import type { Sample } from '@/api/entry'
import { DIRECTOR_WITH_MICRO, MICRO_HEAD } from '@/test/amrBackend'
import {
  CULTURE_FORM_NAME_SLOTS,
  d51Hits,
  RESULT_PAGE_NAME_SLOTS,
  textOutsideAgentNames,
} from '@/test/d51'
import { jsonResponse, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import {
  configuredAntibiotics,
  configuredFacilities,
  resultFixture,
  sampleFixture,
  stubEntryBackend,
  type EntryBackendOptions,
} from '@/test/entryBackend'
import { MICRO_ENTRY } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

/*
 * The Microbiology culture form (plan S3b.5) on the real entry page, served
 * the real current `micro/culture` schema and layout (v3 since S3b.13 U1c:
 * v2's wording, the bench worksheets', plus each isolate's susceptibility
 * results; its other codes and rules are v1's), checked against the shared
 * backend/frontend fixtures (config-fixtures/micro/culture): the isolate group
 * (add, remove, up to three); phenotypes only for a complete screen and only
 * those that apply to the organism; nothing the user entered lost to a wrong
 * choice (kept, not sent, and back when it applies again); and the server's
 * nested errors on the right isolate, following it when isolates are added
 * or removed (review round 1). Synthetic only.
 */

const PAGE = '/d/micro/results/new?test=culture'
const SAMPLE = sampleFixture({
  accessionNo: 'NPHRL-261121-0007',
  department: 'micro',
  patientCode: 'P-4MQ8ZT',
  facility: { code: 'NARH', name: 'New Amsterdam Regional Hospital' },
})
const SUBJECT = `Culture for ${SAMPLE.accessionNo}`

const fixturesDir = join(
  process.cwd(),
  '..',
  'backend/src/test/resources/config-fixtures/micro/culture',
)
function fixture(file: string): Record<string, unknown> {
  return JSON.parse(readFileSync(join(fixturesDir, file), 'utf8')) as Record<string, unknown>
}

/** A culture v3 fixture (S3b.13: susceptibility results). */
const fixtureV3 = (file: string) => fixture(join('v3', file))

/**
 * The reference names by code, read from the repository's antibiotics.json
 * (plan S3b.13, "Reference names"), never from the page under test.
 */
const REFERENCE_NAMES: Readonly<Record<string, string>> = Object.fromEntries(
  (
    JSON.parse(
      readFileSync(
        join(process.cwd(), '..', 'backend/src/main/resources/config/antibiotics.json'),
        'utf8',
      ),
    ) as { antibiotics: { code: string; name: string }[] }
  ).antibiotics.map(({ code, name }) => [code, name]),
)

type User = ReturnType<typeof userEvent.setup>

function asMicroEntry(options: Partial<EntryBackendOptions> = {}) {
  const backend = stubEntryBackend({ me: MICRO_ENTRY, samples: [SAMPLE], ...options })
  signIn('test-token-micro.entry')
  return backend
}

/** A 400 with the given server field errors (ResultService's fixed messages). */
function refusedWith(errors: { field: string; message: string }[]): FakeAnswer {
  return { status: 400, body: { status: 400, title: 'Bad Request', errors } }
}

async function openCulture(): Promise<User> {
  const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime.bind(vi) })
  renderRoute(PAGE)
  await screen.findByRole('heading', { level: 1, name: 'Enter result' })
  await waitFor(() =>
    expect(screen.getByRole('textbox', { name: 'Accession number' })).toBeEnabled(),
  )
  const accession = screen.getByRole('textbox', { name: 'Accession number' })
  await user.type(accession, `${SAMPLE.accessionNo}{Enter}`)
  await screen.findByRole('group', { name: 'Sample found' })
  return user
}

/** The isolates section (named by its heading; the group inside has no second name). */
const isolates = () => screen.getByRole('region', { name: 'Isolates' })
const isolate = (n: number) => within(isolates()).getByRole('group', { name: `Isolate ${n}` })
const entryCount = () => within(isolates()).queryAllByRole('group', { name: /^Isolate \d$/ }).length
const organism = (n: number) => within(isolate(n)).getByRole('combobox', { name: 'Organism' })
const screenBox = (n: number) =>
  within(isolate(n)).getByRole('checkbox', { name: 'Resistance screen complete' })
const phenotypes = (n: number) =>
  within(isolate(n)).queryByRole('group', { name: 'Resistance phenotypes detected' })
const phenotype = (n: number, code: string) =>
  within(phenotypes(n)!)
    .getAllByRole('checkbox')
    .find((box) => box.getAttribute('value') === code)!
const offered = (n: number) =>
  within(phenotypes(n)!)
    .getAllByRole('checkbox')
    .map((box) => box.getAttribute('value'))
const keptNote = (n: number) => isolate(n).querySelector('[data-slot="kept-note"]')
/** An isolate's susceptibility results (S3b.13): the fieldset, its rows and their codes. */
const susceptibility = (n: number) =>
  within(isolate(n)).getByRole('group', { name: 'Susceptibility results' })
const letterRows = (n: number) => within(susceptibility(n)).queryAllByRole('radiogroup')
const rowLabel = (row: HTMLElement) => row.querySelector('[data-slot="susceptibility-label"]')!
const rowCodes = (n: number) => letterRows(n).map((row) => rowLabel(row).children[1]!.textContent)
const letterRow = (n: number, code: string) =>
  letterRows(n).find((row) => rowLabel(row).children[1]!.textContent === code)!
const clearedNote = (n: number) => susceptibility(n).querySelector('[data-slot="cleared-note"]')
const summary = () => screen.queryByRole('region', { name: 'There is a problem' })
const summaryLinks = () =>
  within(summary()!)
    .queryAllByRole('link')
    .map((link) => [link.textContent, link.getAttribute('href')])

async function organismIsolated(user: User, specimen = 'Blood') {
  await user.click(screen.getByRole('radio', { name: specimen }))
  await user.click(screen.getByRole('radio', { name: 'Organism isolated' }))
  await screen.findByRole('group', { name: 'Isolate 1' })
}

/** Isolates by organism and phenotypes (screen ticked when phenotypes are listed or `screened`). */
async function enterIsolates(
  user: User,
  entries: { organism: string; phenotypes?: string[]; screened?: boolean }[],
) {
  for (const [index, entry] of entries.entries()) {
    const n = index + 1
    if (n > entryCount()) await user.click(screen.getByRole('button', { name: 'Add isolate' }))
    await user.selectOptions(organism(n), entry.organism)
    if (entry.screened || entry.phenotypes) {
      await user.click(screenBox(n))
      for (const code of entry.phenotypes ?? []) await user.click(phenotype(n, code))
    }
  }
}

async function save(user: User) {
  await user.click(screen.getByRole('button', { name: 'Save result' }))
}

// Since S3b.13 each isolate carries up to 11 antibiotic rows of four radios, so the page's role
// queries take longer; most tests take 1 to 3.5 s alone and more under a full parallel run.
describe('/d/micro/results/new?test=culture (S3b.5)', { timeout: 15_000 }, () => {
  beforeAll(async () => {
    await import('./ResultEntryPage')
  })

  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('shows the isolates only for "Organism isolated", starting with one; up to three, each removable while more than one', async () => {
    asMicroEntry()
    const user = await openCulture()
    // Before a culture result is chosen the group says when it applies, with no entries.
    expect(isolates().querySelector('[data-slot="group-hint"]')).toHaveTextContent(
      'Only when the culture result is “Organism isolated”.',
    )
    expect(entryCount()).toBe(0)
    expect(within(isolates()).queryByRole('button')).toBeNull()
    // The section's heading names it; the group inside is not named "Isolates" a second time.
    expect(within(isolates()).queryByRole('group', { name: 'Isolates' })).toBeNull()

    await organismIsolated(user)
    expect(entryCount()).toBe(1)
    // The only isolate cannot be removed (at least one is required).
    expect(within(isolates()).queryByRole('button', { name: /^Remove/ })).toBeNull()

    await user.click(screen.getByRole('button', { name: 'Add isolate' }))
    expect(organism(2)).toHaveFocus()
    expect(screen.getByText('Isolate 2 added.')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Add isolate' }))
    expect(organism(3)).toHaveFocus()
    // Three is the most: no Add button, a line says so; the limit is not repeated in the help.
    expect(screen.queryByRole('button', { name: 'Add isolate' })).toBeNull()
    expect(isolates().querySelector('[data-slot="group-full"]')).toHaveTextContent(
      '3 isolates entered. A result can have up to 3.',
    )
    expect(isolates().querySelector('[data-slot="group-hint"]')).toHaveTextContent(
      /^One to three organisms, numbered in the order they are reported\.$/,
    )

    await user.selectOptions(organism(1), 'ESCHERICHIA_COLI')
    await user.selectOptions(organism(2), 'STAPHYLOCOCCUS_AUREUS')
    await user.selectOptions(organism(3), 'ENTEROCOCCUS_FAECIUM')
    await user.click(within(isolate(2)).getByRole('button', { name: 'Remove isolate 2' }))
    // The next isolate moves up and is numbered again; focus goes to it.
    expect(entryCount()).toBe(2)
    expect(organism(1)).toHaveValue('ESCHERICHIA_COLI')
    expect(organism(2)).toHaveValue('ENTEROCOCCUS_FAECIUM')
    expect(organism(2)).toHaveFocus()
    expect(
      screen.getByText('Isolate 2 removed. The isolates after it are numbered again.'),
    ).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Add isolate' })).toBeVisible()
  })

  it('keeps the isolates through a wrong culture result, sends none for it, and brings them back', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    await organismIsolated(user)
    await enterIsolates(user, [
      { organism: 'KLEBSIELLA_PNEUMONIAE', phenotypes: ['CRE'] },
      { organism: 'STAPHYLOCOCCUS_AUREUS' },
    ])
    expect(screen.getByText('Isolate 2 added.')).toBeInTheDocument()

    // ArrowDown on the culture result moves to "Rejected, not cultured": nothing is deleted.
    screen.getByRole('radio', { name: 'Organism isolated' }).focus()
    await user.keyboard('{ArrowDown}')
    expect(screen.getByRole('radio', { name: 'Rejected, not cultured' })).toBeChecked()
    expect(entryCount()).toBe(0)
    const status = isolates().querySelector('[data-slot="group-status"]')
    expect(status).toHaveAttribute('role', 'status')
    expect(isolates().querySelector('[data-slot="group-hint"]')).toBeNull()
    expect(status).toHaveTextContent(
      'These 2 isolates will not be saved with this culture result. Choose “Organism isolated” to use them.',
    )
    // The live region no longer holds "Isolate 2 added.".
    expect(screen.queryByText('Isolate 2 added.')).toBeNull()

    // Back: both isolates as they were.
    await user.keyboard('{ArrowUp}')
    expect(screen.getByRole('radio', { name: 'Organism isolated' })).toBeChecked()
    expect(entryCount()).toBe(2)
    expect(organism(1)).toHaveValue('KLEBSIELLA_PNEUMONIAE')
    expect(phenotype(1, 'CRE')).toBeChecked()
    expect(organism(2)).toHaveValue('STAPHYLOCOCCUS_AUREUS')

    // Saved as "Rejected": the kept isolates are not sent.
    await user.click(screen.getByRole('radio', { name: 'Rejected, not cultured' }))
    await save(user)
    expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
    expect(backend.creates[0]!.body.attributes).toEqual({ specimen: 'BLOOD', category: 'REJECTED' })
  })

  it('shows phenotypes only once the screen is ticked, and only those that apply to the organism', async () => {
    asMicroEntry()
    const user = await openCulture()
    await organismIsolated(user)
    expect(phenotypes(1)).toBeNull()
    await user.click(screenBox(1))
    // No organism yet: nothing to tick.
    expect(isolate(1)).toHaveTextContent('Choose the organism first.')

    for (const [code, expected] of [
      ['ESCHERICHIA_COLI', ['ESBL', 'CRE', 'MBL']],
      ['KLEBSIELLA_PNEUMONIAE', ['ESBL', 'CRE', 'MBL']],
      ['PSEUDOMONAS_AERUGINOSA', ['MBL']],
      ['ACINETOBACTER_BAUMANNII', ['MBL']],
      ['STAPHYLOCOCCUS_AUREUS', ['MRSA', 'ICR']],
      ['ENTEROCOCCUS_FAECALIS', ['VRE']],
      ['ENTEROCOCCUS_FAECIUM', ['VRE']],
    ] as const) {
      await user.selectOptions(organism(1), code)
      expect(offered(1), code).toEqual(expected)
    }
    await user.selectOptions(organism(1), 'STREPTOCOCCUS_PNEUMONIAE')
    expect(phenotypes(1)).toBeNull()
    expect(isolate(1)).toHaveTextContent('None of these apply to Streptococcus pneumoniae.')
  })

  it('unticking the screen keeps the phenotypes, not sent, and ticking it again brings them back', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    await organismIsolated(user)
    await enterIsolates(user, [{ organism: 'KLEBSIELLA_PNEUMONIAE', phenotypes: ['ESBL', 'CRE'] }])
    await user.click(screenBox(1))
    expect(phenotypes(1)).toBeNull()
    expect(keptNote(1)).toHaveTextContent(
      'ESBL and CRE will not be saved until “Resistance screen complete” is ticked.',
    )
    await user.click(screenBox(1))
    expect(phenotype(1, 'ESBL')).toBeChecked()
    expect(phenotype(1, 'CRE')).toBeChecked()
    expect(keptNote(1)).toHaveTextContent('')

    // Saved unticked: the partial screen of the shared fixture, no phenotypes sent.
    await user.click(screenBox(1))
    await save(user)
    expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
    expect(backend.creates[0]!.body.attributes).toEqual(fixture('valid-partial-screen.json'))
  })

  it('a complete screen of an organism with no phenotype sends an empty list (valid-screened-ineligible-organism)', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    await organismIsolated(user)
    await enterIsolates(user, [{ organism: 'STREPTOCOCCUS_PNEUMONIAE', screened: true }])
    await save(user)
    expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
    expect(backend.creates[0]!.body.attributes).toEqual(
      fixture('valid-screened-ineligible-organism.json'),
    )
  })

  it('an organism change keeps the phenotypes that stop applying, with a note, and arrowing back restores them (organism change)', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    // valid-cre-klebsiella: Klebsiella pneumoniae, screen complete, CRE and ESBL.
    await organismIsolated(user)
    await enterIsolates(user, [{ organism: 'KLEBSIELLA_PNEUMONIAE', phenotypes: ['CRE', 'ESBL'] }])

    // Another Enterobacterales organism: both still apply, nothing kept, no note.
    await user.selectOptions(organism(1), 'ESCHERICHIA_COLI')
    expect(phenotype(1, 'ESBL')).toBeChecked()
    expect(phenotype(1, 'CRE')).toBeChecked()
    expect(keptNote(1)).toHaveTextContent('')

    // Arrowing through the list: away to an organism they do not apply to, then on, then back.
    organism(1).focus()
    await user.selectOptions(organism(1), 'STAPHYLOCOCCUS_AUREUS')
    expect(keptNote(1)).toHaveTextContent(
      'ESBL and CRE do not apply to Staphylococcus aureus and will not be saved. Choose Escherichia coli again to keep them.',
    )
    expect(keptNote(1)).toHaveAttribute('role', 'status')
    expect(offered(1)).toEqual(['MRSA', 'ICR'])
    for (const box of within(phenotypes(1)!).getAllByRole('checkbox')) {
      expect(box).not.toBeChecked()
    }
    await user.selectOptions(organism(1), 'ENTEROCOCCUS_FAECALIS')
    // The note stays while they are kept.
    expect(keptNote(1)).toHaveTextContent(
      'ESBL and CRE do not apply to Enterococcus faecalis and will not be saved. Choose Escherichia coli again to keep them.',
    )
    await user.selectOptions(organism(1), 'KLEBSIELLA_PNEUMONIAE')
    expect(phenotype(1, 'ESBL')).toBeChecked()
    expect(phenotype(1, 'CRE')).toBeChecked()
    expect(keptNote(1)).toHaveTextContent('')

    // Ticking by hand ends what was kept: away again, tick MRSA, back: ESBL and CRE are gone.
    await user.selectOptions(organism(1), 'STAPHYLOCOCCUS_AUREUS')
    await user.click(phenotype(1, 'MRSA'))
    expect(keptNote(1)).toHaveTextContent('')
    await save(user)
    expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
    expect(backend.creates[0]!.body.attributes).toEqual({
      ...fixture('valid-cre-klebsiella.json'),
      isolates: [
        { organism: 'STAPHYLOCOCCUS_AUREUS', screen_complete: true, phenotypes: ['MRSA'] },
      ],
    })
  })

  it('records the CRE-positive Klebsiella pneumoniae of the demo exactly as the shared fixture, and lists it when saved', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    // S3.13 U2: the bench worksheets' wording, kept in v3 (S3b.13 U1c), the current form.
    expect(screen.getByRole('radio', { name: 'No significant growth after 48 hrs' })).toBeVisible()
    expect(screen.getByText(/the report asks for the sample to be collected again/)).toBeVisible()
    await organismIsolated(user)
    await enterIsolates(user, [{ organism: 'KLEBSIELLA_PNEUMONIAE', phenotypes: ['CRE', 'ESBL'] }])
    await save(user)
    const saved = await screen.findByText(`Result saved: ${SUBJECT}`)
    const sent = backend.creates[0]!.body
    expect(sent).toMatchObject({ department: 'micro', test: 'culture', formSchemaVersion: 3 })
    // Phenotypes in the form's option order, whatever order they were ticked in.
    expect(sent.attributes).toEqual({
      ...fixture('valid-cre-klebsiella.json'),
      isolates: [
        { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['ESBL', 'CRE'] },
      ],
    })
    // The saved notice lists each isolate.
    const notice = saved.closest('[data-slot="alert"]') ?? saved.parentElement!.parentElement!
    expect(
      within(notice as HTMLElement)
        .getAllByRole('listitem')
        .map((item) => item.textContent),
    ).toEqual([
      'Isolate 1: Klebsiella pneumoniae, resistance screen complete; detected: ESBL, CRE.',
    ])
  })

  it('enters a three-isolate culture by keyboard (valid-three-isolates)', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    // Focus is on the first field after the sample is found: the specimen.
    expect(screen.getByRole('radio', { name: 'Blood' })).toHaveFocus()
    await user.keyboard('{ArrowDown}')
    expect(screen.getByRole('radio', { name: 'Urine' })).toBeChecked()
    await user.tab() // the other specimen type, switched off for urine, is skipped
    expect(screen.getByRole('radio', { name: 'No growth' })).toHaveFocus()
    // Organism isolated is the fifth option.
    await user.keyboard('{ArrowDown}{ArrowDown}{ArrowDown}{ArrowDown}')
    expect(screen.getByRole('radio', { name: 'Organism isolated' })).toBeChecked()

    const entries: [string, string[]][] = [
      ['ESCHERICHIA_COLI', ['ESBL']],
      ['STAPHYLOCOCCUS_AUREUS', ['MRSA', 'ICR']],
      ['ENTEROCOCCUS_FAECIUM', ['VRE']],
    ]
    for (const [index, [code, ticked]] of entries.entries()) {
      const n = index + 1
      if (n === 1) {
        await user.tab()
      } else {
        // From the last field of the previous isolate to "Add isolate", Enter adds and focuses it.
        await user.tab()
        expect(screen.getByRole('button', { name: 'Add isolate' })).toHaveFocus()
        await user.keyboard('{Enter}')
      }
      expect(organism(n)).toHaveFocus()
      // A native select: the browser's own list (type-ahead in a real browser, Playwright E2E).
      await user.selectOptions(organism(n), code)
      await user.tab()
      expect(screenBox(n)).toHaveFocus()
      await user.keyboard(' ')
      expect(screenBox(n)).toBeChecked()
      for (const [position, value] of offered(n).entries()) {
        await user.tab()
        const box = within(phenotypes(n)!).getAllByRole('checkbox')[position]!
        expect(box).toHaveFocus()
        if (ticked.includes(value!)) await user.keyboard(' ')
      }
      // S3b.13: then one stop per antibiotic of the organism's panel, on "Not tested", left as it is.
      expect(letterRows(n).length).toBeGreaterThan(0)
      for (const row of letterRows(n)) {
        await user.tab()
        expect(within(row).getByRole('radio', { name: 'Not tested' })).toHaveFocus()
      }
      if (n > 1) {
        await user.tab()
        expect(
          within(isolate(n)).getByRole('button', { name: `Remove isolate ${n}` }),
        ).toHaveFocus()
      }
    }
    await user.tab()
    expect(screen.getByRole('button', { name: 'Save result' })).toHaveFocus()
    await user.keyboard('{Enter}')
    expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
    expect(backend.creates[0]!.body.attributes).toEqual(fixture('valid-three-isolates.json'))
  })

  it('removing an isolate sends the others in order (group removal)', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    await organismIsolated(user, 'Urine')
    const three = fixture('valid-three-isolates.json').isolates as {
      organism: string
      phenotypes: string[]
    }[]
    await enterIsolates(user, three)
    await user.click(screen.getByRole('button', { name: 'Remove isolate 2' }))
    await save(user)
    expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
    expect(backend.creates[0]!.body.attributes).toEqual({
      specimen: 'URINE',
      category: 'ORGANISM_ISOLATED',
      isolates: [three[0], three[2]],
    })
  })

  it('checks the form in the browser: an isolate without its organism is listed and linked, and keeps its number when another is removed', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    await organismIsolated(user)
    await enterIsolates(user, [{ organism: 'ESCHERICHIA_COLI' }, { organism: 'PROTEUS_MIRABILIS' }])
    await user.click(screen.getByRole('button', { name: 'Add isolate' }))
    await save(user)
    await waitFor(() => expect(summary()).toHaveFocus())
    expect(summaryLinks()).toEqual([
      ['Isolate 3: choose the organism.', '#field-attributes-isolates-2-organism'],
    ])
    expect(organism(3)).toHaveAccessibleDescription(
      expect.stringContaining('Error: Isolate 3: choose the organism.'),
    )
    expect(backend.creates).toHaveLength(0)
    // Isolate 1 removed: the error moves with its isolate, now number 2.
    await user.click(screen.getByRole('button', { name: 'Remove isolate 1' }))
    await waitFor(() =>
      expect(summaryLinks()).toEqual([
        ['Isolate 2: choose the organism.', '#field-attributes-isolates-1-organism'],
      ]),
    )
    expect(organism(2)).toHaveAccessibleDescription(
      expect.stringContaining('Error: Isolate 2: choose the organism.'),
    )
    await user.click(within(summary()!).getByRole('link'))
    expect(organism(2)).toHaveFocus()
    // Fixed in place: the summary empties as the field is corrected.
    await user.selectOptions(organism(2), 'PROTEUS_MIRABILIS')
    await waitFor(() => expect(summary()).toBeNull())
  })

  it('isolates switched off by the culture result lose the browser’s errors too', async () => {
    const backend = asMicroEntry()
    const user = await openCulture()
    await organismIsolated(user)
    await enterIsolates(user, [{ organism: 'ESCHERICHIA_COLI' }])
    await user.click(screen.getByRole('button', { name: 'Add isolate' }))
    await save(user)
    await waitFor(() =>
      expect(summaryLinks()).toEqual([
        ['Isolate 2: choose the organism.', '#field-attributes-isolates-1-organism'],
      ]),
    )
    await user.click(screen.getByRole('radio', { name: 'Mixed growth' }))
    await waitFor(() => expect(summary()).toBeNull())
    // Back on: the kept isolates return without the old error; it is checked again on save.
    await user.click(screen.getByRole('radio', { name: 'Organism isolated' }))
    expect(entryCount()).toBe(2)
    expect(summary()).toBeNull()
    expect(organism(2)).not.toHaveAccessibleDescription(expect.stringContaining('Error'))
    await save(user)
    await waitFor(() =>
      expect(summaryLinks()).toEqual([
        ['Isolate 2: choose the organism.', '#field-attributes-isolates-1-organism'],
      ]),
    )
    expect(backend.creates).toHaveLength(0)
  })

  it('a field the specimen switches off loses its error, from the browser or the server', async () => {
    asMicroEntry({
      resultWork: () =>
        refusedWith([{ field: 'attributes/specimen_other', message: 'is required' }]),
    })
    const user = await openCulture()
    await user.click(screen.getByRole('radio', { name: 'Other' }))
    await user.click(screen.getByRole('radio', { name: 'No growth' }))
    await save(user)
    await waitFor(() =>
      expect(summaryLinks()).toEqual([
        ['Choose the other specimen type.', '#field-attributes-specimen_other'],
      ]),
    )
    // Blood: the other specimen type is switched off, so its error goes.
    await user.click(screen.getByRole('radio', { name: 'Blood' }))
    await waitFor(() => expect(summary()).toBeNull())
    // The server's own error on it goes the same way.
    await user.click(screen.getByRole('radio', { name: 'Other' }))
    await user.selectOptions(screen.getByRole('combobox', { name: 'Other specimen type' }), 'WOUND')
    await save(user)
    await waitFor(() =>
      expect(summaryLinks()).toEqual([
        ['Choose the other specimen type.', '#field-attributes-specimen_other'],
      ]),
    )
    await waitFor(() => expect(screen.getByRole('radio', { name: 'Blood' })).toBeEnabled())
    await user.click(screen.getByRole('radio', { name: 'Blood' }))
    expect(summary()).toBeNull()
  })

  describe('save, then press again (S3.6, the S2.9b approach on the shared result entry)', () => {
    const SECOND = sampleFixture({
      id: '0193a1b2-0000-7000-8000-000000000002',
      accessionNo: 'NPHRL-261121-0008',
      department: 'micro',
      patientCode: 'P-9WD2HL',
      facility: { code: 'NARH', name: 'New Amsterdam Regional Hospital' },
    })
    const SECOND_SUBJECT = `Culture for ${SECOND.accessionNo}`
    const alreadyLine = () => document.querySelector('[data-slot="already-saved"]')!
    const savedResult = () => screen.getByRole('group', { name: 'Saved result' })
    const saveStatus = () =>
      screen.getAllByRole('status').find((element) => element.closest('[data-slot="save-status"]'))!
    /** The form is unlocked again once the acknowledgement has returned. */
    const unlockedAfterSave = () =>
      waitFor(() => expect(screen.getByRole('combobox', { name: 'Test' })).toBeEnabled())

    it('nothing is sent, the saved culture takes focus and a line says so; no "Not saved"', async () => {
      const backend = asMicroEntry()
      const user = await openCulture()
      await organismIsolated(user)
      await enterIsolates(user, [{ organism: 'KLEBSIELLA_PNEUMONIAE', phenotypes: ['CRE'] }])
      await save(user)
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      await unlockedAfterSave()
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
      )
      expect(alreadyLine()).toBeEmptyDOMElement()

      await save(user)
      await waitFor(() => expect(savedResult()).toHaveFocus())
      expect(savedResult()).toHaveTextContent(`Result saved: ${SUBJECT}`)
      expect(alreadyLine()).toHaveAttribute('role', 'status')
      expect(alreadyLine()).toHaveTextContent(
        /^Culture for NPHRL-261121-0007 is saved\. Fill in the form to enter another result\.$/,
      )
      expect(alreadyLine()).toBeVisible()
      expect(summary()).toBeNull()
      expect(saveStatus()).not.toHaveTextContent('Not saved')
      expect(saveStatus()).toHaveTextContent(new RegExp(`^Saved at \\d{2}:\\d{2}: ${SUBJECT}\\.$`))
      expect(backend.creates).toHaveLength(1)

      // A change starts the next result: the line goes, and a problem found in the browser
      // names no record (never the culture just saved).
      await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'N')
      expect(alreadyLine()).toBeEmptyDOMElement()
      await save(user)
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(saveStatus()).toHaveTextContent(
        /^Not saved: fix the problems listed at the top of the form\.$/,
      )
      expect(saveStatus()).not.toHaveTextContent('NPHRL-')
      expect(backend.creates).toHaveLength(1)
    })

    it('a refusal by the server names the culture it refused, not the one saved before', async () => {
      let attempts = 0
      const backend = asMicroEntry({
        samples: [SAMPLE, SECOND],
        resultWork: (body) => {
          attempts += 1
          return attempts === 1
            ? {
                status: 201,
                body: resultFixture({
                  accessionNo: String(body.accessionNo),
                  department: 'micro',
                  test: 'culture',
                  testName: 'Culture',
                  resultType: 'qualitative',
                  unit: null,
                  valueNumeric: null,
                  flags: [],
                  attributes: body.attributes as Record<string, unknown>,
                }),
              }
            : refusedWith([{ field: 'attributes/specimen', message: 'is required' }])
        },
      })
      const user = await openCulture()
      await user.click(screen.getByRole('radio', { name: 'Blood' }))
      await user.click(screen.getByRole('radio', { name: 'No growth' }))
      await save(user)
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      await unlockedAfterSave()

      await user.type(
        screen.getByRole('textbox', { name: 'Accession number' }),
        `${SECOND.accessionNo}{Enter}`,
      )
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Blood' }))
      await user.click(screen.getByRole('radio', { name: 'No growth' }))
      await save(user)
      await waitFor(() =>
        expect(saveStatus()).toHaveTextContent(
          `Not saved (${SECOND_SUBJECT}): fix the problems listed at the top of the form.`,
        ),
      )
      expect(saveStatus()).not.toHaveTextContent(SAMPLE.accessionNo)
      // The notice of the culture saved before has gone: this press was about another sample.
      expect(screen.queryByRole('group', { name: 'Saved result' })).toBeNull()
      expect(backend.creates).toHaveLength(2)
    })
  })

  describe('the server’s errors on isolates follow their isolate', () => {
    const THREE = [
      { organism: 'ESCHERICHIA_COLI', phenotypes: ['ESBL'] },
      { organism: 'KLEBSIELLA_PNEUMONIAE', phenotypes: ['CRE'] },
      { organism: 'STAPHYLOCOCCUS_AUREUS', phenotypes: ['MRSA'] },
    ]
    // The server refuses isolate 2's organism and isolate 3's phenotypes (synthetic answers; MRSA
    // applies to Staphylococcus aureus, so the form cannot name it and says what to do instead).
    const REFUSAL = refusedWith([
      { field: 'attributes/isolates/1/organism', message: 'is not one of the allowed values' },
      { field: 'attributes/isolates/2/phenotypes/0', message: 'is not one of the allowed values' },
    ])

    async function refusedThree() {
      asMicroEntry({ resultWork: () => REFUSAL })
      const user = await openCulture()
      await organismIsolated(user)
      await enterIsolates(user, THREE)
      await save(user)
      await screen.findByRole('region', { name: 'There is a problem' })
      await waitFor(() => expect(organism(1)).toBeEnabled())
      expect(summaryLinks()).toEqual([
        ['Isolate 2: choose the organism from the list.', '#field-attributes-isolates-1-organism'],
        [
          'Isolate 3: tick only the options that apply to the organism.',
          '#field-attributes-isolates-2-phenotypes',
        ],
      ])
      return user
    }

    it('removing an earlier isolate moves its errors and their numbers with them', async () => {
      const user = await refusedThree()
      await user.click(screen.getByRole('button', { name: 'Remove isolate 1' }))
      expect(summaryLinks()).toEqual([
        ['Isolate 1: choose the organism from the list.', '#field-attributes-isolates-0-organism'],
        [
          'Isolate 2: tick only the options that apply to the organism.',
          '#field-attributes-isolates-1-phenotypes',
        ],
      ])
      expect(organism(1)).toHaveAccessibleDescription(
        expect.stringContaining('Isolate 1: choose the organism from the list.'),
      )
      expect(phenotypes(2)).toHaveAccessibleDescription(
        expect.stringContaining('Isolate 2: tick only the options that apply to the organism.'),
      )
      // Every link leads to a control that is on the page.
      for (const [, href] of summaryLinks()) {
        expect(document.getElementById(href!.slice(1))).not.toBeNull()
      }
    })

    it('removing the isolate with an error removes its error; the others stay with theirs', async () => {
      const user = await refusedThree()
      await user.click(screen.getByRole('button', { name: 'Remove isolate 2' }))
      expect(summaryLinks()).toEqual([
        [
          'Isolate 2: tick only the options that apply to the organism.',
          '#field-attributes-isolates-1-phenotypes',
        ],
      ])
      expect(organism(1)).not.toHaveAccessibleDescription(expect.stringContaining('Error'))
      expect(organism(2)).toHaveValue('STAPHYLOCOCCUS_AUREUS')
    })

    it('changing a field clears its error; adding an isolate moves nothing', async () => {
      const user = await refusedThree()
      await user.click(within(isolate(3)).getByRole('button', { name: 'Remove isolate 3' }))
      expect(summaryLinks()).toEqual([
        ['Isolate 2: choose the organism from the list.', '#field-attributes-isolates-1-organism'],
      ])
      // Adding one leaves isolate 2's error where it is. After a refused save the form checks
      // itself as it changes, so the new, empty isolate 3 is listed too.
      await user.click(screen.getByRole('button', { name: 'Add isolate' }))
      await waitFor(() =>
        expect(summaryLinks()).toEqual([
          [
            'Isolate 2: choose the organism from the list.',
            '#field-attributes-isolates-1-organism',
          ],
          ['Isolate 3: choose the organism.', '#field-attributes-isolates-2-organism'],
        ]),
      )
      await user.selectOptions(organism(2), 'KLEBSIELLA_OXYTOCA')
      expect(summaryLinks()).toEqual([
        ['Isolate 3: choose the organism.', '#field-attributes-isolates-2-organism'],
      ])
      expect(organism(2)).not.toHaveAccessibleDescription(expect.stringContaining('Error'))
      await user.selectOptions(organism(3), 'PROTEUS_MIRABILIS')
      await waitFor(() => expect(summary()).toBeNull())
    })

    // Codex round 2: an error on a list that keeps its (empty) value must still go when the
    // change switches the list off or changes what applies.
    async function refusedEmptyPhenotypes(organismCode: string) {
      asMicroEntry({
        resultWork: () =>
          refusedWith([
            { field: 'attributes/isolates/0/phenotypes', message: 'has too many entries' },
          ]),
      })
      const user = await openCulture()
      await organismIsolated(user)
      await enterIsolates(user, [{ organism: organismCode, screened: true }])
      await save(user)
      await screen.findByRole('region', { name: 'There is a problem' })
      await waitFor(() => expect(organism(1)).toBeEnabled())
      expect(summaryLinks()).toEqual([
        [
          'Isolate 1: tick only the options that apply to the organism.',
          '#field-attributes-isolates-0-phenotypes',
        ],
      ])
      return user
    }

    it('unticking the screen clears an error on an empty phenotype list, and hides the list', async () => {
      const user = await refusedEmptyPhenotypes('STAPHYLOCOCCUS_AUREUS')
      expect(phenotypes(1)).not.toBeNull()
      await user.click(screenBox(1))
      expect(summary()).toBeNull()
      expect(phenotypes(1)).toBeNull()
      expect(isolate(1)).not.toHaveTextContent('Error')
    })

    it('an organism change clears an error on an empty phenotype list', async () => {
      const user = await refusedEmptyPhenotypes('STAPHYLOCOCCUS_AUREUS')
      // To an organism with no phenotype that applies: the list's error is out of date.
      await user.selectOptions(organism(1), 'STREPTOCOCCUS_PNEUMONIAE')
      expect(summary()).toBeNull()
      expect(isolate(1)).toHaveTextContent('None of these apply to Streptococcus pneumoniae.')
      expect(isolate(1)).not.toHaveTextContent('Error')
    })

    it('an organism change from one with no phenotype clears the list’s error too', async () => {
      const user = await refusedEmptyPhenotypes('CANDIDA_ALBICANS')
      await user.selectOptions(organism(1), 'ESCHERICHIA_COLI')
      expect(summary()).toBeNull()
      expect(offered(1)).toEqual(['ESBL', 'CRE', 'MBL'])
      expect(phenotypes(1)).not.toHaveAccessibleDescription(expect.stringContaining('Error'))
    })

    it('another culture result clears them for good', async () => {
      const user = await refusedThree()
      await user.click(screen.getByRole('radio', { name: 'No growth' }))
      expect(summary()).toBeNull()
      await user.click(screen.getByRole('radio', { name: 'Organism isolated' }))
      expect(entryCount()).toBe(3)
      expect(summary()).toBeNull()
      expect(organism(2)).not.toHaveAccessibleDescription(expect.stringContaining('Error'))
    })

    it('a duplicate phenotype and an unknown member are worded for the form, never echoed', async () => {
      asMicroEntry({
        resultWork: () =>
          refusedWith([
            {
              field: 'attributes/isolates/0/phenotypes',
              message: 'lists the same value more than once',
            },
            {
              field: 'attributes/isolates/1',
              message: 'contains a field that is not part of this form',
            },
          ]),
      })
      const user = await openCulture()
      await organismIsolated(user)
      await enterIsolates(user, [
        { organism: 'ESCHERICHIA_COLI', phenotypes: ['ESBL'] },
        { organism: 'STAPHYLOCOCCUS_AUREUS' },
      ])
      await save(user)
      const found = await screen.findByRole('region', { name: 'There is a problem' })
      expect(
        within(found)
          .getAllByRole('listitem')
          .map((item) => item.textContent),
      ).toEqual([
        'Isolate 1: tick each of the resistance phenotypes detected only once.',
        'The form sent a field that is not part of it. Reload the page and enter the result again.',
      ])
      await waitFor(() => expect(organism(1)).toBeEnabled())
      expect(phenotypes(1)).toHaveAccessibleDescription(
        expect.stringContaining(
          'Isolate 1: tick each of the resistance phenotypes detected only once.',
        ),
      )
      expect(
        screen.getByText(`Not saved (${SUBJECT}): fix the problems listed at the top of the form.`),
      ).toBeVisible()
    })
  })

  /*
   * Plan S3b.13, "Renderer" and acceptance row 7 (unit half): each isolate's
   * "Susceptibility results" under its phenotypes. Results as recorded only:
   * rows in the panel's fixed order, never sorted; no text advises.
   */
  describe('susceptibility results (S3b.13)', () => {
    const ILLUSTRATIVE =
      'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.'
    const CLEARED =
      "Susceptibility results for antibiotics not on this organism's panel were cleared."

    /** Choose a letter in a row by clicking ("" for Not tested). */
    async function letter(user: User, n: number, code: string, value: string) {
      const name = value === '' ? 'Not tested' : value
      await user.click(within(letterRow(n, code)).getByRole('radio', { name }))
    }

    it('shows the rows of the organism’s panel in panel order, without its exclusions, under the phenotypes', async () => {
      asMicroEntry()
      const user = await openCulture()
      await organismIsolated(user, 'Urine')
      const fieldset = susceptibility(1)
      // No organism yet: no rows, and the line that says why.
      expect(fieldset).toHaveTextContent('Choose the organism first.')
      expect(letterRows(1)).toEqual([])
      expect(fieldset.querySelector('[data-slot="illustrative-panel"]')).toHaveTextContent(
        new RegExp(`^${ILLUSTRATIVE.replace(/[.()]/g, '\\$&')}$`),
      )
      expect(fieldset).toHaveAccessibleDescription(expect.stringContaining(ILLUSTRATIVE))
      // After the resistance screen in page order (and after the phenotypes once they show).
      expect(screenBox(1).compareDocumentPosition(fieldset)).toBe(Node.DOCUMENT_POSITION_FOLLOWING)
      await user.click(screenBox(1))
      await user.selectOptions(organism(1), 'ESCHERICHIA_COLI')
      expect(phenotypes(1)!.compareDocumentPosition(susceptibility(1))).toBe(
        Node.DOCUMENT_POSITION_FOLLOWING,
      )

      for (const [code, expected] of [
        [
          'ESCHERICHIA_COLI',
          ['AMP', 'CXM', 'CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT', 'NIT', 'FOS'],
        ],
        // Exclusions are left out; the rest keep the panel's order.
        ['KLEBSIELLA_PNEUMONIAE', ['CXM', 'CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT', 'NIT']],
        ['SERRATIA_MARCESCENS', ['CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT']],
        ['SALMONELLA_SPP', ['AMP', 'CAZ', 'CIP', 'SXT']],
        ['PSEUDOMONAS_AERUGINOSA', ['TZP', 'CAZ', 'IPM', 'CIP']],
        ['ACINETOBACTER_BAUMANNII', ['CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'SXT']],
        ['STAPHYLOCOCCUS_AUREUS', ['OXA', 'CIP', 'SXT', 'ERY', 'CLI', 'VAN', 'LNZ']],
        ['ENTEROCOCCUS_FAECIUM', ['AMP', 'NIT', 'VAN', 'LNZ']],
      ] as const) {
        await user.selectOptions(organism(1), code)
        expect(rowCodes(1), code).toEqual(expected)
        for (const row of letterRows(1)) {
          // S, I, R and Not tested, in that order; Not tested chosen until a letter is.
          expect(
            within(row)
              .getAllByRole('radio')
              .map((radio) => radio.getAttribute('value')),
          ).toEqual(['S', 'I', 'R', ''])
          expect(within(row).getByRole('radio', { name: 'Not tested' })).toBeChecked()
        }
      }
      // An organism without a panel: no rows, and a line that says so.
      await user.selectOptions(organism(1), 'CANDIDA_ALBICANS')
      expect(letterRows(1)).toEqual([])
      expect(susceptibility(1)).toHaveTextContent('There is no antibiotic panel for this organism.')
      expect(susceptibility(1)).not.toHaveTextContent('Choose the organism first.')
    })

    it('labels a row by name, then code, then “(urine isolates)” for urine-only agents; the name alone in its slot', async () => {
      asMicroEntry()
      const user = await openCulture()
      await organismIsolated(user, 'Urine')
      await user.selectOptions(organism(1), 'ESCHERICHIA_COLI')
      const fos = letterRow(1, 'FOS')
      expect(fos).toHaveAccessibleName('Fosfomycin (oral), FOS (urine isolates)')
      const parts = [...rowLabel(fos).children]
      expect(parts.map((part) => part.textContent)).toEqual([
        'Fosfomycin (oral)',
        'FOS',
        '(urine isolates)',
      ])
      expect(parts.map((part) => part.getAttribute('data-slot'))).toEqual([
        'antibiogram-agent-name',
        null,
        null,
      ])
      expect(parts[0]).not.toHaveClass('text-muted')
      expect(parts[1]).toHaveClass('text-muted')
      expect(parts[2]).toHaveClass('text-muted')
      // The antibiotic reads at body size, as the S, I, R and Not tested labels do (U2 browser
      // review); the code and the note stay muted at the help-text size.
      expect(rowLabel(fos)).toHaveClass('text-base')
      expect(parts[1]).toHaveClass('text-sm')
      expect(parts[2]).toHaveClass('text-sm')
      expect(fos.querySelectorAll('[data-slot="antibiogram-agent-name"]')).toHaveLength(1)
      // D51 (U5 review): every slot of the form is a row label's, holding exactly a reference name;
      // outside the slots nothing on either list (the helper throws otherwise). No search for every
      // reference name here: the phenotype label "Inducible clindamycin resistance" names a class,
      // which the D51 list leaves out on purpose (banned-words.txt).
      const formText = textOutsideAgentNames(screen.getByRole('main'), {
        names: Object.values(REFERENCE_NAMES),
        permitted: CULTURE_FORM_NAME_SLOTS,
      })
      expect(d51Hits(formText)).toEqual([])
      // Only NIT, NOR and FOS say "(urine isolates)"; the others have two parts.
      expect(
        letterRows(1)
          .filter((row) => rowLabel(row).textContent!.endsWith('(urine isolates)'))
          .map((row) => rowLabel(row).children[1]!.textContent),
      ).toEqual(['NOR', 'NIT', 'FOS'])
      expect(letterRow(1, 'CIP')).toHaveAccessibleName(`${REFERENCE_NAMES.CIP}, CIP`)
      expect(rowLabel(letterRow(1, 'CIP')).children).toHaveLength(2)
      // Each name slot holds exactly its code's reference name, and nothing else on the row names it.
      for (const row of letterRows(1)) {
        const code = rowLabel(row).children[1]!.textContent!
        const slots = row.querySelectorAll('[data-slot="antibiogram-agent-name"]')
        expect(slots).toHaveLength(1)
        expect(slots[0]!.textContent).toBe(REFERENCE_NAMES[code])
        expect(row.textContent!.split(REFERENCE_NAMES[code]!)).toHaveLength(2)
      }
    })

    it('records letters by keyboard on three isolates, Tab between rows and arrows within one (valid-susceptibility-three-isolates)', async () => {
      const backend = asMicroEntry()
      const user = await openCulture()
      await organismIsolated(user, 'Urine')
      const expected = fixtureV3('valid-susceptibility-three-isolates.json')
      const isolatesSent = expected.isolates as {
        organism: string
        phenotypes: string[]
        susceptibility: Record<string, string>
      }[]
      await enterIsolates(user, isolatesSent)
      // From "Not tested", the last choice, ArrowUp reaches R, then I, then S.
      const steps: Readonly<Record<string, number>> = { R: 1, I: 2, S: 3 }
      for (const [index, entry] of isolatesSent.entries()) {
        const n = index + 1
        const rows = letterRows(n)
        within(rows[0]!).getByRole('radio', { name: 'Not tested' }).focus()
        for (const [position, row] of rows.entries()) {
          if (position > 0) await user.tab()
          expect(within(row).getByRole('radio', { checked: true })).toHaveFocus()
          const code = rowLabel(row).children[1]!.textContent!
          const wanted = entry.susceptibility[code]
          if (wanted) await user.keyboard('{ArrowUp}'.repeat(steps[wanted]!))
          expect(within(row).getByRole('radio', { checked: true })).toHaveAccessibleName(
            wanted ?? 'Not tested',
          )
          expect(within(row).getByRole('radio', { checked: true })).toHaveFocus()
        }
      }
      await save(user)
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.creates[0]!.body.attributes).toEqual(expected)
      // The saved notice counts each isolate's results and names no antibiotic.
      expect(
        [...document.querySelectorAll('[data-slot="saved-entries"] li')].map(
          (item) => item.textContent,
        ),
      ).toEqual([
        'Isolate 1: Escherichia coli, resistance screen complete; detected: ESBL; susceptibility results recorded: 10.',
        'Isolate 2: Staphylococcus aureus, resistance screen complete; detected: MRSA, inducible clindamycin resistance; susceptibility results recorded: 6.',
        'Isolate 3: Enterococcus faecium, resistance screen complete; detected: VRE; susceptibility results recorded: 3.',
      ])
    })

    it('“Not tested” sends nothing: with no letter set the isolate has no susceptibility key, never {}', async () => {
      const backend = asMicroEntry()
      const user = await openCulture()
      await organismIsolated(user)
      await enterIsolates(user, [
        { organism: 'ESCHERICHIA_COLI' },
        { organism: 'PROTEUS_MIRABILIS' },
      ])
      // A letter set and then put back to Not tested.
      await letter(user, 1, 'CIP', 'S')
      await letter(user, 1, 'CIP', '')
      expect(within(letterRow(1, 'CIP')).getByRole('radio', { name: 'Not tested' })).toBeChecked()
      // One letter on the second isolate only.
      await letter(user, 2, 'GEN', 'R')
      await save(user)
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.creates[0]!.body.attributes).toEqual({
        specimen: 'BLOOD',
        category: 'ORGANISM_ISOLATED',
        isolates: [
          { organism: 'ESCHERICHIA_COLI', screen_complete: false },
          { organism: 'PROTEUS_MIRABILIS', screen_complete: false, susceptibility: { GEN: 'R' } },
        ],
      })
    })

    it('an organism change clears the letters not on the new panel, with a note; to Candida albicans saves with no key and no error', async () => {
      const backend = asMicroEntry()
      const user = await openCulture()
      await organismIsolated(user, 'Urine')
      await enterIsolates(user, [{ organism: 'ESCHERICHIA_COLI' }])
      await letter(user, 1, 'AMP', 'R')
      await letter(user, 1, 'CIP', 'S')
      await letter(user, 1, 'NIT', 'S')
      expect(clearedNote(1)).toHaveTextContent('')

      // Klebsiella pneumoniae leaves out AMP and FOS: AMP's letter is cleared, the others stay.
      await user.selectOptions(organism(1), 'KLEBSIELLA_PNEUMONIAE')
      expect(rowCodes(1)).not.toContain('AMP')
      expect(within(letterRow(1, 'CIP')).getByRole('radio', { name: 'S' })).toBeChecked()
      expect(within(letterRow(1, 'NIT')).getByRole('radio', { name: 'S' })).toBeChecked()
      expect(clearedNote(1)).toHaveAttribute('role', 'status')
      expect(clearedNote(1)).toHaveTextContent(new RegExp(`^${CLEARED}$`))
      // A letter set by hand ends the note.
      await letter(user, 1, 'GEN', 'I')
      expect(clearedNote(1)).toHaveTextContent('')

      // Back to Escherichia coli: AMP is a row again, Not tested (a cleared letter does not come back).
      await user.selectOptions(organism(1), 'ESCHERICHIA_COLI')
      expect(within(letterRow(1, 'AMP')).getByRole('radio', { name: 'Not tested' })).toBeChecked()
      expect(clearedNote(1)).toHaveTextContent('')

      // To an organism with no panel: every letter is cleared, the note says so.
      await user.selectOptions(organism(1), 'CANDIDA_ALBICANS')
      expect(letterRows(1)).toEqual([])
      expect(clearedNote(1)).toHaveTextContent(new RegExp(`^${CLEARED}$`))
      await save(user)
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(summary()).toBeNull()
      expect(backend.creates[0]!.body.attributes).toEqual({
        specimen: 'URINE',
        category: 'ORGANISM_ISOLATED',
        isolates: [{ organism: 'CANDIDA_ALBICANS', screen_complete: false }],
      })
    })

    it('the server’s error on one antibiotic stands at its row, by code; one with no row stands under the rows', async () => {
      asMicroEntry({
        resultWork: () =>
          refusedWith([
            {
              field: 'attributes/isolates/0/susceptibility/CIP',
              message: 'is not one of the allowed values',
            },
            {
              field: 'attributes/isolates/1/susceptibility/OXA',
              message: 'must be left empty for this result',
            },
          ]),
      })
      const user = await openCulture()
      await organismIsolated(user)
      await enterIsolates(user, [
        { organism: 'ESCHERICHIA_COLI' },
        { organism: 'ESCHERICHIA_COLI' },
      ])
      await letter(user, 1, 'CIP', 'S')
      await save(user)
      await screen.findByRole('region', { name: 'There is a problem' })
      await waitFor(() => expect(organism(1)).toBeEnabled())
      expect(summaryLinks()).toEqual([
        [
          'Isolate 1: choose S, I, R or Not tested for CIP.',
          '#field-attributes-isolates-0-susceptibility-CIP',
        ],
        [
          'Isolate 2: OXA is not on the antibiotic panel for this organism. Reload the page and enter the result again.',
          '#field-attributes-isolates-1-susceptibility-OXA',
        ],
      ])
      // Every link leads to something on the page.
      for (const [, href] of summaryLinks()) {
        expect(document.getElementById(href!.slice(1))).not.toBeNull()
      }
      expect(letterRow(1, 'CIP')).toHaveAccessibleDescription(
        expect.stringContaining('Error: Isolate 1: choose S, I, R or Not tested for CIP.'),
      )
      expect(within(letterRow(1, 'CIP')).getByRole('radio', { name: 'S' })).toHaveAttribute(
        'aria-invalid',
        'true',
      )
      // Changing that row's letter clears its error; the other isolate keeps its own.
      await letter(user, 1, 'CIP', 'R')
      await waitFor(() =>
        expect(summaryLinks()).toEqual([
          [
            'Isolate 2: OXA is not on the antibiotic panel for this organism. Reload the page and enter the result again.',
            '#field-attributes-isolates-1-susceptibility-OXA',
          ],
        ]),
      )
      // A change of organism clears the errors on that isolate's results.
      await user.selectOptions(organism(2), 'KLEBSIELLA_PNEUMONIAE')
      await waitFor(() => expect(summary()).toBeNull())
    })
  })
})

describe('a saved culture on the result page (S3b.5)', () => {
  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('shows the isolates as a table, and the culture result once', async () => {
    const id = '0193a1b2-0000-7000-8000-0000000000c1'
    asMicroEntry({
      results: [
        resultFixture({
          id,
          accessionNo: SAMPLE.accessionNo,
          department: 'micro',
          test: 'culture',
          testName: 'Culture',
          resultType: 'qualitative',
          unit: null,
          valueNumeric: null,
          interpretation: 'ORGANISM_ISOLATED',
          flags: [],
          attributes: fixture('valid-three-isolates.json'),
        }),
      ],
    })
    renderRoute(`/d/micro/results/${id}`)
    expect(await screen.findByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
    const result = screen.getByRole('region', { name: 'Result' })
    // Named as the form names it, not "Interpretation".
    expect(within(result).getByText('Culture result').nextElementSibling).toHaveTextContent(
      'Organism isolated',
    )
    expect(within(result).queryByText('Interpretation')).toBeNull()
    const entered = screen.getByRole('region', { name: 'Entered on the form' })
    expect(within(entered).getByText('Specimen type')).toBeVisible()
    expect(within(entered).queryByText('Culture result')).toBeNull()
    const table = within(screen.getByRole('region', { name: 'Isolates' })).getByRole('table', {
      name: 'Isolates',
    })
    expect(
      within(table)
        .getAllByRole('columnheader')
        .map((cell) => cell.textContent),
    ).toEqual([
      'Isolate',
      'Organism',
      'Resistance screen complete',
      'Resistance phenotypes detected',
    ])
    expect(
      within(table)
        .getAllByRole('row')
        .slice(1)
        .map((row) =>
          [...within(row).getAllByRole('rowheader'), ...within(row).getAllByRole('cell')].map(
            (cell) => cell.textContent,
          ),
        ),
    ).toEqual([
      ['1', 'Escherichia coli', 'Yes', 'ESBL'],
      ['2', 'Staphylococcus aureus', 'Yes', 'MRSA, Inducible clindamycin resistance'],
      ['3', 'Enterococcus faecium', 'Yes', 'VRE'],
    ])
    // S3b.13: a culture with no letters says so for each isolate, under the illustrative line.
    const letters = screen.getByRole('region', { name: 'Susceptibility results' })
    expect(within(letters).queryAllByRole('table')).toEqual([])
    expect(
      within(letters)
        .getAllByRole('heading', { level: 3 })
        .map((heading) => heading.textContent),
    ).toEqual([
      'Isolate 1: Escherichia coli',
      'Isolate 2: Staphylococcus aureus',
      'Isolate 3: Enterococcus faecium',
    ])
    expect(within(letters).getAllByText('No susceptibility results recorded.')).toHaveLength(3)
  })

  /** A culture with susceptibility results on its result page (S3b.13), served by the fake API. */
  function letterCulture(options: Partial<EntryBackendOptions> = {}) {
    const id = '0193a1b2-0000-7000-8000-0000000000c4'
    const backend = asMicroEntry({
      results: [
        resultFixture({
          id,
          accessionNo: SAMPLE.accessionNo,
          department: 'micro',
          test: 'culture',
          testName: 'Culture',
          resultType: 'qualitative',
          unit: null,
          valueNumeric: null,
          interpretation: 'ORGANISM_ISOLATED',
          flags: [],
          formSchemaVersion: 3,
          attributes: fixtureV3('valid-susceptibility-without-screen.json'),
        }),
      ],
      ...options,
    })
    return { backend, id }
  }
  const letterRowsOf = (table: HTMLElement) =>
    within(table)
      .getAllByRole('row')
      .slice(1)
      .map((row) => [
        within(row).getByRole('rowheader').textContent,
        within(row).getByRole('cell').textContent,
      ])

  it('takes each name from the antibiotic reference list, not the form (a renamed entry, U2 review)', async () => {
    const list = configuredAntibiotics()
    letterCulture({
      antibiotics: {
        ...list,
        antibiotics: list.antibiotics.map((antibiotic) =>
          antibiotic.code === 'CIP'
            ? { ...antibiotic, name: 'Ciprofloxacin (renamed)' }
            : antibiotic,
        ),
      },
    })
    renderRoute(`/d/micro/results/0193a1b2-0000-7000-8000-0000000000c4`)
    const table = await screen.findByRole('table', { name: 'Isolate 1: Pseudomonas aeruginosa' })
    expect(letterRowsOf(table)).toEqual([
      ['Piperacillin-tazobactam TZP', 'Susceptible (S)'],
      ['Ceftazidime CAZ', 'Intermediate (I)'],
      ['Imipenem IPM', 'Resistant (R)'],
      ['Ciprofloxacin (renamed) CIP', 'Susceptible (S)'],
    ])
  })

  it('waits for the reference list with the page’s loading line, so no code shows without its name', async () => {
    const { backend, id } = letterCulture()
    backend.network.antibiotics.push('hold')
    renderRoute(`/d/micro/results/${id}`)
    await waitFor(() =>
      expect(
        sentRequests(backend.fetch).some((request) => request.url.endsWith('/config/antibiotics')),
      ).toBe(true),
    )
    expect(screen.getByRole('status')).toHaveTextContent('Loading the result…')
    expect(screen.queryByText('TZP')).toBeNull()
    expect(screen.queryByRole('region', { name: 'Susceptibility results' })).toBeNull()
    backend.release()
    const table = await screen.findByRole('table', { name: 'Isolate 1: Pseudomonas aeruginosa' })
    expect(letterRowsOf(table)[0]).toEqual(['Piperacillin-tazobactam TZP', 'Susceptible (S)'])
  })

  it('says the results could not be loaded, with Try again, when the reference list fails; never bare codes', async () => {
    const { backend, id } = letterCulture()
    // The first request and its one retry are lost; asked again, the answer is held a moment.
    backend.network.antibiotics.push('lose-request', 'lose-request', 'hold')
    renderRoute(`/d/micro/results/${id}`)
    // The one retry waits a second (TanStack Query's delay): the clock is moved on, not waited for.
    await waitFor(() =>
      expect(
        sentRequests(backend.fetch).filter((request) =>
          request.url.endsWith('/config/antibiotics'),
        ),
      ).toHaveLength(1),
    )
    await vi.advanceTimersByTimeAsync(1_000)
    const section = await screen.findByRole('region', { name: 'Susceptibility results' })
    const alert = await within(section).findByRole('alert')
    expect(alert).toHaveTextContent('The susceptibility results could not be loaded.')
    expect(within(section).queryByRole('table')).toBeNull()
    expect(section).not.toHaveTextContent('TZP')
    // The rest of the page is shown as usual.
    expect(screen.getByRole('table', { name: 'Isolates' })).toBeVisible()
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime.bind(vi) })
    await user.click(within(section).getByRole('button', { name: 'Try again' }))
    // Asked again: the section says it is loading, still with no code; the page stays as it is.
    expect(await within(section).findByRole('status')).toHaveTextContent(
      'Loading the susceptibility results…',
    )
    expect(section).not.toHaveTextContent('TZP')
    expect(within(section).queryByRole('alert')).toBeNull()
    expect(screen.getByRole('table', { name: 'Isolates' })).toBeVisible()
    backend.release()
    const table = await within(section).findByRole('table', {
      name: 'Isolate 1: Pseudomonas aeruginosa',
    })
    expect(letterRowsOf(table)).toHaveLength(4)
    expect(within(section).queryByRole('status')).toBeNull()
  })

  it('lists each isolate’s susceptibility results in panel order, the name alone in its slot (S3b.13)', async () => {
    const id = '0193a1b2-0000-7000-8000-0000000000c3'
    asMicroEntry({
      results: [
        resultFixture({
          id,
          accessionNo: SAMPLE.accessionNo,
          department: 'micro',
          test: 'culture',
          testName: 'Culture',
          resultType: 'qualitative',
          unit: null,
          valueNumeric: null,
          interpretation: 'ORGANISM_ISOLATED',
          flags: [],
          formSchemaVersion: 3,
          attributes: fixtureV3('valid-susceptibility-three-isolates.json'),
        }),
      ],
    })
    renderRoute(`/d/micro/results/${id}`)
    expect(await screen.findByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
    const letters = screen.getByRole('region', { name: 'Susceptibility results' })
    // After the isolates table, with the illustrative line under its heading.
    expect(screen.getByRole('region', { name: 'Isolates' }).compareDocumentPosition(letters)).toBe(
      Node.DOCUMENT_POSITION_FOLLOWING,
    )
    expect(letters.querySelector('[data-slot="illustrative-panel"]')).toHaveTextContent(
      'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.',
    )
    const table = within(letters).getByRole('table', { name: 'Isolate 1: Escherichia coli' })
    expect(
      within(table)
        .getAllByRole('columnheader')
        .map((cell) => cell.textContent),
    ).toEqual(['Antibiotic', 'Result'])
    // The page's width, as the isolates table (U2 browser review): no form-width cap; the
    // Antibiotic column has a fixed width so Result stays beside it.
    expect(letters.querySelector('[class*="form-max-width"]')).toBeNull()
    expect(within(table).getByRole('columnheader', { name: 'Antibiotic' })).toHaveClass('w-80')
    const rows = within(table).getAllByRole('row').slice(1)
    expect(
      rows.map((row) => [
        within(row).getByRole('rowheader').textContent,
        within(row).getByRole('cell').textContent,
      ]),
    ).toEqual([
      ['Ampicillin AMP', 'Resistant (R)'],
      ['Cefuroxime CXM', 'Resistant (R)'],
      ['Ceftazidime CAZ', 'Susceptible (S)'],
      ['Imipenem IPM', 'Susceptible (S)'],
      ['Gentamicin GEN', 'Intermediate (I)'],
      ['Ciprofloxacin CIP', 'Resistant (R)'],
      ['Norfloxacin NOR (urine isolates)', 'Resistant (R)'],
      ['Trimethoprim-sulfamethoxazole SXT', 'Resistant (R)'],
      ['Nitrofurantoin NIT (urine isolates)', 'Susceptible (S)'],
      ['Fosfomycin (oral) FOS (urine isolates)', 'Susceptible (S)'],
    ])
    // Built like the form's row label: the name alone in the slot, the code and the note muted.
    const fos = within(rows.at(-1)!).getByRole('rowheader')
    expect([...fos.children].map((part) => part.getAttribute('data-slot'))).toEqual([
      'antibiogram-agent-name',
      null,
      null,
    ])
    expect(fos.children[1]).toHaveClass('text-muted')
    expect(fos.children[2]).toHaveClass('text-muted')
    // Each slot holds exactly its code's reference name (antibiotics.json), and only slots name one.
    const slots = [...letters.querySelectorAll('[data-slot="antibiogram-agent-name"]')]
    expect(slots).toHaveLength(19)
    for (const slot of slots) {
      const code = slot.nextElementSibling!.textContent!
      expect(slot.textContent).toBe(REFERENCE_NAMES[code])
    }
    // D51 (U5 review): every slot of the page is an Antibiotic cell's, holding exactly a reference
    // name; outside the slots nothing on either list (the helper throws otherwise). No search for
    // every reference name here: the phenotype label "Inducible clindamycin resistance" names a
    // class, which the D51 list leaves out on purpose (banned-words.txt).
    const pageText = textOutsideAgentNames(screen.getByRole('main'), {
      names: Object.values(REFERENCE_NAMES),
      permitted: RESULT_PAGE_NAME_SLOTS,
    })
    expect(d51Hits(pageText)).toEqual([])
    expect(
      within(letters)
        .getAllByRole('table')
        .map((each) => each.getAttribute('aria-labelledby'))
        .map((labelledBy) => document.getElementById(labelledBy!)!.textContent),
    ).toEqual([
      'Isolate 1: Escherichia coli',
      'Isolate 2: Staphylococcus aureus',
      'Isolate 3: Enterococcus faecium',
    ])
  })

  /*
   * The sending facility (plan S3b.14, D85 to D87): one "Facility" row in the
   * Sample section, from the sample lookup the page already makes, for every
   * reader of the culture; never in the title, the heading, the description or
   * the address. Synthetic values only; DEMO-B is a made-up facility.
   */
  const CULTURE_ID = '0193a1b2-0000-7000-8000-0000000000c2'
  const CULTURE = resultFixture({
    id: CULTURE_ID,
    accessionNo: SAMPLE.accessionNo,
    department: 'micro',
    test: 'culture',
    testName: 'Culture',
    resultType: 'qualitative',
    unit: null,
    valueNumeric: null,
    interpretation: 'ORGANISM_ISOLATED',
    flags: [],
    attributes: fixture('valid-cre-klebsiella.json'),
  })
  const NARH_TEXT = 'NARH – New Amsterdam Regional Hospital'

  /** The culture's result page for `me`, its sample as given (none: the lookup finds nothing). */
  function cultureBackend(
    me: Me,
    sample: Sample | null = SAMPLE,
    options: Partial<EntryBackendOptions> = {},
  ) {
    const backend = stubEntryBackend({
      me,
      samples: sample ? [sample] : [],
      results: [CULTURE],
      ...options,
    })
    signIn(`test-token-${me.username}`)
    return backend
  }

  const sampleSection = () => screen.getByRole('region', { name: 'Sample' })
  const sampleTerms = () =>
    [...sampleSection().querySelectorAll('dt')].map((term) => term.textContent)
  /** The Facility row's description, or null when the section has no such row. */
  const facilityValue = () => {
    const term = [...sampleSection().querySelectorAll('dt')].find(
      (candidate) => candidate.textContent === 'Facility',
    )
    return term ? term.nextElementSibling!.textContent : null
  }
  /** The requests sent so far to `path`. */
  const asked = (backend: ReturnType<typeof stubEntryBackend>, path: string) =>
    sentRequests(backend.fetch).filter((request) => new URL(request.url).pathname === path)

  async function openCultureResult() {
    const view = renderRoute(`/d/micro/results/${CULTURE_ID}`)
    await screen.findByRole('heading', { level: 1, name: 'Culture result' })
    return view
  }

  it('shows the sending facility in the Sample section, after Region and before Collected (S3b.14)', async () => {
    cultureBackend(MICRO_ENTRY)
    await openCultureResult()
    expect(await within(sampleSection()).findByText('P-4MQ8ZT')).toBeVisible()
    expect(sampleTerms()).toEqual([
      'Accession number',
      'Patient code',
      'Sex',
      'Age band',
      'Region',
      'Facility',
      'Collected',
      'Received',
    ])
    expect(facilityValue()).toBe(NARH_TEXT)
  })

  it.each([
    ['micro.head', MICRO_HEAD],
    ['the Director', DIRECTOR_WITH_MICRO],
  ])('shows %s the same Facility row (S3b.14)', async (_who, me) => {
    cultureBackend(me)
    await openCultureResult()
    expect(await within(sampleSection()).findByText('P-4MQ8ZT')).toBeVisible()
    expect(sampleTerms()).toContain('Facility')
    expect(facilityValue()).toBe(NARH_TEXT)
  })

  it('keeps a made-up name whole, and names the facility nowhere but the row (S3b.14)', async () => {
    cultureBackend(MICRO_HEAD, {
      ...SAMPLE,
      facility: { code: 'DEMO-B', name: 'Demo Hospital B (made-up)' },
    })
    const { router } = await openCultureResult()
    expect(await within(sampleSection()).findByText('P-4MQ8ZT')).toBeVisible()
    // A word joiner after the hyphen: "(made-up)" never breaks at the end of a line.
    expect(facilityValue()).toBe('DEMO-B – Demo Hospital B (made-\u2060up)')
    const heading = screen.getByRole('heading', { level: 1 })
    const description = document.querySelector('[data-slot="page-header"] p')!
    expect(description).toHaveTextContent(`Accession number ${SAMPLE.accessionNo}, received`)
    for (const named of ['DEMO-B', 'Demo Hospital', 'made-']) {
      expect(document.title).not.toContain(named)
      expect(heading.textContent).not.toContain(named)
      expect(description.textContent).not.toContain(named)
      expect(router.state.location.href).not.toContain(named)
    }
  })

  it('says "Loading…" in the Facility row while the sample is looked up (S3b.14)', async () => {
    const backend = cultureBackend(MICRO_HEAD)
    backend.network.lookup.push('hold')
    await openCultureResult()
    await waitFor(() => expect(asked(backend, '/api/v1/samples/lookup')).toHaveLength(1))
    expect(sampleTerms()).toContain('Facility')
    expect(facilityValue()).toBe('Loading…')
    backend.release()
    await waitFor(() => expect(facilityValue()).toBe(NARH_TEXT))
  })

  it('says "Not available" when the lookup finds no sample (S3b.14)', async () => {
    cultureBackend(MICRO_HEAD, null)
    await openCultureResult()
    await waitFor(() => expect(facilityValue()).toBe('Not available'))
    expect(within(sampleSection()).getByText('Patient code').nextElementSibling).toHaveTextContent(
      'Not available',
    )
  })

  it('says "Not recorded" for a Microbiology sample that names no facility (S3b.14)', async () => {
    cultureBackend(MICRO_HEAD, { ...SAMPLE, facility: null })
    await openCultureResult()
    expect(await within(sampleSection()).findByText('P-4MQ8ZT')).toBeVisible()
    expect(facilityValue()).toBe('Not recorded')
  })

  it('waits for the departments request, so the Facility row is there from the first render (S3b.14)', async () => {
    const backend = cultureBackend(MICRO_HEAD)
    // The departments request is held first (asked at once), then the lookup (after the result).
    backend.network.departments.push('hold')
    backend.network.lookup.push('hold')
    renderRoute(`/d/micro/results/${CULTURE_ID}`)
    await waitFor(() => expect(asked(backend, '/api/v1/samples/lookup')).toHaveLength(1))
    expect(asked(backend, '/api/v1/departments')).toHaveLength(1)
    // The result is in, the departments are not: still loading, no Sample section yet.
    expect(screen.getByText('Loading the result…')).toBeVisible()
    expect(screen.queryByRole('heading', { level: 1, name: 'Culture result' })).toBeNull()
    expect(screen.queryByRole('region', { name: 'Sample' })).toBeNull()

    backend.release()
    await screen.findByRole('heading', { level: 1, name: 'Culture result' })
    // At the first render the row is in place, before the sample's answer.
    expect(sampleTerms()).toContain('Facility')
    expect(facilityValue()).toBe('Loading…')
    const termsBefore = sampleTerms()
    backend.release()
    await waitFor(() => expect(facilityValue()).toBe(NARH_TEXT))
    // The answer fills the row; no row is added.
    expect(sampleTerms()).toEqual(termsBefore)
  })

  it('still renders when the departments request fails, and the sample alone decides the row (S3b.14)', async () => {
    const backend = cultureBackend(MICRO_HEAD)
    // A 403 (never retried, so no retry delay): the page must not wait on it for ever.
    let refused = 0
    vi.stubGlobal('fetch', async (input: RequestInfo | URL) => {
      const request = input instanceof Request ? input : new Request(input)
      if (new URL(request.url).pathname === '/api/v1/departments') {
        refused += 1
        return jsonResponse(403, { status: 403, title: 'Forbidden' })
      }
      return backend.fetch(request)
    })
    await openCultureResult()
    expect(refused).toBe(1)
    // The sample names NARH: the row shows once the lookup answers.
    expect(await within(sampleSection()).findByText('P-4MQ8ZT')).toBeVisible()
    expect(facilityValue()).toBe(NARH_TEXT)
  })

  it('shows the code and name the lookup gave, with no words about whether the facility is active (S3b.14)', async () => {
    // NARH no longer active: the lookup still names it, and the page never asks for facilities.
    const backend = cultureBackend(MICRO_HEAD, SAMPLE, {
      facilities: configuredFacilities().map((facility) =>
        facility.code === 'NARH' ? { ...facility, active: false } : facility,
      ),
    })
    await openCultureResult()
    expect(await within(sampleSection()).findByText('P-4MQ8ZT')).toBeVisible()
    expect(facilityValue()).toBe(NARH_TEXT)
    expect(asked(backend, '/api/v1/facilities')).toHaveLength(0)
    expect(screen.getByRole('main')).not.toHaveTextContent(/active|no longer|closed/i)
  })

  it('shows no culture, and asks for no sample, through another department’s address (S3b.14)', async () => {
    const backend = cultureBackend(DIRECTOR_WITH_MICRO)
    const { router } = renderRoute(`/d/haem-chem/results/${CULTURE_ID}`)
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(router.state.location.pathname).toBe(`/d/haem-chem/results/${CULTURE_ID}`)
    expect(asked(backend, '/api/v1/samples/lookup')).toHaveLength(0)
    expect(document.body).not.toHaveTextContent(/NARH|New Amsterdam|Facility/)
  })
})

describe('a culture form the screen cannot show (S3b.4 privacy review)', () => {
  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('says what to do instead, with nothing from the schema', async () => {
    const backend = asMicroEntry()
    // A group inside a group: outside what the form understands.
    vi.stubGlobal('fetch', async (input: RequestInfo | URL) => {
      const request = input instanceof Request ? input : new Request(input)
      const response = await backend.fetch(request)
      if (!new URL(request.url).pathname.endsWith('/form-schema')) return response
      const form = (await response.json()) as { schema: { properties: Record<string, unknown> } }
      const isolates = form.schema.properties.isolates as {
        items: { properties: Record<string, unknown> }
      }
      isolates.items.properties.subcultures = {
        type: 'array',
        maxItems: 2,
        items: { type: 'object', properties: {} },
      }
      return jsonResponse(200, form)
    })
    renderRoute(PAGE)
    const title = await screen.findByText(
      'This form cannot be shown. Record the result on paper and tell the Lab Head.',
    )
    expect(title).toBeVisible()
    expect(title.closest('[data-slot="alert"]')).toHaveAttribute('role', 'status')
    const main = screen.getByRole('main')
    for (const internal of ['subcultures', 'isolates', 'schema', 'x-', 'group', 'array']) {
      expect(main).not.toHaveTextContent(new RegExp(internal, 'i'))
    }
    expect(screen.queryByRole('button', { name: 'Save result' })).toBeNull()
  })
})

describe('organism names in italics on the result page (S3.6)', () => {
  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  const culture = (id: string, attributes: Record<string, unknown>, formSchemaVersion = 1) =>
    resultFixture({
      id,
      accessionNo: SAMPLE.accessionNo,
      department: 'micro',
      test: 'culture',
      testName: 'Culture',
      resultType: 'qualitative',
      unit: null,
      valueNumeric: null,
      interpretation: 'ORGANISM_ISOLATED',
      flags: [],
      formSchemaVersion,
      attributes,
    })

  /** The italic parts of an element, in order. */
  const italics = (element: Element) =>
    [...element.querySelectorAll('i[data-slot="organism"]')].map((part) => part.textContent)

  it('sets genus and species in italics in the isolates table, "species" and "Not recorded" upright', async () => {
    const id = '0193a1b2-0000-7000-8000-0000000000d1'
    const attributes = fixture('valid-three-isolates.json') as {
      isolates: Record<string, unknown>[]
    }
    attributes.isolates[1] = { ...attributes.isolates[1], organism: 'SALMONELLA_SPP' }
    const noOrganism = { ...attributes.isolates[2] }
    delete noOrganism.organism
    attributes.isolates[2] = noOrganism
    asMicroEntry({ results: [culture(id, attributes)] })
    renderRoute(`/d/micro/results/${id}`)
    expect(await screen.findByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
    const table = within(screen.getByRole('region', { name: 'Isolates' })).getByRole('table', {
      name: 'Isolates',
    })
    const cells = within(table)
      .getAllByRole('row')
      .slice(1)
      .map((row) => within(row).getAllByRole('cell')[0]!)
    expect(cells.map((cell) => cell.textContent)).toEqual([
      'Escherichia coli',
      'Salmonella species',
      'Not recorded',
    ])
    expect(italics(cells[0]!)).toEqual(['Escherichia coli'])
    expect(italics(cells[1]!)).toEqual(['Salmonella'])
    expect(italics(cells[2]!)).toEqual([])
  })

  it('sets the organism in italics in each isolate’s susceptibility heading, its name unchanged', async () => {
    const id = '0193a1b2-0000-7000-8000-0000000000d2'
    asMicroEntry({
      results: [culture(id, fixtureV3('valid-susceptibility-three-isolates.json'), 3)],
    })
    renderRoute(`/d/micro/results/${id}`)
    expect(await screen.findByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
    const letters = screen.getByRole('region', { name: 'Susceptibility results' })
    const heading = within(letters).getByRole('heading', {
      level: 3,
      name: 'Isolate 1: Escherichia coli',
    })
    expect(italics(heading)).toEqual(['Escherichia coli'])
    expect(
      within(letters).getByRole('table', { name: 'Isolate 1: Escherichia coli' }),
    ).toBeVisible()
  })
})
