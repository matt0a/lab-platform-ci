import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import {
  counts,
  DEFAULT_CHART_FIGURES,
  DEFAULT_ORGANISM_COUNTS,
  DIRECTOR_WITH_MICRO,
  MICRO_HEAD,
  stubAmrBackend,
  type AmrBackendOptions,
  SMALL_MONTH,
  type PhenotypeTriples,
} from '@/test/amrBackend'
import {
  d51Hits,
  DASHBOARD_NAME_SLOTS,
  namesIn,
  referenceAntibioticNames,
  textOutsideAgentNames,
} from '@/test/d51'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { renderRoute } from '@/test/renderRoute'

import { NEEDS_THREE_MONTHS } from './organismView'

/*
 * The charts of the Microbiology dashboard (plan S3b.9c, D65) on the real
 * route tree against a fake backend: priority resistance by month and by
 * facility (counts always, a share only where the API gives one, part
 * months named), the hint when most points have no share, positivity by
 * specimen, the top organisms table, the facility and range in every
 * request, and the loading, empty and error states. Synthetic figures only.
 */

const HOUR = 3_600_000

/** The antibiotic reference list's names (antibiotics.json), never read from the page. */
const REFERENCE_NAMES = referenceAntibioticNames()
/** The dashboard's name slots: the reference names, only in the antibiogram's key and headers. */
const DASHBOARD_SLOTS = { names: REFERENCE_NAMES, permitted: DASHBOARD_NAME_SLOTS }

/** 18 Nov 2026, 12:00 in Guyana: 30 days are 20 Oct – 18 Nov 2026. */
const NOW = new Date('2026-11-18T16:00:00Z')

function asMe(me: Me, options: Partial<AmrBackendOptions> = {}) {
  const backend = stubAmrBackend({ me, now: NOW, ...options })
  signIn(`test-token-${me.username}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  return backend
}

/** The `GET /metrics/amr.*` requests, as metric and query. */
function chartRequests(backend: Parameters<typeof sentRequests>[0]) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname.startsWith('/api/v1/metrics/amr.'))
    .map((url) => ({
      metric: url.pathname.slice('/api/v1/metrics/'.length),
      query: Object.fromEntries(url.searchParams),
    }))
}

async function openDashboard(path: string) {
  const view = renderRoute(path)
  await screen.findByRole(
    'heading',
    { level: 1, name: 'Microbiology dashboard' },
    { timeout: 5_000 },
  )
  return { ...view, user: userEvent.setup() }
}

/** A drawn chart, by its title (the drawing is an image named by title and range). */
const drawing = (title: string) =>
  screen.findByRole('img', { name: new RegExp(`^${title}, `) }, { timeout: 5_000 })

/** A chart's figure (title, notes, drawing and table), by its title. */
const figure = (title: string) => screen.getByRole('figure', { name: title })

/** Open a chart's data table and return its rows' text. */
async function tableRows(user: ReturnType<typeof userEvent.setup>, title: string) {
  const toggle = await screen.findByRole('button', { name: `Show data table: ${title}` })
  await waitFor(() => expect(toggle).toBeEnabled())
  await user.click(toggle)
  const region = screen.getByRole('region', { name: `Data table: ${title}` })
  return within(region)
    .getAllByRole('row')
    .map((row) => Array.from(row.querySelectorAll('th, td'), (cell) => cell.textContent))
}

/** The top-organisms table's body rows: name, all specimens, blood, urine. */
const organismRows = (table: HTMLElement) =>
  within(table)
    .getAllByRole('row')
    .slice(1)
    .map((row) => [
      within(row).getByRole('rowheader').textContent,
      ...within(row)
        .getAllByRole('cell')
        .map((cell) => cell.textContent),
    ])

const NO_ISOLATES: PhenotypeTriples = { ESBL: [0, 0, 0], CRE: [0, 0, 0], MRSA: [0, 0, 0] }
const MANY: PhenotypeTriples = { ESBL: [12, 40, 1], CRE: [2, 40, 1], MRSA: [9, 31, 0] }

describe('/d/micro AMR charts', () => {
  beforeAll(async () => {
    await import('./AmrDashboardPage')
    await import('@/components/charts/EChart')
  }, 60_000)

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('asks for every chart with the range and no facility, and draws them below the KPIs', async () => {
    const backend = asMe(MICRO_HEAD)
    await openDashboard('/d/micro')

    await drawing('ESBL by month, all facilities')
    await drawing('ESBL by facility, all facilities')
    await drawing('Culture positivity by specimen, all facilities')
    expect(
      await screen.findByRole('heading', { level: 2, name: 'Top organisms, all facilities' }),
    ).toBeVisible()
    expect(
      screen.getByRole('heading', { level: 2, name: 'Priority resistance by month and facility' }),
    ).toBeVisible()
    expect(
      screen.getByRole('heading', { level: 3, name: 'ESBL by month, all facilities' }),
    ).toBeVisible()
    // Each chart names its range under its title.
    expect(
      within(figure('ESBL by month, all facilities')).getByText('20 Oct – 18 Nov 2026'),
    ).toBeVisible()

    expect(chartRequests(backend)).toEqual(
      expect.arrayContaining([
        {
          metric: 'amr.priority_resistance',
          query: { department: 'micro', range: '30d', groupBy: 'month' },
        },
        {
          metric: 'amr.priority_resistance',
          query: { department: 'micro', range: '30d', groupBy: 'facility' },
        },
        {
          metric: 'amr.positivity',
          query: { department: 'micro', range: '30d', groupBy: 'specimen' },
        },
        // One request for the organisms table and every tab of its chart, no groupBy (S3b.15).
        { metric: 'amr.organisms', query: { department: 'micro', range: '30d' } },
        // The antibiogram, last on the page, no groupBy (S3b.13).
        { metric: 'amr.antibiogram', query: { department: 'micro', range: '30d' } },
      ]),
    )
    expect(chartRequests(backend)).toHaveLength(5)
    expect(chartRequests(backend).some((request) => request.metric === 'amr.top_organisms')).toBe(
      false,
    )
    // Organism names in italics in the explanation (the antibiogram's captions have their own).
    expect(
      within(
        screen.getByRole('region', { name: 'Priority resistance by month and facility' }),
      ).getByText('Staphylococcus aureus', { selector: 'i:not([data-slot])' }).tagName,
    ).toBe('I')
    // The shared D51 lists (src/test/d51.ts, read from the backend's test resources; S3b.12),
    // over the text outside the antibiogram's name slots (S3b.13).
    await screen.findByRole('table', { name: 'Enterobacterales' }, { timeout: 5_000 })
    const outside = textOutsideAgentNames(screen.getByRole('main'), DASHBOARD_SLOTS)
    expect(d51Hits(outside)).toEqual([])
    expect(namesIn(outside, REFERENCE_NAMES)).toEqual([])
  })

  it('plots counts by month with part months named, and "Too few isolates" instead of a share', async () => {
    asMe(MICRO_HEAD)
    const { user } = await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    const notes = within(figure('ESBL by month, all facilities'))
    expect(
      notes.getByText(
        'Whole period: ESBL detected in 22 of 80 screened isolates (27.5%; 95% confidence interval 22.5% to 32.5%); 4 not screened.',
      ),
    ).toBeVisible()
    expect(
      notes.getByText(
        'Counts only: no month has 30 screened isolates for a share (“Too few isolates” in the table). Part months cover fewer days.',
      ),
    ).toBeVisible()

    const rows = await tableRows(user, 'ESBL by month, all facilities')
    expect(rows).toEqual([
      [
        'Month',
        'Screened isolates (count)',
        'ESBL detected (count)',
        'Not screened (count)',
        'Share with ESBL (%)',
        '95% confidence interval (%)',
      ],
      ['20–31 Oct 2026 (part month)', '12', '3', '1', 'Too few isolates', '–'],
      ['1–18 Nov 2026 (part month)', '12', '3', '1', 'Too few isolates', '–'],
    ])
  })

  it('shows counts for every facility and the share only where the API gives one', async () => {
    asMe(MICRO_HEAD)
    const { user } = await openDashboard('/d/micro')
    await drawing('ESBL by facility, all facilities')
    const rows = await tableRows(user, 'ESBL by facility, all facilities')
    expect(rows).toHaveLength(11)
    expect(rows).toContainEqual([
      'Georgetown Public Hospital',
      '40',
      '12',
      '2',
      '30.0%',
      '25.0% to 35.0%',
    ])
    // 3 of 9 is never shown as 33.3%.
    expect(rows).toContainEqual([
      'New Amsterdam Regional Hospital',
      '9',
      '3',
      '1',
      'Too few isolates',
      '–',
    ])
    expect(rows).toContainEqual([
      'Lethem Regional Hospital',
      '0',
      '0',
      '0',
      'Too few isolates',
      '–',
    ])
    expect(
      screen.getByRole('region', { name: 'Data table: ESBL by facility, all facilities' }),
    ).not.toHaveTextContent('33.3%')
  })

  it('says shares need 30 screened isolates when most points have none, suggesting a longer range', async () => {
    asMe(MICRO_HEAD)
    const { user } = await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    expect(
      await screen.findByText(
        // The whole period already has its ESBL share (22 of 80): only facilities gain (browser review).
        'Shares need 30 screened isolates, so most months here show counts only. If there are earlier figures, a longer range can give shares for more facilities: choose 90 days or a longer custom range.',
      ),
    ).toBeVisible()

    // From 90 days on, only a longer custom range is suggested.
    await user.click(screen.getByRole('button', { name: '90 days' }))
    expect(
      await screen.findByText(
        /choose a longer custom range \(up to 366 days\)\.$/,
        {},
        { timeout: 5_000 },
      ),
    ).toBeVisible()
    expect(screen.queryByText(/choose 90 days/)).toBeNull()
  })

  it('leaves the hint out when most points have a share', async () => {
    asMe(MICRO_HEAD, {
      chartFigures: { month: () => MANY, facility: () => MANY },
    })
    await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    await drawing('ESBL by facility, all facilities')
    expect(screen.queryByText(/^Shares need 30 screened isolates/)).toBeNull()
  })

  it('never works the hint out from a mix of periods while one series loads (review round 1)', async () => {
    let release: (() => void) | undefined
    // 30 days: every month has a share. 90 days: no month has one.
    let months: PhenotypeTriples = MANY
    const facilityPoint = (code: string, label: string) => ({
      key: code,
      label,
      firstDay: null,
      lastDay: null,
      value: {
        categories: null,
        count: null,
        rate: null,
        phenotypes: [
          {
            phenotype: 'ESBL',
            resistant: 12,
            screened: 40,
            notScreened: 0,
            tooFewIsolates: false,
            share: 0.3,
            lower: 0.2,
            upper: 0.4,
          },
        ],
      },
    })
    asMe(MICRO_HEAD, {
      chartFigures: { month: () => months },
      chart: (request, metric, groupBy) => {
        const range = new URL(request.url).searchParams.get('range')
        if (range !== '90d' || metric !== 'amr.priority_resistance' || groupBy !== 'facility') {
          return undefined
        }
        // The 90-day facility series, held: five facilities, each with a share.
        return new Promise<Response>((resolve) => {
          release = () =>
            resolve(
              jsonResponse(200, {
                department: 'micro',
                facility: null,
                groupBy: 'facility',
                metric: 'amr.priority_resistance',
                range: {
                  firstDay: '2026-08-21',
                  lastDay: '2026-11-18',
                  days: 90,
                  from: '2026-08-21T04:00:00Z',
                  to: '2026-11-19T04:00:00Z',
                  preset: '90d',
                },
                specimen: null,
                value: { categories: null, count: null, rate: null, phenotypes: [] },
                series: [
                  facilityPoint('BRH', 'Bartica Regional Hospital'),
                  facilityPoint('GPH', 'Georgetown Public Hospital'),
                  facilityPoint('LHC', 'Linden Hospital Complex'),
                  facilityPoint('NARH', 'New Amsterdam Regional Hospital'),
                  facilityPoint('SRH', 'Suddie Regional Hospital'),
                ],
              }),
            )
        })
      },
    })
    const { user } = await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    await drawing('ESBL by facility, all facilities')
    // 30 days: two months and GPH with a share, NARH without: no hint.
    expect(screen.queryByText(/^Shares need 30 screened isolates/)).toBeNull()

    months = SMALL_MONTH
    await user.click(screen.getByRole('button', { name: '90 days' }))
    await waitFor(() => expect(release).toBeDefined())
    // The 90-day months (none with a share) are in; the facilities are still the 30-day ones.
    // Mixed, four months and one facility without a share against one with: a hint. Never shown.
    await waitFor(() =>
      expect(
        within(figure('ESBL by month, all facilities')).getByText('21 Aug – 18 Nov 2026'),
      ).toBeVisible(),
    )
    expect(screen.queryByText(/^Shares need 30 screened isolates/)).toBeNull()

    // Both 90-day series: four months without a share, five facilities with one: no hint.
    release?.()
    await waitFor(() =>
      expect(
        within(figure('ESBL by facility, all facilities')).getByText('21 Aug – 18 Nov 2026'),
      ).toBeVisible(),
    )
    expect(screen.queryByText(/^Shares need 30 screened isolates/)).toBeNull()
  })

  it('keeps the last settled hint while one series loads', async () => {
    let release: (() => void) | undefined
    asMe(MICRO_HEAD, {
      chart: (request, metric, groupBy) => {
        const range = new URL(request.url).searchParams.get('range')
        if (range !== '90d' || metric !== 'amr.priority_resistance' || groupBy !== 'facility') {
          return undefined
        }
        return new Promise<Response>((resolve) => {
          release = () => resolve(jsonResponse(500, problem(500, 'Internal Server Error')))
        })
      },
    })
    const { user } = await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    const hint = await screen.findByText(/^Shares need 30 screened isolates/)
    expect(hint).toHaveTextContent(/choose 90 days or a longer custom range\.$/)

    await user.click(screen.getByRole('button', { name: '90 days' }))
    await waitFor(() => expect(release).toBeDefined())
    // While the 90-day facility series is held, the 30-day hint stays as it was.
    await waitFor(() =>
      expect(
        within(figure('ESBL by month, all facilities')).getByText('21 Aug – 18 Nov 2026'),
      ).toBeVisible(),
    )
    expect(screen.getByText(/^Shares need 30 screened isolates/)).toHaveTextContent(
      /choose 90 days or a longer custom range\.$/,
    )
    release?.()
  })

  it('switches the resistance shown with the tabs, in the URL', async () => {
    asMe(MICRO_HEAD)
    const { router, user } = await openDashboard('/d/micro?range=7d')
    await drawing('ESBL by month, all facilities')
    const historyBefore = router.history.length
    const tabs = screen.getByRole('tablist', { name: 'Resistance shown' })
    expect(
      within(tabs)
        .getAllByRole('tab')
        .map((tab) => tab.textContent),
    ).toEqual(['ESBL', 'CRE', 'MRSA'])
    await user.click(within(tabs).getByRole('tab', { name: 'CRE' }))
    await drawing('CRE by month, all facilities')
    await drawing('CRE by facility, all facilities')
    expect(screen.queryByRole('heading', { name: 'ESBL by month, all facilities' })).toBeNull()
    // In the URL beside the range, replacing the history entry.
    await waitFor(() =>
      expect(router.state.location.search).toEqual({ range: '7d', resistance: 'cre' }),
    )
    // Keyboard: the arrow keys move between the tabs.
    await user.keyboard('{ArrowRight}')
    await drawing('MRSA by month, all facilities')
    await waitFor(() =>
      expect(router.state.location.search).toEqual({ range: '7d', resistance: 'mrsa' }),
    )
    // Back to ESBL, the default: left out of the URL.
    await user.click(within(tabs).getByRole('tab', { name: 'ESBL' }))
    await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
    expect(router.history.length).toBe(historyBefore)
  })

  it('keeps the tab when the range or facility changes, and opens on the URL’s tab', async () => {
    asMe(MICRO_HEAD)
    const { router, user } = await openDashboard('/d/micro?resistance=cre')
    await drawing('CRE by month, all facilities')
    expect(screen.getByRole('tab', { name: 'CRE' })).toHaveAttribute('aria-selected', 'true')
    await user.click(screen.getByRole('button', { name: '90 days' }))
    await waitFor(() =>
      expect(router.state.location.search).toEqual({ range: '90d', resistance: 'cre' }),
    )
    await waitFor(() =>
      expect(
        within(screen.getByRole('combobox', { name: 'Facility' })).getAllByRole('option').length,
      ).toBeGreaterThan(1),
    )
    await user.selectOptions(screen.getByRole('combobox', { name: 'Facility' }), 'GPH')
    await waitFor(() =>
      expect(router.state.location.search).toEqual({
        range: '90d',
        resistance: 'cre',
        facility: 'GPH',
      }),
    )
    await drawing('CRE by month, GPH – Georgetown Public Hospital')
  })

  it.each([
    ['an unknown value', 'xyz'],
    ['upper case', 'CRE'],
    ['the default written out', 'esbl'],
    ['a repeated parameter', 'cre&resistance=mrsa'],
  ])('falls back to ESBL for %s', async (_, value) => {
    asMe(MICRO_HEAD)
    const { router } = await openDashboard(`/d/micro?range=7d&resistance=${value}`)
    await drawing('ESBL by month, all facilities')
    expect(screen.getByRole('tab', { name: 'ESBL' })).toHaveAttribute('aria-selected', 'true')
    expect(router.state.location.search.resistance).toBeUndefined()
  })

  it('opens the Director’s link on CRE', async () => {
    asMe(DIRECTOR_WITH_MICRO)
    await openDashboard('/d/micro?facility=GPH&resistance=cre')
    await drawing('CRE by facility, GPH – Georgetown Public Hospital')
    expect(screen.getByRole('tab', { name: 'CRE' })).toHaveAttribute('aria-selected', 'true')
  })

  it('follows the facility: URL, requests and titles change, the old charts stay named while new ones load', async () => {
    let release: (() => void) | undefined
    const backend = asMe(MICRO_HEAD, {
      chart: (request, metric, groupBy) => {
        const facility = new URL(request.url).searchParams.get('facility')
        if (facility !== 'GPH' || metric !== 'amr.priority_resistance' || groupBy !== 'month') {
          return undefined
        }
        // Hold the facility's month chart until the test lets it through.
        return new Promise<Response>((resolve) => {
          release = () => {
            resolve(
              jsonResponse(200, {
                department: 'micro',
                facility: 'GPH',
                groupBy: 'month',
                metric: 'amr.priority_resistance',
                range: {
                  firstDay: '2026-10-20',
                  lastDay: '2026-11-18',
                  days: 30,
                  from: '2026-10-20T04:00:00Z',
                  to: '2026-11-19T04:00:00Z',
                  preset: '30d',
                },
                specimen: null,
                value: { categories: null, count: null, rate: null, phenotypes: [] },
                series: [
                  {
                    key: '2026-10',
                    label: null,
                    firstDay: '2026-10-20',
                    lastDay: '2026-10-31',
                    value: {
                      categories: null,
                      count: null,
                      rate: null,
                      phenotypes: [
                        {
                          phenotype: 'ESBL',
                          resistant: 1,
                          screened: 2,
                          notScreened: 0,
                          tooFewIsolates: true,
                          share: null,
                          lower: null,
                          upper: null,
                        },
                      ],
                    },
                  },
                ],
              }),
            )
          }
        })
      },
    })
    const { router, user } = await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    await waitFor(() =>
      expect(
        within(screen.getByRole('combobox', { name: 'Facility' })).getAllByRole('option').length,
      ).toBeGreaterThan(1),
    )
    await user.selectOptions(screen.getByRole('combobox', { name: 'Facility' }), 'GPH')
    await waitFor(() => expect(router.state.location.search).toEqual({ facility: 'GPH' }))

    // The other charts move to the facility.
    await drawing('ESBL by facility, GPH – Georgetown Public Hospital')
    await drawing('Culture positivity by specimen, GPH – Georgetown Public Hospital')
    // The held one keeps the national chart, named as such and marked as updating.
    await waitFor(() => expect(release).toBeDefined())
    const old = figure('ESBL by month, all facilities')
    expect(old).toHaveAttribute('aria-busy', 'true')
    expect(within(old).getByText('Updating the chart…')).toBeVisible()

    release?.()
    await drawing('ESBL by month, GPH – Georgetown Public Hospital')
    expect(screen.queryByText('Updating the chart…')).toBeNull()
    for (const metric of ['amr.priority_resistance', 'amr.positivity', 'amr.organisms']) {
      expect(
        chartRequests(backend).filter(
          (request) => request.metric === metric && request.query.facility === 'GPH',
        ).length,
      ).toBeGreaterThan(0)
    }
    // The facility's top organisms.
    const table = await screen.findByRole('table', {
      name: /^Top organisms, GPH – Georgetown Public Hospital/,
    })
    expect(within(table).getAllByRole('row')).toHaveLength(3)
  })

  it('lists the top organisms by specimen with names in italics, most first, and sorts every column', async () => {
    asMe(MICRO_HEAD)
    const { user } = await openDashboard('/d/micro')
    const table = await screen.findByRole('table', { name: /^Top organisms, all facilities/ })
    expect(
      within(table)
        .getAllByRole('columnheader')
        .map((header) => header.textContent),
    ).toEqual(['Organism', 'All specimens', 'Blood', 'Urine'])
    // The count columns are narrow (UI review: names on one line at 1366×768): 8 px padding,
    // labels that may wrap, and their narrowest width only beside the positivity card below 2xl.
    const [organismHeader, ...countHeaders] = within(table).getAllByRole('columnheader')
    expect(organismHeader).toHaveClass('whitespace-nowrap')
    expect(organismHeader).not.toHaveClass('xl:max-2xl:w-px')
    for (const header of countHeaders) {
      expect(header).toHaveClass('xl:max-2xl:w-px', 'whitespace-normal', 'text-right')
      expect(within(header).getByRole('button')).toHaveClass('px-2', 'whitespace-normal')
    }
    for (const cell of within(table).getAllByRole('cell')) {
      expect(cell).toHaveClass('px-2', 'text-right', 'whitespace-nowrap')
    }
    expect(organismRows(table)).toEqual([
      ['Escherichia coli', '40', '12', '26'],
      ['Klebsiella pneumoniae', '22', '8', '12'],
      ['Staphylococcus aureus', '9', '5', '0'],
      ['Salmonella species', '3', '3', '0'],
      ['Coagulase-negative staphylococci', '2', '2', '0'],
    ])
    expect(within(table).getByText('Escherichia coli').tagName).toBe('I')
    expect(within(table).getByText('Salmonella').tagName).toBe('I')
    expect(within(table).getByText('Coagulase-negative staphylococci').tagName).not.toBe('I')
    const countsLine = screen.getByText(
      '76 first isolates of 5 organisms across all specimens; blood 30, urine 38, other specimens 11.',
    )
    expect(countsLine).toBeVisible()
    // Directly above the table; what the figures count is said once, under it.
    expect(countsLine.nextElementSibling).toBe(table.parentElement)
    const note = screen.getByText(
      'Each patient’s first isolate of an organism in the period. Blood, urine and other specimens are each counted on their own, so together they can be more than all specimens.',
    )
    expect(note).toBeVisible()
    expect(note).toHaveClass('text-sm', 'text-muted')
    expect(table.parentElement!.nextElementSibling).toBe(note)
    // Nationally no row has 0 under All specimens: no sentence about it.
    expect(screen.queryByText(/^A 0 under All specimens/)).toBeNull()
    expect(note).toHaveTextContent(/^Each patient’s first isolate.*more than all specimens\.$/)

    const header = (name: string) => within(table).getByRole('columnheader', { name })
    expect(header('All specimens')).toHaveAttribute('aria-sort', 'descending')
    await user.click(within(table).getByRole('button', { name: /Organism/ }))
    expect(header('Organism')).toHaveAttribute('aria-sort', 'ascending')
    expect(header('All specimens')).not.toHaveAttribute('aria-sort')
    expect(organismRows(table).map(([name]) => name)).toEqual([
      'Coagulase-negative staphylococci',
      'Escherichia coli',
      'Klebsiella pneumoniae',
      'Salmonella species',
      'Staphylococcus aureus',
    ])
    // Urine, most first; ties at 0 by name.
    await user.click(within(table).getByRole('button', { name: /Urine/ }))
    expect(header('Urine')).toHaveAttribute('aria-sort', 'descending')
    expect(organismRows(table).map(([name, , , urine]) => [name, urine])).toEqual([
      ['Escherichia coli', '26'],
      ['Klebsiella pneumoniae', '12'],
      ['Coagulase-negative staphylococci', '0'],
      ['Salmonella species', '0'],
      ['Staphylococcus aureus', '0'],
    ])
    await user.click(within(table).getByRole('button', { name: /Blood/ }))
    expect(header('Blood')).toHaveAttribute('aria-sort', 'descending')
    await user.click(within(table).getByRole('button', { name: /Blood/ }))
    expect(header('Blood')).toHaveAttribute('aria-sort', 'ascending')
    expect(organismRows(table).map(([, , blood]) => blood)).toEqual(['2', '3', '5', '8', '12'])
  })

  it('draws positivity by specimen from the API’s rates', async () => {
    asMe(MICRO_HEAD)
    const { user } = await openDashboard('/d/micro')
    await drawing('Culture positivity by specimen, all facilities')
    const rows = await tableRows(user, 'Culture positivity by specimen, all facilities')
    expect(rows).toEqual([
      [
        'Specimen',
        'Performed cultures (count)',
        'Grew an organism (count)',
        'Positivity (%)',
        '95% confidence interval (%)',
        'Note',
      ],
      ['Blood', '120', '36', '30.0%', '25.0% to 35.0%', ''],
      ['Urine', '200', '50', '25.0%', '20.0% to 30.0%', ''],
      ['Other', '0', '–', '–', '–', 'No performed cultures'],
    ])
  })

  it('says "on" for a single day, as the dashboards do (inPeriod, S2.16)', async () => {
    asMe(MICRO_HEAD, {
      chartFigures: {
        month: () => NO_ISOLATES,
        facility: () => NO_ISOLATES,
        specimen: () => ({ BLOOD: [0, 0], URINE: [0, 0], OTHER: [0, 0] }),
        organisms: () => [],
        organismCounts: () => [],
      },
      figures: () => ({
        cultures: { performed: 0, rejected: 0 },
        bloodPositive: [0, 0],
        bloodContaminated: [0, 0],
        phenotypes: NO_ISOLATES,
      }),
    })
    await openDashboard('/d/micro?range=custom&from=2026-11-17&to=2026-11-17&facility=GPH')
    // By month and by facility.
    expect(
      await screen.findAllByText(
        'No isolates to screen for ESBL on 17 Nov 2026. Choose another time range or facility.',
        {},
        { timeout: 4_000 },
      ),
    ).toHaveLength(2)
    expect(
      await screen.findByText(
        'No performed cultures on 17 Nov 2026. Choose another time range or facility.',
      ),
    ).toBeVisible()
    expect(
      await screen.findByText(
        'No organisms isolated on 17 Nov 2026. Choose another time range or facility.',
      ),
    ).toBeVisible()
  })

  it('says so when a period has nothing to chart', async () => {
    asMe(MICRO_HEAD, {
      chartFigures: {
        month: () => NO_ISOLATES,
        facility: () => NO_ISOLATES,
        specimen: () => ({ BLOOD: [0, 0], URINE: [0, 0], OTHER: [0, 0] }),
        organisms: () => [],
        organismCounts: () => [],
      },
      figures: () => ({
        cultures: { performed: 0, rejected: 0 },
        bloodPositive: [0, 0],
        bloodContaminated: [0, 0],
        phenotypes: NO_ISOLATES,
      }),
    })
    await openDashboard('/d/micro')
    // By month and by facility.
    expect(
      await screen.findAllByText(
        'No isolates to screen for ESBL in 20 Oct – 18 Nov 2026. Choose another time range.',
        {},
        { timeout: 5_000 },
      ),
    ).toHaveLength(2)
    expect(
      await screen.findByText(
        'No performed cultures in 20 Oct – 18 Nov 2026. Choose another time range.',
      ),
    ).toBeVisible()
    expect(
      await screen.findByText(
        'No organisms isolated in 20 Oct – 18 Nov 2026. Choose another time range.',
      ),
    ).toBeVisible()
    // 30 days touch two months: the organisms chart says it needs three (S3b.15).
    expect(screen.getByText(NEEDS_THREE_MONTHS)).toBeVisible()
    // No isolates at all: no hint about 30 screened isolates.
    expect(screen.queryByText(/^Shares need 30 screened isolates/)).toBeNull()
    expect(screen.queryByRole('img')).toBeNull()
  })

  it('shows each chart loading until its figures arrive', async () => {
    let release: (() => void) | undefined
    asMe(MICRO_HEAD, {
      chart: (_request, metric) =>
        metric === 'amr.positivity'
          ? new Promise<Response>((resolve) => {
              release = () => resolve(jsonResponse(500, problem(500, 'Internal Server Error')))
            })
          : undefined,
    })
    await openDashboard('/d/micro')
    const loading = await screen.findByRole('figure', {
      name: 'Culture positivity by specimen, all facilities',
    })
    expect(within(loading).getByRole('status')).toHaveTextContent('Loading the chart…')
    await drawing('ESBL by month, all facilities')
    await waitFor(() => expect(release).toBeDefined())
    release?.()
  })

  it(
    'reserves the same rows before and after the figures arrive (browser review, S3b.9c)',
    { timeout: 20_000 },
    async () => {
      // Every chart series held until the test lets it through (the antibiogram too, S3b.13).
      const held: (() => void)[] = []
      let holding = true
      asMe(MICRO_HEAD, {
        chart: (request) =>
          holding
            ? new Promise<Response>((resolve) => {
                held.push(() => {
                  resolve(fetch(new Request(request)))
                })
              })
            : undefined,
      })
      await openDashboard('/d/micro?resistance=mrsa')
      await waitFor(() => expect(held).toHaveLength(5))

      /** The notes list's reserved rows, and the card class of the organisms table. */
      const reserved = (name: string) =>
        screen
          .getByRole('figure', { name })
          .querySelector('[data-slot="chart-notes"]')
          ?.getAttribute('class')
          ?.match(/min-h-\[calc\(\d+lh\+[\d.]+rem\)\]/)?.[0]
      const organismsCard = () =>
        document.querySelector('[data-slot="amr-top-organisms"]')?.getAttribute('class')
      /**
       * The organisms card's structure (round 3), the same loading and loaded: a stretched,
       * `relative`, clipped card whose content is out of flow beside the positivity card, so
       * the positivity card sets the row's height; at least 18rem; one card element.
       */
      const expectOrganismsStructure = () => {
        const card = document.querySelector('[data-slot="amr-top-organisms"]')!
        expect(card).toHaveClass('relative', 'overflow-hidden', 'xl:min-h-72')
        expect(card.className).not.toMatch(/(^|\s)h-\d/)
        const content = card.querySelector(':scope > [data-slot="amr-top-organisms-content"]')
        expect(content).toHaveClass('flex', 'flex-col', 'xl:absolute', 'xl:inset-0')
        expect(card.parentElement).toHaveClass('items-stretch')
        return card
      }
      const titles = {
        month: 'MRSA by month, all facilities',
        facility: 'MRSA by facility, all facilities',
        positivity: 'Culture positivity by specimen, all facilities',
      }
      const before = {
        month: reserved(titles.month),
        facility: reserved(titles.facility),
        positivity: reserved(titles.positivity),
      }
      expect(before).toEqual({
        month: 'min-h-[calc(2lh+0.25rem)]',
        facility: 'min-h-[calc(2lh+0.25rem)]',
        positivity: 'min-h-[calc(5lh+1rem)]',
      })
      expect(screen.getByText('Loading the table…')).toBeVisible()
      expectOrganismsStructure()
      const classesBefore = organismsCard()
      // The hint's slot is there from the first frame, two lines high and empty (round 2).
      const slot = () => document.querySelector('[data-slot="amr-share-hint-slot"]')
      expect(slot()).toHaveClass('min-h-[2lh]')
      expect(slot()).toBeEmptyDOMElement()
      const slotBefore = slot()

      holding = false
      for (const release of held) release()
      await drawing(titles.month)
      await drawing(titles.facility)
      await drawing(titles.positivity)
      await screen.findByRole('table', { name: /^Top organisms, all facilities/ })
      // The hint arrives in the same slot, which keeps its height: nothing below it moves.
      await waitFor(() => expect(slot()).toHaveTextContent(/^Shares need 30 screened isolates/))
      expect(slot()).toBe(slotBefore)
      expect(slot()).toHaveClass('min-h-[2lh]')
      // The drawn charts keep exactly the rows their loading frames reserved.
      expect({
        month: reserved(titles.month),
        facility: reserved(titles.facility),
        positivity: reserved(titles.positivity),
      }).toEqual(before)
      // Two notes on each resistance chart, as reserved.
      for (const name of [titles.month, titles.facility]) {
        expect(
          within(screen.getByRole('figure', { name })).getAllByRole('listitem').length,
        ).toBeLessThanOrEqual(2)
      }
      // Loaded, the same card; its table scrolls inside the rest of it, under its sticky header.
      const card = expectOrganismsStructure()
      expect(organismsCard()).toBe(classesBefore)
      expect(card.querySelector('[data-slot="table-container"]')).toHaveClass(
        'min-h-0',
        'flex-1',
        'overflow-auto',
        'max-xl:max-h-96',
      )
    },
  )

  it('prints each share on the detected bar the share is of (browser review, S3b.9c)', async () => {
    asMe(MICRO_HEAD, { chartFigures: { month: () => MANY } })
    const { user } = await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    const notes = within(figure('ESBL by month, all facilities'))
    expect(
      notes.getByText(
        'Percentages on the ESBL detected bars: share of screened isolates. Part months cover fewer days.',
      ),
    ).toBeVisible()
    const rows = await tableRows(user, 'ESBL by month, all facilities')
    expect(rows.slice(1).map((row) => row[4])).toEqual(['30.0%', '30.0%'])
  })

  it('says when a chart could not be loaded and offers to try again, leaving the rest', async () => {
    let failing = true
    asMe(MICRO_HEAD, {
      chart: (_request, metric, groupBy) =>
        failing && metric === 'amr.priority_resistance' && groupBy === 'month'
          ? jsonResponse(500, problem(500, 'Internal Server Error'))
          : undefined,
    })
    const { user } = await openDashboard('/d/micro')
    const retry = await screen.findByRole(
      'button',
      { name: 'Try again: ESBL by month, all facilities' },
      { timeout: 10_000 },
    )
    expect(screen.getByText('The chart could not be loaded.')).toBeVisible()
    // The tiles and the other charts are not affected.
    expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent('420')
    await drawing('ESBL by facility, all facilities')

    failing = false
    await waitFor(() => expect(retry).toBeEnabled())
    await user.click(retry)
    await drawing('ESBL by month, all facilities')
    expect(screen.queryByText('The chart could not be loaded.')).toBeNull()
  })

  it('never shows a share the API does not give', async () => {
    // Every cell below 30 screened: no percentage anywhere in the resistance charts.
    asMe(MICRO_HEAD, {
      chartFigures: {
        facility: (code) => (code === 'GPH' ? DEFAULT_CHART_FIGURES.month(0, null) : NO_ISOLATES),
      },
    })
    const { user } = await openDashboard('/d/micro')
    await drawing('ESBL by month, all facilities')
    await drawing('ESBL by facility, all facilities')
    for (const title of ['ESBL by month, all facilities', 'ESBL by facility, all facilities']) {
      const rows = await tableRows(user, title)
      expect(rows.slice(1).every((row) => row[4] === 'Too few isolates')).toBe(true)
      expect(rows.length).toBeGreaterThan(1)
      // The share and interval columns hold no figure at all (3 of 12 would read 25.0%).
      for (const row of rows.slice(1)) {
        expect(row.slice(4)).toEqual(['Too few isolates', '–'])
      }
      expect(
        rows
          .slice(1)
          .flatMap((row) => row.slice(1))
          .join(' '),
      ).not.toMatch(/%/)
    }
  })
})

describe('/d/micro organisms by specimen and over time (S3b.15)', () => {
  beforeAll(async () => {
    await import('./AmrDashboardPage')
    await import('@/components/charts/EChart')
  }, 60_000)

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  const NINETY = '21 Aug – 18 Nov 2026'
  const ALL = 'Organisms by month, all specimens, all facilities'
  const organismsRequests = (backend: Parameters<typeof sentRequests>[0]) =>
    chartRequests(backend).filter((request) => request.metric === 'amr.organisms')
  /** The trend's section, by its heading. */
  const trend = () => screen.getByRole('region', { name: 'Organisms over time' })
  /** The note line reserved above the drawing, and its notes. */
  const notesOf = (title: string) => figure(title).querySelector('[data-slot="chart-notes"]')!
  const footnotesOf = (title: string) =>
    figure(title).querySelector('[data-slot="chart-footnotes"]')?.textContent ?? null

  it(
    'draws the five organisms by month over 90 days, with tabs that ask for nothing',
    { timeout: 20_000 },
    async () => {
      const backend = asMe(MICRO_HEAD)
      const { router, user } = await openDashboard('/d/micro?range=90d')
      await drawing(ALL)
      expect(within(trend()).getByRole('heading', { level: 2 })).toHaveTextContent(
        'Organisms over time',
      )
      expect(
        within(trend()).getByText(
          'The five organisms with the most first isolates in the period, by month. Each month counts a patient once per organism (on the Blood and Urine tabs, once per organism in that specimen), so a month’s count does not depend on the range chosen. Counts, not rates: they also rise and fall with the number of cultures sent.',
        ),
      ).toBeVisible()
      const tabs = within(trend()).getByRole('tablist', { name: 'Specimen shown' })
      expect(
        within(tabs)
          .getAllByRole('tab')
          .map((tab) => tab.textContent),
      ).toEqual(['All specimens', 'Blood', 'Urine'])
      expect(within(tabs).getByRole('tab', { name: 'All specimens' })).toHaveAttribute(
        'aria-selected',
        'true',
      )
      expect(within(figure(ALL)).getByText(NINETY)).toBeVisible()
      // Five organisms: the note line is reserved, and empty.
      expect(notesOf(ALL)).toHaveClass('min-h-[1lh]')
      expect(notesOf(ALL)).toBeEmptyDOMElement()
      expect(footnotesOf(ALL)).toBe(
        'Part months cover fewer days, and the latest days can still rise as cultures are finished.',
      )
      const rows = await tableRows(user, ALL)
      expect(rows).toEqual([
        [
          'Month',
          'Escherichia coli',
          'Klebsiella pneumoniae',
          'Staphylococcus aureus',
          'Salmonella species',
          'Coagulase-negative staphylococci',
        ],
        ['21–31 Aug 2026 (part month)', '10', '6', '2', '1', '1'],
        ['Sep 2026', '10', '6', '2', '1', '1'],
        ['Oct 2026', '10', '6', '2', '1', '1'],
        ['1–18 Nov 2026 (part month)', '10', '6', '2', '1', '1'],
      ])
      // The data table's names in italics, as in the table above.
      const region = screen.getByRole('region', { name: `Data table: ${ALL}` })
      expect(within(region).getByText('Escherichia coli').tagName).toBe('I')
      expect(within(region).getByText('Coagulase-negative staphylococci').tagName).not.toBe('I')

      // The tabs: one request served them all.
      const before = organismsRequests(backend).length
      expect(before).toBe(1)
      await user.click(within(tabs).getByRole('tab', { name: 'Blood' }))
      await drawing('Organisms by month, blood, all facilities')
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ range: '90d', specimen: 'blood' }),
      )
      // Keyboard: the arrow keys move between the tabs, each with its focus ring.
      const urine = within(tabs).getByRole('tab', { name: 'Urine' })
      expect(urine).toHaveClass('focus-visible:outline-2', 'focus-visible:outline-focus')
      await user.keyboard('{ArrowRight}')
      expect(urine).toHaveFocus()
      await drawing('Organisms by month, urine, all facilities')
      expect(
        within(figure('Organisms by month, urine, all facilities')).getByText(
          'Only 2 organisms were isolated from urine in the period.',
        ),
      ).toBeVisible()
      expect(notesOf('Organisms by month, urine, all facilities')).toHaveClass('min-h-[1lh]')
      await user.click(within(tabs).getByRole('tab', { name: 'All specimens' }))
      await drawing(ALL)
      // All specimens is the default: it leaves the URL.
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '90d' }))
      expect(organismsRequests(backend)).toHaveLength(before)
      // D51: only organisms are ranked; no antibiotic is named outside the antibiogram's slots.
      await screen.findByRole('table', { name: 'Enterobacterales' }, { timeout: 5_000 })
      const outside = textOutsideAgentNames(screen.getByRole('main'), DASHBOARD_SLOTS)
      expect(d51Hits(outside)).toEqual([])
      expect(namesIn(outside, REFERENCE_NAMES)).toEqual([])
    },
  )

  it(
    'needs three calendar months: 30 days say so with no chart and no footnote',
    { timeout: 20_000 },
    async () => {
      asMe(MICRO_HEAD)
      await openDashboard('/d/micro')
      await screen.findByRole('table', { name: /^Top organisms, all facilities/ })
      const panel = await within(trend()).findByRole('region', { name: ALL })
      expect(within(panel).getByText(NEEDS_THREE_MONTHS)).toBeVisible()
      expect(within(trend()).queryByRole('img')).toBeNull()
      expect(trend()).not.toHaveTextContent('Part months cover fewer days')
    },
  )

  it.each([
    ['blood', 'Organisms by month, blood, all facilities'],
    ['urine', 'Organisms by month, urine, all facilities'],
  ])('opens on ?specimen=%s', async (value, title) => {
    asMe(MICRO_HEAD)
    await openDashboard(`/d/micro?range=90d&specimen=${value}`)
    await drawing(title)
    expect(
      screen.getByRole('tab', { name: value === 'blood' ? 'Blood' : 'Urine' }),
    ).toHaveAttribute('aria-selected', 'true')
  })

  it.each([
    ['an unknown value', 'xyz'],
    ['upper case', 'BLOOD'],
    ['the default written out', 'all'],
  ])('reads %s as all specimens and leaves the address as it is', async (_, value) => {
    asMe(MICRO_HEAD)
    const { router } = await openDashboard(`/d/micro?range=90d&specimen=${value}`)
    await drawing(ALL)
    expect(screen.getByRole('tab', { name: 'All specimens' })).toHaveAttribute(
      'aria-selected',
      'true',
    )
    expect(router.state.location.search.specimen).toBe(value)
    // The page writes nothing back: the address keeps what was typed, in one history entry.
    expect(router.history.location.search).toContain(`specimen=${value}`)
    expect(router.history.length).toBe(1)
  })

  it(
    'shows 0 under All specimens with its sentence, and the All specimens tab’s own text (the B case)',
    { timeout: 20_000 },
    async () => {
      asMe(MICRO_HEAD, {
        chartFigures: {
          organismCounts: (facility) =>
            facility === 'GPH'
              ? [{ code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', total: counts(0, 1, 0, 0) }]
              : DEFAULT_ORGANISM_COUNTS(facility),
        },
      })
      const { user } = await openDashboard('/d/micro?range=90d&facility=GPH')
      const table = await screen.findByRole('table', {
        name: /^Top organisms, GPH – Georgetown Public Hospital/,
      })
      expect(organismRows(table)).toEqual([['Escherichia coli', '0', '1', '0']])
      expect(
        screen.getByText(
          '0 first isolates of 0 organisms across all specimens; blood 1, urine 0, other specimens 0.',
        ),
      ).toBeVisible()
      const sentence = screen.getByText(
        'A 0 under All specimens means those patients’ first isolate of the organism was at another facility.',
      )
      // In the note under the table, right after what the figures count.
      const note = sentence.closest('p')!
      expect(table.parentElement!.nextElementSibling).toBe(note)
      expect(note).toHaveTextContent(
        'Each patient’s first isolate of an organism in the period. Blood, urine and other specimens are each counted on their own, so together they can be more than all specimens. A 0 under All specimens means those patients’ first isolate of the organism was at another facility.',
        { normalizeWhitespace: false },
      )
      // Assistive technology reads the note as the table's description.
      expect(table).toHaveAttribute('aria-describedby', note.id)
      expect(table).toHaveAccessibleDescription(
        'Each patient’s first isolate of an organism in the period. Blood, urine and other specimens are each counted on their own, so together they can be more than all specimens. A 0 under All specimens means those patients’ first isolate of the organism was at another facility.',
      )

      const allTitle = 'Organisms by month, all specimens, GPH – Georgetown Public Hospital'
      const panel = await within(trend()).findByRole('region', { name: allTitle })
      expect(
        within(panel).getByText(
          `No organism’s first isolate across all specimens was at this facility in ${NINETY}. Choose the Blood or Urine tab.`,
        ),
      ).toBeVisible()
      await user.click(screen.getByRole('tab', { name: 'Blood' }))
      const blood = 'Organisms by month, blood, GPH – Georgetown Public Hospital'
      await drawing(blood)
      expect(
        within(figure(blood)).getByText('Only 1 organism was isolated from blood in the period.'),
      ).toBeVisible()
    },
  )

  it(
    'shows no row and the empty text for an organism with only a month count (the C case)',
    { timeout: 20_000 },
    async () => {
      asMe(MICRO_HEAD, {
        chartFigures: {
          organismCounts: (facility) =>
            facility === 'GPH'
              ? [
                  {
                    code: 'ESCHERICHIA_COLI',
                    name: 'Escherichia coli',
                    total: counts(0, 0, 0, 0),
                    byMonth: (index) => (index === 2 ? counts(1, 0, 1, 0) : counts(0, 0, 0, 0)),
                  },
                ]
              : DEFAULT_ORGANISM_COUNTS(facility),
        },
      })
      const { user } = await openDashboard('/d/micro?range=90d&facility=GPH')
      const empty = `No organisms isolated in ${NINETY}. Choose another time range or facility.`
      // The table and the All specimens tab agree.
      await waitFor(() => expect(screen.getAllByText(empty)).toHaveLength(2), { timeout: 5_000 })
      expect(screen.queryByRole('table', { name: /^Top organisms/ })).toBeNull()
      expect(
        screen.queryByText(/first isolates? of \d+ organisms? across all specimens/),
      ).toBeNull()
      expect(screen.queryByText(/^Each patient’s first isolate/)).toBeNull()
      await user.click(screen.getByRole('tab', { name: 'Urine' }))
      expect(
        await screen.findByText(
          `No first isolates from urine in ${NINETY}. Choose another time range or facility.`,
        ),
      ).toBeVisible()
      expect(within(trend()).queryByRole('img')).toBeNull()
    },
  )

  it('says how many first isolates other specimens hold when no row is listed', async () => {
    asMe(MICRO_HEAD, {
      chartFigures: {
        organismCounts: (facility) =>
          facility === 'GPH'
            ? [{ code: 'PROTEUS_MIRABILIS', name: 'Proteus mirabilis', total: counts(0, 0, 0, 1) }]
            : DEFAULT_ORGANISM_COUNTS(facility),
      },
    })
    await openDashboard('/d/micro?range=90d&facility=GPH')
    const text = `No first isolates across all specimens, from blood or from urine in ${NINETY}; other specimens: 1 first isolate. Choose another time range or facility.`
    // In the table card, and on the All specimens tab (the table's text).
    await waitFor(() => expect(screen.getAllByText(text)).toHaveLength(2), { timeout: 5_000 })
  })

  it(
    'never lists an organism counted only under other specimens, whatever the sort',
    { timeout: 20_000 },
    async () => {
      asMe(MICRO_HEAD, {
        chartFigures: {
          organismCounts: (facility) =>
            facility === 'GPH'
              ? [
                  { code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', total: counts(3, 1, 2, 0) },
                  {
                    code: 'ACINETOBACTER',
                    name: 'Acinetobacter baumannii',
                    total: counts(0, 0, 0, 2),
                  },
                ]
              : DEFAULT_ORGANISM_COUNTS(facility),
        },
      })
      const { user } = await openDashboard('/d/micro?range=90d&facility=GPH')
      const table = await screen.findByRole('table', { name: /^Top organisms, GPH/ })
      expect(
        screen.getByText(
          '3 first isolates of 1 organism across all specimens; blood 1, urine 2, other specimens 2.',
        ),
      ).toBeVisible()
      for (const column of ['Organism', 'All specimens', 'Blood', 'Urine']) {
        const button = within(table).getByRole('button', { name: new RegExp(column) })
        await user.click(button)
        if (column !== 'Organism') await user.click(button)
        expect(within(table).getByRole('columnheader', { name: column })).toHaveAttribute(
          'aria-sort',
          'ascending',
        )
        expect(organismRows(table)).toEqual([['Escherichia coli', '3', '1', '2']])
      }
      expect(table).not.toHaveTextContent('Acinetobacter')
    },
  )

  it(
    'shows one failure in both the table and the chart, and one retry serves both',
    { timeout: 20_000 },
    async () => {
      let failing = true
      const backend = asMe(MICRO_HEAD, {
        chart: (_request, metric) =>
          failing && metric === 'amr.organisms'
            ? jsonResponse(500, problem(500, 'Internal Server Error'))
            : undefined,
      })
      const { user } = await openDashboard('/d/micro?range=90d')
      const tableRetry = await screen.findByRole(
        'button',
        { name: 'Try again: Top organisms, all facilities' },
        { timeout: 10_000 },
      )
      expect(screen.getByRole('button', { name: `Try again: ${ALL}` })).toBeVisible()
      expect(screen.getByText('The table could not be loaded.')).toBeVisible()
      expect(within(trend()).getByText('The chart could not be loaded.')).toBeVisible()
      const failed = organismsRequests(backend).length

      failing = false
      await user.click(tableRetry)
      await screen.findByRole('table', { name: /^Top organisms, all facilities/ })
      await drawing(ALL)
      expect(screen.queryByText('The chart could not be loaded.')).toBeNull()
      expect(organismsRequests(backend)).toHaveLength(failed + 1)
    },
  )

  it(
    'keeps the table’s and chart’s old figures, named, while a facility’s load',
    { timeout: 20_000 },
    async () => {
      let release: (() => void) | undefined
      let holding = true
      asMe(MICRO_HEAD, {
        chart: (request, metric) => {
          if (!holding || metric !== 'amr.organisms') return undefined
          if (new URL(request.url).searchParams.get('facility') !== 'GPH') return undefined
          // Held until the test lets it through, then answered as usual.
          return new Promise<Response>((resolve) => {
            release = () => {
              holding = false
              resolve(fetch(new Request(request)))
            }
          })
        },
      })
      const { user } = await openDashboard('/d/micro?range=90d')
      await drawing(ALL)
      await waitFor(() =>
        expect(within(facilitySelectIn()).getAllByRole('option').length).toBeGreaterThan(1),
      )
      await user.selectOptions(facilitySelectIn(), 'GPH')
      await waitFor(() => expect(release).toBeDefined())
      // The other charts move to the facility; the organisms stay national, named and updating.
      await drawing('Culture positivity by specimen, GPH – Georgetown Public Hospital')
      const card = document.querySelector('[data-slot="amr-top-organisms"]')!
      expect(card).toHaveAttribute('aria-busy', 'true')
      expect(within(card as HTMLElement).getByText('Updating the table…')).toBeVisible()
      expect(
        within(card as HTMLElement).getByRole('heading', { name: 'Top organisms, all facilities' }),
      ).toBeVisible()
      expect(figure(ALL)).toHaveAttribute('aria-busy', 'true')
      expect(within(figure(ALL)).getByText('Updating the chart…')).toBeVisible()
      release?.()
      await screen.findByRole('table', { name: /^Top organisms, GPH/ })
    },
  )

  it('reserves the drawn chart’s rows while it loads', { timeout: 20_000 }, async () => {
    let release: (() => void) | undefined
    let holding = true
    asMe(MICRO_HEAD, {
      chart: (request, metric) =>
        holding && metric === 'amr.organisms'
          ? new Promise<Response>((resolve) => {
              release = () => {
                holding = false
                resolve(fetch(new Request(request)))
              }
            })
          : undefined,
    })
    await openDashboard('/d/micro?range=90d')
    const loading = await screen.findByRole('figure', { name: ALL })
    expect(within(loading).getByRole('status')).toHaveTextContent('Loading the chart…')
    expect(screen.getByText('Loading the table…')).toBeVisible()
    expect(notesOf(ALL)).toHaveClass('min-h-[1lh]')
    expect(footnotesOf(ALL)).toBe(
      'Part months cover fewer days, and the latest days can still rise as cultures are finished.',
    )
    await waitFor(() => expect(release).toBeDefined())
    release?.()
    await drawing(ALL)
    expect(notesOf(ALL)).toHaveClass('min-h-[1lh]')
  })
})

const facilitySelectIn = () => screen.getByRole('combobox', { name: 'Facility' })
