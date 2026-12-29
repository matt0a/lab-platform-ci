import { expect, type Page, type Route } from '@playwright/test'

import {
  d51Hits,
  DASHBOARD_NAME_SLOTS,
  namesIn,
  textOutsideAgentNames,
} from '../../src/test/d51.ts'

/*
 * The antibiogram on /d/micro (plan S3b.13, U5d; acceptance rows 28, 30 and 31, e2e halves),
 * shared by amr.spec.ts and amr-stories.spec.ts. Every expected text is worked out from the
 * API's own answer (`GET /metrics/amr.antibiogram`) by the page's rules (antibiogramView.ts):
 * the fixed order of tables, rows and columns; a cell under the minimum reads "Too few" over its
 * count, never a percentage and never S, I or R; a percentage with one decimal. No figure of the
 * seed is pinned here: the anchor is today on a fresh stack. Antibiotic names may appear only in
 * the name slots; the reference names come from the API (`GET /config/antibiotics`), never from
 * the page under test.
 */

export interface AntibiogramCell {
  antibiotic: string
  state: 'PERCENT' | 'TOO_FEW_ISOLATES' | 'NO_RESULTS' | 'NOT_ON_PANEL'
  tested: number
  susceptible: number
  intermediate: number
  resistant: number
  susceptibleShare: number | null
}

export interface AntibiogramAntibiotic {
  code: string
  name: string
  awareGroup: 'ACCESS' | 'WATCH' | 'RESERVE'
  urineOnly: boolean
}

export interface AntibiogramPanel {
  group: string
  label: string
  labelParts: { text: string; italic: boolean }[]
  antibiotics: AntibiogramAntibiotic[]
  organisms: { code: string; name: string; firstIsolates: number; cells: AntibiogramCell[] }[]
}

export interface Antibiogram {
  metric: 'amr.antibiogram'
  department: string
  range: { firstDay: string; lastDay: string; days: number }
  facility: string | null
  minimumTested: number
  breakpoints: string | null
  awareEdition: string
  illustrativePanel: boolean
  unpanelledFirstIsolates: number
  excludedNonUrine: number
  panels: AntibiogramPanel[]
}

type Headers = Record<string, string>

const count = (value: number) => new Intl.NumberFormat('en-GB').format(value)

/** A share as the page writes it: 1 decimal, "31.4%". */
const percent = (share: number) =>
  `${new Intl.NumberFormat('en-GB', { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(Number((share * 100).toPrecision(15)))}%`

const AWARE = { ACCESS: 'Access', WATCH: 'Watch', RESERVE: 'Reserve' } as const

/** At most this many antibiotic columns per table (antibiogramView.MAX_ANTIBIOTIC_COLUMNS: 11). */
const MAX_COLUMNS = 11

/** `GET /metrics/amr.antibiogram` with the given query (department micro added), as the API answers. */
export async function apiAntibiogram(
  page: Page,
  headers: Headers,
  query: Record<string, string>,
): Promise<Antibiogram> {
  const search = new URLSearchParams({ department: 'micro', ...query })
  const response = await page.request.get(`/api/v1/metrics/amr.antibiogram?${search}`, {
    headers,
  })
  expect(response.status(), `amr.antibiogram ${search}`).toBe(200)
  return (await response.json()) as Antibiogram
}

/** The reference list's names (`GET /config/antibiotics`), every entry, inactive ones included. */
export async function apiAntibioticNames(page: Page, headers: Headers): Promise<string[]> {
  const response = await page.request.get('/api/v1/config/antibiotics', { headers })
  expect(response.status()).toBe(200)
  const body = (await response.json()) as { antibiotics: { name: string }[] }
  expect(body.antibiotics.length).toBeGreaterThan(0)
  return body.antibiotics.map((entry) => entry.name)
}

/** A cell as the page draws it (its visible lines) and as a screen reader hears it. */
export function expectedCell(cell: AntibiogramCell): { lines: string[]; hidden: string } {
  switch (cell.state) {
    case 'NOT_ON_PANEL':
      return { lines: ['\u2013'], hidden: 'Not on the panel for this organism' }
    case 'NO_RESULTS':
      return { lines: ['No results'], hidden: 'No results' }
    default:
      if (cell.state === 'PERCENT' && cell.susceptibleShare != null) {
        const share = percent(cell.susceptibleShare)
        return {
          lines: [share, count(cell.tested)],
          hidden: `${share} susceptible, ${count(cell.tested)} tested`,
        }
      }
      return {
        lines: ['Too few', count(cell.tested)],
        hidden: `Too few isolates, ${count(cell.tested)} tested`,
      }
  }
}

/**
 * The short-range rule (antibiogramView.shortRangeLine): more than half of the cells that show a
 * figure or "Too few" (something tested, on the panel) are under the minimum.
 */
export function mostlyTooFew(api: Antibiogram): boolean {
  const cells = api.panels.flatMap((panel) =>
    panel.organisms.flatMap((organism) =>
      organism.cells.filter((cell) => cell.state !== 'NOT_ON_PANEL' && cell.tested > 0),
    ),
  )
  const tooFew = cells.filter((cell) => cell.state === 'TOO_FEW_ISOLATES').length
  return cells.length > 0 && tooFew * 2 > cells.length
}

interface ShownBlock {
  caption: string
  headers: string[]
  rows: { name: string; firstIsolates: string; cells: { lines: string[]; hidden: string }[] }[]
  key: string[]
  empty: string | null
  hasTable: boolean
}

/** The section's tables, read in one browser call so no re-render can mix two answers. */
async function shownBlocks(page: Page): Promise<ShownBlock[]> {
  return page.locator('[data-slot="amr-antibiogram"]').evaluate((section) =>
    Array.from(section.querySelectorAll('[data-slot="antibiogram-table"]')).map((block) => {
      const text = (element: Element | null) =>
        (element?.textContent ?? '').replace(/[\u00a0\u2060]/g, (c) => (c === '\u2060' ? '' : ' '))
      const table = block.querySelector('table')
      return {
        caption: text(block.querySelector('h3')),
        headers: table
          ? Array.from(table.querySelectorAll('thead th')).map((th) =>
              text(th.querySelector('.sr-only') ?? th),
            )
          : [],
        rows: table
          ? Array.from(table.querySelectorAll('tbody tr')).map((row) => ({
              name: text(row.querySelector('th')),
              firstIsolates: text(row.querySelector('td')),
              cells: Array.from(row.querySelectorAll('[data-slot="antibiogram-cell"]')).map(
                (cell) => ({
                  lines: Array.from(cell.querySelectorAll('[aria-hidden="true"] > span')).map(
                    (line) => text(line),
                  ),
                  hidden: text(cell.querySelector('.sr-only')),
                }),
              ),
            }))
          : [],
        key: Array.from(block.querySelectorAll('[data-slot="antibiogram-key-line"]')).map((line) =>
          text(line).replace(/\s+/g, ' ').trim(),
        ),
        empty: block.querySelector('[data-slot="antibiogram-group-empty"]')
          ? text(block.querySelector('[data-slot="antibiogram-group-empty"]'))
          : null,
        hasTable: table != null,
      }
    }),
  )
}

/**
 * The section shows exactly the API's answer: one table per panel (split at 11 antibiotic
 * columns), captions from the label, the columns in the API's order headed "Name, CODE, Aware",
 * the organisms in the API's order with their first isolates, each cell by the page's rules, the
 * key in column order, "(urine isolates)" after the urine-only codes; a group without organisms
 * keeps its caption and key and says so; the short-range line exactly when the rule holds; the
 * illustrative line exactly while the API marks the panel; and no percentage under the minimum.
 */
export async function expectAntibiogram(page: Page, api: Antibiogram, where: string) {
  const section = page.getByRole('region', { name: 'Antibiogram', exact: true })
  await expect(section).toBeVisible()
  await expect(section).not.toHaveAttribute('aria-busy', 'true')
  const scope = await section.locator('[data-slot="antibiogram-scope"]').textContent()
  expect(scope!.replace(/\u2060/g, '').replace(/\u00a0/g, ' ')).toMatch(
    new RegExp(`, ${where.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}$`),
  )
  await expect(section.locator('[data-slot="illustrative-panel"]')).toHaveCount(
    api.illustrativePanel ? 1 : 0,
  )

  const everyEmpty = api.panels.every((panel) => panel.organisms.length === 0)
  if (everyEmpty) {
    await expect(section.locator('[data-slot="antibiogram-empty"]')).toContainText(
      'No first isolates of organisms with an antibiotic panel',
    )
    await expect(section.locator('table')).toHaveCount(0)
    return
  }
  await expect(section.locator('[data-slot="antibiogram-short-range"]')).toHaveCount(
    mostlyTooFew(api) ? 1 : 0,
  )
  if (mostlyTooFew(api)) {
    await expect(section.locator('[data-slot="antibiogram-short-range"]')).toContainText(
      /^Most cells have fewer than 30 tested first isolates\./,
    )
  }

  const expected = api.panels.flatMap((panel): ShownBlock[] => {
    const keyLine = (antibiotic: AntibiogramAntibiotic) =>
      [antibiotic.code, antibiotic.name, AWARE[antibiotic.awareGroup]]
        .concat(antibiotic.urineOnly ? ['(urine isolates)'] : [])
        .join(' ')
    if (panel.organisms.length === 0) {
      return [
        {
          caption: panel.label,
          headers: [],
          rows: [],
          key: panel.antibiotics.map(keyLine),
          empty: `No first isolates of ${panel.label} `,
          hasTable: false,
        },
      ]
    }
    const parts: [number, number][] = []
    for (let start = 0; start < panel.antibiotics.length; start += MAX_COLUMNS) {
      parts.push([start, Math.min(panel.antibiotics.length, start + MAX_COLUMNS)])
    }
    return parts.map(([start, end]) => {
      const antibiotics = panel.antibiotics.slice(start, end)
      const total = panel.antibiotics.length
      const suffix =
        parts.length === 1
          ? ''
          : end - start === 1
            ? `, antibiotic ${end} of ${total}`
            : `, antibiotics ${start + 1} to ${end} of ${total}`
      return {
        caption: `${panel.label}${suffix}`,
        headers: [
          'Organism',
          'First isolates',
          ...antibiotics.map(
            (antibiotic) =>
              `${antibiotic.name}, ${antibiotic.code}, ${AWARE[antibiotic.awareGroup]}`,
          ),
        ],
        rows: panel.organisms.map((organism) => ({
          name: organism.name,
          firstIsolates: count(organism.firstIsolates),
          cells: antibiotics.map((antibiotic) =>
            expectedCell(organism.cells.find((cell) => cell.antibiotic === antibiotic.code)!),
          ),
        })),
        key: antibiotics.map(keyLine),
        empty: null,
        hasTable: true,
      }
    })
  })

  const shown = await shownBlocks(page)
  expect(shown.map((block) => block.caption)).toEqual(expected.map((block) => block.caption))
  for (const [index, block] of expected.entries()) {
    const actual = shown[index]!
    expect(actual.hasTable, `${block.caption}: a table`).toBe(block.hasTable)
    expect(actual.headers, `${block.caption}: columns`).toEqual(block.headers)
    expect(actual.rows, `${block.caption}: rows and cells`).toEqual(block.rows)
    expect(actual.key, `${block.caption}: key`).toEqual(block.key)
    if (block.empty == null) expect(actual.empty).toBeNull()
    else expect(actual.empty!.startsWith(block.empty), `${block.caption}: empty text`).toBe(true)
    // The 30 rule, as the page shows it: under the minimum, never a percentage.
    for (const row of actual.rows) {
      for (const cell of row.cells) {
        if (cell.lines[0] === 'Too few') expect(cell.lines.join(' ')).not.toContain('%')
      }
    }
  }
  // No sort control and no aria-sort anywhere in the section (fixed order, D51).
  await expect(section.locator('[aria-sort]')).toHaveCount(0)
  await expect(section.getByRole('button')).toHaveCount(0)
}

/**
 * D51 on screen (row 28, e2e half): every name slot sits in the antibiogram's key or its
 * headers (DASHBOARD_NAME_SLOTS) and holds exactly a reference name; the text of main outside
 * the slots, whitespace normalised, matches neither list and holds no reference name.
 */
export async function expectNamesOnlyInSlots(page: Page, names: string[]) {
  const main = page.getByRole('main')
  // Throws in the page (failing the test) for a slot outside the antibiogram's key and headers
  // or one not exactly a reference name; the text comes back with its whitespace normalised.
  const outside = await main.evaluate(textOutsideAgentNames, {
    names,
    permitted: DASHBOARD_NAME_SLOTS,
  })
  // Both lists, with the word joiners kept and with them removed; no reference name either way.
  expect(d51Hits(outside)).toEqual([])
  expect(namesIn(outside, names)).toEqual([])
  for (const slot of await main.locator('[data-slot="antibiogram-agent-name"]').allTextContents()) {
    expect(names).toContain(slot)
  }
}

/**
 * The layout at the current viewport (row 30, e2e half), read in one browser call: no sideways
 * scroll on the page or inside a table's area; every table within its section; every figure
 * (a percentage, a count) on one line.
 */
export async function expectAntibiogramFits(page: Page) {
  const measured = await page.locator('[data-slot="amr-antibiogram"]').evaluate((section) => {
    const main = document.getElementById('main-content')!
    const tables = Array.from(section.querySelectorAll('table')).map((table) => {
      const wrapper = table.closest('[data-slot="antibiogram-scroll"]') as HTMLElement
      return {
        caption: table.querySelector('h3')?.textContent ?? '',
        width: table.getBoundingClientRect().width,
        sectionWidth: section.clientWidth,
        wrapperScrolls: wrapper.scrollWidth > wrapper.clientWidth + 1,
        wrapperRole: wrapper.getAttribute('role'),
      }
    })
    /*
     * Every drawn figure ("100.0%", "9,999") and every "Too few": its height (one line), and its
     * text's own box, measured with a Range on the text (a line box can be wider than its
     * column without showing in scrollWidth; U5 browser review), against its cell's content box
     * (the cell's box less its padding).
     */
    const figures = Array.from(
      section.querySelectorAll(
        '[data-state="PERCENT"] [data-slot="antibiogram-cell-value"], [data-state="TOO_FEW_ISOLATES"] [data-slot="antibiogram-cell-value"], [data-slot="antibiogram-cell-count"]',
      ),
    ).map((line) => {
      const style = getComputedStyle(line)
      const lineHeight = parseFloat(style.lineHeight)
      const range = document.createRange()
      range.selectNodeContents(line)
      const text = range.getBoundingClientRect()
      const cell = line.closest('td')!
      const box = cell.getBoundingClientRect()
      const cellStyle = getComputedStyle(cell)
      return {
        text: line.textContent,
        height: line.getBoundingClientRect().height,
        lineHeight,
        textLeft: text.left,
        textRight: text.right,
        contentLeft: box.left + parseFloat(cellStyle.paddingLeft),
        contentRight: box.right - parseFloat(cellStyle.paddingRight),
      }
    })
    return {
      tables,
      figures,
      mainScrolls: main.scrollWidth > main.clientWidth + 1,
      pageScrolls: document.documentElement.scrollWidth > document.documentElement.clientWidth + 1,
    }
  })
  expect(measured.pageScrolls, 'the page scrolls sideways').toBe(false)
  expect(measured.mainScrolls, 'the content area scrolls sideways').toBe(false)
  expect(measured.tables.length).toBeGreaterThan(0)
  for (const table of measured.tables) {
    expect(table.width, `${table.caption} inside its section`).toBeLessThanOrEqual(
      table.sectionWidth,
    )
    expect(table.wrapperScrolls, `${table.caption} scrolls inside its area`).toBe(false)
    expect(table.wrapperRole, `${table.caption}: no scroll region while it fits`).toBeNull()
  }
  for (const figure of measured.figures) {
    expect(figure.height, `"${figure.text}" on one line`).toBeLessThan(figure.lineHeight * 1.5)
    // Inside its cell's content box, half a pixel allowed for rounding.
    expect(figure.textLeft, `"${figure.text}" starts inside its cell`).toBeGreaterThanOrEqual(
      figure.contentLeft - 0.5,
    )
    expect(figure.textRight, `"${figure.text}" ends inside its cell`).toBeLessThanOrEqual(
      figure.contentRight + 0.5,
    )
  }
  return measured
}

/** The 10 Enterobacterales organisms of the current culture form (codes and labels), in its order. */
async function enterobacterales(page: Page, headers: Headers) {
  const response = await page.request.get('/api/v1/departments/micro/form-schema?test=culture', {
    headers,
  })
  expect(response.status()).toBe(200)
  const body = (await response.json()) as {
    schema: {
      properties: {
        isolates: {
          items: {
            properties: {
              organism: {
                enum: string[]
                'x-enum-labels': Record<string, string>
                'x-enum-groups': Record<string, string>
              }
            }
          }
        }
      }
    }
  }
  const organism = body.schema.properties.isolates.items.properties.organism
  return organism.enum
    .filter((code) => organism['x-enum-groups'][code] === 'ENTEROBACTERALES')
    .map((code) => ({ code, name: organism['x-enum-labels'][code]! }))
}

/**
 * Answers every amr.antibiogram request with the real answer whose first panel
 * (Enterobacterales) has 11 antibiotic columns (its own, topped up from the reference list if
 * it has fewer; MAX_COLUMNS) and 10 organisms, every cell "100.0%" over "9,999": the widest table and the widest
 * figures the layout must hold (row 30; the `route.fulfill` pattern of hub.spec.ts).
 */
export async function routeWidestAntibiogram(page: Page, headers: Headers) {
  const organisms = await enterobacterales(page, headers)
  expect(organisms.length).toBe(10)
  const response = await page.request.get('/api/v1/config/antibiotics', { headers })
  const reference = (
    (await response.json()) as {
      antibiotics: { code: string; name: string; awareGroup: AntibiogramAntibiotic['awareGroup'] }[]
    }
  ).antibiotics
  await page.route(
    (url) => url.pathname === '/api/v1/metrics/amr.antibiogram',
    async (route: Route) => {
      const real = await route.fetch()
      const body = (await real.json()) as Antibiogram
      const panel = body.panels[0]!
      expect(panel.group).toBe('ENTEROBACTERALES')
      // The panel's own columns, topped up from the reference list to the most one table holds.
      const extra = reference
        .filter((entry) => !panel.antibiotics.some((antibiotic) => antibiotic.code === entry.code))
        .map((entry) => ({
          code: entry.code,
          name: entry.name,
          awareGroup: entry.awareGroup,
          urineOnly: false,
        }))
      const antibiotics = [...panel.antibiotics, ...extra].slice(0, MAX_COLUMNS)
      expect(antibiotics).toHaveLength(MAX_COLUMNS)
      panel.antibiotics = antibiotics
      panel.organisms = organisms.map((organism) => ({
        code: organism.code,
        name: organism.name,
        firstIsolates: 9_999,
        cells: antibiotics.map((antibiotic) => ({
          antibiotic: antibiotic.code,
          state: 'PERCENT' as const,
          tested: 9_999,
          susceptible: 9_999,
          intermediate: 0,
          resistant: 0,
          susceptibleShare: 1,
        })),
      }))
      await route.fulfill({ response: real, json: body })
    },
  )
}
