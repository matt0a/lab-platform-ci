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
import { resetSession, signIn } from '@/test/fakeApi'
import {
  resultFixture,
  sampleFixture,
  stubEntryBackend,
  type EntryBackendOptions,
} from '@/test/entryBackend'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

/*
 * Loading and error states of the result entry page and the result page (plan
 * S3.6, required on every page) that their own test files leave out: the entry
 * page while its list of tests loads, when that list or a test's form cannot
 * be loaded (what failed, why, and Try again), and the result page when the
 * result cannot be loaded. On the real route tree against the fake backend.
 * Synthetic data only.
 */

const HOUR = 3_600_000
const RESULT_ID = '0193a1b2-0000-7000-8000-0000000000aa'
const NO_CONNECTION = 'The server could not be reached. Check the connection and try again.'

function asUser(login: SeededLogin, options: Partial<EntryBackendOptions> = {}) {
  const backend = stubEntryBackend({
    me: ME_FIXTURES[login],
    samples: [sampleFixture()],
    ...options,
  })
  signIn(`test-token-${login}`, new Date(Date.now() + 8 * HOUR).toISOString())
  return backend
}

describe(
  'result entry and result page: loading and error states (S3.6)',
  { timeout: 15_000 },
  () => {
    beforeAll(async () => {
      await import('./ResultEntryPage')
      await import('./ResultDetailPage')
    }, 60_000)

    let consoleError: MockInstance
    beforeEach(() => {
      resetSession()
      clearEntryMemory()
      consoleError = vi.spyOn(console, 'error')
    })
    afterEach(() => {
      expect(consoleError).not.toHaveBeenCalled()
      resetSession()
      clearEntryMemory()
      vi.unstubAllGlobals()
      vi.restoreAllMocks()
    })

    describe('/d/$dept/results/new', () => {
      it('says it is loading while the list of tests is on its way', async () => {
        const backend = asUser('haemchem.entry')
        backend.network.tests.push('hold')
        renderRoute('/d/haem-chem/results/new')
        await screen.findByRole('heading', { level: 1, name: 'Enter result' })
        expect(await screen.findByText('Loading…')).toHaveAttribute('role', 'status')
        expect(screen.queryByRole('combobox', { name: 'Test' })).not.toBeInTheDocument()
        // The request may not have reached the fake yet: release until the list shows.
        await waitFor(() => {
          backend.release()
          expect(screen.getByRole('combobox', { name: 'Test' })).toBeInTheDocument()
        })
        expect(screen.queryByText('Loading…')).not.toBeInTheDocument()
      })

      it('says the list of tests could not be loaded and why, and Try again recovers', async () => {
        const backend = asUser('haemchem.entry')
        // The first request and its one automatic retry are both lost.
        backend.network.tests.push('lose-request', 'lose-request')
        renderRoute('/d/haem-chem/results/new')
        const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
        expect(alert).toHaveTextContent('The list of tests could not be loaded.')
        expect(alert).toHaveTextContent(NO_CONNECTION)
        expect(screen.queryByRole('combobox', { name: 'Test' })).not.toBeInTheDocument()
        await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
        expect(await screen.findByRole('combobox', { name: 'Test' })).toBeVisible()
        expect(screen.queryByRole('alert')).not.toBeInTheDocument()
      })

      it("says the chosen test's form could not be loaded and why, and Try again recovers", async () => {
        const backend = asUser('haemchem.entry')
        backend.network.schema.push('lose-request', 'lose-request')
        renderRoute('/d/haem-chem/results/new?test=glucose')
        const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
        expect(alert).toHaveTextContent('The Glucose form could not be loaded.')
        expect(alert).toHaveTextContent(NO_CONNECTION)
        expect(screen.queryByRole('button', { name: 'Save result' })).not.toBeInTheDocument()
        await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
        expect(await screen.findByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeVisible()
        expect(screen.queryByRole('alert')).not.toBeInTheDocument()
      })
    })

    describe('/d/$dept/results/$resultId', () => {
      it('says the result could not be loaded and why, and Try again recovers', async () => {
        const backend = asUser('haemchem.entry', { results: [resultFixture({ id: RESULT_ID })] })
        backend.network.fetch.push('lose-request', 'lose-request')
        renderRoute(`/d/haem-chem/results/${RESULT_ID}`)
        expect(
          await screen.findByRole('heading', { level: 1, name: 'Result' }, { timeout: 5_000 }),
        ).toBeVisible()
        const alert = screen.getByRole('alert')
        expect(alert).toHaveTextContent('The result could not be loaded.')
        expect(alert).toHaveTextContent(NO_CONNECTION)
        expect(screen.getByRole('link', { name: 'Back to results' })).toBeVisible()
        await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
        expect(
          await screen.findByRole('heading', { level: 1, name: 'Glucose result' }),
        ).toBeVisible()
        expect(
          within(screen.getByRole('region', { name: 'Result' })).getByText('7.2 mmol/L'),
        ).toBeVisible()
        expect(screen.queryByRole('alert')).not.toBeInTheDocument()
      })
    })
  },
)
