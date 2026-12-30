import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

/*
 * D51, figures only (plan S3b.12, "The D51 word lists"): the one list of
 * words no text may hold, read by both sides. The files live with the
 * backend's test resources (`backend/src/test/resources/d51/`), which
 * `CultureExportsIT` reads too; the frontend reads them from the repository
 * root, as `formSchemas.test.ts` reads the backend's Ajv cases. One regular
 * expression alternative per line; blank lines and lines starting with `#`
 * are ignored; the lines are joined with `|` and matched case-insensitively.
 * Used by the Vitest suites (jsdom or node) and by the Playwright specs.
 */

/*
 * From this file's own path (src/test), not `new URL(…, import.meta.url)`: Vite rewrites that
 * pattern as an asset address, and jsdom's URL is not Node's.
 */
const D51_DIR = join(
  dirname(fileURLToPath(import.meta.url)),
  '../../../backend/src/test/resources/d51',
)

/** The alternatives of one list file, as the backend reads them (stripped, no blanks or comments). */
export function d51Alternatives(file: 'banned-words.txt' | 'treatment-words.txt'): string[] {
  const alternatives = readFileSync(join(D51_DIR, file), 'utf8')
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line !== '' && !line.startsWith('#'))
  if (alternatives.length === 0) throw new Error(`The D51 list ${file} is empty.`)
  return alternatives
}

/**
 * Wording that names an antibiotic as a choice, ranks antibiotics or
 * recommends one, and the antibiotic agents themselves.
 */
export const D51_BANNED = new RegExp(d51Alternatives('banned-words.txt').join('|'), 'i')

/** Treatment, isolation or prescribing advice, on word boundaries. */
export const TREATMENT_WORDS = new RegExp(d51Alternatives('treatment-words.txt').join('|'), 'i')

/*
 * D51 scans, narrowed, not weakened (plan S3b.13, "D51 scans: narrowed, not weakened"): an
 * antibiotic's full name may appear on screen only in a name slot
 * (`data-slot="antibiogram-agent-name"`: the antibiogram's key and hidden header names, the
 * culture form's row labels, the result page's Antibiotic cells), and a slot holds only an
 * exact reference-list name. Scans run on the text outside the slots.
 */

/**
 * The reference list's names (`backend/src/main/resources/config/antibiotics.json`), every
 * entry, inactive ones included. Unit tests take the names from here, never from the page
 * under test; the Playwright specs take them from the API (`GET /config/antibiotics`).
 */
export function referenceAntibioticNames(): string[] {
  const file = join(
    dirname(fileURLToPath(import.meta.url)),
    '../../../backend/src/main/resources/config/antibiotics.json',
  )
  const list = JSON.parse(readFileSync(file, 'utf8')) as { antibiotics: { name: string }[] }
  const names = list.antibiotics.map((entry) => entry.name)
  if (names.length === 0) throw new Error('The antibiotic reference list is empty.')
  return names
}

/*
 * Where a name slot may sit, per page (U5 review): each entry is a selector its PARENT element
 * must match, so a slot is permitted only as the direct child of one of the page's own
 * containers, identified by structure (ancestor section, container slots, table parts), never
 * by text. A slot anywhere else, even inside the same section (a caption, a note), is refused.
 */

/**
 * The Microbiology dashboard (`/d/micro`, AmrDashboardPage, AmrCharts and AntibiogramSection
 * tests, amr.spec.ts and amr-stories.spec.ts): only inside the antibiogram section, in a key
 * line of a table's key, and in the hidden name line of an antibiotic column header.
 */
export const DASHBOARD_NAME_SLOTS: readonly string[] = [
  '[data-slot="amr-antibiogram"] [data-slot="antibiogram-key"] > [data-slot="antibiogram-key-line"]',
  '[data-slot="amr-antibiogram"] thead th > [data-slot="antibiogram-header-name"]',
]

/** The culture entry form (SusceptibilityField): the label of an antibiotic's row. */
export const CULTURE_FORM_NAME_SLOTS: readonly string[] = [
  '[data-slot="susceptibility-row"] > [data-slot="susceptibility-label"]',
]

/** A culture's result page (SusceptibilityResults): the Antibiotic cell (row header) of a row. */
export const RESULT_PAGE_NAME_SLOTS: readonly string[] = [
  '[data-slot="susceptibility-results"] [data-slot="isolate-susceptibility"] tbody tr > th',
]

/** What to scan with: the reference names and the page's permitted slot containers. */
export interface AgentNameSlots {
  /** The reference list's names (antibiotics.json, or the API's list in a browser). */
  names: readonly string[]
  /** The page's permitted containers: DASHBOARD_NAME_SLOTS, CULTURE_FORM_NAME_SLOTS, … */
  permitted: readonly string[]
}

/**
 * The text of `root` that the D51 lists are applied to:
 * 1. every name slot (`data-slot="antibiogram-agent-name"`) must sit directly in one of the
 *    `permitted` containers and hold exactly one of `names`, else this throws, naming the slot;
 * 2. those slots' texts are left out (a space takes each one's place, so the words either side
 *    never join);
 * 3. the whitespace is normalised as Testing Library's `toHaveTextContent` does: every run of
 *    spaces, tabs, line breaks and no-break spaces (U+00A0) made one space, the ends trimmed,
 *    so "first  choice" or "first", a line break and "choice" still match the lists. Word
 *    joiners (U+2060) are kept: removing them can join two words and hide a match (U5 review),
 *    so `d51Hits` applies the lists both with them and without them.
 * Self-contained (DOM APIs only, nothing from outside the function), so a Playwright spec can
 * pass it to `page.evaluate` with `{ names, permitted }`.
 */
export function textOutsideAgentNames(root: Element, slots: AgentNameSlots): string {
  const copy = root.cloneNode(true) as Element
  const found = copy.querySelectorAll('[data-slot="antibiogram-agent-name"]')
  found.forEach((slot) => {
    const text = slot.textContent ?? ''
    const parent = slot.parentElement
    const where = parent
      ? `<${parent.tagName.toLowerCase()} data-slot="${parent.getAttribute('data-slot') ?? ''}">`
      : 'no parent'
    if (!parent || !slots.permitted.some((selector) => parent.matches(selector))) {
      throw new Error(`A name slot outside the permitted places, in ${where}: "${text}"`)
    }
    if (!slots.names.includes(text)) {
      throw new Error(`A name slot that is not exactly a reference name, in ${where}: "${text}"`)
    }
  })
  found.forEach((slot) => {
    slot.textContent = ' '
  })
  return (copy.textContent ?? '').replace(/[\s\u00a0]+/g, ' ').trim()
}

/**
 * The text's joiner-free variant: its word joiners (U+2060) removed, then its whitespace
 * normalised again as `textOutsideAgentNames` normalises it (runs of spaces, tabs, line breaks
 * and U+00A0 made one space, the ends trimmed), so both variants are normalised alike (U5
 * review): "first-\u2060choice" reads "first-choice", and "first \u2060 choice" reads
 * "first choice", not "first", two spaces and "choice". The one place both the Vitest helpers
 * and the e2e support take it from (through `d51Hits` and `namesIn`).
 */
export function withoutJoiners(text: string): string {
  return text
    .replace(/\u2060/g, '')
    .replace(/[\s\u00a0]+/g, ' ')
    .trim()
}

/**
 * Every D51 hit in a scanned text (from `textOutsideAgentNames`): both lists applied to the
 * text as it is, word joiners kept ("should\u2060not" still has "should" as a word), and to its
 * joiner-free form ("first-\u2060choice" becomes "first-choice"). A hit in either fails a scan;
 * an empty list means clean. The hits are returned so a failure names the wording found.
 */
export function d51Hits(text: string): string[] {
  const hits: string[] = []
  for (const variant of [text, withoutJoiners(text)]) {
    for (const list of [D51_BANNED, TREATMENT_WORDS]) {
      const match = list.exec(variant)
      if (match && !hits.includes(match[0])) hits.push(match[0])
    }
  }
  return hits
}

/** The reference names found in a scanned text, with and without its word joiners, any case. */
export function namesIn(text: string, names: readonly string[]): string[] {
  const variants = [text, withoutJoiners(text)].map((variant) => variant.toLowerCase())
  return names.filter((name) => variants.some((variant) => variant.includes(name.toLowerCase())))
}
