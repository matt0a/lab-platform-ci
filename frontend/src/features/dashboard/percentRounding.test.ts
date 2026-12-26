import { describe, expect, it } from 'vitest'

import type { MetricResult } from '@/api/dashboard'
import { positivityChart } from '@/components/charts/positivityChart'
import { rateBarChart } from '@/components/charts/rateBarChart'
import { formatPercent } from '@/lib/format'

import { positivityLine } from './rateSpec'

/*
 * S3.6 (found by the S3.10 parity task): the tiles round a share with
 * `formatPercent`, which tidies the binary noise of `p * 100` first. The weekly
 * tables, their intervals and the period line used to round the raw product,
 * so 0.4145 read 41.5% on a tile and 41.4% in the table under it. They now use
 * the tile's rule. Synthetic figures only.
 */

// 0.4145 * 100 is 41.449999999999996 and 0.0045 * 100 is 0.44999999999999996.
const RATE = 0.4145
const LOWER = 0.0045
const UPPER = 0.6145

describe('percentages round the tile way in tables, intervals and the period line (S3.6)', () => {
  it('the rule itself: half up after tidying the scaling', () => {
    expect(formatPercent(RATE)).toBe('41.5%')
    expect(formatPercent(LOWER)).toBe('0.5%')
  })

  it('the positivity table, its interval, tooltip and part-week footnote', () => {
    const spec = positivityChart({
      testName: 'Dengue NS1',
      bucket: 'week',
      points: [
        {
          period: '2026-10-05',
          tests: 2000,
          positives: 829,
          rate: RATE,
          lower: LOWER,
          upper: UPPER,
        },
        {
          period: '2026-10-12',
          tests: 2000,
          positives: 829,
          rate: RATE,
          lower: LOWER,
          upper: UPPER,
          partial: '3 of 7 days',
        },
      ],
    })
    expect(spec.table.rows[0][3]).toBe('41.5%')
    expect(spec.table.rows[0][4]).toBe('0.5% to 61.5%')
    const formatter = (spec.option.tooltip as { formatter: (params: unknown) => string }).formatter
    expect(formatter([{ dataIndex: 0 }])).toContain('41.5%')
    expect(spec.footnotes?.[0]).toContain('41.5% (95% confidence interval 0.5% to 61.5%)')
  })

  it('the rate-by-test table and its interval', () => {
    const spec = rateBarChart({
      seriesName: 'Positivity',
      numeratorLabel: 'Positive',
      denominatorLabel: 'Eligible results',
      categoryTitle: 'Test',
      ci: true,
      bars: [
        {
          category: 'Dengue NS1 antigen',
          numerator: 829,
          denominator: 2000,
          rate: RATE,
          lower: LOWER,
          upper: UPPER,
        },
      ],
    })
    expect(spec.table.rows[0][3]).toBe('41.5%')
    expect(spec.table.rows[0][4]).toBe('0.5% to 61.5%')
  })

  it('the period line, as the tile writes the same figure', () => {
    const result = {
      value: {
        rate: { numerator: 829, denominator: 2000, rate: RATE, lower: LOWER, upper: UPPER },
      },
    } as unknown as MetricResult
    expect(positivityLine('Dengue NS1 positivity', result)).toBe(
      'Dengue NS1 positivity for the whole period: 41.5% (95% confidence interval 0.5% to 61.5%), from 2,000 eligible results.',
    )
  })
})
