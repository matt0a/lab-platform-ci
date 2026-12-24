import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { jsonResponse, resetSession, signIn } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'
import { stubQcBackend, type QcBackendOptions } from '@/test/qcBackend'
import { renderRoute } from '@/test/renderRoute'

/*
 * The QC runs list's loading, empty and error states (plan S3.6, required on
 * every page), on the real route tree against the fake QC backend. The rest of
 * the list is in QcRunsPage.test.tsx. Synthetic runs only.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana. */
const NOW = new Date('2026-11-18T16:00:00Z')

function asHead(options: Partial<QcBackendOptions> = {}) {
  const backend = stubQcBackend({ me: ME_FIXTURES['haemchem.head'], ...options })
  signIn('test-token-haemchem.head', new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  return backend
}

const isRuns = (request: Request) =>
  request.method === 'GET' && new URL(request.url).pathname === '/api/v1/qc/runs'

async function openList() {
  renderRoute('/d/haem-chem/qc')
  await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
}

const table = () => screen.findByRole('table', { name: /^QC runs in / }, { timeout: 5_000 })

describe('/d/$dept/qc runs list: loading, empty and error states (S3.6)', () => {
  beforeAll(async () => {
    await import('./QcRunsPage')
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

  it('says it is loading until the runs arrive', async () => {
    let release!: () => void
    const held = new Promise<void>((resolve) => (release = resolve))
    asHead({ hold: (request) => (isRuns(request) ? held : undefined) })
    await openList()
    expect(await screen.findByText('Loading QC runs…')).toHaveAttribute('role', 'status')
    expect(screen.queryByRole('table')).not.toBeInTheDocument()
    release()
    await table()
    expect(screen.queryByText('Loading QC runs…')).not.toBeInTheDocument()
  })

  it('says when the department has no QC runs yet, and where they will appear', async () => {
    asHead({
      answer: (request) =>
        isRuns(request)
          ? jsonResponse(200, {
              items: [],
              size: 50,
              totalItems: 0,
              nextCursor: null,
              previousCursor: null,
            })
          : undefined,
    })
    await openList()
    expect(
      await screen.findByRole(
        'heading',
        { level: 2, name: 'No QC runs in Haematology/Chemistry yet.' },
        { timeout: 5_000 },
      ),
    ).toBeVisible()
    expect(
      screen.getByText('QC runs recorded in Haematology/Chemistry will appear here.'),
    ).toBeVisible()
    expect(screen.queryByRole('table')).not.toBeInTheDocument()
  })

  it('says what happened when the runs cannot be loaded, and tries again', async () => {
    let fail = true
    asHead({
      answer: (request) =>
        isRuns(request) && fail
          ? jsonResponse(500, { status: 500, title: 'Internal Server Error' })
          : undefined,
    })
    await openList()
    // One automatic retry with back-off first.
    const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
    expect(alert).toHaveTextContent('QC runs could not be loaded.')
    expect(alert).toHaveTextContent(
      'Something went wrong on the server. Try again in a few minutes.',
    )
    expect(screen.queryByRole('table')).not.toBeInTheDocument()
    fail = false
    await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
    await table()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })
})
