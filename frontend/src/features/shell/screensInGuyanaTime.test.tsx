import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { clearEntryMemory } from '@/features/forms/entryMemory'
import { qcAlert, stubAlertsBackend } from '@/test/alertsBackend'
import { resetSession, signIn } from '@/test/fakeApi'
import { resultFixture, sampleFixture, stubEntryBackend } from '@/test/entryBackend'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'

/*
 * Every displayed time in Guyana time with the house formats (plan S3.6,
 * required): the screens whose own tests do not pin the clock, rendered on the
 * real route tree at 02:30 UTC on 18 Nov 2026, which is 22:30 on 17 Nov in
 * Guyana (UTC−4, no daylight saving). The Guyana date differs from the UTC
 * date, so a time shown in UTC, or a date taken from the UTC day, fails. The
 * other screens pin the clock in their own tests (see plan S3.6, step 0).
 * Synthetic data only: role logins, the patient code P-7F3K9Q.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 02:30 UTC: 17 Nov 2026, 22:30 in Guyana. */
const NOW = new Date('2026-11-18T02:30:00Z')
const RESULT_ID = '0193a1b2-0000-7000-8000-0000000000aa'

/** The session store keeps the real clock, so the session's expiry follows it. */
function startSession(login: SeededLogin) {
  signIn(`test-token-${login}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
}

/** The text of the `<dd>` after the term `term` inside `scope`. */
function detail(scope: HTMLElement, term: string) {
  return asRead(
    within(scope).getByText(term, { selector: 'dt' }).nextElementSibling?.textContent ?? '',
  )
}

describe('screens in Guyana time with a fixed UTC clock (S3.6)', { timeout: 20_000 }, () => {
  beforeAll(async () => {
    await import('@/features/alerts/AlertsPage')
    await import('@/features/results/ResultEntryPage')
    await import('@/features/results/ResultDetailPage')
    await import('@/features/samples/SampleRegistrationPage')
  }, 60_000)

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('runs on the pinned clock, an evening in Guyana', () => {
    expect(new Date().toISOString()).toBe('2026-11-18T02:30:00.000Z')
  })

  it('alerts: raised and run times, and the list’s update time', async () => {
    // Raised 01:12 UTC on 18 Nov, run at 01:10 UTC: 21:12 and 21:10 on 17 Nov in Guyana.
    const alert = qcAlert(1, {
      createdAt: '2026-11-18T01:12:00Z',
      runAt: '2026-11-18T01:10:00Z',
    })
    stubAlertsBackend({ me: ME_FIXTURES['haemchem.head'], alerts: [alert] })
    startSession('haemchem.head')
    renderRoute('/alerts')
    const table = await screen.findByRole('table', { name: /newest first\.$/ })
    const [row] = within(table).getAllByRole('row').slice(1)
    expect(asRead(within(row!).getByRole('rowheader').textContent ?? '')).toBe('17 Nov 2026, 21:12')
    expect(
      within(row!)
        .getAllByRole('cell')
        .map((cell) => asRead(cell.textContent ?? '')),
    ).toContain('17 Nov 2026, 21:10')
    expect(screen.getByText('Updated 22:30')).toBeVisible()
  })

  it('result entry: the sample’s received time, and the time a result is saved', async () => {
    // Received 01:15 UTC on 18 Nov: 21:15 on 17 Nov in Guyana.
    stubEntryBackend({
      me: ME_FIXTURES['haemchem.entry'],
      samples: [sampleFixture({ receivedAt: '2026-11-18T01:15:00Z' })],
    })
    startSession('haemchem.entry')
    const user = userEvent.setup()
    renderRoute('/d/haem-chem/results/new?test=glucose')
    const value = await screen.findByRole(
      'textbox',
      { name: 'Glucose (mmol/L)' },
      { timeout: 5_000 },
    )
    await waitFor(() => expect(value).toBeEnabled())
    await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'NPHRL-261118-0001')
    await user.click(screen.getByRole('button', { name: 'Find sample' }))
    const found = await screen.findByRole('group', { name: 'Sample found' })
    expect(found).toHaveTextContent(
      'NPHRL-261118-0001: P-7F3K9Q, female, 25 to 34 years, Region 4, received 17 Nov 2026, 21:15.',
    )
    await user.type(value, '7.2')
    await user.click(screen.getByRole('button', { name: 'Save result' }))
    expect(
      await screen.findByText('Result saved: Glucose for NPHRL-261118-0001', undefined, {
        timeout: 5_000,
      }),
    ).toBeVisible()
    const status = screen
      .getAllByRole('status')
      .find((element) => element.closest('[data-slot="save-status"]'))!
    expect(status).toHaveTextContent('Saved at 22:30: Glucose for NPHRL-261118-0001.')
  })

  it('result page: received, collected, entered and released times', async () => {
    stubEntryBackend({
      me: ME_FIXTURES['haemchem.entry'],
      samples: [
        sampleFixture({
          receivedAt: '2026-11-18T01:15:00Z',
          collectedAt: '2026-11-18T00:40:00Z',
        }),
      ],
      results: [
        resultFixture({
          id: RESULT_ID,
          receivedAt: '2026-11-18T01:15:00Z',
          enteredAt: '2026-11-18T02:05:00Z',
          releasedAt: '2026-11-18T02:20:00Z',
        }),
      ],
    })
    startSession('haemchem.entry')
    renderRoute(`/d/haem-chem/results/${RESULT_ID}`)
    await screen.findByRole('heading', { level: 1, name: 'Glucose result' }, { timeout: 5_000 })
    expect(
      screen.getByText(
        'Accession number NPHRL-261118-0001, received 17 Nov 2026, 21:15 (Guyana time).',
      ),
    ).toBeVisible()
    const result = screen.getByRole('region', { name: 'Result' })
    expect(detail(result, 'Entered')).toBe('17 Nov 2026, 22:05')
    expect(detail(result, 'Released')).toBe('17 Nov 2026, 22:20')
    const sample = screen.getByRole('region', { name: 'Sample' })
    await waitFor(() => expect(detail(sample, 'Collected')).toBe('17 Nov 2026, 20:40'))
    expect(detail(sample, 'Received')).toBe('17 Nov 2026, 21:15')
  })

  it('sample registration: received now in Guyana, then the registered sample’s time', async () => {
    const backend = stubEntryBackend({ me: ME_FIXTURES['haemchem.entry'], samples: [] })
    startSession('haemchem.entry')
    const user = userEvent.setup()
    renderRoute('/d/haem-chem/samples/new')
    await screen.findByRole('heading', { level: 1, name: 'Register sample' })
    const date = await screen.findByLabelText(/^Date received/, undefined, { timeout: 5_000 })
    // The form starts on now, in Guyana: the evening of 17 Nov, not the UTC day.
    expect(date).toHaveValue('2026-11-17')
    expect(
      screen.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' }),
    ).toHaveValue('22:30')
    expect(screen.getByText('17 Nov 2026')).toBeVisible()
    await user.click(screen.getByRole('radio', { name: 'Female' }))
    await user.selectOptions(screen.getByRole('combobox', { name: 'Age band' }), '25-34')
    await user.selectOptions(screen.getByRole('combobox', { name: 'Region' }), '4')
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    expect(
      await screen.findByText('Sample registered: NPHRL-261118-0001', undefined, {
        timeout: 5_000,
      }),
    ).toBeVisible()
    expect(screen.getByText('Patient P-9KXT4M, received 17 Nov 2026, 22:30.')).toBeVisible()
    expect(backend.creates[0]!.body).toMatchObject({ receivedAt: '2026-11-17T22:30:00-04:00' })
  })
})
