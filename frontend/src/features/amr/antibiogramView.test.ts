import { describe, expect, it } from 'vitest'

import type { AmrAntibiogramCell, AmrAntibiogramResult } from '@/api/amr'
import {
  amrAntibiogramFixture,
  antibiogramCell,
  culturePanelHints,
  defaultAntibiogram,
  type AntibiogramFigure,
  type Letters,
} from '@/test/amrBackend'
import { metricRange } from '@/test/dashboardBackend'
import { rangeLabel } from '@/features/dashboard/dashboardView'

import {
  ANTIBIOGRAM_DESCRIPTION,
  ANTIBIOGRAM_HEADING,
  ANTIBIOGRAM_NOTE,
  antibiogramCellText,
  antibiogramEmptyText,
  antibiogramNote,
  antibiogramNoteSentences,
  antibiogramTables,
  AWARE_WORDS,
  columnParts,
  countsForShortRange,
  excludedNonUrineSentence,
  ILLUSTRATIVE_PANEL_LINE,
  MAX_ANTIBIOTIC_COLUMNS,
  shortRangeLine,
  sourcesLine,
  unpanelledSentence,
} from './antibiogramView'

/*
 * The antibiogram's view model (plan S3b.13, "The view on /d/micro"; acceptance rows 25 and
 * 26, view halves): the fixed order whatever the figures, and every text pinned as a literal
 * (the shared case file pins the note's conditional sentences against the PDF from U6a).
 * The panels come from the real current culture form and reference list (the fake backend
 * reads them). Synthetic figures only.
 */

const THIRTY = metricRange('2026-10-20', '2026-11-18', '30d')
/** "20 Oct – 18 Nov 2026" as the page writes it (no-break spaces inside the dates and before the dash). */
const RANGE_TEXT = rangeLabel(THIRTY)

/** One cell with the given letters (not excluded). */
const cell = (letters: Letters): AmrAntibiogramCell => antibiogramCell('CIP', letters, false)

/** A custom range of `days` days ending 18 Nov 2026. */
function rangeOf(days: number) {
  const last = Date.UTC(2026, 10, 18)
  const first = new Date(last - (days - 1) * 86_400_000).toISOString().slice(0, 10)
  return metricRange(first, '2026-11-18', null)
}

describe('the texts (row 26)', () => {
  it('pins the heading, the description, the illustrative line and the sources line', () => {
    expect(ANTIBIOGRAM_HEADING).toBe('Antibiogram')
    expect(ANTIBIOGRAM_DESCRIPTION).toBe(
      "Percent susceptible: of each organism's first isolates tested against an antibiotic, the share recorded S. Each patient's first isolate of an organism in the period counts once, across all specimens (CLSI M39). Intermediate (I) and resistant (R) results are not counted as susceptible. Each cell shows the percentage and, under it, the number of first isolates tested. A percentage needs at least 30 tested first isolates; below that the cell says Too few. Antibiotics are listed in a fixed order by class, not by their figures.",
    )
    expect(ILLUSTRATIVE_PANEL_LINE).toBe(
      'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.',
    )
    // The form's own line is the same text, so screen and form say it alike.
    expect(culturePanelHints().illustrative).toBe(true)
    const result = defaultAntibiogram(THIRTY, null)
    expect(result.illustrativePanel).toBe(true)
    expect(sourcesLine(result)).toBe(
      'Results as recorded, CLSI M100, 36th edition. AWaRe: the WHO grouping of antibiotics into Access, Watch and Reserve (WHO AWaRe classification, 2025), shown as a label.',
    )
    expect(sourcesLine({ breakpoints: null, awareEdition: 'WHO AWaRe classification, 2025' })).toBe(
      'Results as recorded. AWaRe: the WHO grouping of antibiotics into Access, Watch and Reserve (WHO AWaRe classification, 2025), shown as a label.',
    )
  })

  it('writes each cell state as pinned, with its accessible text', () => {
    // 125 of 145: 86.2%; one decimal through the shared formatter.
    expect(antibiogramCellText(cell([125, 5, 15]))).toEqual({
      state: 'PERCENT',
      lines: ['86.2%', '145'],
      accessibleText: '86.2% susceptible, 145 tested',
      muted: false,
    })
    expect(antibiogramCellText(cell([9_999, 0, 0]))).toEqual({
      state: 'PERCENT',
      lines: ['100.0%', '9,999'],
      accessibleText: '100.0% susceptible, 9,999 tested',
      muted: false,
    })
    // 10 S, 10 I and 10 R: 33.3% (I and R are tested, not susceptible).
    expect(antibiogramCellText(cell([10, 10, 10])).lines).toEqual(['33.3%', '30'])
    expect(antibiogramCellText(cell([0, 0, 30])).lines).toEqual(['0.0%', '30'])
    // Under 30: "Too few" over the count; never a percentage, never S, I or R.
    const tooFew = antibiogramCellText(cell([10, 1, 1]))
    expect(tooFew).toEqual({
      state: 'TOO_FEW_ISOLATES',
      lines: ['Too few', '12'],
      accessibleText: 'Too few isolates, 12 tested',
      muted: true,
    })
    expect(antibiogramCellText(cell([29, 0, 0])).lines).toEqual(['Too few', '29'])
    expect(antibiogramCellText(cell([1, 0, 0])).lines).toEqual(['Too few', '1'])
    expect(antibiogramCellText(cell([0, 0, 0]))).toEqual({
      state: 'NO_RESULTS',
      lines: ['No results'],
      accessibleText: 'No results',
      muted: true,
    })
    expect(antibiogramCellText(antibiogramCell('AMP', undefined, true))).toEqual({
      state: 'NOT_ON_PANEL',
      lines: ['–'],
      accessibleText: 'Not on the panel for this organism',
      muted: true,
    })
  })

  it('shows a percentage only when the API gives one', () => {
    const noShare: AmrAntibiogramCell = { ...cell([40, 0, 0]), susceptibleShare: null }
    expect(antibiogramCellText(noShare).lines).toEqual(['Too few', '40'])
    expect(antibiogramCellText(noShare).accessibleText).not.toMatch(/%/)
  })

  it('heads each column with the code and the AWaRe word, the full name read first', () => {
    const [enterobacterales] = antibiogramTables(defaultAntibiogram(THIRTY, null))
    const cip = enterobacterales!.columns.find((entry) => entry.code === 'CIP')!
    expect(cip).toEqual({
      code: 'CIP',
      name: 'Ciprofloxacin',
      aware: 'Watch',
      urineOnly: false,
      accessibleName: 'Ciprofloxacin, CIP, Watch',
    })
    expect(AWARE_WORDS).toEqual({ ACCESS: 'Access', WATCH: 'Watch', RESERVE: 'Reserve' })
  })

  it('writes one key line per antibiotic in panel order, "(urine isolates)" after NIT, NOR and FOS', () => {
    const [enterobacterales] = antibiogramTables(defaultAntibiogram(THIRTY, null))
    expect(enterobacterales!.keyLines.map((line) => line.text)).toEqual([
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
    const fos = enterobacterales!.keyLines.at(-1)!
    expect(fos).toEqual({
      code: 'FOS',
      name: 'Fosfomycin (oral)',
      aware: 'Watch',
      urineOnly: '(urine isolates)',
      text: 'FOS Fosfomycin (oral) Watch (urine isolates)',
    })
  })

  it('pins the note and its conditional sentences as literals', () => {
    expect(ANTIBIOGRAM_NOTE).toBe(
      "A cell's tested count can be lower than the first isolates: some had no result for that antibiotic, and NIT, NOR and FOS count urine isolates only.",
    )
    expect(unpanelledSentence(3)).toBe(
      '3 first isolates of organisms without a panel (for example streptococci and yeasts) are not listed.',
    )
    expect(unpanelledSentence(1)).toBe(
      '1 first isolate of an organism without a panel (for example streptococci and yeasts) is not listed.',
    )
    expect(unpanelledSentence(1_234)).toBe(
      '1,234 first isolates of organisms without a panel (for example streptococci and yeasts) are not listed.',
    )
    expect(unpanelledSentence(0)).toBeNull()
    expect(excludedNonUrineSentence(1)).toBe(
      '1 result for NIT, NOR or FOS on isolates other than urine is not counted.',
    )
    expect(excludedNonUrineSentence(2)).toBe(
      '2 results for NIT, NOR or FOS on isolates other than urine are not counted.',
    )
    expect(excludedNonUrineSentence(0)).toBeNull()
    // 0 adds neither sentence.
    expect(antibiogramNote({ unpanelledFirstIsolates: 0, excludedNonUrine: 0 })).toBe(
      ANTIBIOGRAM_NOTE,
    )
    expect(antibiogramNoteSentences({ unpanelledFirstIsolates: 0, excludedNonUrine: 0 })).toEqual(
      [],
    )
    expect(antibiogramNote({ unpanelledFirstIsolates: 3, excludedNonUrine: 2 })).toBe(
      `${ANTIBIOGRAM_NOTE} 3 first isolates of organisms without a panel (for example streptococci and yeasts) are not listed. 2 results for NIT, NOR or FOS on isolates other than urine are not counted.`,
    )
    expect(antibiogramNote({ unpanelledFirstIsolates: 0, excludedNonUrine: 1 })).toBe(
      `${ANTIBIOGRAM_NOTE} 1 result for NIT, NOR or FOS on isolates other than urine is not counted.`,
    )
  })

  it('writes the empty texts: a group without organisms, and every group empty', () => {
    const tables = antibiogramTables(defaultAntibiogram(THIRTY, null))
    const acinetobacter = tables.find((table) => table.group === 'A_BAUMANNII')!
    expect(acinetobacter.rows).toEqual([])
    expect(RANGE_TEXT.replace(/\u00a0/g, ' ')).toBe('20 Oct – 18 Nov 2026')
    expect(acinetobacter.emptyText).toEqual([
      { text: 'No first isolates of ', italic: false },
      { text: 'Acinetobacter baumannii', italic: true },
      { text: ' complex', italic: false },
      { text: ` in ${RANGE_TEXT}.`, italic: false },
    ])
    // The caption and the key stay.
    expect(acinetobacter.captionText).toBe('Acinetobacter baumannii complex')
    expect(acinetobacter.keyLines.map((line) => line.code)).toEqual([
      'CAZ',
      'IPM',
      'GEN',
      'AMK',
      'CIP',
      'SXT',
    ])
    expect(antibiogramEmptyText(defaultAntibiogram(THIRTY, null))).toBeNull()

    const none = amrAntibiogramFixture(THIRTY, null, [])
    expect(antibiogramEmptyText(none)).toBe(
      `No first isolates of organisms with an antibiotic panel in ${RANGE_TEXT}. Choose another time range.`,
    )
    expect(antibiogramEmptyText(amrAntibiogramFixture(THIRTY, 'GPH', []))).toBe(
      `No first isolates of organisms with an antibiotic panel in ${RANGE_TEXT}. Choose another time range or facility.`,
    )
    // One day reads "on", as the page's other empty texts do.
    const oneDay = metricRange('2026-11-18', '2026-11-18', null)
    expect(antibiogramEmptyText(amrAntibiogramFixture(oneDay, null, []))).toBe(
      `No first isolates of organisms with an antibiotic panel on ${rangeLabel(oneDay)}. Choose another time range.`,
    )
  })

  it('takes the captions from the label parts, italic exactly where they say', () => {
    const tables = antibiogramTables(defaultAntibiogram(THIRTY, null))
    expect(tables.map((table) => table.caption)).toEqual([
      [{ text: 'Enterobacterales', italic: false }],
      [{ text: 'Pseudomonas aeruginosa', italic: true }],
      [
        { text: 'Acinetobacter baumannii', italic: true },
        { text: ' complex', italic: false },
      ],
      [{ text: 'Staphylococcus aureus', italic: true }],
      [
        { text: 'Enterococcus faecalis', italic: true },
        { text: ' and ', italic: false },
        { text: 'E. faecium', italic: true },
      ],
    ])
    expect(tables.map((table) => table.captionText)).toEqual([
      'Enterobacterales',
      'Pseudomonas aeruginosa',
      'Acinetobacter baumannii complex',
      'Staphylococcus aureus',
      'Enterococcus faecalis and E. faecium',
    ])
    expect(tables.every((table) => table.captionSuffix == null)).toBe(true)
  })
})

describe('the short-range line (row 26)', () => {
  /** Every E. coli cell under 30 tested (more than half of the cells with a result). */
  const mostlyTooFew = (days: number) =>
    amrAntibiogramFixture(rangeOf(days), null, [
      { code: 'ESCHERICHIA_COLI', firstIsolates: 20, letters: { AMP: [5, 0, 5], CIP: [9, 0, 1] } },
    ])

  it('suggests 90 days below 90, a longer custom range from 90, nothing from 359', () => {
    expect(rangeOf(89).days).toBe(89)
    expect(shortRangeLine(mostlyTooFew(89))).toBe(
      'Most cells have fewer than 30 tested first isolates. Choose 90 days or a longer custom range.',
    )
    expect(shortRangeLine(mostlyTooFew(7))).toBe(
      'Most cells have fewer than 30 tested first isolates. Choose 90 days or a longer custom range.',
    )
    for (const days of [90, 358]) {
      expect(shortRangeLine(mostlyTooFew(days))).toBe(
        'Most cells have fewer than 30 tested first isolates. Choose a longer custom range (up to 366 days).',
      )
    }
    for (const days of [359, 366]) {
      expect(shortRangeLine(mostlyTooFew(days))).toBe(
        'Most cells have fewer than 30 tested first isolates.',
      )
    }
  })

  it('shows only when more than half of the cells with a result are under 30', () => {
    // Two cells with a result: one too few, one with a share; half is not more than half.
    const half = amrAntibiogramFixture(THIRTY, null, [
      { code: 'ESCHERICHIA_COLI', firstIsolates: 40, letters: { AMP: [5, 0, 5], CIP: [30, 0, 5] } },
    ])
    expect(shortRangeLine(half)).toBeNull()
    // Cells without a result, and excluded cells with no letters, do not count either way.
    const twoOfThree = amrAntibiogramFixture(THIRTY, null, [
      {
        code: 'ESCHERICHIA_COLI',
        firstIsolates: 40,
        letters: { AMP: [5, 0, 5], CXM: [3, 0, 0], CIP: [30, 0, 5] },
      },
      { code: 'KLEBSIELLA_PNEUMONIAE', firstIsolates: 1 },
    ])
    expect(shortRangeLine(twoOfThree)).toMatch(/^Most cells have fewer than 30/)
    // Nothing tested at all: no line (the tables say there are no results).
    expect(
      shortRangeLine(
        amrAntibiogramFixture(THIRTY, null, [{ code: 'ESCHERICHIA_COLI', firstIsolates: 5 }]),
      ),
    ).toBeNull()
    expect(shortRangeLine(amrAntibiogramFixture(THIRTY, null, []))).toBeNull()
  })

  it('leaves an excluded cell out either way, whatever counts it carries (U5 review)', () => {
    /*
     * The line describes what the reader sees, so it counts only the cells that show a figure
     * or "Too few" (decided by the main session after the U5 review). The API keeps the counts
     * in an excluded cell (AmrFigures.cell), but the page shows only the dash there, so such a
     * cell counts in neither the too-few cells nor the cells counted.
     */
    const klebsiella = (letters: Record<string, Letters>) =>
      amrAntibiogramFixture(THIRTY, null, [
        { code: 'KLEBSIELLA_PNEUMONIAE', firstIsolates: 40, letters },
      ])
    const cells = (result: AmrAntibiogramResult) => result.panels[0]!.organisms[0]!.cells
    const cell = (result: AmrAntibiogramResult, code: string) =>
      cells(result).find((entry) => entry.antibiotic === code)!

    // One too few and an excluded cell with 5 letters: the excluded cell is left out, so one
    // of one is too few and the line shows (counted among the cells, it would have been one of
    // two, not more than half, and no line).
    const oneTooFew = klebsiella({ CIP: [5, 0, 5], AMP: [3, 0, 2] })
    expect(cell(oneTooFew, 'AMP')).toMatchObject({
      state: 'NOT_ON_PANEL',
      tested: 5,
      susceptibleShare: null,
    })
    expect(countsForShortRange(cell(oneTooFew, 'AMP'))).toBe(false)
    expect(countsForShortRange(cell(oneTooFew, 'CIP'))).toBe(true)
    expect(shortRangeLine(oneTooFew)).toBe(
      'Most cells have fewer than 30 tested first isolates. Choose 90 days or a longer custom range.',
    )
    // The same answer without the excluded letters gives the same line.
    expect(shortRangeLine(klebsiella({ CIP: [5, 0, 5] }))).toBe(shortRangeLine(oneTooFew))

    // Two too few, one share and two excluded cells with letters: two of three are too few, so
    // the line shows (counted among the cells it would have been two of five, and no line).
    const twoOfThree = klebsiella({
      CIP: [5, 0, 5],
      GEN: [4, 0, 0],
      CAZ: [30, 0, 5],
      AMP: [40, 0, 0],
      FOS: [40, 0, 0],
    })
    expect(cell(twoOfThree, 'FOS').state).toBe('NOT_ON_PANEL')
    expect(shortRangeLine(twoOfThree)).toMatch(/^Most cells have fewer/)

    // One too few and one share, with an excluded cell: one of two, not more than half.
    expect(
      shortRangeLine(klebsiella({ CIP: [5, 0, 5], CAZ: [30, 0, 5], AMP: [3, 0, 2] })),
    ).toBeNull()

    // Only excluded cells carry letters: nothing counts, no line.
    expect(shortRangeLine(klebsiella({ AMP: [3, 0, 2], FOS: [1, 0, 0] }))).toBeNull()
    expect(countsForShortRange(antibiogramCell('CIP', undefined, false))).toBe(false)
  })
})

describe('the fake backend follows AmrFigures.cell (U5 review)', () => {
  it('keeps the recorded counts in every state; only a PERCENT cell has a share', () => {
    expect(antibiogramCell('AMP', [31, 2, 7], true)).toEqual({
      antibiotic: 'AMP',
      state: 'NOT_ON_PANEL',
      tested: 40,
      susceptible: 31,
      intermediate: 2,
      resistant: 7,
      susceptibleShare: null,
    })
    expect(antibiogramCell('AMP', undefined, true)).toMatchObject({
      state: 'NOT_ON_PANEL',
      tested: 0,
    })
    expect(antibiogramCell('CIP', undefined, false)).toEqual({
      antibiotic: 'CIP',
      state: 'NO_RESULTS',
      tested: 0,
      susceptible: 0,
      intermediate: 0,
      resistant: 0,
      susceptibleShare: null,
    })
    expect(antibiogramCell('CIP', [10, 9, 10], false)).toEqual({
      antibiotic: 'CIP',
      state: 'TOO_FEW_ISOLATES',
      tested: 29,
      susceptible: 10,
      intermediate: 9,
      resistant: 10,
      susceptibleShare: null,
    })
    expect(antibiogramCell('CIP', [10, 10, 10], false)).toEqual({
      antibiotic: 'CIP',
      state: 'PERCENT',
      tested: 30,
      susceptible: 10,
      intermediate: 10,
      resistant: 10,
      susceptibleShare: 10 / 30,
    })
    // The fixture passes an excluded code's letters through to its cell.
    const result = amrAntibiogramFixture(THIRTY, null, [
      { code: 'KLEBSIELLA_PNEUMONIAE', firstIsolates: 40, letters: { FOS: [1, 0, 2] } },
    ])
    const fos = result.panels[0]!.organisms[0]!.cells.find((entry) => entry.antibiotic === 'FOS')!
    expect(fos).toMatchObject({ state: 'NOT_ON_PANEL', tested: 3, susceptible: 1, resistant: 2 })
    // The page shows none of those counts.
    expect(antibiogramCellText(fos)).toEqual({
      state: 'NOT_ON_PANEL',
      lines: ['–'],
      accessibleText: 'Not on the panel for this organism',
      muted: true,
    })
  })
})

describe('the fixed order (row 25)', () => {
  const codes = culturePanelHints().panels[0]!.antibiotics

  /** E. coli and K. pneumoniae with shares rising (or falling) along the panel. */
  function fixture(direction: 'ascending' | 'descending'): AmrAntibiogramResult {
    const letters = (offset: number) =>
      Object.fromEntries(
        codes.map((code, index) => {
          const step = direction === 'ascending' ? index : codes.length - 1 - index
          const susceptible = 30 + step * 5 + offset
          return [code, [susceptible, 0, 100 - susceptible] as Letters]
        }),
      )
    const figures: AntibiogramFigure[] = [
      // Given in the other order, and K. pneumoniae with more first isolates: neither sorts.
      { code: 'KLEBSIELLA_PNEUMONIAE', firstIsolates: 300, letters: letters(10) },
      { code: 'ESCHERICHIA_COLI', firstIsolates: 120, letters: letters(0) },
    ]
    return amrAntibiogramFixture(THIRTY, null, figures)
  }

  it('keeps the API order of tables, rows and columns whatever the figures', () => {
    const ascending = antibiogramTables(fixture('ascending'))
    const descending = antibiogramTables(fixture('descending'))
    const order = (tables: typeof ascending) =>
      tables.map((table) => ({
        group: table.group,
        columns: table.columns.map((entry) => entry.code),
        rows: table.rows.map((row) => row.code),
        key: table.keyLines.map((line) => line.code),
      }))
    expect(order(ascending)).toEqual(order(descending))
    const [enterobacterales] = ascending
    expect(enterobacterales!.columns.map((entry) => entry.code)).toEqual(codes)
    // The form's organism order: E. coli before K. pneumoniae.
    expect(enterobacterales!.rows.map((row) => row.code)).toEqual([
      'ESCHERICHIA_COLI',
      'KLEBSIELLA_PNEUMONIAE',
    ])
    expect(ascending.map((table) => table.group)).toEqual([
      'ENTEROBACTERALES',
      'P_AERUGINOSA',
      'A_BAUMANNII',
      'S_AUREUS',
      'E_FAECALIS_FAECIUM',
    ])
    // The figures did differ.
    expect(enterobacterales!.rows[0]!.cells[0]!.lines).not.toEqual(
      antibiogramTables(fixture('descending'))[0]!.rows[0]!.cells[0]!.lines,
    )
  })

  it('places each figure under its own column, the exclusions as not on the panel', () => {
    const [enterobacterales] = antibiogramTables(defaultAntibiogram(THIRTY, null))
    const row = (code: string) => enterobacterales!.rows.find((entry) => entry.code === code)!
    const coli = row('ESCHERICHIA_COLI')
    expect(coli.name).toBe('Escherichia coli')
    expect(coli.firstIsolates).toBe('40')
    expect(coli.cells.map((entry) => [entry.antibiotic, ...entry.lines])).toEqual([
      ['AMP', '41.7%', '36'],
      ['CXM', '81.1%', '37'],
      ['CAZ', '94.7%', '38'],
      ['IPM', '100.0%', '38'],
      ['GEN', '86.8%', '38'],
      ['AMK', '100.0%', '37'],
      ['CIP', '68.4%', '38'],
      ['NOR', 'Too few', '26'],
      ['SXT', '57.9%', '38'],
      ['NIT', 'Too few', '25'],
      ['FOS', 'No results'],
    ])
    const klebsiella = row('KLEBSIELLA_PNEUMONIAE')
    expect(klebsiella.cells.find((entry) => entry.antibiotic === 'AMP')!.state).toBe('NOT_ON_PANEL')
    expect(klebsiella.cells.find((entry) => entry.antibiotic === 'FOS')!.lines).toEqual(['–'])
    // A missing cell reads "No results", never a figure from another column.
    const result = defaultAntibiogram(THIRTY, null)
    const gap = structuredClone(result)
    gap.panels[0]!.organisms[0]!.cells = gap.panels[0]!.organisms[0]!.cells.filter(
      (entry) => entry.antibiotic !== 'CIP',
    )
    const gapRow = antibiogramTables(gap)[0]!.rows[0]!
    expect(gapRow.cells.map((entry) => entry.antibiotic)).toEqual(codes)
    expect(gapRow.cells.find((entry) => entry.antibiotic === 'CIP')!.lines).toEqual(['No results'])
  })

  it('appends an older version’s antibiotic after the panel, in reference order', () => {
    const result = amrAntibiogramFixture(
      THIRTY,
      null,
      [{ code: 'STAPHYLOCOCCUS_AUREUS', firstIsolates: 4 }],
      { olderAntibiotics: { S_AUREUS: ['GEN', 'AMP'] } },
    )
    const aureus = antibiogramTables(result).find((table) => table.group === 'S_AUREUS')!
    expect(aureus.columns.map((entry) => entry.code)).toEqual([
      'OXA',
      'CIP',
      'SXT',
      'ERY',
      'CLI',
      'VAN',
      'LNZ',
      'AMP',
      'GEN',
    ])
    expect(aureus.keyLines.at(-1)!.text).toBe('GEN Gentamicin Access')
    expect(aureus.rows[0]!.cells.at(-1)!.lines).toEqual(['No results'])
  })
})

describe('the 11-column split (U5 browser review; was 12)', () => {
  it('splits at most 11 antibiotic columns per table, in panel order', () => {
    expect(MAX_ANTIBIOTIC_COLUMNS).toBe(11)
    expect(columnParts(4)).toEqual([[0, 4]])
    expect(columnParts(11)).toEqual([[0, 11]])
    expect(columnParts(12)).toEqual([
      [0, 11],
      [11, 12],
    ])
    expect(columnParts(13)).toEqual([
      [0, 11],
      [11, 13],
    ])
    expect(columnParts(14)).toEqual([
      [0, 11],
      [11, 14],
    ])
    expect(columnParts(25)).toEqual([
      [0, 11],
      [11, 22],
      [22, 25],
    ])
  })

  /** Enterobacterales with its own 11 antibiotics and the given extra codes, in that order. */
  const widened = (extra: string[], figures: AntibiogramFigure[]) =>
    amrAntibiogramFixture(THIRTY, 'GPH', figures, {
      panelAntibiotics: {
        ENTEROBACTERALES: [...culturePanelHints().panels[0]!.antibiotics, ...extra],
      },
    })
  const coli = [{ code: 'ESCHERICHIA_COLI', firstIsolates: 50 }]

  it('captions a 12-column panel 11 + 1 and a 13-column panel 11 + 2', () => {
    const parts = (extra: string[]) =>
      antibiogramTables(widened(extra, coli))
        .filter((table) => table.group === 'ENTEROBACTERALES')
        .map((table) => table.captionText)
    expect(parts(['TZP'])).toEqual([
      'Enterobacterales, antibiotics 1 to 11 of 12',
      'Enterobacterales, antibiotic 12 of 12',
    ])
    expect(parts(['TZP', 'ERY'])).toEqual([
      'Enterobacterales, antibiotics 1 to 11 of 13',
      'Enterobacterales, antibiotics 12 to 13 of 13',
    ])
    // The plan's own panel (11) is never split.
    expect(parts([])).toEqual(['Enterobacterales'])
  })

  /** Enterobacterales with 14 antibiotics: its own 11 and three more, in reference order. */
  const fourteen = (figures: AntibiogramFigure[]) =>
    amrAntibiogramFixture(THIRTY, 'GPH', figures, {
      panelAntibiotics: {
        ENTEROBACTERALES: [...culturePanelHints().panels[0]!.antibiotics, 'TZP', 'ERY', 'LNZ'],
      },
    })

  it('splits a 14-antibiotic panel 11 + 3 with exact captions, keys and cells', () => {
    const tables = antibiogramTables(
      fourteen([
        {
          code: 'ESCHERICHIA_COLI',
          firstIsolates: 50,
          letters: { AMP: [20, 0, 20], LNZ: [31, 0, 0] },
        },
      ]),
    ).filter((table) => table.group === 'ENTEROBACTERALES')
    expect(tables.map((table) => table.columns.length)).toEqual([11, 3])
    expect(tables.map((table) => table.captionText)).toEqual([
      'Enterobacterales, antibiotics 1 to 11 of 14',
      'Enterobacterales, antibiotics 12 to 14 of 14',
    ])
    expect(tables.map((table) => table.captionSuffix)).toEqual([
      ', antibiotics 1 to 11 of 14',
      ', antibiotics 12 to 14 of 14',
    ])
    expect(tables.map((table) => table.id)).toEqual(['ENTEROBACTERALES-1', 'ENTEROBACTERALES-2'])
    expect(tables[1]!.columns.map((entry) => entry.code)).toEqual(['TZP', 'ERY', 'LNZ'])
    expect(tables[1]!.keyLines.map((line) => line.code)).toEqual(['TZP', 'ERY', 'LNZ'])
    // Each part repeats the organism and its first isolates.
    expect(tables.map((table) => table.rows.map((row) => [row.name, row.firstIsolates]))).toEqual([
      [['Escherichia coli', '50']],
      [['Escherichia coli', '50']],
    ])
    expect(tables[0]!.rows[0]!.cells[0]!.lines).toEqual(['50.0%', '40'])
    expect(tables[1]!.rows[0]!.cells[2]!.lines).toEqual(['100.0%', '31'])
  })

  it('keeps one table for a group with no organisms, whatever its size', () => {
    const tables = antibiogramTables(fourteen([])).filter(
      (table) => table.group === 'ENTEROBACTERALES',
    )
    expect(tables).toHaveLength(1)
    expect(tables[0]!.captionText).toBe('Enterobacterales')
    expect(tables[0]!.keyLines).toHaveLength(14)
  })
})
