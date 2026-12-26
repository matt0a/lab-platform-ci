import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import { AmrKpi } from '@/features/amr/AmrKpi'
import type { AmrCountTile, AmrPhenotypeTile } from '@/features/amr/amrView'
import { QcKpi } from '@/features/dashboard/QcKpi'
import { HubResistanceTile } from '@/features/hub/HubResistanceTile'
import type { HubPhenotype } from '@/features/hub/hubView'

import { Kpi } from './Kpi'
import { KPI_TILE_FRAME, KPI_VALUE } from './kpiTile'

/*
 * One tile style everywhere (plan S3b.15, request 2, Option A): every KPI tile
 * takes its frame from KPI_TILE_FRAME (`--border-strong`) and its headline
 * figure from KPI_VALUE (`text-2xl`, 32 px on a 40 px line); the hub's
 * per-phenotype shares are sub-figures and stay at `text-lg`. Synthetic
 * figures only.
 */

const VS = '18 Sep – 17 Oct'

const classes = (text: string) => text.split(' ')

describe('KPI tile classes', () => {
  it('frames a tile with the strong border, a 4 px radius and no shadow; values at 32 px', () => {
    expect(classes(KPI_TILE_FRAME)).toEqual(
      expect.arrayContaining(['border', 'border-border-strong', 'rounded-md', 'bg-surface']),
    )
    expect(KPI_TILE_FRAME).not.toMatch(/shadow|gradient|border-l-|border-2/)
    expect(classes(KPI_VALUE)).toContain('text-2xl')
    expect(KPI_VALUE).not.toMatch(/font-(bold|medium|extrabold)/)
  })

  it('Kpi uses the frame and the value class', () => {
    render(<Kpi label="Tests completed" kind="count" value={1234} comparisonLabel={VS} />)
    const tile = screen.getByRole('group', { name: 'Tests completed' })
    expect(tile).toHaveClass(...classes(KPI_TILE_FRAME))
    expect(tile).not.toHaveClass('border-border')
    expect(screen.getByText('1,234')).toHaveClass(...classes(KPI_VALUE))
  })

  it('QcKpi uses the frame and the value class', () => {
    render(
      <QcKpi
        label="QC status"
        rangeLabel="18 Oct – 16 Nov 2026"
        state={{ runs: 40, accepted: 37, rejected: 2, warning: 1, reviewOpen: 1, reviewClosed: 1 }}
      />,
    )
    const tile = screen.getByRole('group', { name: 'QC status' })
    expect(tile).toHaveClass(...classes(KPI_TILE_FRAME))
    expect(tile).not.toHaveClass('border-border')
    expect(screen.getByText('rejected', { exact: false }).closest('span.text-2xl')).not.toBeNull()
  })

  it('AmrKpi uses the frame, the value class, and the value’s line height without a figure', () => {
    const count: AmrCountTile = {
      type: 'count',
      label: 'Cultures received',
      count: 0,
      performed: 0,
      rejected: 0,
      emptyText: 'No cultures received',
      advice: null,
    }
    const { rerender } = render(<AmrKpi tile={count} />)
    const tile = screen.getByRole('group', { name: 'Cultures received' })
    expect(tile).toHaveClass(...classes(KPI_TILE_FRAME))
    expect(tile).not.toHaveClass('border-border')
    const empty = screen.getByText('No cultures received')
    expect(empty).toHaveClass('text-base', 'min-h-10', 'leading-6')
    expect(empty).not.toHaveClass('leading-7')
    expect(empty).not.toHaveClass('leading-10')

    rerender(<AmrKpi tile={{ ...count, count: 1503, performed: 1490, rejected: 13 }} />)
    expect(screen.getByText('1,503')).toHaveClass(...classes(KPI_VALUE))
  })

  it('HubResistanceTile takes the frame only; its phenotype shares stay at 20 px', () => {
    const phenotype = (
      code: AmrPhenotypeTile['phenotype'],
      share: number | null,
    ): HubPhenotype => ({
      type: 'phenotype',
      label: code,
      phenotype: code,
      share,
      tooFewIsolates: share == null,
      interval: null,
      noIsolates: false,
      countText: null,
      notScreenedText: null,
      advice: null,
      countLines: ['41 of 130 screened isolates.', '3 not screened.'],
    })
    render(
      <HubResistanceTile
        resistance={{
          label: 'Priority resistance, share of screened isolates',
          phenotypes: [phenotype('ESBL', 0.315), phenotype('CRE', 0.042), phenotype('MRSA', null)],
        }}
      />,
    )
    const tile = screen.getByRole('group', {
      name: 'Priority resistance, share of screened isolates',
    })
    expect(tile).toHaveClass(...classes(KPI_TILE_FRAME))
    expect(tile).not.toHaveClass('border-border')
    const share = screen.getByText('31.5%')
    expect(share).toHaveClass('text-lg')
    expect(share).not.toHaveClass('text-2xl')
  })
})
