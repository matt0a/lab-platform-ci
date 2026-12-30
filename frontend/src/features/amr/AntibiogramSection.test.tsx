import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'

import type { AmrAntibiogramResult } from '@/api/amr'
import { ApiError } from '@/api/problem'
import { rangeLabel } from '@/features/dashboard/dashboardView'
import {
  amrAntibiogramFixture,
  culturePanelHints,
  defaultAntibiogram,
  type AntibiogramFigure,
  type Letters,
} from '@/test/amrBackend'
import {
  D51_BANNED,
  d51Hits,
  DASHBOARD_NAME_SLOTS,
  namesIn,
  referenceAntibioticNames,
  textOutsideAgentNames,
} from '@/test/d51'
import { metricRange } from '@/test/dashboardBackend'

import { AntibiogramSection, type AntibiogramQuery } from './AntibiogramSection'

/*
 * The antibiogram section (plan S3b.13, "The view on /d/micro"; acceptance rows 25 to 28 and
 * 30, unit halves): the fixed order, the pinned texts as rendered, no highlighting, D51
 * outside the name slots, and the fixed layout with the 11-column split (jsdom has no layout:
 * the widths set, not measured; the browser half is U5d's). Synthetic figures only.
 */

const THIRTY = metricRange('2026-10-20', '2026-11-18', '30d')
const NAMES = new Map([
  ['GPH', 'Georgetown Public Hospital'],
  ['DEMO-B', 'Demo Hospital B (made-up)'],
])
const REFERENCE_NAMES = referenceAntibioticNames()
/** The dashboard's name slots: the reference names, only in the antibiogram's key and headers. */
const DASHBOARD_SLOTS = { names: REFERENCE_NAMES, permitted: DASHBOARD_NAME_SLOTS }

const query = (data: AmrAntibiogramResult | undefined, extra: Partial<AntibiogramQuery> = {}) => ({
  data,
  error: null,
  isPlaceholderData: false,
  refetch: vi.fn(),
  ...extra,
})

function show(result: AmrAntibiogramResult | undefined, extra: Partial<AntibiogramQuery> = {}) {
  const antibiogram = query(result, extra)
  render(
    <AntibiogramSection
      antibiogram={antibiogram}
      updating={extra.isPlaceholderData ?? false}
      requestedPhrase="all facilities"
      requestedRange={rangeLabel(THIRTY)}
      facilityNames={NAMES}
    />,
  )
  return antibiogram
}

const section = () => screen.getByRole('region', { name: 'Antibiogram' })
const tableOf = (name: string) => within(section()).getByRole('table', { name })
/** A header as read: its hidden line when it has one (the antibiotics), else its text. */
const headerText = (header: Element) => (header.querySelector('.sr-only') ?? header).textContent
const plainText = (element: Element) => (element.textContent ?? '').replace(/\u00a0/g, ' ')

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('the texts (rows 26 and 27)', () => {
  it('shows the heading, the scope, the description, the illustrative and sources lines', () => {
    show(defaultAntibiogram(THIRTY, null))
    expect(within(section()).getByRole('heading', { level: 2 })).toHaveTextContent('Antibiogram')
    expect(plainText(section().querySelector('[data-slot="antibiogram-scope"]')!)).toBe(
      '20 Oct – 18 Nov 2026, all facilities',
    )
    expect(section().querySelector('[data-slot="antibiogram-description"]')).toHaveTextContent(
      "Percent susceptible: of each organism's first isolates tested against an antibiotic, the share recorded S. Each patient's first isolate of an organism in the period counts once, across all specimens (CLSI M39). Intermediate (I) and resistant (R) results are not counted as susceptible. Each cell shows the percentage and, under it, the number of first isolates tested. A percentage needs at least 30 tested first isolates; below that the cell says Too few. Antibiotics are listed in a fixed order by class, not by their figures.",
    )
    expect(section().querySelector('[data-slot="illustrative-panel"]')).toHaveTextContent(
      'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.',
    )
    expect(section().querySelector('[data-slot="antibiogram-sources"]')).toHaveTextContent(
      'Results as recorded, CLSI M100, 36th edition. AWaRe: the WHO grouping of antibiotics into Access, Watch and Reserve (WHO AWaRe classification, 2025), shown as a label.',
    )
    // The description, then the illustrative line, then the sources line.
    const order = [...section().querySelectorAll('[data-slot]')]
      .map((element) => element.getAttribute('data-slot'))
      .filter((slot) =>
        ['antibiogram-description', 'illustrative-panel', 'antibiogram-sources'].includes(slot!),
      )
    expect(order).toEqual(['antibiogram-description', 'illustrative-panel', 'antibiogram-sources'])
  })

  it('leaves the illustrative line out when the API no longer marks the panel', () => {
    show(amrAntibiogramFixture(THIRTY, null, [], { illustrativePanel: false }))
    expect(section().querySelector('[data-slot="illustrative-panel"]')).toBeNull()
  })

  it('names a facility as the rest of the page does', () => {
    show(defaultAntibiogram(THIRTY, 'DEMO-B'))
    // facilityPhrase: "DEMO-B – Demo Hospital B (made-up)", the name kept whole at its hyphen.
    expect(
      plainText(section().querySelector('[data-slot="antibiogram-scope"]')!).replace(/\u2060/g, ''),
    ).toBe('20 Oct – 18 Nov 2026, DEMO-B – Demo Hospital B (made-up)')
  })

  it('captions each table with the group label, italic exactly where its runs say', () => {
    show(defaultAntibiogram(THIRTY, null))
    const captions = [...section().querySelectorAll('h3')]
    expect(captions.map((caption) => caption.textContent)).toEqual([
      'Enterobacterales',
      'Pseudomonas aeruginosa',
      'Acinetobacter baumannii complex',
      'Staphylococcus aureus',
      'Enterococcus faecalis and E. faecium',
    ])
    const runs = (caption: Element) =>
      [...caption.childNodes].map((node) => [
        node.textContent,
        (node as Element).tagName === 'I' ? 'italic' : 'upright',
      ])
    expect(runs(captions[0]!)).toEqual([['Enterobacterales', 'upright']])
    expect(runs(captions[2]!)).toEqual([
      ['Acinetobacter baumannii', 'italic'],
      [' complex', 'upright'],
    ])
    expect(runs(captions[4]!)).toEqual([
      ['Enterococcus faecalis', 'italic'],
      [' and ', 'upright'],
      ['E. faecium', 'italic'],
    ])
    // A real caption names each table with organisms.
    expect(tableOf('Enterobacterales').querySelector('caption h3')).toBe(captions[0])
    expect(tableOf('Staphylococcus aureus')).toBeInTheDocument()
  })

  it('heads the columns with the code over the AWaRe word, the full name read first', () => {
    show(defaultAntibiogram(THIRTY, null))
    const headers = within(tableOf('Enterobacterales')).getAllByRole('columnheader')
    expect(headers.map(headerText)).toEqual([
      'Organism',
      'First isolates',
      'Ampicillin, AMP, Access',
      'Cefuroxime, CXM, Watch',
      'Ceftazidime, CAZ, Watch',
      'Imipenem, IPM, Watch',
      'Gentamicin, GEN, Access',
      'Amikacin, AMK, Access',
      'Ciprofloxacin, CIP, Watch',
      'Norfloxacin, NOR, Watch',
      'Trimethoprim-sulfamethoxazole, SXT, Access',
      'Nitrofurantoin, NIT, Access',
      'Fosfomycin (oral), FOS, Watch',
    ])
    expect(
      within(tableOf('Enterobacterales')).getByRole('columnheader', {
        name: 'Ciprofloxacin, CIP, Watch',
      }),
    ).toBeInTheDocument()
    // Only the name is in the slot; the code and the word are shown.
    const cip = headers[8]!
    expect(cip.querySelector('[data-slot="antibiogram-agent-name"]')!.textContent).toBe(
      'Ciprofloxacin',
    )
    expect(cip.querySelector('.sr-only [data-slot="antibiogram-agent-name"]')).not.toBeNull()
    expect(cip.querySelector('.font-semibold')!.textContent).toBe('CIP')
    expect(cip.querySelector('.text-xs')!.textContent).toBe('Watch')
    // The drawn lines are not read a second time.
    expect(cip.querySelector('.font-semibold')!.closest('[aria-hidden="true"]')).not.toBeNull()
  })

  it('writes each cell as pinned: share over count, too few, no results, the dash', () => {
    show(defaultAntibiogram(THIRTY, null))
    const coli = within(tableOf('Enterobacterales')).getByRole('row', {
      name: /^Escherichia coli/,
    })
    const cells = within(coli).getAllByRole('cell')
    const visible = (cell: Element) =>
      [...cell.querySelectorAll('[aria-hidden="true"] > span')].map((line) => line.textContent)
    expect(cells.map(visible)).toEqual([
      [],
      ['41.7%', '36'],
      ['81.1%', '37'],
      ['94.7%', '38'],
      ['100.0%', '38'],
      ['86.8%', '38'],
      ['100.0%', '37'],
      ['68.4%', '38'],
      ['Too few', '26'],
      ['57.9%', '38'],
      ['Too few', '25'],
      ['No results'],
    ])
    expect(cells[0]).toHaveTextContent('40')
    // What a screen reader hears.
    expect(cells.slice(1).map((cell) => cell.querySelector('.sr-only')!.textContent)).toEqual([
      '41.7% susceptible, 36 tested',
      '81.1% susceptible, 37 tested',
      '94.7% susceptible, 38 tested',
      '100.0% susceptible, 38 tested',
      '86.8% susceptible, 38 tested',
      '100.0% susceptible, 37 tested',
      '68.4% susceptible, 38 tested',
      'Too few isolates, 26 tested',
      '57.9% susceptible, 38 tested',
      'Too few isolates, 25 tested',
      'No results',
    ])
    expect(within(coli).getByRole('cell', { name: '68.4% susceptible, 38 tested' })).toBe(cells[7])
    const klebsiella = within(tableOf('Enterobacterales')).getByRole('row', {
      name: /^Klebsiella pneumoniae/,
    })
    const amp = within(klebsiella).getAllByRole('cell')[1]!
    expect(amp).toHaveAccessibleName('Not on the panel for this organism')
    expect(visible(amp)).toEqual(['–'])
    // Organism names in italics, as in the top-organisms table.
    expect(within(coli).getByRole('rowheader').querySelector('i')).toHaveTextContent(
      'Escherichia coli',
    )
  })

  it('shows an excluded cell as the dash only, even when the API keeps its counts (U5 review)', () => {
    // AmrFigures.cell keeps tested, S, I and R in a NOT_ON_PANEL cell; the page shows none.
    show(
      amrAntibiogramFixture(THIRTY, null, [
        {
          code: 'KLEBSIELLA_PNEUMONIAE',
          firstIsolates: 40,
          letters: { AMP: [31, 2, 7], CIP: [30, 0, 10] },
        },
      ]),
    )
    const klebsiella = within(tableOf('Enterobacterales')).getByRole('row', {
      name: /^Klebsiella pneumoniae/,
    })
    const amp = within(klebsiella).getAllByRole('cell')[1]!
    expect(amp).toHaveAttribute('data-state', 'NOT_ON_PANEL')
    expect(amp.textContent).toBe('–Not on the panel for this organism')
    expect(amp).toHaveAccessibleName('Not on the panel for this organism')
    expect(amp.textContent).not.toMatch(/\d/)
  })

  it('never shows S, I or R counts for a cell under 30', () => {
    // 10 S, 9 I and 8 R: 27 tested, too few; the S, I and R figures appear nowhere.
    show(
      amrAntibiogramFixture(THIRTY, null, [
        { code: 'ESCHERICHIA_COLI', firstIsolates: 27, letters: { CIP: [10, 9, 8] } },
      ]),
    )
    const coli = within(tableOf('Enterobacterales')).getByRole('row', {
      name: /^Escherichia coli/,
    })
    const cip = within(coli).getAllByRole('cell')[7]!
    expect(cip.textContent).toBe('Too few27Too few isolates, 27 tested')
    expect(cip).not.toHaveTextContent('%')
  })

  it('keys each table: one line per antibiotic in its order, "(urine isolates)" after NIT, NOR and FOS', () => {
    show(defaultAntibiogram(THIRTY, null))
    const keys = [...section().querySelectorAll('[data-slot="antibiogram-key"]')]
    expect(keys).toHaveLength(5)
    expect(keys[0]).toHaveAccessibleName('Key, Enterobacterales')
    expect(
      [...keys[0]!.querySelectorAll('li')].map((line) => line.textContent!.replace(/\s+/g, ' ')),
    ).toEqual([
      'AMP Ampicillin Access',
      'CXM Cefuroxime Watch',
      'CAZ Ceftazidime Watch',
      'IPM Imipenem Watch',
      'GEN Gentamicin Access',
      'AMK Amikacin Access',
      'CIP Ciprofloxacin Watch',
      'NOR Norfloxacin Watch (urine isolates)',
      'SXT Trimethoprim-sulfamethoxazole Access',
      'NIT Nitrofurantoin Access (urine isolates)',
      'FOS Fosfomycin (oral) Watch (urine isolates)',
    ])
    // The key stays under a group without organisms.
    expect(
      [...keys[2]!.querySelectorAll('li')].map((line) => line.firstElementChild!.textContent),
    ).toEqual(['CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'SXT'])
    // The name alone in its slot; the note outside it.
    const fos = [...keys[0]!.querySelectorAll('li')].at(-1)!
    expect(fos.querySelector('[data-slot="antibiogram-agent-name"]')!.textContent).toBe(
      'Fosfomycin (oral)',
    )
  })

  it('writes the note under the last table, with its conditional sentences', () => {
    show(defaultAntibiogram(THIRTY, null))
    const note = section().querySelector('[data-slot="antibiogram-note"]')!
    // Two unpanelled first isolates nationally in the default answer.
    expect(note).toHaveTextContent(
      "A cell's tested count can be lower than the first isolates: some had no result for that antibiotic, and NIT, NOR and FOS count urine isolates only. 2 first isolates of organisms without a panel (for example streptococci and yeasts) are not listed.",
    )
    const tables = section().querySelectorAll('[data-slot="antibiogram-table"]')
    expect(tables[tables.length - 1]!.compareDocumentPosition(note)).toBe(
      Node.DOCUMENT_POSITION_FOLLOWING,
    )
  })

  it.each([
    [
      3,
      0,
      ' 3 first isolates of organisms without a panel (for example streptococci and yeasts) are not listed.',
    ],
    [0, 1, ' 1 result for NIT, NOR or FOS on isolates other than urine is not counted.'],
    [0, 2, ' 2 results for NIT, NOR or FOS on isolates other than urine are not counted.'],
    [0, 0, ''],
  ])('unpanelled %i and not counted %i add their sentences', (unpanelled, excluded, added) => {
    show(
      amrAntibiogramFixture(
        THIRTY,
        null,
        [{ code: 'ESCHERICHIA_COLI', firstIsolates: 1, letters: { CIP: [1, 0, 0] } }],
        { unpanelledFirstIsolates: unpanelled, excludedNonUrine: excluded },
      ),
    )
    expect(section().querySelector('[data-slot="antibiogram-note"]')!.textContent).toBe(
      `A cell's tested count can be lower than the first isolates: some had no result for that antibiotic, and NIT, NOR and FOS count urine isolates only.${added}`,
    )
  })

  it('says so for a group without organisms, its caption and key kept', () => {
    show(defaultAntibiogram(THIRTY, null))
    const blocks = [...section().querySelectorAll('[data-slot="antibiogram-table"]')]
    const acinetobacter = blocks[2]!
    expect(acinetobacter.querySelector('table')).toBeNull()
    expect(acinetobacter.querySelector('h3')).toHaveTextContent('Acinetobacter baumannii complex')
    const empty = acinetobacter.querySelector('[data-slot="antibiogram-group-empty"]')!
    expect(plainText(empty)).toBe(
      'No first isolates of Acinetobacter baumannii complex in 20 Oct – 18 Nov 2026.',
    )
    expect(empty.querySelector('i')).toHaveTextContent('Acinetobacter baumannii')
    expect(acinetobacter.querySelector('[data-slot="antibiogram-key"]')).not.toBeNull()
  })

  it.each([
    [null, 'Choose another time range.'],
    ['GPH', 'Choose another time range or facility.'],
  ])('says so once when every group is empty (facility %s)', (facility, hint) => {
    show(amrAntibiogramFixture(THIRTY, facility, [], { unpanelledFirstIsolates: 4 }))
    expect(section().querySelector('table')).toBeNull()
    expect(section().querySelector('[data-slot="antibiogram-table"]')).toBeNull()
    expect(section().querySelector('[data-slot="antibiogram-note"]')).toBeNull()
    expect(plainText(section().querySelector('[data-slot="antibiogram-empty"]')!)).toBe(
      `No first isolates of organisms with an antibiotic panel in 20 Oct – 18 Nov 2026. ${hint} 4 first isolates of organisms without a panel (for example streptococci and yeasts) are not listed.`,
    )
  })

  it('shows the short-range line above the first table when most cells are under 30', () => {
    // The default national answer: 21 of the 29 cells with a result are under 30, over 30 days.
    show(defaultAntibiogram(THIRTY, null))
    const line = section().querySelector('[data-slot="antibiogram-short-range"]')!
    expect(line).toHaveTextContent(
      'Most cells have fewer than 30 tested first isolates. Choose 90 days or a longer custom range.',
    )
    expect(line.compareDocumentPosition(section().querySelector('table')!)).toBe(
      Node.DOCUMENT_POSITION_FOLLOWING,
    )
  })

  it('shows no short-range line when most cells have a share', () => {
    show(
      amrAntibiogramFixture(THIRTY, null, [
        { code: 'ESCHERICHIA_COLI', firstIsolates: 40, letters: { CIP: [30, 2, 8] } },
      ]),
    )
    expect(section().querySelector('[data-slot="antibiogram-short-range"]')).toBeNull()
  })
})

describe('the fixed order (row 25)', () => {
  const codes = culturePanelHints().panels[0]!.antibiotics

  function fixture(direction: 'ascending' | 'descending') {
    const letters = (offset: number) =>
      Object.fromEntries(
        codes.map((code, index) => {
          const step = direction === 'ascending' ? index : codes.length - 1 - index
          const susceptible = 30 + step * 5 + offset
          return [code, [susceptible, 0, 100 - susceptible] as Letters]
        }),
      )
    const figures: AntibiogramFigure[] = [
      { code: 'PROTEUS_MIRABILIS', firstIsolates: 500, letters: letters(20) },
      { code: 'KLEBSIELLA_PNEUMONIAE', firstIsolates: 300, letters: letters(10) },
      { code: 'ESCHERICHIA_COLI', firstIsolates: 120, letters: letters(0) },
    ]
    return amrAntibiogramFixture(THIRTY, null, figures)
  }

  const layout = () => {
    const table = tableOf('Enterobacterales')
    return {
      columns: within(table).getAllByRole('columnheader').map(headerText),
      rows: within(table)
        .getAllByRole('rowheader')
        .map((header) => header.textContent),
      key: [...section().querySelectorAll('[data-slot="antibiogram-key-line"]')].map(
        (line) => line.firstElementChild!.textContent,
      ),
    }
  }

  it('renders the same order for ascending and descending figures', () => {
    show(fixture('ascending'))
    const ascending = layout()
    const firstCells = within(tableOf('Enterobacterales'))
      .getAllByRole('row')[1]!
      .querySelectorAll('[data-slot="antibiogram-cell-value"]')
    const ascendingValues = [...firstCells].map((cell) => cell.textContent)
    cleanup()
    show(fixture('descending'))
    expect(layout()).toEqual(ascending)
    // The form's organism order, not the first isolates' (P. mirabilis has the most).
    expect(ascending.rows).toEqual([
      'Escherichia coli',
      'Klebsiella pneumoniae',
      'Proteus mirabilis',
    ])
    expect(ascending.columns.slice(2).map((text) => text!.split(', ')[1])).toEqual(codes)
    // The figures did differ.
    const descendingValues = [
      ...within(tableOf('Enterobacterales'))
        .getAllByRole('row')[1]!
        .querySelectorAll('[data-slot="antibiogram-cell-value"]'),
    ].map((cell) => cell.textContent)
    expect(descendingValues).not.toEqual(ascendingValues)
  })

  it('has no sort control and no aria-sort', () => {
    show(fixture('ascending'))
    expect(within(section()).queryAllByRole('button')).toEqual([])
    expect(section().querySelector('[aria-sort]')).toBeNull()
    expect(section().querySelector('[data-slot="table-sort-button"]')).toBeNull()
  })
})

describe('no highlighting (row 27)', () => {
  it('gives every percentage, every AWaRe word and every count one tone, with no icon or badge', () => {
    show(
      amrAntibiogramFixture(THIRTY, null, [
        {
          code: 'ESCHERICHIA_COLI',
          firstIsolates: 200,
          letters: { AMP: [10, 0, 190], CIP: [100, 0, 100], IPM: [200, 0, 0], NIT: [5, 0, 0] },
        },
        {
          code: 'STAPHYLOCOCCUS_AUREUS',
          firstIsolates: 60,
          letters: { OXA: [30, 0, 30], VAN: [60, 0, 0], LNZ: [59, 1, 0] },
        },
      ]),
    )
    const percents = [
      ...section().querySelectorAll('[data-state="PERCENT"] [data-slot="antibiogram-cell-value"]'),
    ]
    expect(percents.map((cell) => cell.textContent)).toEqual([
      '5.0%',
      '100.0%',
      '50.0%',
      '50.0%',
      '100.0%',
      '98.3%',
    ])
    expect(new Set(percents.map((cell) => cell.className)).size).toBe(1)
    expect(percents[0]).toHaveClass('text-text')
    const counts = [...section().querySelectorAll('[data-slot="antibiogram-cell-count"]')]
    expect(new Set(counts.map((cell) => cell.className)).size).toBe(1)
    // Every cell of a state has the same classes, whatever its figure.
    const cellClasses = [...section().querySelectorAll('[data-slot="antibiogram-cell"]')].map(
      (cell) => [cell.getAttribute('data-state'), cell.className],
    )
    for (const state of ['PERCENT', 'TOO_FEW_ISOLATES', 'NO_RESULTS', 'NOT_ON_PANEL']) {
      expect(
        new Set(cellClasses.filter(([entry]) => entry === state).map(([, name]) => name)).size,
      ).toBeLessThanOrEqual(1)
    }
    expect(new Set(cellClasses.map(([, name]) => name)).size).toBe(1)
    // The AWaRe words: one class for Access, Watch and Reserve alike.
    const words = [...section().querySelectorAll('th .text-xs')]
    expect(new Set(words.map((word) => word.textContent))).toEqual(
      new Set(['Access', 'Watch', 'Reserve']),
    )
    expect(new Set(words.map((word) => word.className)).size).toBe(1)
    // No colour, weight, icon or badge on any figure.
    for (const cell of section().querySelectorAll('[data-slot="antibiogram-cell"]')) {
      expect(cell.innerHTML).not.toMatch(
        /font-(semibold|bold|medium)|text-(error|warning|success|primary)|bg-/,
      )
    }
    expect(section().querySelector('svg')).toBeNull()
    expect(section().querySelector('[data-slot="badge"]')).toBeNull()
    expect(section().querySelector('b, strong, mark')).toBeNull()
  })
})

describe('D51 on screen (row 28)', () => {
  it('names an antibiotic only in its slots, each slot a reference name, nothing banned outside', () => {
    show(
      amrAntibiogramFixture(
        THIRTY,
        null,
        [
          { code: 'ESCHERICHIA_COLI', firstIsolates: 40, letters: { CIP: [30, 0, 10] } },
          { code: 'STAPHYLOCOCCUS_AUREUS', firstIsolates: 5, letters: { CLI: [5, 0, 0] } },
          { code: 'ENTEROCOCCUS_FAECIUM', firstIsolates: 2 },
        ],
        { unpanelledFirstIsolates: 3, excludedNonUrine: 2 },
      ),
    )
    const root = section()
    const slots = [...root.querySelectorAll('[data-slot="antibiogram-agent-name"]')]
    // A hidden header name per column of a table with organisms and a key line per antibiotic.
    expect(slots.length).toBeGreaterThan(0)
    for (const slot of slots) expect(REFERENCE_NAMES).toContain(slot.textContent)
    const outside = textOutsideAgentNames(root, DASHBOARD_SLOTS)
    expect(d51Hits(outside)).toEqual([])
    // Names only in slots: none outside, clindamycin and oxacillin included.
    expect(namesIn(outside, REFERENCE_NAMES)).toEqual([])
    // The whole text does name antibiotics, so the narrowing is needed and does something.
    expect(root.textContent).toMatch(D51_BANNED)
  })
})

describe('layout (row 30, unit half)', () => {
  it('fixes the table layout and the column widths of the width budget', () => {
    show(defaultAntibiogram(THIRTY, null))
    const table = tableOf('Enterobacterales')
    expect(table).toHaveClass('table-fixed')
    // 160 + 64 + 11 × 72 px = 1016 px (U5 browser review: 72 px antibiotic columns).
    expect(table.style.width).toBe('63.5rem')
    const cols = [...table.querySelectorAll('col')].map((col) => col.style.width)
    expect(cols).toEqual(['10rem', '4rem', ...Array<string>(11).fill('4.5rem')])
    // Each antibiotic column takes 6 px side padding, so 60 px of text, wide enough for "100.0%"
    // (56.1 px measured in the browser). The first-isolates column takes 6 px too, so 52 px of
    // text in its 64 px, wide enough for "isolates" (51.5 px; U5 browser re-check: with 8 px,
    // 48 px of text, the header ran 3.5 px past the figures below it).
    const [, firstIsolates, ...antibiotics] = within(table).getAllByRole('columnheader')
    expect(firstIsolates).toHaveTextContent(/^First isolates$/)
    expect(firstIsolates).toHaveClass('px-1.5', 'whitespace-normal')
    expect(firstIsolates).not.toHaveClass('px-2')
    const firstIsolateCells = table.querySelectorAll('[data-slot="antibiogram-first-isolates"]')
    expect(firstIsolateCells.length).toBeGreaterThan(0)
    for (const cell of firstIsolateCells) {
      expect(cell).toHaveClass('px-1.5')
      expect(cell).not.toHaveClass('px-2')
    }
    for (const header of antibiotics) {
      expect(header).toHaveClass('px-1.5')
      expect(header).not.toHaveClass('px-2')
    }
    for (const cell of table.querySelectorAll('[data-slot="antibiogram-cell"]')) {
      expect(cell).toHaveClass('px-1.5', 'text-right')
    }
  })

  it('top-aligns the organism row header, as every cell is (U5 browser review)', () => {
    show(defaultAntibiogram(THIRTY, null))
    for (const header of within(tableOf('Enterobacterales')).getAllByRole('rowheader')) {
      expect(header).toHaveClass('align-top')
      expect(header).not.toHaveClass('align-bottom')
    }
  })

  it('keeps each key at most as wide as its table (U5 browser review)', () => {
    show(defaultAntibiogram(THIRTY, null))
    const keys = [...section().querySelectorAll<HTMLElement>('[data-slot="antibiogram-key"]')]
    // Enterobacterales 11 columns (63.5rem), P. aeruginosa 4 (32rem), A. baumannii 6 (41rem,
    // no table), S. aureus 7 (45.5rem), the enterococci 4 (32rem).
    expect(keys.map((key) => key.style.maxWidth)).toEqual([
      '63.5rem',
      '32rem',
      '41rem',
      '45.5rem',
      '32rem',
    ])
    expect(keys[0]!.style.maxWidth).toBe(tableOf('Enterobacterales').style.width)
    for (const key of keys) {
      expect(key).toHaveClass('grid-cols-[repeat(auto-fill,minmax(16rem,1fr))]')
      expect(key.className).not.toMatch(/(sm|xl):grid-cols-/)
    }
  })

  it('splits a 14-antibiotic panel 11 + 3, each table at its own width, with exact captions', () => {
    show(
      amrAntibiogramFixture(
        THIRTY,
        null,
        [{ code: 'ESCHERICHIA_COLI', firstIsolates: 50, letters: { LNZ: [50, 0, 0] } }],
        {
          panelAntibiotics: {
            ENTEROBACTERALES: [...culturePanelHints().panels[0]!.antibiotics, 'TZP', 'ERY', 'LNZ'],
          },
        },
      ),
    )
    const first = tableOf('Enterobacterales, antibiotics 1 to 11 of 14')
    const second = tableOf('Enterobacterales, antibiotics 12 to 14 of 14')
    // 160 + 64 + 11 × 72 = 1016 px; 160 + 64 + 3 × 72 = 440 px.
    expect(first.style.width).toBe('63.5rem')
    expect(second.style.width).toBe('27.5rem')
    expect(within(first).getAllByRole('columnheader')).toHaveLength(13)
    expect(within(second).getAllByRole('columnheader').map(headerText)).toEqual([
      'Organism',
      'First isolates',
      'Piperacillin-tazobactam, TZP, Watch',
      'Erythromycin, ERY, Watch',
      'Linezolid, LNZ, Reserve',
    ])
    expect(within(second).getByRole('rowheader')).toHaveTextContent('Escherichia coli')
    expect(within(second).getAllByRole('cell')[3]).toHaveAccessibleName(
      '100.0% susceptible, 50 tested',
    )
  })

  it('is not a tab stop while the table fits; a named, focusable region when it scrolls', async () => {
    show(defaultAntibiogram(THIRTY, null))
    const wrapper = tableOf('Enterobacterales').closest('[data-slot="antibiogram-scroll"]')!
    expect(wrapper).not.toHaveAttribute('tabindex')
    expect(wrapper).not.toHaveAttribute('role')
    expect(wrapper).toHaveClass('overflow-x-auto')
  })

  it('makes a scrolling table a focusable region named by its caption', async () => {
    // A narrow screen: every wrapper is narrower than its table.
    vi.stubGlobal(
      'ResizeObserver',
      class {
        private readonly callback: () => void
        constructor(callback: () => void) {
          this.callback = callback
        }
        observe(element: Element) {
          Object.defineProperty(element, 'scrollWidth', { configurable: true, value: 928 })
          Object.defineProperty(element, 'clientWidth', { configurable: true, value: 700 })
          this.callback()
        }
        disconnect() {}
      },
    )
    show(defaultAntibiogram(THIRTY, null))
    const region = await screen.findByRole('region', { name: 'Enterobacterales' })
    expect(region).toHaveAttribute('tabindex', '0')
    expect(within(region).getByRole('table', { name: 'Enterobacterales' })).toBeInTheDocument()
    await userEvent.setup().tab()
    expect(region).toHaveFocus()
  })

  it('follows its content: a table that grows or shrinks within an unchanged wrapper (U5 review)', () => {
    /*
     * A wrapper always 700 px wide whose content is as wide as its table (the table's width
     * style, in rem of 16 px), as a browser lays it out. The stub reports on observe, as a
     * ResizeObserver does; it never reports a wrapper resize, because there is none.
     */
    const observed: Element[] = []
    vi.stubGlobal(
      'ResizeObserver',
      class {
        private readonly callback: () => void
        constructor(callback: () => void) {
          this.callback = callback
        }
        observe(element: Element) {
          observed.push(element)
          if (element.matches('[data-slot="antibiogram-scroll"]')) {
            Object.defineProperty(element, 'clientWidth', { configurable: true, value: 700 })
            Object.defineProperty(element, 'scrollWidth', {
              configurable: true,
              get: () => parseFloat(element.querySelector('table')!.style.width) * 16,
            })
          }
          this.callback()
        }
        disconnect() {}
      },
    )
    // Only Pseudomonas aeruginosa has organisms: one table, of 4 columns (512 px), then 11
    // (1016 px) with seven older-version columns, then 4 again.
    const figures = [{ code: 'PSEUDOMONAS_AERUGINOSA', firstIsolates: 12 }]
    const narrow = amrAntibiogramFixture(THIRTY, null, figures)
    const wide = amrAntibiogramFixture(THIRTY, null, figures, {
      olderAntibiotics: {
        P_AERUGINOSA: ['AMP', 'OXA', 'CXM', 'GEN', 'AMK', 'NOR', 'SXT'],
      },
    })
    const view = (result: AmrAntibiogramResult) => (
      <AntibiogramSection
        antibiogram={query(result)}
        updating={false}
        requestedPhrase="all facilities"
        requestedRange={rangeLabel(THIRTY)}
        facilityNames={NAMES}
      />
    )
    const wrapper = () =>
      tableOf('Pseudomonas aeruginosa').closest('[data-slot="antibiogram-scroll"]')!
    const expectFits = () => {
      expect(wrapper()).not.toHaveAttribute('role')
      expect(wrapper()).not.toHaveAttribute('aria-label')
      expect(wrapper()).not.toHaveAttribute('tabindex')
    }

    const { rerender } = render(view(narrow))
    expectFits()
    // The table itself is observed, not only its wrapper.
    expect(observed).toContain(tableOf('Pseudomonas aeruginosa'))

    rerender(view(wide))
    expect(tableOf('Pseudomonas aeruginosa').style.width).toBe('63.5rem')
    expect(wrapper()).toHaveAttribute('role', 'region')
    expect(wrapper()).toHaveAccessibleName('Pseudomonas aeruginosa')
    expect(wrapper()).toHaveAttribute('tabindex', '0')

    rerender(view(narrow))
    expect(tableOf('Pseudomonas aeruginosa').style.width).toBe('32rem')
    expectFits()
  })
})

describe('loading, failure and updating', () => {
  it('shows the section title and range while the figures load', () => {
    show(undefined)
    const card = screen.getByRole('region', { name: 'Antibiogram' })
    expect(within(card).getByRole('status')).toHaveTextContent('Loading the tables…')
    expect(plainText(card)).toContain('20 Oct – 18 Nov 2026, all facilities')
    expect(card.querySelector('table')).toBeNull()
  })

  it('says what happened and tries again on request', async () => {
    const antibiogram = show(undefined, {
      error: new ApiError(
        500,
        { title: 'Internal Server Error', detail: 'Something failed.' },
        null,
      ),
    })
    const card = screen.getByRole('region', { name: 'Antibiogram' })
    expect(card).toHaveTextContent('The tables could not be loaded.')
    await userEvent
      .setup()
      .click(within(card).getByRole('button', { name: 'Try again: Antibiogram' }))
    expect(antibiogram.refetch).toHaveBeenCalledTimes(1)
  })

  it('keeps the old figures, named by their own range and facility, while new ones load', () => {
    show(defaultAntibiogram(metricRange('2026-08-21', '2026-11-18', '90d'), 'GPH'), {
      isPlaceholderData: true,
    })
    expect(section()).toHaveAttribute('aria-busy', 'true')
    expect(within(section()).getByRole('status')).toHaveTextContent('Updating the tables…')
    expect(plainText(section().querySelector('[data-slot="antibiogram-scope"]')!)).toBe(
      '21 Aug – 18 Nov 2026, GPH – Georgetown Public Hospital',
    )
  })
})
