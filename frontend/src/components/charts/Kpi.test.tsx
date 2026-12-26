import { render, screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import { Kpi } from './Kpi'
import { describeChange, formatKpiValue, lowConfidenceNote, noDataToCompare } from './kpiText'

const VS = '18 Sep – 17 Oct'

describe('describeChange', () => {
  it.each([
    ['count up', 'count', 3284, 2932, 'up 12.0% vs 18 Sep – 17 Oct'],
    ['count down', 'count', 2639, 2932, 'down 10.0% vs 18 Sep – 17 Oct'],
    ['count unchanged', 'count', 12, 12, 'no change vs 18 Sep – 17 Oct'],
    ['rate up in points', 'rate', 0.314, 0.272, 'up 4.2 pts vs 18 Sep – 17 Oct'],
    ['rate down in points', 'rate', 0.25, 0.3, 'down 5.0 pts vs 18 Sep – 17 Oct'],
    ['rate from 0% is still a change', 'rate', 0.05, 0, 'up 5.0 pts vs 18 Sep – 17 Oct'],
    ['hours down', 'hours', 5.2, 5.6, 'down 0.4 hours vs 18 Sep – 17 Oct'],
    ['a change that rounds to 0.0', 'count', 10001, 10000, 'no change vs 18 Sep – 17 Oct'],
    // A previous count of 0 is data (nothing happened), not missing data.
    ['count up from 0', 'count', 3, 0, 'up from 0 vs 18 Sep – 17 Oct'],
    ['count 0 then 0', 'count', 0, 0, 'no change vs 18 Sep – 17 Oct'],
    // Below 30 a percentage of the previous count says little ("up 18,866.7%"): the count instead.
    ['count up from a small count', 'count', 569, 3, 'up from 3 vs 18 Sep – 17 Oct'],
    ['count down to 0', 'count', 0, 4, 'down from 4 vs 18 Sep – 17 Oct'],
    ['count down from 29', 'count', 12, 29, 'down from 29 vs 18 Sep – 17 Oct'],
    ['count unchanged and small', 'count', 7, 7, 'no change vs 18 Sep – 17 Oct'],
    ['count from 30 in percent', 'count', 33, 30, 'up 10.0% vs 18 Sep – 17 Oct'],
    ['a large count after a small one', 'count', 12840, 12, 'up from 12 vs 18 Sep – 17 Oct'],
    ['hours from 0', 'hours', 1.5, 0, 'up 1.5 hours vs 18 Sep – 17 Oct'],
  ] as const)('%s', (_case, kind, current, previous, expected) => {
    expect(describeChange(kind, current, previous, VS)).toBe(expected)
  })

  it.each([
    ['count', 3, null],
    ['count', 0, undefined],
    ['rate', 0.2, null],
    ['hours', 4, undefined],
  ] as const)('%s with previous %s has no comparison', (kind, current, previous) => {
    expect(describeChange(kind, current, previous, VS)).toBe(
      'No data for 18 Sep – 17 Oct to compare.',
    )
    expect(noDataToCompare(VS)).toBe('No data for 18 Sep – 17 Oct to compare.')
  })
})

describe('KPI values and notes', () => {
  it('formats counts, rates and hours', () => {
    expect(formatKpiValue('count', 3284)).toBe('3,284')
    expect(formatKpiValue('rate', 0.314)).toBe('31.4%')
    expect(formatKpiValue('hours', 5.24)).toBe('5.2')
  })

  it('notes low confidence only for 0 < n < 30', () => {
    expect(lowConfidenceNote(18)).toBe('Low confidence: based on 18 tests.')
    expect(lowConfidenceNote(1)).toBe('Low confidence: based on 1 test.')
    expect(lowConfidenceNote(29, 'results')).toBe('Low confidence: based on 29 results.')
    expect(lowConfidenceNote(30)).toBeNull()
    expect(lowConfidenceNote(0)).toBeNull()
    expect(lowConfidenceNote(undefined)).toBeNull()
  })
})

describe('<Kpi>', () => {
  it('shows the label, value, unit and change in words', () => {
    render(
      <Kpi
        label="Median turnaround"
        kind="hours"
        unit="hours"
        value={5.2}
        previous={5.6}
        n={2841}
        comparisonLabel={VS}
      />,
    )
    const tile = screen.getByRole('group', { name: 'Median turnaround' })
    expect(tile).toHaveTextContent('5.2 hours')
    expect(tile).toHaveTextContent('down 0.4 hours vs 18 Sep – 17 Oct')
    expect(within(tile).queryByText(/Low confidence/)).not.toBeInTheDocument()
  })

  it('shows a rate with points and a low-confidence note when n < 30', () => {
    render(
      <Kpi
        label="Dengue IgM positivity"
        kind="rate"
        value={0.222}
        previous={0.188}
        n={18}
        comparisonLabel={VS}
      />,
    )
    const tile = screen.getByRole('group', { name: 'Dengue IgM positivity' })
    expect(tile).toHaveTextContent('22.2%')
    expect(tile).toHaveTextContent('up 3.4 pts vs 18 Sep – 17 Oct')
    expect(within(tile).getByText('Low confidence: based on 18 tests.')).toBeInTheDocument()
  })

  it('says "up from 0" when the previous count was 0', () => {
    render(
      <Kpi label="QC runs rejected" kind="count" value={3} previous={0} comparisonLabel={VS} />,
    )
    const tile = screen.getByRole('group', { name: 'QC runs rejected' })
    expect(tile).toHaveTextContent('up from 0 vs 18 Sep – 17 Oct')
    expect(tile).not.toHaveTextContent(/to compare/)
  })

  it('says there is nothing to compare only when there is no previous value', () => {
    render(
      <Kpi label="Tests completed" kind="count" value={3} previous={null} comparisonLabel={VS} />,
    )
    expect(screen.getByRole('group', { name: 'Tests completed' })).toHaveTextContent(
      'No data for 18 Sep – 17 Oct to compare.',
    )
  })

  it('never wraps the comparison date range', () => {
    render(
      <Kpi
        label="Tests completed"
        kind="count"
        value={3284}
        previous={2932}
        comparisonLabel={VS}
      />,
    )
    const range = screen.getByText(VS)
    expect(range.tagName).toBe('SPAN')
    expect(range).toHaveClass('whitespace-nowrap')
    expect(range.parentElement).toHaveTextContent('up 12.0% vs 18 Sep – 17 Oct')
  })

  it('reserves two lines for the label so values line up across a row', () => {
    render(<Kpi label="Tests completed" kind="count" value={1} comparisonLabel={VS} />)
    expect(screen.getByText('Tests completed')).toHaveClass('min-h-10')
  })

  it('suppresses the value when n = 0 and shows the comparison instead', () => {
    render(
      <Kpi
        label="Zika IgM positivity"
        kind="rate"
        value={0}
        previous={0.05}
        n={0}
        comparisonLabel={VS}
      />,
    )
    const tile = screen.getByRole('group', { name: 'Zika IgM positivity' })
    expect(within(tile).getByText('No tests')).toBeInTheDocument()
    expect(tile).toHaveTextContent('5.0% in 18 Sep – 17 Oct')
    expect(tile).not.toHaveTextContent('No tests in this period')
    expect(tile).not.toHaveTextContent('0.0%')
    expect(tile).not.toHaveTextContent(/pts/)
  })

  it('gives a plain next step when there is nothing to show at all', () => {
    render(<Kpi label="Zika IgM positivity" kind="rate" value={null} n={0} comparisonLabel={VS} />)
    const tile = screen.getByRole('group', { name: 'Zika IgM positivity' })
    expect(tile).toHaveTextContent('No tests')
    expect(tile).toHaveTextContent('Choose another time range.')
  })

  it('leaves the next step out when the page already says it (hint={false}, S2.10b)', () => {
    render(
      <>
        <Kpi
          label="Zika IgM positivity"
          kind="rate"
          value={null}
          n={0}
          comparisonLabel={VS}
          hint={false}
        />
        <Kpi
          label="Dengue NS1 positivity"
          kind="rate"
          value={0}
          previous={0.05}
          n={0}
          comparisonLabel={VS}
          hint={false}
        />
      </>,
    )
    const empty = screen.getByRole('group', { name: 'Zika IgM positivity' })
    expect(empty).toHaveTextContent('No tests')
    expect(empty).not.toHaveTextContent('Choose another time range.')
    // A previous figure is information, not a hint: it stays.
    expect(screen.getByRole('group', { name: 'Dengue NS1 positivity' })).toHaveTextContent(
      'No tests5.0% in 18 Sep – 17 Oct',
    )
  })

  it('names the empty state after what n counts', () => {
    render(
      <>
        <Kpi
          label="Median turnaround"
          kind="hours"
          unit="hours"
          value={null}
          previous={5.6}
          n={0}
          nNoun="results"
          comparisonLabel={VS}
        />
        <Kpi
          label="P90 turnaround"
          kind="hours"
          unit="hours"
          value={null}
          n={0}
          nNoun="results"
          emptyText="No results released"
          comparisonLabel={VS}
        />
      </>,
    )
    const median = screen.getByRole('group', { name: 'Median turnaround' })
    expect(within(median).getByText('No results')).toBeInTheDocument()
    expect(median).toHaveTextContent('5.6 hours in 18 Sep – 17 Oct')
    expect(median).not.toHaveTextContent('No tests')
    const p90 = screen.getByRole('group', { name: 'P90 turnaround' })
    expect(within(p90).getByText('No results released')).toBeInTheDocument()
  })

  it('shows the 95% interval of a rate when given, and never for a suppressed one', () => {
    render(
      <>
        <Kpi
          label="Dengue NS1 positivity"
          kind="rate"
          value={0.314}
          previous={0.272}
          n={412}
          interval={{ lower: 0.27, upper: 0.3605 }}
          comparisonLabel={VS}
        />
        <Kpi
          label="Zika IgM positivity"
          kind="rate"
          value={null}
          n={0}
          interval={{ lower: 0.1, upper: 0.2 }}
          comparisonLabel={VS}
        />
      </>,
    )
    expect(screen.getByRole('group', { name: 'Dengue NS1 positivity' })).toHaveTextContent(
      '95% confidence interval 27.0% to 36.1%.',
    )
    expect(screen.getByRole('group', { name: 'Zika IgM positivity' })).not.toHaveTextContent(
      'confidence interval',
    )
  })

  it('shows a rate or turnaround change only when both periods have 30 results (S2.8a UI review)', () => {
    render(
      <>
        <Kpi
          label="Positivity"
          kind="rate"
          value={0.3}
          previous={0.2}
          n={412}
          previousN={29}
          comparisonLabel={VS}
        />
        <Kpi
          label="Median turnaround"
          kind="hours"
          unit="hours"
          value={5.2}
          previous={5.6}
          n={12}
          previousN={300}
          nNoun="results"
          comparisonLabel={VS}
        />
        <Kpi
          label="Abnormal results"
          kind="rate"
          value={0.25}
          previous={0.2}
          n={30}
          previousN={30}
          comparisonLabel={VS}
        />
        <Kpi label="Tests completed" kind="count" value={60} previous={30} comparisonLabel={VS} />
      </>,
    )
    const positivity = screen.getByRole('group', { name: 'Positivity' })
    expect(positivity).toHaveTextContent('Too few results to compare.')
    expect(positivity).not.toHaveTextContent('pts')
    expect(screen.getByRole('group', { name: 'Median turnaround' })).toHaveTextContent(
      'Too few results to compare.',
    )
    expect(screen.getByRole('group', { name: 'Abnormal results' })).toHaveTextContent(
      'up 5.0 pts vs 18 Sep – 17 Oct',
    )
    // Counts keep their change, whatever the size.
    expect(screen.getByRole('group', { name: 'Tests completed' })).toHaveTextContent(
      'up 100.0% vs 18 Sep – 17 Oct',
    )
  })

  it('says "No tests" when a count is 0 in both periods (S2.8a UI review)', () => {
    render(
      <>
        <Kpi label="Tests completed" kind="count" value={0} previous={0} comparisonLabel={VS} />
        <Kpi label="Dengue NS1 tests" kind="count" value={0} comparisonLabel={VS} />
        <Kpi label="QC runs" kind="count" value={0} previous={4} comparisonLabel={VS} />
      </>,
    )
    for (const name of ['Tests completed', 'Dengue NS1 tests']) {
      const tile = screen.getByRole('group', { name })
      expect(within(tile).getByText('No tests')).toBeInTheDocument()
      expect(tile).toHaveTextContent('Choose another time range.')
      expect(tile).not.toHaveTextContent('no change')
      expect(within(tile).queryByText('0')).not.toBeInTheDocument()
    }
    // A count that fell to 0 is a real 0, compared.
    const fell = screen.getByRole('group', { name: 'QC runs' })
    expect(fell).toHaveTextContent('0down from 4 vs 18 Sep – 17 Oct')
  })

  it('says "on" a single comparison day and "in" a longer one (S2.16 browser review)', () => {
    render(
      <>
        <Kpi
          label="Positivity"
          kind="rate"
          value={null}
          n={0}
          previous={0}
          comparisonLabel="21 Nov"
        />
        <Kpi
          label="Median turnaround time"
          kind="hours"
          unit="hours"
          value={null}
          n={0}
          previous={12.5}
          comparisonLabel={VS}
        />
      </>,
    )
    expect(screen.getByRole('group', { name: 'Positivity' })).toHaveTextContent('0.0% on 21 Nov')
    expect(screen.getByRole('group', { name: 'Median turnaround time' })).toHaveTextContent(
      `12.5 hours in ${VS}`,
    )
  })

  it('says the given text instead of the change when there is no fair comparison (S2.16)', () => {
    render(
      <Kpi
        label="Tests completed"
        kind="count"
        value={380}
        changeText="Data starts 1 Nov 2026."
        comparisonLabel={VS}
      />,
    )
    const tile = screen.getByRole('group', { name: 'Tests completed' })
    expect(tile).toHaveTextContent(/^Tests completed380Data starts 1 Nov 2026\.$/)
    expect(within(tile).getByText('Data starts 1 Nov 2026.')).toHaveClass('text-muted')
  })

  it('shows empty-state headlines at body size, not the value size (S2.8a UI review)', () => {
    render(
      <>
        <Kpi label="Positivity" kind="rate" value={null} n={0} comparisonLabel={VS} />
        <Kpi label="Tests completed" kind="count" value={0} previous={0} comparisonLabel={VS} />
        <Kpi label="Volume" kind="count" value={12} comparisonLabel={VS} />
      </>,
    )
    for (const headline of screen.getAllByText('No tests')) {
      expect(headline).toHaveClass('text-base')
      expect(headline).not.toHaveClass('text-xl')
      expect(headline).not.toHaveClass('text-2xl')
    }
    // The value at 32 px on a 40 px line (S3b.15, Option A).
    expect(screen.getByText('12')).toHaveClass('text-2xl')
  })

  it('is a bordered card with no shadow', () => {
    render(<Kpi label="Tests completed" kind="count" value={1} comparisonLabel={VS} />)
    const tile = screen.getByRole('group', { name: 'Tests completed' })
    // The strong frame (S3b.15, Option A), from the shared KPI_TILE_FRAME.
    expect(tile).toHaveClass('border', 'border-border-strong', 'rounded-md')
    expect(tile).not.toHaveClass('border-border')
    expect(tile.className).not.toMatch(/shadow/)
  })
})
