import { QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRouter,
  RouterProvider,
} from '@tanstack/react-router'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { Dispatch, SetStateAction } from 'react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { amrDashboardKeys } from '@/api/amr'
import type { Me } from '@/api/auth'
import { dashboardKeys } from '@/api/dashboard'
import {
  amrDashboardFixture,
  DIRECTOR_WITH_MICRO,
  FACILITY_FIGURES,
  MICRO_DATA_ENTRY,
  MICRO_HEAD,
  NATIONAL_FIGURES,
  NO_FIGURES,
  stubAmrBackend,
  type AmrBackendOptions,
  type AmrFigures,
} from '@/test/amrBackend'
import {
  D51_BANNED,
  d51Hits,
  DASHBOARD_NAME_SLOTS,
  namesIn,
  referenceAntibioticNames,
  textOutsideAgentNames,
} from '@/test/d51'
import { periods, stubDashboardBackend } from '@/test/dashboardBackend'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'
import { TODAY_COUNTS_NOTE } from '@/features/dashboard/dashboardView'
import { PageReadyContext } from '@/features/shell/pageReady'
import { createQueryClient } from '@/lib/queryClient'
import { renderRoute } from '@/test/renderRoute'

import { AmrDashboardPage } from './AmrDashboardPage'
import { ALL_FACILITIES } from './FacilityFilter'

/*
 * The Microbiology (AMR) dashboard (plan S3b.9b) on the real route tree
 * against a fake backend: the KPI row in plain language with the counts
 * behind each share, "Too few isolates" where the API gives no share, the
 * facility filter in the URL and in the request, the not-found state, the
 * loading, error, being-prepared and empty states, and who may open it.
 * Synthetic figures only.
 */

const HOUR = 3_600_000

/** The antibiotic reference list's names (antibiotics.json), never read from the page. */
const REFERENCE_NAMES = referenceAntibioticNames()
/** The dashboard's name slots: the reference names, only in the antibiogram's key and headers. */
const DASHBOARD_SLOTS = { names: REFERENCE_NAMES, permitted: DASHBOARD_NAME_SLOTS }

/** 18 Nov 2026, 12:00 in Guyana: every expected date follows from it. */
const NOW = new Date('2026-11-18T16:00:00Z')

function asMe(me: Me, options: Partial<AmrBackendOptions> = {}) {
  const backend = stubAmrBackend({ me, now: NOW, ...options })
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${me.username}`, expiresAt)
  return backend
}

/** The `GET /departments/{code}/dashboard` requests, as path and query. */
function dashboardRequests(backend: Parameters<typeof sentRequests>[0]) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname.endsWith('/dashboard'))
    .map((url) => ({ path: url.pathname, query: Object.fromEntries(url.searchParams) }))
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

const tile = (name: string) => screen.findByRole('group', { name })
const facilitySelect = () => screen.getByRole('combobox', { name: 'Facility' })

describe('/d/micro AMR dashboard', () => {
  beforeAll(async () => {
    // The chart wrapper too: the page-ready tests wait for every chart to be drawn (S3b.9d).
    await import('@/components/charts/EChart')
    await import('./AmrDashboardPage')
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

  describe('KPI row', () => {
    it('shows every KPI in plain language with the counts behind each share', async () => {
      const backend = asMe(MICRO_HEAD)
      await openDashboard('/d/micro')
      expect(document.title).toBe('Dashboard – Microbiology – NPHRL Lab Data Platform')

      const cultures = await tile('Cultures received')
      expect(cultures).toHaveTextContent('420')
      expect(cultures).toHaveTextContent('412 performed, 8 rejected.')

      const positive = await tile('Blood cultures positive')
      expect(positive).toHaveTextContent('30.0%')
      expect(positive).toHaveTextContent('36 of 120 performed blood cultures grew an organism.')
      expect(positive).toHaveTextContent('95% confidence interval 25.0% to 35.0%.')
      expect(positive).not.toHaveTextContent('Low confidence')

      const contaminated = await tile('Blood cultures possibly contaminated')
      expect(contaminated).toHaveTextContent('5.0%')
      expect(contaminated).toHaveTextContent(
        '6 of 120 performed blood cultures recorded as possible contamination.',
      )
      // All facilities: no all-facilities line, and the culture row's own height (S3b.9d).
      expect(screen.queryByText(/^All facilities:/)).toBeNull()
      for (const box of [cultures, positive, contaminated]) {
        expect(box).toHaveClass('min-h-70')
        expect(box).not.toHaveClass('min-h-90')
      }

      const esbl = await tile('ESBL among Enterobacterales')
      expect(esbl).toHaveTextContent('27.5%')
      expect(esbl).toHaveTextContent('ESBL in 22 of 80 screened isolates.')
      expect(esbl).toHaveTextContent('4 not screened.')
      const cre = await tile('CRE among Enterobacterales')
      expect(cre).toHaveTextContent('6.3%')
      expect(cre).toHaveTextContent('CRE in 5 of 80 screened isolates.')
      const mrsa = await tile('MRSA among Staphylococcus aureus')
      expect(mrsa).toHaveTextContent('29.0%')
      expect(mrsa).toHaveTextContent('MRSA in 9 of 31 screened isolates.')
      expect(mrsa).toHaveTextContent('2 not screened.')

      expect(screen.getByRole('heading', { level: 2, name: 'Cultures' })).toBeVisible()
      expect(screen.getByRole('heading', { level: 2, name: 'Priority resistance' })).toBeVisible()
      expect(
        screen.getByText(
          'Figures for 20 Oct – 18 Nov 2026, today so far, all facilities. Updated 18 Nov 2026, 12:00.',
        ),
      ).toBeVisible()
      expect(facilitySelect()).toHaveValue('')
      expect(within(facilitySelect()).getByRole('option', { name: ALL_FACILITIES })).toBeVisible()
      // National: no facility in the request.
      expect(dashboardRequests(backend)).toEqual([
        { path: '/api/v1/departments/micro/dashboard', query: { range: '30d' } },
      ])
      // Figures only: nothing names, ranks or recommends an antibiotic (D51). The charts are AmrCharts.test.tsx's.
      // The shared D51 lists (src/test/d51.ts, read from the backend's test resources; S3b.12),
      // over the text outside the antibiogram's name slots (S3b.13): names only in the slots.
      await screen.findByRole('table', { name: 'Enterobacterales' }, { timeout: 5_000 })
      const outside = textOutsideAgentNames(screen.getByRole('main'), DASHBOARD_SLOTS)
      expect(d51Hits(outside)).toEqual([])
      expect(namesIn(outside, REFERENCE_NAMES)).toEqual([])
      // The page does name antibiotics, in the slots only, so the narrowing is needed.
      expect(screen.getByRole('main')).toHaveTextContent(D51_BANNED)
      // Organism names in italics; the tiles keep their plain accessible names.
      expect(within(esbl).getByText('Enterobacterales').tagName).toBe('I')
      expect(within(mrsa).getByText('Staphylococcus aureus').tagName).toBe('I')
      // Every tile has a figure: no hint to choose another range.
      expect(screen.queryByText(/^Choose another time range/)).toBeNull()
    })

    it('shows a share from 30 screened isolates and "Too few isolates" at 29', async () => {
      asMe(MICRO_HEAD, {
        figures: () => ({
          ...NATIONAL_FIGURES,
          phenotypes: { ESBL: [10, 30, 0], CRE: [5, 29, 1], MRSA: [0, 30, 0] },
        }),
      })
      await openDashboard('/d/micro')
      const esbl = await tile('ESBL among Enterobacterales')
      expect(esbl).toHaveTextContent('33.3%')
      expect(esbl).toHaveTextContent('ESBL in 10 of 30 screened isolates.')
      expect(esbl).not.toHaveTextContent('Too few isolates')
      const cre = await tile('CRE among Enterobacterales')
      expect(cre).toHaveTextContent('Too few isolates')
      expect(cre).toHaveTextContent('CRE in 5 of 29 screened isolates.')
      expect(cre).not.toHaveTextContent('%')
      // A share of 0 is a figure, not an empty tile.
      expect(await tile('MRSA among Staphylococcus aureus')).toHaveTextContent('0.0%')
      // The advice sits in the tile without a share (browser review, S3b.9c), nowhere else.
      expect(within(cre).getByText('Choose another time range.')).toBeVisible()
      expect(screen.getAllByText(/^Choose another time range/)).toHaveLength(1)
    })

    it('says "Too few isolates" with the counts, never a share of its own, below 30 screened isolates', async () => {
      asMe(MICRO_HEAD)
      await openDashboard('/d/micro?facility=NARH')

      const esbl = await tile('ESBL among Enterobacterales')
      expect(esbl).toHaveTextContent('Too few isolates')
      expect(esbl).toHaveTextContent('ESBL in 3 of 9 screened isolates.')
      expect(esbl).toHaveTextContent('1 not screened.')
      // 3 of 9 is 33.3%: never worked out here.
      expect(esbl).not.toHaveTextContent('%')
      const cre = await tile('CRE among Enterobacterales')
      expect(cre).toHaveTextContent('Too few isolates')
      expect(cre).toHaveTextContent('0 not screened.')
      expect(cre).not.toHaveTextContent('%')
      const mrsa = await tile('MRSA among Staphylococcus aureus')
      expect(mrsa).toHaveTextContent('Too few isolates')
      expect(mrsa).toHaveTextContent('No screened isolates.')
      expect(mrsa).toHaveTextContent('2 not screened.')
      // In each tile without a share (browser review, S3b.9c); another facility can help, as one
      // is chosen. No line left alone under the row.
      for (const box of [esbl, cre, mrsa]) {
        expect(within(box).getByText('Choose another time range or facility.')).toBeVisible()
      }
      expect(screen.getAllByText('Choose another time range or facility.')).toHaveLength(3)
      // One height per tile row in every state (browser review, round 2): the resistance row's
      // and the culture row's tallest state at 1366 px. With a facility selected the culture row
      // also holds the all-facilities line (S3b.9d, FACILITY_CULTURE_TILE_HEIGHT).
      for (const box of [esbl, cre, mrsa]) expect(box).toHaveClass('min-h-60')
      for (const name of [
        'Cultures received',
        'Blood cultures positive',
        'Blood cultures possibly contaminated',
      ]) {
        expect(await tile(name)).toHaveClass('min-h-90')
        expect(await tile(name)).not.toHaveClass('min-h-70')
      }

      // A blood-culture rate on fewer than 30 is the API's rate, with a low-confidence note.
      const positive = await tile('Blood cultures positive')
      expect(positive).toHaveTextContent('33.3%')
      expect(positive).toHaveTextContent('4 of 12 performed blood cultures grew an organism.')
      expect(positive).toHaveTextContent('Low confidence: based on 12 blood cultures.')
    })

    it('says once under the culture tiles that counts include today when the range ends today (S2.16)', async () => {
      asMe(MICRO_HEAD)
      await openDashboard('/d/micro')
      const note = await screen.findByText(TODAY_COUNTS_NOTE)
      expect(note).toHaveAttribute('data-slot', 'today-note')
      // Under the culture tiles, outside every status region (not announced on each update).
      expect(note.closest('section')).toBe(
        screen.getByRole('heading', { level: 2, name: 'Cultures' }).closest('section'),
      )
      expect(note.closest('[role="status"]')).toBeNull()
      expect(screen.getAllByText(TODAY_COUNTS_NOTE)).toHaveLength(1)
    })

    it('leaves the today line out when the range ends before today', async () => {
      asMe(MICRO_HEAD)
      await openDashboard('/d/micro?range=custom&from=2026-11-01&to=2026-11-10')
      expect(await tile('Cultures received')).toBeVisible()
      expect(screen.queryByText(TODAY_COUNTS_NOTE)).toBeNull()
    })

    it('says there are no cultures when the period has none', async () => {
      asMe(MICRO_HEAD, { figures: () => NO_FIGURES })
      await openDashboard('/d/micro')

      const cultures = await tile('Cultures received')
      expect(cultures).toHaveTextContent('No cultures received')
      expect(cultures).not.toHaveTextContent(/\d/)
      // The same heights as with figures (browser review, round 2); "All facilities" keeps the
      // culture row's own height, not the facility reserve (S3b.9d design review).
      for (const box of [
        cultures,
        await tile('Blood cultures positive'),
        await tile('Blood cultures possibly contaminated'),
      ]) {
        expect(box).toHaveClass('min-h-70')
        expect(box).not.toHaveClass('min-h-90')
      }
      const positive = await tile('Blood cultures positive')
      expect(positive).toHaveTextContent('No blood cultures performed')
      expect(positive).not.toHaveTextContent(/%|\d/)
      const contaminated = await tile('Blood cultures possibly contaminated')
      expect(contaminated).toHaveTextContent('No blood cultures performed')
      for (const name of [
        'ESBL among Enterobacterales',
        'CRE among Enterobacterales',
        'MRSA among Staphylococcus aureus',
      ]) {
        const phenotype = await tile(name)
        // No isolates at all: "No isolates", not "Too few isolates" (browser review, S3b.9c).
        expect(phenotype).toHaveTextContent('No isolates')
        expect(phenotype).not.toHaveTextContent('Too few isolates')
        expect(phenotype).not.toHaveTextContent(/\d/)
        expect(within(phenotype).getByText('Choose another time range.')).toBeVisible()
        expect(phenotype).toHaveClass('min-h-60')
      }
      // In each tile without figures, culture and resistance alike, and nowhere else (browser
      // review, round 2); no facility is chosen, so only the range is suggested.
      // "Cultures positive" (all specimens, S3b.15) says none were performed too.
      const all = await tile('Cultures positive')
      expect(all).toHaveTextContent('No cultures performed')
      expect(all).toHaveClass('min-h-70')
      for (const box of [cultures, all, positive, contaminated]) {
        expect(within(box).getByText('Choose another time range.')).toBeVisible()
      }
      const advice = screen.getAllByText(/^Choose another time range/)
      expect(advice).toHaveLength(7)
      expect(advice.every((line) => line.closest('[data-slot="kpi"]') !== null)).toBe(true)
      expect(document.querySelector('[data-slot="amr-empty-hint"]')).toBeNull()
    })
  })

  describe('facility filter', () => {
    it('reads the facility from the URL and sends it with the request', async () => {
      const backend = asMe(MICRO_HEAD)
      await openDashboard('/d/micro?facility=NARH&range=7d')
      expect(await tile('Cultures received')).toHaveTextContent('40 performed, 1 rejected.')
      await waitFor(() => expect(facilitySelect()).toHaveValue('NARH'))
      expect(
        screen.getByText(
          'Figures for 12 Nov – 18 Nov 2026, today so far, NARH – New Amsterdam Regional Hospital. Updated 18 Nov 2026, 12:00.',
        ),
      ).toBeVisible()
      // Exactly one request for the facility, and exactly one for all facilities over the same
      // range (the contamination tile's reference, S3b.9d), asked for alongside it.
      const requests = dashboardRequests(backend)
      expect(requests.filter((request) => 'facility' in request.query)).toEqual([
        {
          path: '/api/v1/departments/micro/dashboard',
          query: { range: '7d', facility: 'NARH' },
        },
      ])
      expect(requests.filter((request) => !('facility' in request.query))).toEqual([
        { path: '/api/v1/departments/micro/dashboard', query: { range: '7d' } },
      ])
      expect(requests).toHaveLength(2)
    })

    it('switches facility in the URL and the request, keeping the time range', async () => {
      const backend = asMe(MICRO_HEAD)
      const { router, user } = await openDashboard('/d/micro?range=7d')
      expect(await tile('Cultures received')).toHaveTextContent('420')

      await waitFor(() =>
        expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
      )
      // Facilities by name, as on the registration screen, "All facilities" first.
      const options = within(facilitySelect())
        .getAllByRole('option')
        .map((option) => option.textContent)
      expect(options[0]).toBe(ALL_FACILITIES)
      expect(options).toContain('GPH – Georgetown Public Hospital')

      await user.selectOptions(facilitySelect(), 'GPH')
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ range: '7d', facility: 'GPH' }),
      )
      await waitFor(() =>
        expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent(
          '40 performed, 1 rejected.',
        ),
      )
      expect(
        await screen.findByText(
          /^Figures for 12 Nov – 18 Nov 2026, today so far, GPH – Georgetown/,
        ),
      ).toBeVisible()
      // Still the last request: the all-facilities 7-day answer the contamination tile's line
      // needs (S3b.9d) is cached from the first load, so choosing GPH asks for nothing else.
      expect(dashboardRequests(backend).at(-1)).toEqual({
        path: '/api/v1/departments/micro/dashboard',
        query: { range: '7d', facility: 'GPH' },
      })

      // The range changes, the facility stays.
      await user.click(screen.getByRole('button', { name: '90 days' }))
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ range: '90d', facility: 'GPH' }),
      )
      await waitFor(() =>
        expect(
          dashboardRequests(backend)
            .filter((request) => 'facility' in request.query)
            .at(-1),
        ).toEqual({
          path: '/api/v1/departments/micro/dashboard',
          query: { range: '90d', facility: 'GPH' },
        }),
      )
      // And all facilities over the new range, for the contamination tile's line (S3b.9d).
      await waitFor(() =>
        expect(dashboardRequests(backend)).toContainEqual({
          path: '/api/v1/departments/micro/dashboard',
          query: { range: '90d' },
        }),
      )

      // Back to every facility: no facility in the URL or in any request sent after the switch.
      const beforeSwitch = dashboardRequests(backend).length
      await user.selectOptions(facilitySelect(), '')
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '90d' }))
      await waitFor(() =>
        expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent(
          '412 performed, 8 rejected.',
        ),
      )
      expect(
        dashboardRequests(backend)
          .slice(beforeSwitch)
          .filter((request) => 'facility' in request.query),
      ).toEqual([])
      // The national figures, with no all-facilities line of their own.
      const contaminated = screen.getByRole('group', {
        name: 'Blood cultures possibly contaminated',
      })
      expect(contaminated).toHaveTextContent('6 of 120 performed blood cultures')
      expect(contaminated).not.toHaveTextContent('All facilities:')
    })

    it('keeps the old figures, named, while a new facility loads', async () => {
      let release: (() => void) | undefined
      asMe(MICRO_HEAD, {
        dashboard: (request) => {
          const facility = new URL(request.url).searchParams.get('facility')
          if (facility !== 'GPH') return undefined
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          const body = amrDashboardFixture(range, previousRange, 'GPH', FACILITY_FIGURES)
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { user } = await openDashboard('/d/micro')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      await waitFor(() =>
        expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
      )
      await user.selectOptions(facilitySelect(), 'GPH')
      expect(
        await screen.findByText(
          'Showing 20 Oct – 18 Nov 2026, all facilities, while the new figures load.',
        ),
      ).toBeVisible()
      expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent('420')
      // Still the old figures once the request for the new facility has gone out.
      await waitFor(() => expect(release).toBeDefined())
      // The national figures kept on screen never get the all-facilities line (S3b.9d).
      expect(screen.queryByText(/^All facilities:/)).toBeNull()
      expect(
        screen.getByText(
          'Showing 20 Oct – 18 Nov 2026, all facilities, while the new figures load.',
        ),
      ).toBeVisible()
      release?.()
      await waitFor(() =>
        expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent(
          '40 performed, 1 rejected.',
        ),
      )
      expect(
        screen.getByRole('group', { name: 'Blood cultures possibly contaminated' }),
      ).toHaveTextContent('All facilities: 5.0% (6 of 120 blood cultures).')
    })

    it('shows a not-found state for an unknown facility, with a way back to all facilities', async () => {
      const backend = asMe(MICRO_HEAD)
      const { router, user } = await openDashboard('/d/micro?facility=XYZ&range=7d')
      expect(
        await screen.findByRole('heading', { level: 2, name: 'Facility not found' }),
      ).toBeVisible()
      expect(screen.getByText(/No facility on the list has the code “XYZ”/)).toBeVisible()
      // No figures for it, and no error wording or retry.
      expect(screen.queryByRole('group', { name: 'Cultures received' })).toBeNull()
      expect(screen.queryByRole('alert')).toBeNull()
      // Exactly one request carries XYZ; the all-facilities one sent alongside (S3b.9d) is not
      // used here, and no line shows anywhere.
      await waitFor(() => expect(dashboardRequests(backend)).toHaveLength(2))
      expect(dashboardRequests(backend).filter((request) => 'facility' in request.query)).toEqual([
        { path: '/api/v1/departments/micro/dashboard', query: { range: '7d', facility: 'XYZ' } },
      ])
      expect(
        dashboardRequests(backend).filter((request) => !('facility' in request.query)),
      ).toEqual([{ path: '/api/v1/departments/micro/dashboard', query: { range: '7d' } }])
      expect(screen.queryByText(/^All facilities:/)).toBeNull()
      await waitFor(() =>
        expect(
          within(facilitySelect()).getByRole<HTMLOptionElement>('option', {
            name: 'XYZ – not found',
          }).selected,
        ).toBe(true),
      )
      expect(
        within(facilitySelect()).getByRole('option', { name: 'XYZ – not found' }),
      ).toBeDisabled()

      await user.click(screen.getByRole('link', { name: 'Show all facilities' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
      expect(await tile('Cultures received')).toHaveTextContent('420')
      expect(screen.queryByText('Facility not found')).toBeNull()
    })

    it('treats an inactive facility as not found', async () => {
      asMe(MICRO_HEAD, {
        facilities: [
          { code: 'GPH', name: 'Georgetown Public Hospital', region: 4, active: true },
          { code: 'OLD', name: 'Closed facility', region: 4, active: false },
        ],
      })
      await openDashboard('/d/micro?facility=OLD')
      expect(
        await screen.findByRole('heading', { level: 2, name: 'Facility not found' }),
      ).toBeVisible()
    })

    it.each([
      ['text with spaces', 'not%20a%20code', 'not a code – not found'],
      ['lower case', 'gph', 'gph – not found'],
      ['a blank value', '%20', 'no code – not found'],
      ['an empty value', '', 'no code – not found'],
      ['surrounding spaces', '%20GPH', 'GPH – not found'],
      ['an over-long code', 'A'.repeat(65), `${'A'.repeat(40)}… – not found`],
      ['a boolean-looking value', 'true', 'true – not found'],
      ['a null-looking value', 'null', 'null – not found'],
      ['a repeated parameter', 'GPH&facility=NARH', '["GPH","NARH"] – not found'],
      ['a JSON array', '%5B%22GPH%22%5D', '["GPH"] – not found'],
    ])(
      'shows %s as not found, sending nothing (never every facility)',
      async (_, value, option) => {
        const backend = asMe(MICRO_HEAD)
        const { router } = await openDashboard(`/d/micro?range=7d&facility=${value}`)
        expect(
          await screen.findByRole('heading', { level: 2, name: 'Facility not found' }),
        ).toBeVisible()
        expect(dashboardRequests(backend)).toEqual([])
        expect(screen.queryByRole('group', { name: 'Cultures received' })).toBeNull()
        const shown = within(facilitySelect()).getByRole<HTMLOptionElement>('option', {
          name: option,
        })
        expect(shown.selected).toBe(true)
        expect(shown).toBeDisabled()
        expect(router.state.location.search.facility).toBeDefined()
      },
    )

    it('says when the address gives a facility without a code', async () => {
      asMe(MICRO_HEAD)
      await openDashboard('/d/micro?facility=')
      expect(
        await screen.findByText(/^The address names a facility but gives no code\./),
      ).toBeVisible()
    })

    it('asks the API about a numeric code, never for every facility', async () => {
      const backend = asMe(MICRO_HEAD)
      await openDashboard('/d/micro?range=7d&facility=123')
      expect(
        await screen.findByRole('heading', { level: 2, name: 'Facility not found' }),
      ).toBeVisible()
      expect(screen.getByText(/No facility on the list has the code “123”/)).toBeVisible()
      // Exactly one request for "123", and exactly one for all facilities over the same range
      // (S3b.9d); never one for every facility in place of "123".
      await waitFor(() => expect(dashboardRequests(backend)).toHaveLength(2))
      expect(dashboardRequests(backend).filter((request) => 'facility' in request.query)).toEqual([
        {
          path: '/api/v1/departments/micro/dashboard',
          query: { range: '7d', facility: '123' },
        },
      ])
      expect(
        dashboardRequests(backend).filter((request) => !('facility' in request.query)),
      ).toEqual([{ path: '/api/v1/departments/micro/dashboard', query: { range: '7d' } }])
      expect(screen.queryByText(/^All facilities:/)).toBeNull()
    })

    it('treats a 400 on the facility as not found', async () => {
      asMe(MICRO_HEAD, {
        dashboard: () =>
          jsonResponse(
            400,
            problem(400, 'Bad Request', {
              errors: [{ field: 'facility', message: 'is too long' }],
            }),
          ),
      })
      await openDashboard('/d/micro?facility=GPH')
      expect(
        await screen.findByRole('heading', { level: 2, name: 'Facility not found' }),
      ).toBeVisible()
      expect(screen.queryByRole('alert')).toBeNull()
    })

    it('arrowing through the list adds one history entry and asks once, for the last facility', async () => {
      const backend = asMe(MICRO_HEAD)
      const { router } = await openDashboard('/d/micro?range=7d')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      await waitFor(() =>
        expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
      )
      const before = router.history.length
      // Three changes in a row while the list keeps focus, as the arrow keys make them.
      const select = facilitySelect()
      fireEvent.focus(select)
      for (const code of ['GPH', 'NARH', 'LRH']) {
        fireEvent.change(select, { target: { value: code } })
      }
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ range: '7d', facility: 'LRH' }),
      )
      expect(router.history.length).toBe(before + 1)
      await waitFor(() =>
        expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent(
          '40 performed, 1 rejected.',
        ),
      )
      // One request, for the facility the list settled on.
      expect(
        dashboardRequests(backend)
          .map((request) => request.query.facility)
          .filter(Boolean),
      ).toEqual(['LRH'])
      fireEvent.blur(select)

      // Back returns to where the visit to the list started: every facility.
      router.history.back()
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
      await waitFor(() =>
        expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent('420'),
      )
    })

    it('gives two deliberate choices two history entries (review round 2)', async () => {
      asMe(MICRO_HEAD)
      const { router } = await openDashboard('/d/micro?range=7d')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      await waitFor(() =>
        expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
      )
      // The list's own clock, moved on by hand between the changes.
      const realNow = performance.now.bind(performance)
      let offset = 0
      const clock = vi.spyOn(performance, 'now').mockImplementation(() => realNow() + offset)
      try {
        const before = router.history.length
        const select = facilitySelect()
        fireEvent.focus(select)
        fireEvent.change(select, { target: { value: 'GPH' } })
        // Half a second later, focus still on the list: the same visit (arrowing on).
        offset += 500
        fireEvent.change(select, { target: { value: 'NARH' } })
        // Two seconds later: a new, deliberate choice.
        offset += 2_000
        fireEvent.change(select, { target: { value: 'LRH' } })
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '7d', facility: 'LRH' }),
        )
        expect(router.history.length).toBe(before + 2)

        router.history.back()
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '7d', facility: 'NARH' }),
        )
        router.history.back()
        await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
        await waitFor(() =>
          expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent(
            '412 performed, 8 rejected.',
          ),
        )
      } finally {
        clock.mockRestore()
      }
    })

    it('moving to a facility that is not a code inside the app never shows or asks for it', async () => {
      const backend = asMe(MICRO_HEAD)
      const { router } = await openDashboard('/d/micro?range=7d')
      expect(await tile('Cultures received')).toHaveTextContent('420')

      router.history.push('/d/micro?range=7d&facility=gph')
      await waitFor(() => expect(router.state.location.search.facility).toBe('gph'))
      // While the new facility settles, the national figures are never named as current.
      expect(screen.queryByText(/^Figures for .*, all facilities\. Updated /)).toBeNull()
      expect(
        await screen.findByRole('heading', { level: 2, name: 'Facility not found' }),
      ).toBeVisible()
      expect(screen.queryByRole('group', { name: 'Cultures received' })).toBeNull()
      expect(dashboardRequests(backend).filter((request) => 'facility' in request.query)).toEqual(
        [],
      )

      // Back: the national figures return, at once.
      router.history.back()
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
      await waitFor(() =>
        expect(screen.getByRole('group', { name: 'Cultures received' })).toHaveTextContent(
          '412 performed, 8 rejected.',
        ),
      )
      expect(screen.queryByText('Facility not found')).toBeNull()
      expect(dashboardRequests(backend).filter((request) => 'facility' in request.query)).toEqual(
        [],
      )
    })

    it('still offers "All facilities" when the facility list cannot be loaded', async () => {
      asMe(MICRO_HEAD, {
        facilityList: () => jsonResponse(500, problem(500, 'Internal Server Error')),
      })
      await openDashboard('/d/micro')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      expect(
        await screen.findByText(
          'The facility list could not be loaded. Reload the page to try again.',
          {},
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(
        within(facilitySelect())
          .getAllByRole('option')
          .map((o) => o.textContent),
      ).toEqual([ALL_FACILITIES])
    })

    it('leaves the facility out of other departments’ dashboards', async () => {
      const backend = stubDashboardBackend({ me: ME_FIXTURES['serology.head'], now: NOW })
      signIn('test-token-serology', new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
      renderRoute('/d/serology?facility=GPH')
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Serology dashboard' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      await waitFor(() => expect(dashboardRequests(backend)).toHaveLength(1))
      expect(dashboardRequests(backend)[0]!.query).toEqual({ range: '30d' })
      expect(screen.queryByRole('combobox', { name: 'Facility' })).toBeNull()
    })
  })

  describe('all-facilities line on the contamination tile (S3b.9d)', () => {
    const CONTAMINATED = 'Blood cultures possibly contaminated'
    /** National 30-day and 7-day figures (NATIONAL_FIGURES): 6 of 120. */
    const LINE = 'All facilities: 5.0% (6 of 120 blood cultures).'
    /** The 90-day national figures of the period-change tests. */
    const LINE_90D = 'All facilities: 3.0% (9 of 300 blood cultures).'
    const NATIONAL_90D: AmrFigures = { ...NATIONAL_FIGURES, bloodContaminated: [9, 300] }
    const SEVEN_DAYS = '12 Nov – 18 Nov 2026'
    const NINETY_DAYS = '21 Aug – 18 Nov 2026'

    const lineIn = (box: HTMLElement) => within(box).queryByText(/^All facilities:/)
    const main = () => document.getElementById('main-content')!
    const isReady = () => main().getAttribute('data-ready') === 'true'
    /** Every chart area of the page drawn (only with a moving clock: ECharts needs time). */
    async function chartsDrawn() {
      await waitFor(
        () => {
          const areas = main().querySelectorAll('[data-slot="chart-area"]')
          expect(areas.length).toBeGreaterThan(0)
          for (const area of areas) expect(area).toHaveAttribute('data-ready', 'true')
        },
        { timeout: 15_000 },
      )
    }
    /** Date moves on (ECharts reports "finished" only then); for the page-ready tests. */
    function movingClock() {
      vi.useRealTimers()
      vi.useFakeTimers({ toFake: ['Date'], shouldAdvanceTime: true })
      vi.setSystemTime(NOW)
    }

    it('ends a facility’s contamination tile with the all-facilities figure, on that tile only', async () => {
      asMe(MICRO_HEAD)
      await openDashboard('/d/micro?facility=NARH&range=7d')
      const contaminated = await tile(CONTAMINATED)
      await waitFor(() => expect(lineIn(contaminated)).not.toBeNull())
      // The facility's own figure, count, interval and note, then the line, last.
      expect(contaminated).toHaveTextContent('8.3%')
      expect(contaminated).toHaveTextContent(
        '1 of 12 performed blood cultures recorded as possible contamination.',
      )
      expect(contaminated).toHaveTextContent('Low confidence: based on 12 blood cultures.')
      const line = lineIn(contaminated)!
      expect(line.textContent).toBe(LINE)
      expect(contaminated.lastElementChild).toBe(line)
      // Positivity, cultures and resistance never show one; the page shows it once.
      for (const name of [
        'Cultures received',
        'Blood cultures positive',
        'ESBL among Enterobacterales',
        'CRE among Enterobacterales',
        'MRSA among Staphylococcus aureus',
      ]) {
        expect(await tile(name)).not.toHaveTextContent('All facilities:')
      }
      expect(screen.getAllByText(/^All facilities:/)).toHaveLength(1)
      // The facility reserve, which holds the line; set 4 px apart from the interval above it.
      expect(contaminated).toHaveClass('min-h-90')
      expect(contaminated).not.toHaveClass('min-h-70')
      expect(line).toHaveClass('mt-1')
      expect(screen.queryByRole('alert')).toBeNull()
    })

    it('takes the facility reserve with the facility, before its line arrives, and keeps it', async () => {
      let release: (() => void) | undefined
      asMe(MICRO_HEAD, {
        dashboard: (request) => {
          if (new URL(request.url).searchParams.get('facility') != null) return undefined
          const { range, previousRange } = periods({ range: '7d' }, NOW)
          const body = amrDashboardFixture(range, previousRange, null, NATIONAL_FIGURES)
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      await openDashboard('/d/micro?facility=NARH&range=7d')
      const contaminated = await tile(CONTAMINATED)
      expect(contaminated).toHaveTextContent('8.3%')
      await waitFor(() => expect(release).toBeDefined())
      const row = () =>
        ['Cultures received', 'Blood cultures positive', CONTAMINATED].map((name) =>
          screen.getByRole('group', { name }),
        )
      // The reference is held: no line yet, and already the facility reserve.
      expect(lineIn(contaminated)).toBeNull()
      for (const box of row()) {
        expect(box).toHaveClass('min-h-90')
        expect(box).not.toHaveClass('min-h-70')
      }
      const before = row().map((box) => box.className)
      release?.()
      await waitFor(() => expect(lineIn(contaminated)?.textContent).toBe(LINE))
      // The line's arrival changes no tile's height.
      expect(row().map((box) => box.className)).toEqual(before)
    })

    it('changes the row’s height once when a facility is chosen, and once when cleared', async () => {
      let release: (() => void) | undefined
      asMe(MICRO_HEAD, {
        dashboard: (request) => {
          if (new URL(request.url).searchParams.get('facility') !== 'NARH') return undefined
          const { range, previousRange } = periods({ range: '7d' }, NOW)
          const body = amrDashboardFixture(range, previousRange, 'NARH', FACILITY_FIGURES)
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { router, user } = await openDashboard('/d/micro?range=7d')
      const contaminated = () => screen.getByRole('group', { name: CONTAMINATED })
      expect(await tile(CONTAMINATED)).toHaveClass('min-h-70')
      await waitFor(() =>
        expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
      )
      // Every state the contamination tile goes through from here on: its height, and "+line"
      // while it holds the all-facilities line.
      const states: string[] = []
      const record = () => {
        // The tile stays on screen throughout (older figures are kept while new ones load).
        const box = screen.queryByRole('group', { name: CONTAMINATED })
        const height = box ? (/min-h-\d+/.exec(box.className)?.[0] ?? '') : 'no tile'
        const line = box?.querySelector('[data-slot="amr-reference"]') ? '+line' : ''
        const state = `${height}${line}`
        if (states.at(-1) !== state) states.push(state)
      }
      record()
      const observer = new MutationObserver(record)
      observer.observe(document.body, {
        subtree: true,
        childList: true,
        attributes: true,
        characterData: true,
      })
      try {
        await user.selectOptions(facilitySelect(), 'NARH')
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '7d', facility: 'NARH' }),
        )
        // On the choice itself, while the national figures are still shown.
        await waitFor(() => expect(contaminated()).toHaveClass('min-h-90'))
        expect(contaminated()).toHaveTextContent('5.0%')
        await waitFor(() => expect(release).toBeDefined())
        release?.()
        await waitFor(() => expect(contaminated()).toHaveTextContent('8.3%'))
        await waitFor(() => expect(lineIn(contaminated())?.textContent).toBe(LINE))
        expect(contaminated()).toHaveClass('min-h-90')

        await user.selectOptions(facilitySelect(), '')
        await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
        await waitFor(() => expect(contaminated()).toHaveTextContent('5.0%'))
        expect(contaminated()).toHaveClass('min-h-70')
      } finally {
        observer.disconnect()
      }
      record()
      // Never the line at the smaller height (clearing keeps the reserve while the facility's
      // figures and line are still shown), and one height change each way: on choosing, the
      // reserve comes at once, over the national figures; the facility's figures arrive with
      // their line (the all-facilities answer is cached); on clearing, the national figures
      // replace them at the row's own height.
      expect(states).not.toContain('min-h-70+line')
      expect(states).toEqual(['min-h-70', 'min-h-90', 'min-h-90+line', 'min-h-70'])
    })

    it('clears to all facilities in one height change when their figures were never cached', async () => {
      // The all-facilities request fails (500, and its one retry) while facilities are shown, so
      // nothing national is cached when the user goes back to "All facilities".
      let failing = true
      const backend = asMe(MICRO_HEAD, {
        dashboard: (request) =>
          failing && new URL(request.url).searchParams.get('facility') == null
            ? jsonResponse(500, problem(500, 'Internal Server Error'))
            : undefined,
      })
      const { router, queryClient, user } = await openDashboard('/d/micro?facility=GPH&range=7d')
      const contaminated = () => screen.getByRole('group', { name: CONTAMINATED })
      expect(await tile(CONTAMINATED)).toHaveTextContent('8.3%')
      const national = amrDashboardKeys.dashboard('micro', { range: '7d' }, null)
      const nationalRequests = () =>
        dashboardRequests(backend).filter((request) => !('facility' in request.query))
      // Settled as failed: the request and its one retry (about a second later), nothing cached.
      await waitFor(() => expect(queryClient.getQueryState(national)?.status).toBe('error'), {
        timeout: 5_000,
      })
      expect(nationalRequests()).toHaveLength(2)
      expect(queryClient.getQueryData(national)).toBeUndefined()
      await waitFor(() =>
        expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
      )

      // Every state the contamination tile goes through, as in the height test.
      const states: string[] = []
      const record = () => {
        const box = screen.queryByRole('group', { name: CONTAMINATED })
        const height = box ? (/min-h-\d+/.exec(box.className)?.[0] ?? '') : 'no tile'
        const line = box?.querySelector('[data-slot="amr-reference"]') ? '+line' : ''
        const state = `${height}${line}`
        if (states.at(-1) !== state) states.push(state)
      }
      record()
      const observer = new MutationObserver(record)
      observer.observe(document.body, {
        subtree: true,
        childList: true,
        attributes: true,
        characterData: true,
      })
      let clearedAt: number | undefined
      try {
        // The user chooses NARH: its figures, still no line (the all-facilities answer failed).
        await user.selectOptions(facilitySelect(), 'NARH')
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '7d', facility: 'NARH' }),
        )
        await waitFor(() =>
          expect(
            screen.getByText(/^Figures for 12 Nov – 18 Nov 2026, today so far, NARH/),
          ).toBeVisible(),
        )
        expect(lineIn(contaminated())).toBeNull()
        expect(nationalRequests()).toHaveLength(2)

        // Then clears back to "All facilities", which now answers.
        failing = false
        clearedAt = states.length
        await user.selectOptions(facilitySelect(), '')
        await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
        await waitFor(() =>
          expect(
            screen.getByText(/^Figures for 12 Nov – 18 Nov 2026, today so far, all facilities\./),
          ).toBeVisible(),
        )
      } finally {
        observer.disconnect()
      }
      record()
      // The national figures, at the row's own height, with no line.
      expect(contaminated()).toHaveTextContent('5.0%')
      expect(contaminated()).toHaveTextContent(
        '6 of 120 performed blood cultures recorded as possible contamination.',
      )
      expect(lineIn(contaminated())).toBeNull()
      expect(contaminated()).toHaveClass('min-h-70')
      expect(screen.queryByRole('alert')).toBeNull()
      // Never the line at the smaller height, and exactly one change, from the reserve, on clearing.
      expect(states).not.toContain('min-h-70+line')
      expect(states).toEqual(['min-h-90', 'min-h-70'])
      expect(clearedAt).toBe(1)
    })

    it.each<[number, [number, number], string]>([
      [29, [3, 29], 'All facilities: 10.3% (3 of 29 blood cultures). Low confidence.'],
      [30, [3, 30], 'All facilities: 10.0% (3 of 30 blood cultures).'],
      [1, [0, 1], 'All facilities: 0.0% (0 of 1 blood culture). Low confidence.'],
    ])(
      'with %i blood cultures for all facilities, reads exactly as the API counts them',
      async (_, counts, expected) => {
        asMe(MICRO_HEAD, {
          figures: (facility) =>
            facility == null
              ? { ...NATIONAL_FIGURES, bloodContaminated: counts }
              : FACILITY_FIGURES,
        })
        await openDashboard('/d/micro?facility=NARH')
        const contaminated = await tile(CONTAMINATED)
        await waitFor(() => expect(lineIn(contaminated)?.textContent).toBe(expected))
      },
    )

    it.each<[string, AmrFigures, AmrFigures]>([
      ['the facility has no performed blood culture', NO_FIGURES, NATIONAL_FIGURES],
      [
        'all facilities have none',
        FACILITY_FIGURES,
        { ...NATIONAL_FIGURES, bloodContaminated: [0, 0] },
      ],
    ])('shows no line when %s', async (_, facilityFigures, nationalFigures) => {
      asMe(MICRO_HEAD, {
        figures: (facility) => (facility == null ? nationalFigures : facilityFigures),
      })
      const { queryClient } = await openDashboard('/d/micro?facility=NARH&range=7d')
      const contaminated = await tile(CONTAMINATED)
      // Both answers in.
      await waitFor(() =>
        expect(
          queryClient.getQueryState(amrDashboardKeys.dashboard('micro', { range: '7d' }, null))
            ?.status,
        ).toBe('success'),
      )
      await waitFor(() => expect(queryClient.isFetching()).toBe(0))
      expect(lineIn(contaminated)).toBeNull()
      expect(screen.queryByText(/^All facilities:/)).toBeNull()
    })

    it.each<[string, string | null]>([
      ['the facility’s new figures', 'NARH'],
      ['the all-facilities figures', null],
    ])('never shows a line for another period while %s are held back', async (_, held) => {
      let release: (() => void) | undefined
      asMe(MICRO_HEAD, {
        dashboard: (request) => {
          const url = new URL(request.url)
          if (url.searchParams.get('range') !== '90d') return undefined
          const facility = url.searchParams.get('facility')
          const { range, previousRange } = periods({ range: '90d' }, NOW)
          const body = amrDashboardFixture(
            range,
            previousRange,
            facility,
            facility == null ? NATIONAL_90D : FACILITY_FIGURES,
          )
          if (facility !== held) return jsonResponse(200, body)
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { user, queryClient } = await openDashboard('/d/micro?facility=NARH&range=7d')
      const contaminated = await tile(CONTAMINATED)
      await waitFor(() => expect(lineIn(contaminated)?.textContent).toBe(LINE))

      // Every state the page goes through: the period the figures are named for, and the line.
      const seen: { status: string; line: string | null }[] = []
      const record = () =>
        seen.push({
          status: (
            document.querySelector('[data-slot="dashboard-updated"]')?.textContent ?? ''
          ).replace(/\s+/g, ' '),
          line: document.querySelector('[data-slot="amr-reference"]')?.textContent ?? null,
        })
      const observer = new MutationObserver(record)
      observer.observe(document.body, { subtree: true, childList: true, characterData: true })
      try {
        await user.click(screen.getByRole('button', { name: '90 days' }))
        // The held request has gone out, and the other one is in.
        await waitFor(() => expect(release).toBeDefined())
        const other = amrDashboardKeys.dashboard(
          'micro',
          { range: '90d' },
          held == null ? 'NARH' : null,
        )
        await waitFor(() => expect(queryClient.getQueryState(other)?.status).toBe('success'))
        record()
        // The facility's figures stay; no line, since the two answers' periods differ.
        const now = screen.getByRole('group', { name: CONTAMINATED })
        expect(now).toHaveTextContent('8.3%')
        expect(lineIn(now)).toBeNull()
        expect(screen.queryByRole('alert')).toBeNull()

        release?.()
        await waitFor(() =>
          expect(lineIn(screen.getByRole('group', { name: CONTAMINATED }))?.textContent).toBe(
            LINE_90D,
          ),
        )
        expect(
          screen.getByText(new RegExp(`^Figures for ${NINETY_DAYS}, today so far, NARH`)),
        ).toBeVisible()
      } finally {
        observer.disconnect()
      }
      record()
      // At no moment a line for a period other than the figures' own.
      expect(seen.some((entry) => entry.line === LINE_90D)).toBe(true)
      for (const entry of seen) {
        if (entry.line == null) continue
        if (entry.status.includes(SEVEN_DAYS)) expect(entry.line).toBe(LINE)
        else {
          expect(entry.status).toContain(NINETY_DAYS)
          expect(entry.line).toBe(LINE_90D)
        }
      }
    })

    it('is not ready while the all-facilities figures load, and ready with the line once in', async () => {
      movingClock()
      let release: (() => void) | undefined
      asMe(MICRO_HEAD, {
        dashboard: (request) => {
          if (new URL(request.url).searchParams.get('facility') != null) return undefined
          const { range, previousRange } = periods({ range: '7d' }, NOW)
          const body = amrDashboardFixture(range, previousRange, null, NATIONAL_FIGURES)
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      await openDashboard('/d/micro?facility=NARH&range=7d')
      const contaminated = await tile(CONTAMINATED)
      expect(contaminated).toHaveTextContent('8.3%')
      await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 5_000 })
      await chartsDrawn()
      // Everything else is in: only the all-facilities answer holds the marker back.
      expect(release).toBeDefined()
      expect(lineIn(contaminated)).toBeNull()
      expect(isReady()).toBe(false)
      await act(() => new Promise((resolve) => setTimeout(resolve, 300)))
      expect(isReady()).toBe(false)

      release?.()
      await waitFor(() => expect(lineIn(contaminated)?.textContent).toBe(LINE))
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
    })

    it('tells the page-ready marker it is not ready until the all-facilities answer is in', async () => {
      let release: (() => void) | undefined
      asMe(MICRO_HEAD, {
        dashboard: (request) => {
          if (new URL(request.url).searchParams.get('facility') != null) return undefined
          const { range, previousRange } = periods({ range: '7d' }, NOW)
          const body = amrDashboardFixture(range, previousRange, null, NATIONAL_FIGURES)
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      // The page alone, with a context that records what it passes to usePageReady (no shell,
      // so the shell's own "nothing fetching" rule cannot hide the page's condition).
      const ready: boolean[] = []
      const record: Dispatch<SetStateAction<boolean>> = (value) => {
        ready.push(typeof value === 'function' ? value(ready.at(-1) ?? false) : value)
      }
      const rootRoute = createRootRoute({
        component: () => (
          <PageReadyContext value={record}>
            <AmrDashboardPage
              department={MICRO_HEAD.departments[0]!}
              me={MICRO_HEAD}
              search={{ range: '7d' }}
              facility="NARH"
              onSearchChange={() => {}}
              onFacilityChange={() => {}}
              now={NOW}
            />
          </PageReadyContext>
        ),
      })
      const router = createRouter({
        routeTree: rootRoute,
        history: createMemoryHistory({ initialEntries: ['/d/micro?facility=NARH&range=7d'] }),
      })
      const queryClient = createQueryClient()
      render(
        <QueryClientProvider client={queryClient}>
          <RouterProvider router={router} />
        </QueryClientProvider>,
      )
      const contaminated = await tile(CONTAMINATED)
      expect(contaminated).toHaveTextContent('8.3%')
      // Everything else is in: only the held all-facilities request is still in flight.
      await waitFor(() => expect(release).toBeDefined())
      await waitFor(() => expect(queryClient.isFetching()).toBe(1))
      // The cache changes at once but React hears of it on a timer: let that render run first.
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 0))
      })
      expect(
        queryClient.getQueryState(amrDashboardKeys.dashboard('micro', { range: '7d' }, null))
          ?.status,
      ).toBe('pending')
      expect(ready.length).toBeGreaterThan(0)
      expect(ready.at(-1)).toBe(false)

      release?.()
      await waitFor(() => expect(lineIn(contaminated)?.textContent).toBe(LINE))
      await waitFor(() => expect(ready.at(-1)).toBe(true))
    })

    it.each<[string, () => Response, number | null]>([
      // Asked once more after about a second (shouldRetry), then failed: exactly two requests.
      ['fails', () => jsonResponse(500, problem(500, 'Internal Server Error')), 2],
      // Not retried, polled after Retry-After (10 s): at least one request.
      [
        'is being prepared',
        () =>
          jsonResponse(503, problem(503, 'Statistics are being prepared'), { 'Retry-After': '10' }),
        null,
      ],
    ])(
      'when the all-facilities request %s: no line, nothing else changes, and the page is ready',
      async (_, answer, exactRequests) => {
        movingClock()
        const backend = asMe(MICRO_HEAD, {
          dashboard: (request) =>
            new URL(request.url).searchParams.get('facility') == null ? answer() : undefined,
        })
        await openDashboard('/d/micro?facility=NARH&range=7d')
        const contaminated = await tile(CONTAMINATED)
        await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 5_000 })
        await chartsDrawn()
        // A failure is asked once more after about a second (shouldRetry); then the page is ready.
        await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
        const allFacilities = dashboardRequests(backend).filter(
          (request) => !('facility' in request.query),
        )
        if (exactRequests == null) expect(allFacilities.length).toBeGreaterThanOrEqual(1)
        else expect(allFacilities).toHaveLength(exactRequests)
        expect(contaminated).toHaveTextContent('8.3%')
        expect(contaminated).toHaveTextContent(
          '1 of 12 performed blood cultures recorded as possible contamination.',
        )
        expect(lineIn(contaminated)).toBeNull()
        expect(screen.queryByRole('alert')).toBeNull()
        expect(screen.queryByText('Statistics are being prepared')).toBeNull()
        expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull()
        expect(
          screen.getByText(
            new RegExp(`^Figures for ${SEVEN_DAYS}, today so far, NARH – New Amsterdam`),
          ),
        ).toBeVisible()
      },
    )
  })

  describe('key figures first, organisms by specimen and over time (S3b.15)', () => {
    /** The `GET /metrics/amr.*` requests, as metric and query. */
    const metricRequests = (backend: Parameters<typeof sentRequests>[0]) =>
      sentRequests(backend)
        .map((request) => new URL(request.url))
        .filter((url) => url.pathname.startsWith('/api/v1/metrics/amr.'))
        .map((url) => ({
          metric: url.pathname.slice('/api/v1/metrics/'.length),
          query: Object.fromEntries(url.searchParams),
        }))
    const organismsRequests = (backend: Parameters<typeof sentRequests>[0]) =>
      metricRequests(backend)
        .filter((request) => request.metric === 'amr.organisms')
        .map((request) => request.query)

    it(
      'orders the page: key figures, positivity and organisms, the trend, then resistance',
      { timeout: 20_000 },
      async () => {
        asMe(MICRO_HEAD)
        await openDashboard('/d/micro')
        await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 5_000 })
        await screen.findByRole('region', {
          name: 'Organisms by month, all specimens, all facilities',
        })
        expect(
          screen.getByText(
            'Cultures, organisms and priority resistance, for all facilities or one.',
          ),
        ).toBeVisible()
        expect(
          within(screen.getByRole('main'))
            .getAllByRole('heading', { level: 2 })
            .map((heading) => heading.textContent),
        ).toEqual([
          'Cultures',
          'Priority resistance',
          'Culture positivity by specimen, all facilities',
          'Top organisms, all facilities',
          'Organisms over time',
          'Priority resistance by month and facility',
          'Antibiogram',
        ])
        // Positivity and the organisms side by side, in one row.
        const row = document.querySelector('[data-slot="amr-lower-row"]')!
        expect(row).toHaveClass('xl:grid-cols-2')
        // While its data table is open, the positivity card spans the row (S3.6 browser review).
        expect(row).toHaveClass(
          'xl:[&>:has([data-slot=chart-data-table]:not([hidden]))]:col-span-2',
        )
        // The organisms card, then alone in the next row, takes the one-column layout: no
        // minimum height, its content in flow, its table at most 24rem (S3.6, Codex round 2).
        expect(row).toHaveClass(
          'xl:[&:has([data-slot=chart-data-table]:not([hidden]))>:has(>[data-slot=amr-top-organisms-content])]:min-h-auto',
          'xl:[&:has([data-slot=chart-data-table]:not([hidden]))_[data-slot=amr-top-organisms-content]]:static',
          'xl:[&:has([data-slot=chart-data-table]:not([hidden]))_[data-slot=amr-top-organisms-content]_[data-slot=table-container]]:max-h-96',
        )
        // The slots those classes name are where they are meant to be.
        const card = row.querySelector('[data-slot="amr-top-organisms"]')!
        expect(card).not.toBeNull()
        expect(card.parentElement).toBe(row)
        const content = card.querySelector(':scope > [data-slot="amr-top-organisms-content"]')
        expect(content).toHaveClass('xl:absolute', 'xl:inset-0')
        expect(content!.querySelector('[data-slot="table-container"]')).toHaveClass(
          'max-xl:max-h-96',
        )
        expect(card).toHaveClass('xl:min-h-72')
      },
    )

    it(
      'shows the four culture tiles in order, "Cultures positive" second',
      { timeout: 20_000 },
      async () => {
        asMe(MICRO_HEAD)
        await openDashboard('/d/micro')
        await tile('Cultures received')
        const cultures = screen
          .getByRole('heading', { level: 2, name: 'Cultures' })
          .closest('section')!
        expect(
          within(cultures as HTMLElement)
            .getAllByRole('group')
            .map(
              (group) => group.getAttribute('aria-label') ?? group.firstElementChild?.textContent,
            ),
        ).toEqual([
          'Cultures received',
          'Cultures positive',
          'Blood cultures positive',
          'Blood cultures possibly contaminated',
        ])
        const all = await tile('Cultures positive')
        expect(all).toHaveTextContent('33.3%')
        expect(all).toHaveTextContent('137 of 412 performed cultures grew an organism.')
        expect(all).toHaveTextContent('95% confidence interval 28.3% to 38.3%.')
        expect(all).not.toHaveTextContent('Low confidence')
        expect(all).toHaveClass('min-h-70')
      },
    )

    it(
      'gives "Cultures positive" the facility reserve and its low-confidence note below 30',
      { timeout: 20_000 },
      async () => {
        asMe(MICRO_HEAD, {
          figures: (facility) =>
            facility == null
              ? NATIONAL_FIGURES
              : { ...FACILITY_FIGURES, culturesPositive: [9, 29] },
        })
        await openDashboard('/d/micro?facility=NARH&range=7d')
        const atNarh = await tile('Cultures positive')
        expect(atNarh).toHaveClass('min-h-90')
        expect(atNarh).toHaveTextContent('9 of 29 performed cultures grew an organism.')
        expect(atNarh).toHaveTextContent('Low confidence: based on 29 cultures.')
        // No all-facilities line on it: that stays on the contamination tile (S3b.9d).
        await waitFor(() => expect(screen.getAllByText(/^All facilities:/)).toHaveLength(1))
        expect(within(atNarh).queryByText(/^All facilities:/)).toBeNull()
      },
    )

    it(
      'asks once for amr.organisms per range and facility, never amr.top_organisms, and nothing for a tab',
      { timeout: 20_000 },
      async () => {
        const backend = asMe(MICRO_HEAD)
        const { user } = await openDashboard('/d/micro')
        await screen.findByRole('table', { name: /^Top organisms, all facilities/ })
        expect(organismsRequests(backend)).toEqual([{ department: 'micro', range: '30d' }])
        // The new tile is in the dashboard's answer: one dashboard request, five metric requests
        // (three chart series, amr.organisms and, from S3b.13, amr.antibiogram).
        expect(dashboardRequests(backend)).toHaveLength(1)
        expect(metricRequests(backend)).toHaveLength(5)

        await user.click(screen.getByRole('button', { name: '90 days' }))
        await screen.findByRole(
          'img',
          { name: /^Organisms by month, all specimens, all facilities, / },
          { timeout: 5_000 },
        )
        for (const name of ['Blood', 'Urine', 'All specimens']) {
          await user.click(screen.getByRole('tab', { name }))
        }
        await waitFor(() =>
          expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
        )
        await user.selectOptions(facilitySelect(), 'GPH')
        await screen.findByRole('table', { name: /^Top organisms, GPH/ }, { timeout: 5_000 })
        expect(organismsRequests(backend)).toEqual([
          { department: 'micro', range: '30d' },
          { department: 'micro', range: '90d' },
          { department: 'micro', range: '90d', facility: 'GPH' },
        ])
        expect(
          metricRequests(backend).some((request) => request.metric === 'amr.top_organisms'),
        ).toBe(false)
      },
    )

    it('sends nothing for a malformed facility', async () => {
      const backend = asMe(MICRO_HEAD)
      await openDashboard('/d/micro?facility=gph')
      expect(await screen.findByRole('heading', { name: 'Facility not found' })).toBeVisible()
      expect(organismsRequests(backend)).toEqual([])
    })

    it(
      'replaces the history entry on a tab change; Back and Forward keep the tab with the range',
      { timeout: 20_000 },
      async () => {
        asMe(MICRO_HEAD)
        const { router, user } = await openDashboard('/d/micro?range=7d')
        await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 5_000 })
        await user.click(screen.getByRole('button', { name: '90 days' }))
        await waitFor(() => expect(router.state.location.search).toEqual({ range: '90d' }))
        const length = router.history.length
        await user.click(screen.getByRole('tab', { name: 'Blood' }))
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '90d', specimen: 'blood' }),
        )
        expect(router.history.length).toBe(length)
        // Back goes to the entry before the tab change, never to All specimens of the same range.
        router.history.back()
        await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
        router.history.forward()
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '90d', specimen: 'blood' }),
        )
        expect(screen.getByRole('tab', { name: 'Blood' })).toHaveAttribute('aria-selected', 'true')

        // A range change keeps the tab; Back returns to the previous range with it.
        await user.click(screen.getByRole('button', { name: '60 days' }))
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '60d', specimen: 'blood' }),
        )
        router.history.back()
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '90d', specimen: 'blood' }),
        )
        router.history.forward()
        await waitFor(() =>
          expect(router.state.location.search).toEqual({ range: '60d', specimen: 'blood' }),
        )
        // "Show all facilities" keeps it too.
        act(() => router.history.push('/d/micro?facility=NOPE&specimen=blood'))
        await user.click(await screen.findByRole('link', { name: 'Show all facilities' }))
        await waitFor(() => expect(router.state.location.search).toEqual({ specimen: 'blood' }))
      },
    )

    it(
      'tells the page-ready marker it is ready only once the amr.organisms answer is in',
      { timeout: 20_000 },
      async () => {
        let holding = true
        let release: (() => void) | undefined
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
        // The page alone, with a context that records what it passes to usePageReady.
        const ready: boolean[] = []
        const record: Dispatch<SetStateAction<boolean>> = (value) => {
          ready.push(typeof value === 'function' ? value(ready.at(-1) ?? false) : value)
        }
        const rootRoute = createRootRoute({
          component: () => (
            <PageReadyContext value={record}>
              <AmrDashboardPage
                department={MICRO_HEAD.departments[0]!}
                me={MICRO_HEAD}
                search={{ range: '7d' }}
                facility={null}
                onSearchChange={() => {}}
                onFacilityChange={() => {}}
                now={NOW}
              />
            </PageReadyContext>
          ),
        })
        const router = createRouter({
          routeTree: rootRoute,
          history: createMemoryHistory({ initialEntries: ['/d/micro?range=7d'] }),
        })
        const queryClient = createQueryClient()
        render(
          <QueryClientProvider client={queryClient}>
            <RouterProvider router={router} />
          </QueryClientProvider>,
        )
        expect(await tile('Cultures positive')).toHaveTextContent('33.3%')
        await waitFor(() => expect(release).toBeDefined())
        // Everything else is in: only the held organisms request is in flight.
        await waitFor(() => expect(queryClient.isFetching()).toBe(1))
        await act(async () => {
          await new Promise((resolve) => setTimeout(resolve, 0))
        })
        expect(ready.at(-1)).toBe(false)
        release?.()
        await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 5_000 })
        await waitFor(() => expect(ready.at(-1)).toBe(true))
      },
    )
  })

  describe('the antibiogram, last on the page (S3b.13)', () => {
    /** The `GET /metrics/amr.antibiogram` requests' queries, in order. */
    const antibiogramRequests = (backend: Parameters<typeof sentRequests>[0]) =>
      sentRequests(backend)
        .map((request) => new URL(request.url))
        .filter((url) => url.pathname === '/api/v1/metrics/amr.antibiogram')
        .map((url) => Object.fromEntries(url.searchParams))
    const antibiogram = () => screen.getByRole('region', { name: 'Antibiogram' })

    it(
      'asks once per range and facility, with no grouping, and names the figures it shows',
      { timeout: 20_000 },
      async () => {
        const backend = asMe(MICRO_HEAD)
        const { user } = await openDashboard('/d/micro')
        await screen.findByRole('table', { name: 'Enterobacterales' }, { timeout: 5_000 })
        expect(antibiogramRequests(backend)).toEqual([{ department: 'micro', range: '30d' }])
        expect(antibiogram().querySelector('[data-slot="antibiogram-scope"]')!.textContent).toMatch(
          /, all facilities$/,
        )
        // The last section of the page.
        const sections = within(screen.getByRole('main')).getAllByRole('heading', { level: 2 })
        expect(sections.at(-1)).toHaveTextContent('Antibiogram')

        // A tab of another section asks for nothing more.
        await user.click(screen.getByRole('tab', { name: 'Blood' }))
        await user.click(screen.getByRole('button', { name: '90 days' }))
        await waitFor(() =>
          expect(within(facilitySelect()).getAllByRole('option').length).toBeGreaterThan(1),
        )
        await user.selectOptions(facilitySelect(), 'GPH')
        await waitFor(
          () =>
            expect(
              antibiogram().querySelector('[data-slot="antibiogram-scope"]')!.textContent,
            ).toMatch(/GPH – Georgetown Public Hospital$/),
          { timeout: 5_000 },
        )
        expect(antibiogramRequests(backend)).toEqual([
          { department: 'micro', range: '30d' },
          { department: 'micro', range: '90d' },
          { department: 'micro', range: '90d', facility: 'GPH' },
        ])
      },
    )

    it('sends nothing for a malformed facility', async () => {
      const backend = asMe(MICRO_HEAD)
      await openDashboard('/d/micro?facility=gph')
      expect(await screen.findByRole('heading', { name: 'Facility not found' })).toBeVisible()
      expect(antibiogramRequests(backend)).toEqual([])
      expect(screen.queryByRole('region', { name: 'Antibiogram' })).toBeNull()
    })

    it('fails on its own: the rest of the page stays, and it tries again', async () => {
      let failing = true
      const backend = asMe(MICRO_HEAD, {
        chart: (_request, metric) =>
          failing && metric === 'amr.antibiogram'
            ? jsonResponse(500, problem(500, 'Internal Server Error'))
            : undefined,
      })
      const { user } = await openDashboard('/d/micro')
      await screen.findByText('The tables could not be loaded.', {}, { timeout: 5_000 })
      expect(await tile('Cultures received')).toHaveTextContent('420')
      expect(await screen.findByRole('table', { name: /^Top organisms/ })).toBeVisible()
      failing = false
      await user.click(screen.getByRole('button', { name: 'Try again: Antibiogram' }))
      expect(
        await screen.findByRole('table', { name: 'Enterobacterales' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(antibiogramRequests(backend).length).toBeGreaterThanOrEqual(2)
    })

    it(
      'tells the page-ready marker it is ready only once the antibiogram answer is in',
      { timeout: 20_000 },
      async () => {
        let holding = true
        let release: (() => void) | undefined
        asMe(MICRO_HEAD, {
          chart: (request, metric) =>
            holding && metric === 'amr.antibiogram'
              ? new Promise<Response>((resolve) => {
                  release = () => {
                    holding = false
                    resolve(fetch(new Request(request)))
                  }
                })
              : undefined,
        })
        const ready: boolean[] = []
        const record: Dispatch<SetStateAction<boolean>> = (value) => {
          ready.push(typeof value === 'function' ? value(ready.at(-1) ?? false) : value)
        }
        const rootRoute = createRootRoute({
          component: () => (
            <PageReadyContext value={record}>
              <AmrDashboardPage
                department={MICRO_HEAD.departments[0]!}
                me={MICRO_HEAD}
                search={{ range: '7d' }}
                facility={null}
                onSearchChange={() => {}}
                onFacilityChange={() => {}}
                now={NOW}
              />
            </PageReadyContext>
          ),
        })
        const router = createRouter({
          routeTree: rootRoute,
          history: createMemoryHistory({ initialEntries: ['/d/micro?range=7d'] }),
        })
        const queryClient = createQueryClient()
        render(
          <QueryClientProvider client={queryClient}>
            <RouterProvider router={router} />
          </QueryClientProvider>,
        )
        await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 5_000 })
        await waitFor(() => expect(release).toBeDefined())
        // Everything else is in: only the held antibiogram request is in flight.
        await waitFor(() => expect(queryClient.isFetching()).toBe(1))
        await act(async () => {
          await new Promise((resolve) => setTimeout(resolve, 0))
        })
        expect(ready.at(-1)).toBe(false)
        expect(screen.getByText('Loading the tables…')).toBeVisible()
        release?.()
        await screen.findByRole('table', { name: 'Enterobacterales' }, { timeout: 5_000 })
        await waitFor(() => expect(ready.at(-1)).toBe(true))
      },
    )
  })

  describe('states', () => {
    it('shows a loading state until the figures arrive', async () => {
      let release: (() => void) | undefined
      asMe(MICRO_HEAD, {
        dashboard: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          const body = amrDashboardFixture(range, previousRange, null, NATIONAL_FIGURES)
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      await openDashboard('/d/micro')
      expect(await screen.findByText('Loading the dashboard…')).toHaveAttribute('role', 'status')
      release?.()
      expect(await tile('Cultures received')).toHaveTextContent('420')
      expect(screen.queryByText('Loading the dashboard…')).not.toBeInTheDocument()
    })

    it('says statistics are being prepared on a 503, and shows the figures once ready', async () => {
      let preparing = true
      const backend = asMe(MICRO_HEAD, {
        dashboard: () =>
          preparing
            ? jsonResponse(503, problem(503, 'Statistics are being prepared'), {
                'Retry-After': '10',
              })
            : undefined,
      })
      const { queryClient } = await openDashboard('/d/micro')
      expect(await screen.findByText('Statistics are being prepared')).toBeVisible()
      expect(screen.getByText(/This page tries again in 10 seconds\./)).toBeVisible()
      expect(screen.queryByRole('group', { name: 'Cultures received' })).not.toBeInTheDocument()
      expect(dashboardRequests(backend)).toHaveLength(1)

      preparing = false
      await queryClient.refetchQueries({ queryKey: dashboardKeys.all('micro') })
      expect(await tile('Cultures received')).toHaveTextContent('420')
    })

    it('shows an error with a way to try again', async () => {
      let failing = true
      asMe(MICRO_HEAD, {
        dashboard: () =>
          failing ? jsonResponse(500, problem(500, 'Internal Server Error')) : undefined,
      })
      const { user } = await openDashboard('/d/micro')
      const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
      expect(alert).toHaveTextContent('The dashboard could not be loaded.')
      // A server error is not a missing facility.
      expect(screen.queryByText('Facility not found')).toBeNull()
      failing = false
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      expect(await tile('Cultures received')).toHaveTextContent('420')
    })

    it('says when no dashboard is set up', async () => {
      asMe(MICRO_HEAD, {
        dashboard: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          return jsonResponse(200, {
            ...amrDashboardFixture(range, previousRange, null, NATIONAL_FIGURES),
            kpis: [],
          })
        },
      })
      await openDashboard('/d/micro')
      expect(
        await screen.findByRole('heading', {
          name: 'No dashboard is set up for Microbiology yet.',
        }),
      ).toBeVisible()
      expect(screen.getByText("Use View results to see the department's results.")).toBeVisible()
    })
  })

  describe('a Viewer in Microbiology: RESULT_READ per department (main-application plan M3.4)', () => {
    // Code review of unit M3-U2, round 2, suggestions 2 and 3: DASHBOARD_READ only, written out.
    const VIEWER_MICRO: Me = {
      username: 'probe.viewer.micro',
      displayName: 'Synthetic test login',
      role: 'VIEWER',
      permissions: ['DASHBOARD_READ'],
      allDepartments: false,
      departments: [{ code: 'micro', name: 'Microbiology', permissions: ['DASHBOARD_READ'] }],
    }
    const resultRequests = (backend: Parameters<typeof sentRequests>[0]) =>
      sentRequests(backend)
        .map((request) => new URL(request.url).pathname)
        .filter((path) => path.startsWith('/api/v1/results') || path.endsWith('/tests'))

    it('shows a Viewer the figures, with no results link and no results request, and the page becomes ready', async () => {
      // Date moves on, as in the page-ready tests: ECharts reports "finished" only then.
      vi.useRealTimers()
      vi.useFakeTimers({ toFake: ['Date'], shouldAdvanceTime: true })
      vi.setSystemTime(NOW)
      const backend = asMe(VIEWER_MICRO)
      await openDashboard('/d/micro')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      expect(screen.queryByRole('link', { name: 'View results' })).toBeNull()
      const main = document.getElementById('main-content')!
      await waitFor(() => expect(main).toHaveAttribute('data-ready', 'true'), { timeout: 15_000 })
      expect(resultRequests(backend)).toEqual([])
      // The test's own limit above the wait's, so a page that never becomes ready fails at the wait.
    }, 30_000)

    it('gives a Viewer the empty state without an instruction for the results it cannot read', async () => {
      asMe(VIEWER_MICRO, {
        dashboard: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          return jsonResponse(200, {
            ...amrDashboardFixture(range, previousRange, null, NATIONAL_FIGURES),
            kpis: [],
          })
        },
      })
      await openDashboard('/d/micro')
      expect(
        await screen.findByRole('heading', {
          name: 'No dashboard is set up for Microbiology yet.',
        }),
      ).toBeVisible()
      expect(
        screen.getByText('Its figures will appear here once a dashboard is set up.'),
      ).toBeVisible()
      expect(screen.queryByText(/View results/)).toBeNull()
    })
  })

  describe('export in the header (S3b.12)', () => {
    /** The header's actions, in order, by their text. */
    const headerActions = () => {
      const header = document.querySelector('[data-slot="page-header"]') as HTMLElement
      return [...header.querySelectorAll('a, button')].map((element) => element.textContent)
    }

    it('comes first, before View results, as a secondary action; the header keeps one primary action', async () => {
      asMe(MICRO_HEAD)
      await openDashboard('/d/micro')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      const exportButton = screen.getByRole('button', { name: 'Export' })
      expect(exportButton).toHaveAttribute('data-variant', 'secondary')
      expect(headerActions().slice(0, 2)).toEqual(['Export', 'View results'])
      const header = exportButton.closest('[data-slot="page-header"]') as HTMLElement
      expect(
        header.querySelectorAll('[data-variant="primary"], a[class*="bg-primary"]').length,
      ).toBeLessThanOrEqual(1)
    })

    it('is in the header from the first frame, while the figures load', async () => {
      asMe(MICRO_HEAD, {
        // The dashboard never answers.
        dashboard: () => new Promise<Response>(() => {}),
      })
      await openDashboard('/d/micro?facility=NARH')
      expect(await screen.findByText('Loading the dashboard…')).toBeVisible()
      expect(headerActions().slice(0, 2)).toEqual(['Export', 'View results'])
    })

    it.each<[string, string, Partial<AmrBackendOptions>, () => Promise<unknown>]>([
      [
        'Facility not found',
        '/d/micro?facility=XYZ',
        {},
        () => screen.findByRole('heading', { level: 2, name: 'Facility not found' }),
      ],
      [
        'an error',
        '/d/micro',
        { dashboard: () => jsonResponse(500, problem(500, 'Internal Server Error')) },
        () => screen.findByRole('alert', {}, { timeout: 5_000 }),
      ],
    ])('stays in the header on %s', async (_, path, options, shown) => {
      asMe(DIRECTOR_WITH_MICRO, options)
      await openDashboard(path)
      await shown()
      expect(headerActions().slice(0, 2)).toEqual(['Export', 'View results'])
    })

    it('checks EXPORT in the route’s department, not in any department', async () => {
      // EXPORT in Haem/Chem only; in Microbiology the dashboard alone.
      const mixed: Me = {
        username: 'mixed.reader',
        displayName: 'Mixed grants',
        role: 'LAB_HEAD',
        permissions: ME_FIXTURES['haemchem.head'].permissions,
        allDepartments: false,
        departments: [
          {
            code: 'haem-chem',
            name: 'Haematology/Chemistry',
            permissions: ME_FIXTURES['haemchem.head'].permissions,
          },
          { code: 'micro', name: 'Microbiology', permissions: MICRO_DATA_ENTRY.permissions },
        ],
      }
      asMe(mixed)
      await openDashboard('/d/micro')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      expect(screen.queryByRole('button', { name: /export/i })).toBeNull()
    })

    it('opens the cultures export for the URL’s facility and range', async () => {
      asMe(MICRO_HEAD)
      const { user } = await openDashboard('/d/micro?range=7d&facility=NARH')
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export cultures' })
      await waitFor(() =>
        expect(dialog.querySelector('[data-slot="export-facility"]')).toHaveTextContent(
          'NARH – New Amsterdam Regional Hospital',
        ),
      )
      expect(dialog.querySelector('[data-slot="export-period"]')).toHaveTextContent(
        /^12 Nov\s–\s18 Nov 2026 \(7 days, Guyana time\)$/,
      )
      expect(dialog.textContent).not.toContain('\u2060')
    })
  })

  describe('access', () => {
    it.each([
      ['micro.head', MICRO_HEAD, true],
      ['micro.entry', MICRO_DATA_ENTRY, false],
      ['director', DIRECTOR_WITH_MICRO, true],
    ])('opens for %s (Export: %s)', async (_, me, exports) => {
      asMe(me)
      await openDashboard('/d/micro')
      expect(await tile('Cultures received')).toHaveTextContent('420')
      expect(screen.getByRole('combobox', { name: 'Facility' })).toBeVisible()
      // Export only with EXPORT in Microbiology: the head and the Director, never data entry (S3b.12).
      if (exports) {
        expect(screen.getByRole('button', { name: 'Export' })).toBeVisible()
      } else {
        expect(screen.queryByRole('button', { name: /export/i })).toBeNull()
      }
    })

    it.each([
      ['admin', ME_FIXTURES.admin],
      ['haemchem.head', ME_FIXTURES['haemchem.head']],
      ['serology.entry', ME_FIXTURES['serology.entry']],
    ])('is "Page not found" for %s, asking nothing', async (_, me) => {
      const backend = asMe(me)
      renderRoute('/d/micro?facility=GPH')
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(dashboardRequests(backend)).toEqual([])
      expect(screen.queryByRole('combobox', { name: 'Facility' })).toBeNull()
    })
  })
})
