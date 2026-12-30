import { screen, waitFor } from '@testing-library/react'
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
import { jsonResponse, resetSession, signIn } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'
import { stubQcBackend, type QcBackendOptions } from '@/test/qcBackend'
import { renderRoute } from '@/test/renderRoute'

/*
 * The new QC run form's loading, empty and error states (plan S3.6, required
 * on every page), on the real route tree against the fake QC backend. The
 * form itself is in QcRunEntryPage.test.tsx. Synthetic values only.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana. */
const NOW = new Date('2026-11-18T16:00:00Z')
const PAGE = '/d/haem-chem/qc/new'

function asEntry(options: Partial<QcBackendOptions> = {}) {
  const backend = stubQcBackend({ me: ME_FIXTURES['haemchem.entry'], ...options })
  signIn('test-token-haemchem.entry', new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  return backend
}

const isLots = (request: Request) =>
  request.method === 'GET' && new URL(request.url).pathname === '/api/v1/qc/lots'

const testList = () => screen.getByRole('combobox', { name: 'Test' })

describe('/d/$dept/qc/new: loading, empty and error states (S3.6)', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('./QcRunEntryPage')
  }, 60_000)

  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.unstubAllGlobals()
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('says it is loading until the control lots arrive', async () => {
    let release!: () => void
    const held = new Promise<void>((resolve) => (release = resolve))
    asEntry({ hold: (request) => (isLots(request) ? held : undefined) })
    renderRoute(PAGE)
    expect(
      await screen.findByText('Loading the QC run form…', undefined, { timeout: 5_000 }),
    ).toHaveAttribute('role', 'status')
    expect(screen.queryByRole('combobox', { name: 'Test' })).not.toBeInTheDocument()
    release()
    await waitFor(() => expect(testList()).toBeEnabled(), { timeout: 5_000 })
    expect(screen.queryByText('Loading the QC run form…')).not.toBeInTheDocument()
  })

  it('says when no control lots are set up, with a way back to quality control', async () => {
    asEntry({ answer: (request) => (isLots(request) ? jsonResponse(200, []) : undefined) })
    renderRoute(PAGE)
    expect(
      await screen.findByRole(
        'heading',
        { level: 2, name: 'No control lots are set up in Haematology/Chemistry.' },
        { timeout: 5_000 },
      ),
    ).toBeVisible()
    expect(
      screen.getByText("QC runs can be entered once the department's control lots are configured."),
    ).toBeVisible()
    expect(screen.getByRole('link', { name: 'Back to quality control' })).toHaveAttribute(
      'href',
      '/d/haem-chem/qc',
    )
    expect(screen.queryByRole('button', { name: 'Save QC run' })).not.toBeInTheDocument()
  })

  it('says what happened when the form cannot be loaded, and tries again', async () => {
    let fail = true
    asEntry({
      answer: (request) =>
        isLots(request) && fail
          ? jsonResponse(500, { status: 500, title: 'Internal Server Error' })
          : undefined,
    })
    renderRoute(PAGE)
    // One automatic retry with back-off first.
    const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
    expect(alert).toHaveTextContent('The QC run form could not be loaded.')
    expect(alert).toHaveTextContent(
      'Something went wrong on the server. Try again in a few minutes.',
    )
    expect(screen.queryByRole('button', { name: 'Save QC run' })).not.toBeInTheDocument()
    fail = false
    await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
    await waitFor(() => expect(testList()).toBeEnabled(), { timeout: 5_000 })
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })
})
