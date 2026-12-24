import { describe, expect, it } from 'vitest'

import { asRead } from '@/test/text'

import type { ChartGeometry } from './chartSpec'
import { leveyJenningsChart, type QcLot, type QcReading } from './leveyJenningsChart'
import { LABEL_HEIGHT_PX, LINE_CLEARANCE_PX, labelWidth } from './ruleLabelLayout'

/*
 * The Levey-Jennings builder's placement step on a fixed geometry (S2.16):
 * the lot-change line reaches the label layout as a vertical obstacle, so a
 * label never crosses it and stays on its reading's side; and the "Readings
 * start" note when the period starts before the first reading.
 */

const OLD: QcLot = { lot: 'GLU-L2-2608', mean: 14.7, sd: 0.4 }
const NEW: QcLot = { lot: 'GLU-L2-2611', mean: 15, sd: 0.4 }
const DAY_MS = 86_400_000
/** 1 Aug 2026, 07:30 in Guyana. */
const FIRST = Date.UTC(2026, 7, 1, 11, 30)

/** Ten readings on the old lot, then ten on the new; the new lot's first reading breaks 1-3s. */
const READINGS: QcReading[] = Array.from({ length: 20 }, (_, index) => {
  const lot = index < 10 ? OLD : NEW
  const z = index === 10 ? 3.2 : (((index * 37) % 17) - 8) / 10
  return {
    id: `r${index}`,
    measuredAt: new Date(FIRST + index * DAY_MS).toISOString(),
    value: Math.round((lot.mean + z * lot.sd) * 1000) / 1000,
    z,
    lot: lot.lot,
    rules: index === 10 ? ['1-3s'] : [],
  }
})

const input = (extra: { rangeFirstDay?: string; readings?: QcReading[] } = {}) => ({
  analyte: 'Glucose',
  levelName: 'Level 2',
  unit: 'mmol/L',
  decimals: 1,
  lots: [OLD, NEW],
  readings: READINGS,
  ...extra,
})

/** 20 px per run from x = 60; 14.7 − 4 SD at the bottom (y = 220), 15 + 4 SD at the top (y = 20). */
const PLOT = { left: 50, top: 20, right: 450, bottom: 220 }
const LOW = OLD.mean - 4 * OLD.sd
const HIGH = NEW.mean + 4 * NEW.sd
const geometry: ChartGeometry = {
  plot: PLOT,
  toPixel: (x, y) => [60 + x * 20, PLOT.bottom - ((y - LOW) / (HIGH - LOW)) * 200],
}

describe('Levey-Jennings placement on a fixed geometry (S2.16)', () => {
  it('keeps a rule label 3 px clear of the lot-change line, on its reading’s side', () => {
    const spec = leveyJenningsChart(input())
    const placement = spec.place!(geometry)
    const series = (
      placement.option.series as { data: { value: number[]; label: unknown }[] }[]
    )[0]!
    const label = series.data.find((datum) => datum.value[0] === 10)!.label as {
      show: boolean
      offset: [number, number]
    }
    expect(label.show).toBe(true)
    const [x, y] = geometry.toPixel(10, READINGS[10]!.value)
    const centreX = x + label.offset[0]
    const centreY = y + label.offset[1]
    const width = labelWidth('1-3s')
    const box = {
      left: centreX - width / 2,
      right: centreX + width / 2,
      top: centreY - LABEL_HEIGHT_PX / 2,
      bottom: centreY + LABEL_HEIGHT_PX / 2,
    }
    // The change falls half a run before the new lot's first reading: x = 250, the reading at 260.
    const [lotChangeX] = geometry.toPixel(9.5, 0)
    expect(lotChangeX).toBe(250)
    expect(box.left).toBeGreaterThanOrEqual(lotChangeX + LINE_CLEARANCE_PX)
  })

  it('says when the readings start after the period does', () => {
    const spec = leveyJenningsChart(input({ rangeFirstDay: '2026-07-20' }))
    expect(spec.notes.map(asRead)).toContain('Readings start 1 Aug 2026.')
  })

  it('says nothing when the first reading is on the period’s first day, or no period is given', () => {
    expect(leveyJenningsChart(input({ rangeFirstDay: '2026-08-01' })).notes.join(' ')).not.toMatch(
      /Readings start/,
    )
    expect(leveyJenningsChart(input()).notes.join(' ')).not.toMatch(/Readings start/)
  })

  it('takes the first reading’s Guyana day: a reading late in the evening is that day, not the next', () => {
    // 31 Jul 2026, 22:00 in Guyana is 1 Aug 02:00 UTC.
    const late = { ...READINGS[0]!, measuredAt: '2026-08-01T02:00:00Z' }
    const spec = leveyJenningsChart(
      input({ rangeFirstDay: '2026-07-31', readings: [late, ...READINGS.slice(1)] }),
    )
    expect(spec.notes.join(' ')).not.toMatch(/Readings start/)
    const earlier = leveyJenningsChart(
      input({ rangeFirstDay: '2026-07-30', readings: [late, ...READINGS.slice(1)] }),
    )
    expect(earlier.notes.map(asRead)).toContain('Readings start 31 Jul 2026.')
  })

  it('says nothing about the start when there are no readings (the empty note says it all)', () => {
    const spec = leveyJenningsChart(input({ rangeFirstDay: '2026-07-20', readings: [] }))
    expect(spec.notes.join(' ')).not.toMatch(/Readings start/)
  })
})
