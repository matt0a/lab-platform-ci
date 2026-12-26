import type {
  AmrAntibiogramAntibiotic,
  AmrAntibiogramCell,
  AmrAntibiogramLabelPart,
  AmrAntibiogramPanel,
  AmrAntibiogramResult,
} from '@/api/amr'
import { rangeLabel } from '@/features/dashboard/dashboardView'
import { URINE_ONLY_TEXT } from '@/features/forms/groupText'
import { formatNumber, formatPercent, inPeriod } from '@/lib/format'
import { MAX_CUSTOM_DAYS } from '@/lib/timeRange'

import { NEAR_LONGEST_DAYS } from './amrChartSpecs'
import { emptyHint } from './amrView'

/*
 * The antibiogram on `/d/micro` (plan S3b.13, "The view on /d/micro"), as pure functions of
 * `GET /metrics/amr.antibiogram`, so every text and state is tested without rendering. This
 * module is also the reference the PDF's page 3 is checked against (`pdfParity.test.tsx`,
 * from U6a): the cell texts and the note's conditional sentences are written here once.
 *
 * Figures only (D51, D71, D73, D75): tables, rows and columns keep the API's fixed order
 * (the form's panels and organisms, the reference list's antibiotics), never sorted or
 * ranked; nothing here depends on a figure except the text of its own cell. A cell under the
 * minimum says "Too few" with the number tested, never a percentage and never S, I or R
 * counts. Antibiotic names are passed through from the API for their name slots only.
 */

/** The section's heading (h2). */
export const ANTIBIOGRAM_HEADING = 'Antibiogram'

/** What the figures are and how they are counted (pinned). */
export const ANTIBIOGRAM_DESCRIPTION =
  "Percent susceptible: of each organism's first isolates tested against an antibiotic, the share recorded S. Each patient's first isolate of an organism in the period counts once, across all specimens (CLSI M39). Intermediate (I) and resistant (R) results are not counted as susceptible. Each cell shows the percentage and, under it, the number of first isolates tested. A percentage needs at least 30 tested first isolates; below that the cell says Too few. Antibiotics are listed in a fixed order by class, not by their figures."

/** Under the description while the API marks the panel as illustrative (pinned, as on the form). */
export const ILLUSTRATIVE_PANEL_LINE =
  'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.'

/**
 * Where the letters and the AWaRe groups come from: "Results as recorded, CLSI M100, 36th
 * edition. AWaRe: the WHO grouping of antibiotics into Access, Watch and Reserve (WHO AWaRe
 * classification, 2025), shown as a label." Without a breakpoint edition (a form with no
 * panels) the first sentence ends after "recorded".
 */
export function sourcesLine(result: Pick<AmrAntibiogramResult, 'breakpoints' | 'awareEdition'>) {
  const recorded =
    result.breakpoints == null
      ? 'Results as recorded.'
      : `Results as recorded, ${result.breakpoints}.`
  return `${recorded} AWaRe: the WHO grouping of antibiotics into Access, Watch and Reserve (${result.awareEdition}), shown as a label.`
}

/** The organism column's header (shared with the PDF: the case file's `fixedText` cases). */
export const ORGANISM_HEADER = 'Organism'

/** The first-isolates column's header (shared with the PDF). */
export const FIRST_ISOLATES_HEADER = 'First isolates'

/** The AWaRe group as a plain, neutral word: never a colour, an order or an emphasis. */
export const AWARE_WORDS: Readonly<Record<AmrAntibiogramAntibiotic['awareGroup'], string>> = {
  ACCESS: 'Access',
  WATCH: 'Watch',
  RESERVE: 'Reserve',
}

/**
 * At most this many antibiotic columns per table; a larger panel is split, in panel order. The
 * PDF's page 3 has the same limit (U5 browser review, decided by the main session; was 12).
 */
export const MAX_ANTIBIOTIC_COLUMNS = 11

/*
 * Column widths (plan S3b.13, "Width budget at 1366"; changed after the U5 browser review), in
 * rem of 16 px, with a fixed table layout: Organism 160 px (an italic name may wrap to two
 * lines), First isolates 64 px with 6 px side padding (FIRST_ISOLATES_CELL_PADDING; its header
 * wraps to two lines), each antibiotic 72 px with
 * 6 px side padding (ANTIBIOTIC_CELL_PADDING), so 60 px of text. "100.0%" measured 56.1 px in
 * the browser, wider than the plan's 48 px (and its 66 px fallback's 50 px). Eleven antibiotics
 * need 160 + 64 + 11 × 72 = 1016 px, within the about 1044 px a bordered card leaves at 1366.
 */
export const ORGANISM_COLUMN_REM = 10
export const FIRST_ISOLATES_COLUMN_REM = 4
export const ANTIBIOTIC_COLUMN_REM = 4.5

/** An antibiotic header's and cell's side padding: 6 px each side of 72 px leaves 60 px. */
export const ANTIBIOTIC_CELL_PADDING = 'px-1.5'

/**
 * The first-isolates header's and cells' side padding: 6 px each side of 64 px leaves 52 px, so
 * the header's second line, "isolates" (51.5 px in the browser), stays over the figures below it
 * (U5 browser re-check: with 8 px it ran 3.5 px past them).
 */
export const FIRST_ISOLATES_CELL_PADDING = 'px-1.5'

/** A table's whole width for `antibiotics` columns, in rem: 63.5 for 11 (1016 px). */
export function antibiogramTableWidthRem(antibiotics: number): number {
  return ORGANISM_COLUMN_REM + FIRST_ISOLATES_COLUMN_REM + antibiotics * ANTIBIOTIC_COLUMN_REM
}

/** The cell texts under the 30 rule (plan: "Too few" over the count). */
export const TOO_FEW_TEXT = 'Too few'
export const NO_RESULTS_TEXT = 'No results'
/** U+2013 EN DASH: an antibiotic not reported for the organism. */
export const NOT_ON_PANEL_TEXT = '–'
export const NOT_ON_PANEL_HIDDEN = 'Not on the panel for this organism'

/** One cell as shown: one or two visible lines, what a screen reader hears, and its tone. */
export interface AntibiogramCellText {
  state: AmrAntibiogramCell['state']
  /** The first line (the percentage, "Too few", "No results" or the dash), then the count. */
  lines: readonly [string] | readonly [string, string]
  /** "86.2% susceptible, 146 tested", "Too few isolates, 12 tested". */
  accessibleText: string
  /** Muted text: every state but a percentage. One tone for every percentage. */
  muted: boolean
}

/**
 * One cell's text, from the API's state and figures only. A percentage only when the API
 * gives one (`susceptibleShare`); a PERCENT cell without one reads as too few (it cannot
 * happen: the API never gives a share under its minimum).
 */
export function antibiogramCellText(cell: AmrAntibiogramCell): AntibiogramCellText {
  const tested = formatNumber(cell.tested)
  switch (cell.state) {
    case 'NOT_ON_PANEL':
      return {
        state: cell.state,
        lines: [NOT_ON_PANEL_TEXT],
        accessibleText: NOT_ON_PANEL_HIDDEN,
        muted: true,
      }
    case 'NO_RESULTS':
      return {
        state: cell.state,
        lines: [NO_RESULTS_TEXT],
        accessibleText: NO_RESULTS_TEXT,
        muted: true,
      }
    case 'PERCENT':
      if (cell.susceptibleShare != null) {
        const percent = formatPercent(cell.susceptibleShare)
        return {
          state: cell.state,
          lines: [percent, tested],
          accessibleText: `${percent} susceptible, ${tested} tested`,
          muted: false,
        }
      }
      return tooFew(cell, tested)
    case 'TOO_FEW_ISOLATES':
      return tooFew(cell, tested)
  }
}

function tooFew(cell: AmrAntibiogramCell, tested: string): AntibiogramCellText {
  return {
    state: cell.state,
    lines: [TOO_FEW_TEXT, tested],
    accessibleText: `Too few isolates, ${tested} tested`,
    muted: true,
  }
}

/** One antibiotic column's header: the code, then the AWaRe word; the full name read first. */
export interface AntibiogramColumn {
  code: string
  /** The reference list's name, from the API, for the hidden name slot. */
  name: string
  aware: string
  urineOnly: boolean
  /** "Ciprofloxacin, CIP, Watch". */
  accessibleName: string
}

/** One line of a table's key: "CIP Ciprofloxacin Watch", "(urine isolates)" after NIT, NOR, FOS. */
export interface AntibiogramKeyLine {
  code: string
  name: string
  aware: string
  /** "(urine isolates)" for an antibiotic counted on urine isolates only; else null. */
  urineOnly: string | null
  /** The line as read: "NIT Nitrofurantoin Access (urine isolates)". */
  text: string
}

export interface AntibiogramRow {
  code: string
  /** The organism's name from the API (its label in the current form). */
  name: string
  firstIsolates: string
  cells: (AntibiogramCellText & { antibiotic: string })[]
}

/** A run of caption or sentence text, italic exactly where the API's label parts say. */
export type TextRun = AmrAntibiogramLabelPart

/** One table: a panel, or a part of one with more than MAX_ANTIBIOTIC_COLUMNS antibiotics. */
export interface AntibiogramTable {
  /** Unique on the page: "ENTEROBACTERALES-1". */
  id: string
  group: string
  /** The group label's runs, drawn as given (never re-italicised by guesswork). */
  caption: readonly TextRun[]
  /** ", antibiotics 1 to 12 of 14" for a split panel; else null. */
  captionSuffix: string | null
  /** The caption as plain text (runs joined, then the suffix), for accessible names. */
  captionText: string
  columns: AntibiogramColumn[]
  /** The group's organisms in the API's (the form's) order; empty for a group with none. */
  rows: AntibiogramRow[]
  keyLines: AntibiogramKeyLine[]
  /** "No first isolates of <group> in <range>." as runs, for a group with no organisms; else null. */
  emptyText: readonly TextRun[] | null
}

const column = (antibiotic: AmrAntibiogramAntibiotic): AntibiogramColumn => {
  const aware = AWARE_WORDS[antibiotic.awareGroup]
  return {
    code: antibiotic.code,
    name: antibiotic.name,
    aware,
    urineOnly: antibiotic.urineOnly,
    accessibleName: `${antibiotic.name}, ${antibiotic.code}, ${aware}`,
  }
}

const keyLine = (antibiotic: AmrAntibiogramAntibiotic): AntibiogramKeyLine => {
  const aware = AWARE_WORDS[antibiotic.awareGroup]
  const urineOnly = antibiotic.urineOnly ? URINE_ONLY_TEXT : null
  return {
    code: antibiotic.code,
    name: antibiotic.name,
    aware,
    urineOnly,
    text: [antibiotic.code, antibiotic.name, aware, urineOnly].filter(Boolean).join(' '),
  }
}

/** The column ranges of a panel of `count` antibiotics: [0, 12), [12, 14) for 14. */
export function columnParts(count: number): [number, number][] {
  const parts: [number, number][] = []
  for (let start = 0; start < count; start += MAX_ANTIBIOTIC_COLUMNS) {
    parts.push([start, Math.min(count, start + MAX_ANTIBIOTIC_COLUMNS)])
  }
  return parts
}

/** ", antibiotics 1 to 12 of 14"; ", antibiotic 13 of 13" for a part of one. */
function partSuffix([start, end]: [number, number], count: number): string {
  return end - start === 1
    ? `, antibiotic ${end} of ${count}`
    : `, antibiotics ${start + 1} to ${end} of ${count}`
}

const plain = (text: string): TextRun => ({ text, italic: false })

/** "No first isolates of Enterobacterales in 20 Oct – 18 Nov 2026.", italics as the label says. */
export function groupEmptyText(
  panel: Pick<AmrAntibiogramPanel, 'labelParts'>,
  range: AmrAntibiogramResult['range'],
): TextRun[] {
  return [
    plain('No first isolates of '),
    ...panel.labelParts,
    plain(` ${inPeriod(rangeLabel(range))}.`),
  ]
}

/** No cell of a row is missing: a column the API gave no cell for reads "No results". */
function cellFor(cells: readonly AmrAntibiogramCell[], code: string): AmrAntibiogramCell {
  return (
    cells.find((cell) => cell.antibiotic === code) ?? {
      antibiotic: code,
      state: 'NO_RESULTS',
      tested: 0,
      susceptible: 0,
      intermediate: 0,
      resistant: 0,
      susceptibleShare: null,
    }
  )
}

/**
 * The tables, in the API's panel order; a panel with more than MAX_ANTIBIOTIC_COLUMNS
 * antibiotics becomes consecutive tables of at most that many, in panel order, each with the
 * organism and first-isolate columns and its own key. Rows and columns keep the API's order.
 */
export function antibiogramTables(result: AmrAntibiogramResult): AntibiogramTable[] {
  return result.panels.flatMap((panel): AntibiogramTable[] => {
    const label = panel.labelParts.map((part) => part.text).join('')
    const count = panel.antibiotics.length
    if (panel.organisms.length === 0) {
      // No rows: the caption and the key stay; the body says there is nothing (no split).
      return [
        {
          id: `${panel.group}-1`,
          group: panel.group,
          caption: panel.labelParts,
          captionSuffix: null,
          captionText: label,
          columns: panel.antibiotics.map(column),
          rows: [],
          keyLines: panel.antibiotics.map(keyLine),
          emptyText: groupEmptyText(panel, result.range),
        },
      ]
    }
    const parts = columnParts(count)
    return parts.map(([start, end], index) => {
      const antibiotics = panel.antibiotics.slice(start, end)
      const suffix = parts.length > 1 ? partSuffix([start, end], count) : null
      return {
        id: `${panel.group}-${index + 1}`,
        group: panel.group,
        caption: panel.labelParts,
        captionSuffix: suffix,
        captionText: `${label}${suffix ?? ''}`,
        columns: antibiotics.map(column),
        rows: panel.organisms.map((organism) => ({
          code: organism.code,
          name: organism.name,
          firstIsolates: formatNumber(organism.firstIsolates),
          cells: antibiotics.map((antibiotic) => ({
            antibiotic: antibiotic.code,
            ...antibiogramCellText(cellFor(organism.cells, antibiotic.code)),
          })),
        })),
        keyLines: antibiotics.map(keyLine),
        emptyText: null,
      }
    })
  })
}

/** True when no panel has an organism (or there is no panel): one empty text replaces the tables. */
export function noOrganismsAtAll(result: AmrAntibiogramResult): boolean {
  return result.panels.every((panel) => panel.organisms.length === 0)
}

/**
 * "No first isolates of organisms with an antibiotic panel in <range>. Choose another time
 * range." ("… time range or facility." with a facility chosen); null when a panel has organisms.
 */
export function antibiogramEmptyText(result: AmrAntibiogramResult): string | null {
  if (!noOrganismsAtAll(result)) return null
  return `No first isolates of organisms with an antibiotic panel ${inPeriod(rangeLabel(result.range))}. ${emptyHint(result.facility != null)}`
}

/** Always the start of the note under the last table (pinned). */
export const ANTIBIOGRAM_NOTE =
  "A cell's tested count can be lower than the first isolates: some had no result for that antibiotic, and NIT, NOR and FOS count urine isolates only."

/**
 * First isolates of organisms without a panel, which are not listed: "3 first isolates of
 * organisms without a panel (for example streptococci and yeasts) are not listed."; the
 * singular for 1; null for 0.
 */
export function unpanelledSentence(count: number): string | null {
  if (count <= 0) return null
  return count === 1
    ? '1 first isolate of an organism without a panel (for example streptococci and yeasts) is not listed.'
    : `${formatNumber(count)} first isolates of organisms without a panel (for example streptococci and yeasts) are not listed.`
}

/**
 * Letters for the urine-only antibiotics on isolates of other specimens, which are not
 * counted: "1 result for NIT, NOR or FOS on isolates other than urine is not counted.", "2
 * results … are not counted."; null for 0.
 */
export function excludedNonUrineSentence(count: number): string | null {
  if (count <= 0) return null
  return count === 1
    ? '1 result for NIT, NOR or FOS on isolates other than urine is not counted.'
    : `${formatNumber(count)} results for NIT, NOR or FOS on isolates other than urine are not counted.`
}

/** The note's conditional sentences, in order: the unpanelled one, then the not-counted one. */
export function antibiogramNoteSentences(
  result: Pick<AmrAntibiogramResult, 'unpanelledFirstIsolates' | 'excludedNonUrine'>,
): string[] {
  return [
    unpanelledSentence(result.unpanelledFirstIsolates),
    excludedNonUrineSentence(result.excludedNonUrine),
  ].filter((sentence): sentence is string => sentence != null)
}

/** The note under the last table: ANTIBIOGRAM_NOTE, then the conditional sentences. */
export function antibiogramNote(
  result: Pick<AmrAntibiogramResult, 'unpanelledFirstIsolates' | 'excludedNonUrine'>,
): string {
  return [ANTIBIOGRAM_NOTE, ...antibiogramNoteSentences(result)].join(' ')
}

const MOSTLY_TOO_FEW = 'Most cells have fewer than 30 tested first isolates.'

/**
 * The cells the short-range line counts: those that show a figure or "Too few" (something
 * tested, on the panel). A NOT_ON_PANEL cell shows only the dash, so it counts neither way,
 * whatever counts the API keeps in it (U5 review, decided by the main session).
 */
export function countsForShortRange(cell: AmrAntibiogramCell): boolean {
  return cell.state !== 'NOT_ON_PANEL' && cell.tested > 0
}

/**
 * Shown above the first table when more than half of the cells that show a figure or "Too
 * few" (countsForShortRange) are under the minimum (D65): what to do, never a shorter range and never "this year" (early in
 * the year it can be shorter). Below 90 days: "Choose 90 days or a longer custom range."; from
 * 90 days: "Choose a longer custom range (up to 366 days)."; within a week of the longest
 * custom range (from 359 days): no suggestion. Null otherwise.
 */
export function shortRangeLine(result: AmrAntibiogramResult): string | null {
  const cells = result.panels.flatMap((panel) =>
    panel.organisms.flatMap((organism) => organism.cells.filter(countsForShortRange)),
  )
  const tooFew = cells.filter((cell) => cell.state === 'TOO_FEW_ISOLATES').length
  if (cells.length === 0 || tooFew * 2 <= cells.length) return null
  const days = result.range.days
  if (days >= MAX_CUSTOM_DAYS - NEAR_LONGEST_DAYS) return MOSTLY_TOO_FEW
  return days < 90
    ? `${MOSTLY_TOO_FEW} Choose 90 days or a longer custom range.`
    : `${MOSTLY_TOO_FEW} Choose a longer custom range (up to ${MAX_CUSTOM_DAYS} days).`
}
