import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import {
  amrDashboardFixture,
  NATIONAL_FIGURES,
  NO_FIGURES,
  type AmrFigures,
} from '@/test/amrBackend'
import { metricRange } from '@/test/dashboardBackend'

import { AmrKpi } from './AmrKpi'
import {
  amrTiles,
  CULTURE_TILE_HEIGHT,
  FACILITY_CULTURE_TILE_HEIGHT,
  RESISTANCE_TILE_HEIGHT,
  type AmrRateTile,
} from './amrView'

/*
 * The tile's height reserve (S3b.9d): without `height` a tile takes its row's
 * own height (CULTURE_TILE_HEIGHT, RESISTANCE_TILE_HEIGHT), used wherever no
 * `height` is passed; a given `height` replaces it.
 * Synthetic figures only.
 */

const RANGE = metricRange('2026-10-20', '2026-11-18', '30d')
const PREVIOUS = metricRange('2026-09-20', '2026-10-19', null)
const { cultures, resistance } = amrTiles(
  amrDashboardFixture(RANGE, PREVIOUS, null, NATIONAL_FIGURES),
)
const rateTile = cultures.find(
  (tile): tile is AmrRateTile =>
    tile.type === 'rate' && tile.label === 'Blood cultures possibly contaminated',
)!
const phenotypeTile = resistance[0]!

/** The all-specimens "Cultures positive" tile (plan S3b.15) for the given figures. */
function allTile(figures: AmrFigures, facility: string | null = null): AmrRateTile {
  const tile = amrTiles(amrDashboardFixture(RANGE, PREVIOUS, facility, figures)).cultures.find(
    (entry) => entry.label === 'Cultures positive',
  )
  if (tile?.type !== 'rate') throw new Error('no Cultures positive tile')
  return tile
}

describe('the "Cultures positive" tile (S3b.15, texts from amrKpiTiles and AmrKpi)', () => {
  const box = () => screen.getByRole('group', { name: 'Cultures positive' })

  it('shows the rate, the count line and the interval, with no low-confidence note from 30', () => {
    const tile = allTile({ ...NATIONAL_FIGURES, culturesPositive: [400, 1254] })
    // The API's Wilson bounds for 400 of 1,254 (the fixture's are approximate).
    render(<AmrKpi tile={{ ...tile, interval: { lower: 0.2942, upper: 0.3451 } }} />)
    expect(box()).toHaveTextContent('31.9%')
    expect(screen.getByText('400 of 1,254 performed cultures grew an organism.')).toBeVisible()
    expect(screen.getByText('95% confidence interval 29.4% to 34.5%.')).toBeVisible()
    expect(box()).not.toHaveTextContent('Low confidence')
  })

  it('marks low confidence at 29 performed cultures, not at 30', () => {
    const { unmount } = render(
      <AmrKpi tile={allTile({ ...NATIONAL_FIGURES, culturesPositive: [10, 29] })} />,
    )
    expect(screen.getByText('Low confidence: based on 29 cultures.')).toBeVisible()
    unmount()
    render(<AmrKpi tile={allTile({ ...NATIONAL_FIGURES, culturesPositive: [10, 30] })} />)
    expect(box()).not.toHaveTextContent('Low confidence')
  })

  it('says one culture in the singular', () => {
    render(<AmrKpi tile={allTile({ ...NATIONAL_FIGURES, culturesPositive: [0, 1] })} />)
    expect(screen.getByText('0 of 1 performed culture grew an organism.')).toBeVisible()
    expect(screen.getByText('Low confidence: based on 1 culture.')).toBeVisible()
  })

  it('says none were performed, with the hint and its facility variant', () => {
    const { unmount } = render(<AmrKpi tile={allTile(NO_FIGURES)} />)
    expect(box()).toHaveTextContent('No cultures performed')
    expect(screen.getByText('Choose another time range.')).toBeVisible()
    expect(box()).not.toHaveTextContent(/%|\d/)
    unmount()
    render(<AmrKpi tile={allTile(NO_FIGURES, 'NARH')} />)
    expect(screen.getByText('Choose another time range or facility.')).toBeVisible()
  })
})

describe('AmrKpi heights', () => {
  it('has one measured reserve per row at every width (S3b.15)', () => {
    expect(CULTURE_TILE_HEIGHT).toBe('min-h-70')
    expect(RESISTANCE_TILE_HEIGHT).toBe('min-h-60')
    expect(FACILITY_CULTURE_TILE_HEIGHT).toBe('min-h-90')
  })

  it('gives a rate tile without a height the culture row’s default', () => {
    render(<AmrKpi tile={rateTile} />)
    expect(screen.getByRole('group', { name: rateTile.label })).toHaveClass('min-h-70')
  })

  it('gives a phenotype tile without a height the resistance row’s default', () => {
    render(<AmrKpi tile={phenotypeTile} />)
    const box = screen.getByRole('group', { name: phenotypeTile.label })
    expect(box).toHaveClass('min-h-60')
    expect(box).not.toHaveClass('min-h-70')
  })

  it('uses the height it is given in place of the default', () => {
    render(<AmrKpi tile={rateTile} height={FACILITY_CULTURE_TILE_HEIGHT} />)
    const box = screen.getByRole('group', { name: rateTile.label })
    expect(box).toHaveClass('min-h-90')
    expect(box).not.toHaveClass('min-h-70')
  })

  it('takes the culture row’s height for "Cultures positive" too (S3b.15)', () => {
    render(<AmrKpi tile={allTile(NATIONAL_FIGURES)} />)
    expect(screen.getByRole('group', { name: 'Cultures positive' })).toHaveClass('min-h-70')
  })

  it('sets the all-facilities line apart, last in the tile (S3b.9d)', () => {
    const line = 'All facilities: 1.9% (12 of 640 blood cultures).'
    render(<AmrKpi tile={{ ...rateTile, referenceText: line }} />)
    const box = screen.getByRole('group', { name: rateTile.label })
    const reference = screen.getByText(line)
    expect(box.lastElementChild).toBe(reference)
    expect(reference).toHaveClass('mt-1')
    // Only the line: the interval above it keeps the tile's 4 px gap.
    expect(screen.getByText(/^95% confidence interval/)).not.toHaveClass('mt-1')
  })
})
