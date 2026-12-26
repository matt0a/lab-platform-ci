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

import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'

describe('/dev/components', () => {
  // The route component is code-split; load it once so the first test does not
  // spend its findBy timeout on module compilation. Compiling ECharts can take
  // more than the default 10 s hook timeout while the whole suite runs with coverage.
  beforeAll(async () => {
    await import('./ComponentExamples')
  }, 60_000)

  let consoleError: MockInstance
  let consoleWarn: MockInstance

  beforeEach(() => {
    consoleError = vi.spyOn(console, 'error')
    consoleWarn = vi.spyOn(console, 'warn')
  })

  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    expect(consoleWarn).not.toHaveBeenCalled()
    vi.restoreAllMocks()
  })

  it('is clearly marked as development only and shows every block', async () => {
    renderRoute('/dev/components')
    expect(
      await screen.findByRole('heading', {
        level: 1,
        name: 'Component examples, development only',
      }),
    ).toBeInTheDocument()
    expect(screen.getByRole('note', { name: 'Environment' })).toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: 'Main navigation' })).toBeInTheDocument()
    for (const name of [
      'Notices',
      'Form fields, error summary and save status',
      'Save outcomes',
      'Status badges',
      'Table',
      'Tabs',
      'Empty state',
      'Charts',
      'Dates and numbers',
    ]) {
      expect(screen.getByRole('heading', { level: 2, name })).toBeInTheDocument()
    }
    expect(screen.getByRole('table')).toBeInTheDocument()
    expect(screen.getByRole('tablist', { name: 'QC level' })).toBeInTheDocument()
  })

  it('uses only synthetic identifiers', async () => {
    renderRoute('/dev/components')
    await screen.findByRole('heading', { level: 1 })
    const text = document.body.textContent ?? ''
    expect(text).toMatch(/P-[0-9A-Z]{6}/)
    expect(text).not.toMatch(/John|Jane|Doe|Smith|Lorem|!/)
  })

  it('moves focus to the error summary when the example form is submitted empty', async () => {
    const user = userEvent.setup()
    renderRoute('/dev/components')
    await user.click(await screen.findByRole('button', { name: 'Save result' }))
    const summary = screen.getByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveFocus()
    expect(within(summary).getAllByRole('link')).toHaveLength(4)
    const form = summary.closest('form')!
    expect(within(form).getByText(/^Not saved:/)).toBeInTheDocument()
  })

  it('saves the example form when it is valid', async () => {
    const user = userEvent.setup()
    renderRoute('/dev/components')
    await user.type(await screen.findByRole('textbox', { name: 'Patient code' }), 'p-7f3k9q')
    await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'glucose')
    await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '5.4')
    await user.click(screen.getByRole('radio', { name: 'Normal' }))
    await user.type(screen.getByRole('textbox', { name: 'Comment' }), 'Repeat on next run.')
    await user.click(screen.getByRole('checkbox', { name: 'Repeat test requested' }))
    await user.click(screen.getByRole('button', { name: 'Save result' }))
    expect(screen.queryByRole('region', { name: 'There is a problem' })).not.toBeInTheDocument()
    const form = screen.getByRole('button', { name: 'Save result' }).closest('form')!
    expect(within(form).getByRole('status')).toHaveTextContent(/^Saved at \d{2}:\d{2}\.$/)
  })

  it('sorts the example table from its headers', async () => {
    const user = userEvent.setup()
    renderRoute('/dev/components')
    const valueHeader = await screen.findByRole('columnheader', { name: 'Glucose (mmol/L)' })
    const received = screen.getByRole('columnheader', { name: 'Received' })
    expect(received).toHaveAttribute('aria-sort', 'descending')

    await user.click(within(valueHeader).getByRole('button'))
    expect(valueHeader).toHaveAttribute('aria-sort', 'ascending')
    expect(received).not.toHaveAttribute('aria-sort')
    const firstValue = () => within(screen.getAllByRole('row')[1]).getAllByRole('cell')[1]
    expect(firstValue()).toHaveTextContent('3.2')

    await user.click(within(valueHeader).getByRole('button'))
    expect(valueHeader).toHaveAttribute('aria-sort', 'descending')
    expect(firstValue()).toHaveTextContent('12.1')

    await user.click(within(received).getByRole('button'))
    expect(received).toHaveAttribute('aria-sort', 'ascending')
  })

  it('draws every example chart with a title, date range and data table', async () => {
    renderRoute('/dev/components')
    await screen.findByRole('heading', { level: 2, name: 'Charts' })
    const titles = [
      'Tests completed, last 90 days',
      'Tests completed, last 30 days',
      'Tests completed per week',
      'Dengue NS1 results by outcome',
      'Dengue NS1 positivity by week',
      'Turnaround time, received to released',
      'Glucose level 2 QC, Levey-Jennings',
    ]
    for (const title of titles) {
      expect(screen.getByRole('figure', { name: title })).toBeInTheDocument()
    }
    const images = screen.getAllByRole('img')
    // Attributes are read as written: dates keep their no-break spaces.
    expect(images.map((img) => asRead(img.getAttribute('aria-label') ?? ''))).toEqual([
      'Tests completed, last 90 days, 19 Aug – 16 Nov 2026',
      'Tests completed, last 30 days, 18 Oct – 16 Nov 2026',
      'Tests completed per week, 17 Aug – 15 Nov 2026',
      'Dengue NS1 results by outcome, 17 Aug – 15 Nov 2026',
      'Dengue NS1 positivity by week, 18 May – 15 Nov 2026',
      'Turnaround time, received to released, 17 Aug – 15 Nov 2026',
      'Glucose level 2 QC, Levey-Jennings, 28 Sep – 16 Nov 2026',
    ])
    await waitFor(() => {
      for (const img of images) expect(img).toHaveAttribute('data-ready', 'true')
    })
    // One toggle per chart, each with a unique accessible name.
    const toggles = screen.getAllByRole('button', { name: /^Show data table: / })
    expect(toggles.map((t) => t.getAttribute('aria-label'))).toEqual(
      titles.map((title) => `Show data table: ${title}`),
    )
  })

  it('shows the planted QC problems in the Levey-Jennings data table', async () => {
    const user = userEvent.setup()
    renderRoute('/dev/components')
    const figure = await screen.findByRole('figure', { name: 'Glucose level 2 QC, Levey-Jennings' })
    await user.click(
      within(figure).getByRole('button', {
        name: 'Show data table: Glucose level 2 QC, Levey-Jennings',
      }),
    )
    const rules = within(within(figure).getByRole('table'))
      .getAllByRole('row')
      .slice(1)
      // The run number is the row header, so the rules are the fourth data cell.
      .map((row) => within(row).getAllByRole('cell')[3].textContent)
      .filter(Boolean)
    expect(rules).toEqual(['1-3s, 1-2s', '1-2s', '2-2s, 1-2s', '4-1s', '10x'])
    expect(
      within(figure).getByText(/lot GLU-L2-2612 mean 15\.30 mmol\/L, SD 0\.42 mmol\/L/),
    ).toBeInTheDocument()
  })

  it('shows the KPI row with the comparison window', async () => {
    renderRoute('/dev/components')
    const positivity = await screen.findByRole('group', { name: 'Dengue NS1 positivity' })
    expect(positivity).toHaveTextContent('31.4%')
    expect(positivity).toHaveTextContent('up 4.2 pts vs 18 Sep – 17 Oct')
    const zika = screen.getByRole('group', { name: 'Zika IgM positivity' })
    expect(zika).toHaveTextContent('No tests')
    expect(zika).toHaveTextContent('5.0% in 18 Sep – 17 Oct')
    expect(screen.getByRole('group', { name: 'QC runs rejected' })).toHaveTextContent(
      'up from 0 vs 18 Sep – 17 Oct',
    )
    expect(
      screen.getByRole('group', { name: 'Chikungunya IgM tests completed' }),
    ).toHaveTextContent('No data for 18 Sep – 17 Oct to compare.')
  })

  it('keeps the time range in the address', async () => {
    const user = userEvent.setup()
    const { router } = renderRoute('/dev/components?range=7d')
    const group = await screen.findByRole('group', { name: 'Time range' })
    expect(within(group).getByRole('button', { name: '7 days' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    expect(screen.getByText('10 Nov – 16 Nov 2026')).toBeInTheDocument()
    await user.click(within(group).getByRole('button', { name: '60 days' }))
    expect(router.state.location.href).toBe('/dev/components?range=60d')
  })

  it('opens and closes the example dialog', async () => {
    const user = userEvent.setup()
    renderRoute('/dev/components')
    const trigger = await screen.findByRole('button', { name: 'Open example dialog' })
    await user.click(trigger)
    expect(screen.getByRole('dialog', { name: 'Record corrective action' })).toBeInTheDocument()
    await user.keyboard('{Escape}')
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(trigger).toHaveFocus()
  })
})
