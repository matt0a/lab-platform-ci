import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
  useNavigate,
  useSearch,
} from '@tanstack/react-router'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import {
  createTimeRangeSearchSchema,
  METRICS_DATE_BOUNDS,
  type DateBounds,
  type TimeRangeSearch,
} from '@/lib/timeRange'

import { TimeRangePicker } from './TimeRangePicker'

const BEFORE_MIDNIGHT = new Date('2026-11-17T03:59:00Z')
const AT_MIDNIGHT = new Date('2026-11-17T04:00:00Z')

const resolved = () => document.querySelector('[data-slot="time-range-resolved"]')!
const pressed = () =>
  screen.getByRole('group', { name: 'Time range' }).querySelector('button[aria-pressed="true"]')!
    .textContent

describe('<TimeRangePicker> presets', () => {
  it('fills the selected button with the primary colour and keeps aria-pressed', () => {
    render(<TimeRangePicker value={{ range: '60d' }} onChange={() => {}} now={BEFORE_MIDNIGHT} />)
    const group = screen.getByRole('group', { name: 'Time range' })
    const selected = within(group).getByRole('button', { name: '60 days' })
    expect(selected).toHaveAttribute('aria-pressed', 'true')
    expect(selected).toHaveClass('bg-primary', 'text-on-primary')
    const other = within(group).getByRole('button', { name: '30 days' })
    expect(other).toHaveAttribute('aria-pressed', 'false')
    expect(other).toHaveClass('bg-surface', 'text-text')
    expect(other).not.toHaveClass('bg-primary')
  })

  it('shows the last 30 Guyana days, ending 16 Nov just before midnight', () => {
    render(<TimeRangePicker value={{ range: '30d' }} onChange={() => {}} now={BEFORE_MIDNIGHT} />)
    expect(resolved()).toHaveTextContent('18 Oct – 16 Nov 2026 (30 days)')
    expect(pressed()).toBe('30 days')
  })

  it('moves to 17 Nov exactly at Guyana midnight', () => {
    render(<TimeRangePicker value={{ range: '30d' }} onChange={() => {}} now={AT_MIDNIGHT} />)
    expect(resolved()).toHaveTextContent('19 Oct – 17 Nov 2026 (30 days)')
  })

  it('offers 7, 30, 60 and 90 days, this quarter, this year and custom, and reports the chosen preset', async () => {
    const user = userEvent.setup()
    const onChange = vi.fn()
    render(<TimeRangePicker value={{ range: '30d' }} onChange={onChange} now={BEFORE_MIDNIGHT} />)
    const group = screen.getByRole('group', { name: 'Time range' })
    expect(
      within(group)
        .getAllByRole('button')
        .map((b) => b.textContent),
    ).toEqual(['7 days', '30 days', '60 days', '90 days', 'This quarter', 'This year', 'Custom'])
    await user.click(within(group).getByRole('button', { name: '7 days' }))
    expect(onChange).toHaveBeenCalledWith({ range: '7d' })
    await user.click(within(group).getByRole('button', { name: 'This quarter' }))
    expect(onChange).toHaveBeenLastCalledWith({ range: 'quarter' })
    await user.click(within(group).getByRole('button', { name: 'This year' }))
    expect(onChange).toHaveBeenLastCalledWith({ range: 'year' })
  })

  it('shows this quarter and this year in dates, from 1 Oct and 1 Jan to today (S2.15)', () => {
    const { rerender } = render(
      <TimeRangePicker value={{ range: 'quarter' }} onChange={() => {}} now={BEFORE_MIDNIGHT} />,
    )
    expect(resolved()).toHaveTextContent('1 Oct – 16 Nov 2026 (47 days)')
    expect(pressed()).toBe('This quarter')
    rerender(
      <TimeRangePicker value={{ range: 'year' }} onChange={() => {}} now={BEFORE_MIDNIGHT} />,
    )
    expect(resolved()).toHaveTextContent('1 Jan – 16 Nov 2026 (320 days)')
    expect(pressed()).toBe('This year')
  })
})

describe('<TimeRangePicker> custom range', () => {
  async function openCustom(onChange = vi.fn(), bounds?: DateBounds) {
    const user = userEvent.setup()
    render(
      <TimeRangePicker
        value={{ range: '30d' }}
        onChange={onChange}
        now={BEFORE_MIDNIGHT}
        bounds={bounds}
      />,
    )
    await user.click(screen.getByRole('button', { name: 'Custom' }))
    const form = screen.getByRole('form', { name: 'Custom time range' })
    return { user, onChange, form }
  }

  it('starts from the current range and does not change the URL until applied', async () => {
    const { onChange, form } = await openCustom()
    expect(within(form).getByLabelText('From')).toHaveValue('2026-10-18')
    expect(within(form).getByLabelText('To (inclusive)')).toHaveValue('2026-11-16')
    expect(within(form).getByLabelText('To (inclusive)')).toHaveAttribute('max', '2026-11-16')
    expect(pressed()).toBe('Custom')
    expect(onChange).not.toHaveBeenCalled()
  })

  it('previews typed dates as "not yet applied", in house format', async () => {
    const { onChange, form } = await openCustom()
    // Opening Custom on a preset changes nothing yet: the range in use is shown as it is.
    expect(resolved()).toHaveTextContent('18 Oct – 16 Nov 2026 (30 days)')
    expect(resolved()).not.toHaveTextContent('not yet applied')
    fireEvent.change(within(form).getByLabelText('From'), { target: { value: '2026-10-01' } })
    fireEvent.change(within(form).getByLabelText('To (inclusive)'), {
      target: { value: '2026-10-31' },
    })
    // The preview says what is typed and what is still in use.
    expect(resolved()).toHaveTextContent(
      '1 Oct – 31 Oct 2026 (31 days), not yet applied. Showing 18 Oct – 16 Nov 2026.',
    )
    fireEvent.change(within(form).getByLabelText('From'), { target: { value: '' } })
    expect(resolved()).toHaveTextContent(
      'Custom range not yet applied. Enter the dates, then select Apply range. Showing 18 Oct – 16 Nov 2026.',
    )
    expect(onChange).not.toHaveBeenCalled()
  })

  it('keeps both date fields a fixed width, so an error never moves the "To" field', async () => {
    const { user, form } = await openCustom()
    fireEvent.change(within(form).getByLabelText('From'), { target: { value: '2026-11-10' } })
    fireEvent.change(within(form).getByLabelText('To (inclusive)'), {
      target: { value: '2026-11-01' },
    })
    await user.click(within(form).getByRole('button', { name: 'Apply range' }))
    for (const label of ['From', 'To (inclusive)']) {
      const field = within(form).getByLabelText(label).closest('[data-slot="field"]')
      expect(field).toHaveClass('w-44')
    }
  })

  it('shows each typed date in house format under its input', async () => {
    const { form } = await openCustom()
    const fromInput = within(form).getByLabelText('From')
    // The accessible description keeps the no-break spaces of a date.
    expect(fromInput).toHaveAccessibleDescription('18\u00a0Oct\u00a02026')
    fireEvent.change(fromInput, { target: { value: '2026-10-01' } })
    expect(fromInput).toHaveAccessibleDescription('1\u00a0Oct\u00a02026')
    fireEvent.change(fromInput, { target: { value: '' } })
    expect(fromInput).toHaveAccessibleDescription('No date entered')
    expect(within(form).getByLabelText('To (inclusive)')).toHaveAccessibleDescription(
      '16\u00a0Nov\u00a02026',
    )
  })

  it('drops "not yet applied" once the range in the URL matches the dates', () => {
    render(
      <TimeRangePicker
        value={{ range: 'custom', from: '2026-10-01', to: '2026-10-01' }}
        onChange={() => {}}
        now={BEFORE_MIDNIGHT}
      />,
    )
    expect(resolved()).toHaveTextContent('1 Oct 2026 (1 day)')
    expect(resolved()).not.toHaveTextContent('not yet applied')
  })

  it('shows an error summary, focused, and field errors for an invalid range', async () => {
    const { user, onChange, form } = await openCustom()
    fireEvent.change(within(form).getByLabelText('From'), { target: { value: '2026-11-10' } })
    fireEvent.change(within(form).getByLabelText('To (inclusive)'), {
      target: { value: '2026-11-01' },
    })
    await user.click(within(form).getByRole('button', { name: 'Apply range' }))

    const summary = screen.getByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveFocus()
    expect(within(summary).getByRole('link')).toHaveTextContent(
      'Enter a start date on or before the end date.',
    )
    expect(within(form).getByLabelText('From')).toHaveAttribute('aria-invalid', 'true')
    expect(onChange).not.toHaveBeenCalled()
  })

  it('rejects an end date after today in Guyana', async () => {
    const { user, onChange, form } = await openCustom()
    fireEvent.change(within(form).getByLabelText('To (inclusive)'), {
      target: { value: '2026-11-17' },
    })
    await user.click(within(form).getByRole('button', { name: 'Apply range' }))
    expect(
      within(form).getAllByText('Enter an end date on or before today, 16 Nov 2026.').length,
    ).toBeGreaterThan(0)
    expect(onChange).not.toHaveBeenCalled()
  })

  it('without bounds (the results page) applies a range before 2000 and sets no minimum', async () => {
    const { user, onChange, form } = await openCustom()
    const from = within(form).getByLabelText('From')
    expect(from).not.toHaveAttribute('min')
    expect(within(form).getByText(/^Dates are Guyana calendar days\. A range/)).toBeVisible()
    fireEvent.change(from, { target: { value: '1999-01-01' } })
    fireEvent.change(within(form).getByLabelText('To (inclusive)'), {
      target: { value: '1999-01-31' },
    })
    await user.click(within(form).getByRole('button', { name: 'Apply range' }))
    expect(onChange).toHaveBeenCalledWith({ range: 'custom', from: '1999-01-01', to: '1999-01-31' })
  })

  it('refuses dates before 2000 with field errors when given the metrics bounds (S2.8a review)', async () => {
    const { user, onChange, form } = await openCustom(vi.fn(), METRICS_DATE_BOUNDS)
    expect(
      within(form).getByText(/^Dates are Guyana calendar days from 1 Jan 2000\./),
    ).toBeVisible()
    const from = within(form).getByLabelText('From')
    expect(from).toHaveAttribute('min', '2000-01-01')
    expect(within(form).getByLabelText('To (inclusive)')).toHaveAttribute('min', '2000-01-01')
    fireEvent.change(from, { target: { value: '1999-12-31' } })
    fireEvent.change(within(form).getByLabelText('To (inclusive)'), {
      target: { value: '2000-01-31' },
    })
    await user.click(within(form).getByRole('button', { name: 'Apply range' }))
    expect(
      within(form).getAllByText('Enter a start date on or after 1 Jan 2000.').length,
    ).toBeGreaterThan(0)
    expect(onChange).not.toHaveBeenCalled()

    fireEvent.change(from, { target: { value: '2000-01-01' } })
    await user.click(within(form).getByRole('button', { name: 'Apply range' }))
    expect(onChange).toHaveBeenCalledWith({ range: 'custom', from: '2000-01-01', to: '2000-01-31' })
  })

  it('applies a valid range', async () => {
    const { user, onChange, form } = await openCustom()
    fireEvent.change(within(form).getByLabelText('From'), { target: { value: '2026-10-01' } })
    fireEvent.change(within(form).getByLabelText('To (inclusive)'), {
      target: { value: '2026-10-31' },
    })
    await user.click(within(form).getByRole('button', { name: 'Apply range' }))
    expect(onChange).toHaveBeenCalledWith({ range: 'custom', from: '2026-10-01', to: '2026-10-31' })
    expect(screen.queryByRole('region', { name: 'There is a problem' })).not.toBeInTheDocument()
  })
})

/** A one-route app that keeps the range in the URL, as a dashboard route will. */
function renderInRouter(path: string) {
  const rootRoute = createRootRoute({ component: Outlet })
  const pageRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: '/',
    validateSearch: createTimeRangeSearchSchema(() => BEFORE_MIDNIGHT),
    component: function Page() {
      const search = useSearch({ strict: false }) as TimeRangeSearch
      const navigate = useNavigate()
      return (
        <TimeRangePicker
          value={search}
          onChange={(next) => void navigate({ to: '/', search: next })}
          now={BEFORE_MIDNIGHT}
        />
      )
    },
  })
  const router = createRouter({
    routeTree: rootRoute.addChildren([pageRoute]),
    history: createMemoryHistory({ initialEntries: [path] }),
  })
  render(<RouterProvider router={router} />)
  return router
}

describe('<TimeRangePicker> in the URL', () => {
  it('writes a preset to the URL and reads it back', async () => {
    const user = userEvent.setup()
    const router = renderInRouter('/')
    await user.click(await screen.findByRole('button', { name: '90 days' }))
    expect(router.state.location.search).toEqual({ range: '90d' })
    expect(router.state.location.href).toBe('/?range=90d')
    expect(resolved()).toHaveTextContent('19 Aug – 16 Nov 2026 (90 days)')
  })

  it('follows back and forward: custom to preset and back', async () => {
    const user = userEvent.setup()
    const router = renderInRouter('/')
    await user.click(await screen.findByRole('button', { name: 'Custom' }))
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-10-01' } })
    fireEvent.change(screen.getByLabelText('To (inclusive)'), { target: { value: '2026-10-31' } })
    await user.click(screen.getByRole('button', { name: 'Apply range' }))
    await user.click(screen.getByRole('button', { name: '7 days' }))
    expect(pressed()).toBe('7 days')

    // Back: the custom range returns, applied, with its own dates in the inputs.
    await act(async () => router.history.back())
    await waitFor(() => expect(pressed()).toBe('Custom'))
    expect(screen.getByLabelText('From')).toHaveValue('2026-10-01')
    expect(screen.getByLabelText('To (inclusive)')).toHaveValue('2026-10-31')
    expect(resolved()).toHaveTextContent('1 Oct – 31 Oct 2026 (31 days)')
    expect(resolved()).not.toHaveTextContent('not yet applied')

    // Forward: the preset again, and the Custom panel closes.
    await act(async () => router.history.forward())
    await waitFor(() => expect(pressed()).toBe('7 days'))
    expect(screen.queryByRole('form', { name: 'Custom time range' })).not.toBeInTheDocument()
    expect(resolved()).toHaveTextContent('10 Nov – 16 Nov 2026 (7 days)')
  })

  it('follows back and forward between two custom ranges', async () => {
    const user = userEvent.setup()
    const router = renderInRouter('/?range=custom&from=2026-10-01&to=2026-10-31')
    await screen.findByRole('form', { name: 'Custom time range' })
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-09-01' } })
    fireEvent.change(screen.getByLabelText('To (inclusive)'), { target: { value: '2026-09-30' } })
    await user.click(screen.getByRole('button', { name: 'Apply range' }))
    expect(resolved()).toHaveTextContent('1 Sep – 30 Sep 2026 (30 days)')

    await act(async () => router.history.back())
    await waitFor(() => expect(screen.getByLabelText('From')).toHaveValue('2026-10-01'))
    expect(screen.getByLabelText('To (inclusive)')).toHaveValue('2026-10-31')
    expect(resolved()).toHaveTextContent('1 Oct – 31 Oct 2026 (31 days)')
    expect(resolved()).not.toHaveTextContent('not yet applied')
  })

  it('keeps unapplied edits while nothing in the URL changes', async () => {
    const user = userEvent.setup()
    renderInRouter('/?range=30d')
    await user.click(await screen.findByRole('button', { name: 'Custom' }))
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-10-05' } })
    // An unrelated re-render (focus moves, the clock ticks) keeps the draft.
    await user.click(screen.getByLabelText('To (inclusive)'))
    expect(screen.getByLabelText('From')).toHaveValue('2026-10-05')
    expect(pressed()).toBe('Custom')
  })

  it('round-trips a custom range through the URL', async () => {
    const user = userEvent.setup()
    const router = renderInRouter('/')
    await user.click(await screen.findByRole('button', { name: 'Custom' }))
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-10-01' } })
    fireEvent.change(screen.getByLabelText('To (inclusive)'), { target: { value: '2026-10-31' } })
    await user.click(screen.getByRole('button', { name: 'Apply range' }))
    const href = router.state.location.href
    expect(router.state.location.search).toEqual({
      range: 'custom',
      from: '2026-10-01',
      to: '2026-10-31',
    })

    // A fresh page load from the same address shows the same range.
    cleanup()
    renderInRouter(href)
    expect(await screen.findByText('1 Oct – 31 Oct 2026')).toBeInTheDocument()
    expect(pressed()).toBe('Custom')
  })

  it.each([
    '/?range=45d',
    '/?range=custom&from=2026-11-10&to=2026-11-01',
    '/?range=custom&from=2026-10-01&to=2026-12-01',
  ])('falls back to 30 days for %s', async (path) => {
    const router = renderInRouter(path)
    expect(await screen.findByText('18 Oct – 16 Nov 2026')).toBeInTheDocument()
    // The raw address keeps the bad values; the validated search the page uses is 30 days.
    expect(router.state.matches.at(-1)?.search).toEqual({ range: '30d' })
    expect(pressed()).toBe('30 days')
  })
})
