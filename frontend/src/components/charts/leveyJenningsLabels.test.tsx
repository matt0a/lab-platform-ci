import { cleanup, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import { asRead } from '@/test/text'

import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'
import { EChart } from './EChart'
import { leftOffNote, leveyJenningsChart, type QcLot, type QcReading } from './leveyJenningsChart'

/*
 * Rule labels as ECharts really draws them (SVG in jsdom), placed on the
 * laid-out chart (S2.9a UI review, round 3), on the seeded glucose level 2
 * shape (synthetic-data skill): 180 daily runs, the shift on days 150-165
 * (4-1s from day 153, 10x from day 159) labelled once as a stretch, 1-2s
 * warnings including one just past +2 SD and two a few runs apart. At 30,
 * 60, 90 and 180 days (two lots), and at several widths, every drawn rule
 * label clears every other text, every SD and mean line (by 3 px) and every
 * marker; a warning label with no clear position is left off, and only then
 * the chart says how many. Reject labels (a 2-2s pair on the old lot, as in
 * the seed, and a reopened 1-3s) are never left off (round 4, D57).
 */

const MEAN = 15
const SD = 0.4
const DAY_MS = 86_400_000
const FIRST = Date.UTC(2026, 4, 24, 11, 30)

/** z of the seeded shape, by seed day. */
function zOn(day: number): number {
  if (day >= 150 && day <= 165) return 1.1 + ((day * 7) % 9) / 10
  if (day === 171) return 2.2 // just past +2 SD
  if (day === 130) return 2.3 // two warnings three runs apart
  if (day === 133) return 2.4
  if (day === 128) return -2.3
  if (day === 101) return 2.6
  if (day === 62) return -2.3 // 2-2s pair on the old lot
  if (day === 63) return -2.5
  if (day === 175) return 3.2 // 1-3s, review reopened
  return (((day * 37) % 17) - 8) / 10
}

function rulesOn(day: number): string[] {
  if (day >= 159 && day <= 165) return ['4-1s', '10x']
  if (day >= 153 && day <= 158) return ['4-1s']
  if (day === 63) return ['2-2s', '1-2s']
  if (day === 175) return ['1-3s', '1-2s']
  if (Math.abs(zOn(day)) > 2) return ['1-2s']
  return []
}

const CURRENT: QcLot = { lot: 'GLU-L2-2611', mean: MEAN, sd: SD }
const OLD: QcLot = { lot: 'GLU-L2-2608', mean: MEAN - 0.8 * SD, sd: SD }

/** 180 days: the old lot until day 90 (warnings near its −3 SD and −2 SD), then the current lot. */
const SEEDED: QcReading[] = Array.from({ length: 180 }, (_, day) => {
  const lot = day < 90 ? OLD : CURRENT
  const z = day === 40 ? -2.9 : day === 41 ? -2.2 : zOn(day)
  return {
    id: `g${day}`,
    measuredAt: new Date(FIRST + day * DAY_MS).toISOString(),
    value: Math.round((lot.mean + z * lot.sd) * 1000) / 1000,
    z,
    lot: lot.lot,
    rules:
      Math.abs(z) > 2 && !(day >= 150 && day <= 165) && rulesOn(day).length === 0
        ? ['1-2s']
        : rulesOn(day),
    // Day 101: a 1-2s on this level whose run was rejected by the other level and reopened.
    reopened: day === 175 || day === 101,
  }
})

const RULE_TEXT = /^(1-2s|1-3s|2-2s|R-4s|4-1s|10x|Reopened)/

interface Box {
  text: string
  left: number
  right: number
  top: number
  bottom: number
}

/** The same generous estimates the placement uses (jsdom has no text layout). */
const CHAR_PX = 7
const LINE_PX = 14

/** Each text's box from its translate(), x/y attributes and anchor. */
function textBoxes(chart: HTMLElement): Box[] {
  return Array.from(chart.querySelectorAll('text')).flatMap((node) => {
    const text = node.textContent ?? ''
    if (!text.trim()) return []
    const match = /translate\(([-\d.e]+)[ ,]+([-\d.e]+)\)/.exec(
      node.getAttribute('transform') ?? '',
    )
    const x = Number(match?.[1] ?? 0) + Number(node.getAttribute('x') ?? 0)
    const y = Number(match?.[2] ?? 0) + Number(node.getAttribute('y') ?? 0)
    const width = text.length * CHAR_PX
    const anchor = node.getAttribute('text-anchor') ?? 'start'
    const left = anchor === 'middle' ? x - width / 2 : anchor === 'end' ? x - width : x
    return [{ text, left, right: left + width, top: y - LINE_PX / 2, bottom: y + LINE_PX / 2 }]
  })
}

/** The rule labels drawn at markers (not the stretch label, not legend entries). */
const ruleLabels = (boxes: Box[]) =>
  boxes.filter(
    (box) => RULE_TEXT.test(box.text) && !box.text.includes(': ') && !/rule|review/.test(box.text),
  )

/** Horizontal SD and mean lines: unfilled paths stroked in a limit colour, wider than a legend icon. */
function limitLines(chart: HTMLElement) {
  const colours: string[] = [
    CHART_TOKENS.text,
    CHART_TOKENS.borderStrong,
    CHART_TOKENS.warning,
    CHART_TOKENS.error,
  ]
  return Array.from(chart.querySelectorAll('path')).flatMap((path) => {
    if (!colours.includes(path.getAttribute('stroke') ?? '') || path.getAttribute('transform'))
      return []
    const numbers =
      (path.getAttribute('d') ?? '').match(/-?\d+(?:\.\d+)?(?:e-?\d+)?/g)?.map(Number) ?? []
    const xs = numbers.filter((_, i) => i % 2 === 0)
    const ys = numbers.filter((_, i) => i % 2 === 1)
    if (ys.length < 2 || Math.max(...ys) - Math.min(...ys) > 0.5) return []
    const [x1, x2] = [Math.min(...xs), Math.max(...xs)]
    return x2 - x1 > 30 ? [{ x1, x2, y: ys[0]! }] : []
  })
}

/** Markers: symbols ECharts draws as unit shapes scaled into place (matrix(s,0,0,s,x,y)). */
function markerBoxes(chart: HTMLElement): Box[] {
  const fills: string[] = [CHART_PALETTE[0], CHART_TOKENS.error, CHART_TOKENS.warning]
  return Array.from(chart.querySelectorAll('path')).flatMap((path) => {
    const match = /matrix\(([-\d.e]+),[-\d.e]+,[-\d.e]+,[-\d.e]+,([-\d.e]+),([-\d.e]+)\)/.exec(
      (path.getAttribute('transform') ?? '').replace(/\s+/g, ','),
    )
    if (!match) return []
    const fill = path.getAttribute('fill') ?? ''
    const stroke = path.getAttribute('stroke') ?? ''
    if (!fills.includes(fill) && !fills.includes(stroke)) return []
    if (path.getAttribute('fill-opacity') === '0' || path.getAttribute('opacity') === '0') return []
    const [scale, x, y] = [Number(match[1]), Number(match[2]), Number(match[3])]
    if (scale < 1.5) return []
    return [
      { text: 'marker', left: x - scale, right: x + scale, top: y - scale, bottom: y + scale },
    ]
  })
}

const overlap = (a: Box, b: Box) =>
  a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

async function draw(readings: readonly QcReading[]) {
  render(
    <EChart
      title="Glucose level 2 control readings"
      dateRange="range"
      spec={leveyJenningsChart({
        analyte: 'Glucose',
        levelName: 'Level 2',
        unit: 'mmol/L',
        decimals: 1,
        lots: [OLD, CURRENT],
        readings,
      })}
    />,
  )
  const chart = screen.getByRole('img')
  await waitFor(() => expect(chart.textContent).toContain('Mean 15.0'))
  return chart
}

/** Everything the review asked for, on one drawn chart. */
function expectClearLabels(chart: HTMLElement, readings: readonly QcReading[]) {
  const texts = textBoxes(chart)
  const labels = ruleLabels(texts)
  // The detectors see the chart: 7 lines per lot, and a marker for (nearly) every reading.
  expect(limitLines(chart).length).toBeGreaterThanOrEqual(7)
  expect(markerBoxes(chart).length).toBeGreaterThanOrEqual(readings.length * 0.9)
  for (const label of labels) {
    const others = texts.filter((other) => other !== label && overlap(label, other))
    expect(
      others.map((other) => other.text),
      `"${label.text}" over text`,
    ).toEqual([])
    const lines = limitLines(chart).filter(
      (line) =>
        line.x1 < label.right &&
        label.left < line.x2 &&
        line.y > label.top - 3 &&
        line.y < label.bottom + 3,
    )
    expect(lines, `"${label.text}" on an SD line`).toEqual([])
    const markers = markerBoxes(chart).filter((marker) => overlap(label, marker))
    expect(markers, `"${label.text}" over a marker`).toEqual([])
  }
  // Horizontal, with the halo.
  for (const node of Array.from(chart.querySelectorAll('text')).filter((n) =>
    labels.some((label) => label.text === n.textContent),
  )) {
    expect(node.getAttribute('transform') ?? '').not.toMatch(/matrix|rotate/)
    expect(node.getAttribute('stroke')).toBe('#ffffff')
  }
  // Every reject outside the stretch is labelled with its reject rule only, and every reopened
  // reading is labelled whatever it broke itself: never left off (D57; Codex round 5).
  const rejects = readings.filter(
    (reading) =>
      reading.reopened || reading.rules.some((rule) => ['1-3s', '2-2s', 'R-4s'].includes(rule)),
  )
  const rejectTexts = rejects.map((reading) => {
    const rejectRules = reading.rules.filter((rule) => rule !== '1-2s')
    const text = rejectRules.length > 0 ? rejectRules.join(', ') : reading.rules.join(', ')
    return reading.reopened ? `${text} (reopened)` : text
  })
  expect(labels.filter((label) => label.text !== '1-2s').map((label) => label.text)).toEqual(
    expect.arrayContaining(rejectTexts),
  )
  // A reject label never carries the 1-2s too.
  expect(labels.filter((label) => /(1-3s|2-2s|R-4s).*1-2s/.test(label.text))).toEqual([])
  expect(chart.getAttribute('data-reject-labels-left-off')).toBe('0')
  // Every warning outside the stretch is labelled, or the chart says how many were left off.
  const expected = readings.filter(
    (reading) => reading.rules.join() === '1-2s' && !reading.reopened,
  ).length
  const drawn = labels.filter((label) => label.text === '1-2s').length
  expect(chart.getAttribute('data-labels-left-off')).toBe(String(expected - drawn))
  const note = screen.queryByText(/rule labels? (is|are) left off/)
  if (drawn === expected) expect(note).toBeNull()
  else expect(note).toHaveTextContent(leftOffNote(expected - drawn))
  return { labels, drawn, expected, rejects: rejectTexts.length }
}

describe('Levey-Jennings rule labels, drawn and placed (seeded glucose level 2 shape)', () => {
  afterEach(() => {
    cleanup()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  const size = (width: number) => {
    vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(width)
    vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(320)
    // Reduced motion: no animation, so the SVG holds the final geometry (markers at full size).
    vi.stubGlobal(
      'matchMedia',
      (query: string) =>
        ({
          matches: query.includes('prefers-reduced-motion'),
          media: query,
          addEventListener: () => {},
          removeEventListener: () => {},
        }) as unknown as MediaQueryList,
    )
  }

  for (const width of [640, 1060]) {
    for (const days of [30, 60, 90]) {
      it(`${days} days at ${width} px: the shift labelled once; every rule label clear of text, lines and markers`, async () => {
        size(width)
        const readings = SEEDED.slice(-days)
        const chart = await draw(readings)
        const stretch = textBoxes(chart).filter((box) => box.text.startsWith('4-1s, 10x: '))
        expect(stretch.map((box) => asRead(box.text))).toEqual(['4-1s, 10x: 24 Oct – 5 Nov'])
        expectClearLabels(chart, readings)
      })
    }
  }

  for (const width of [1060, 1700]) {
    it(`180 days across the lot change at ${width} px: no text, line or marker under any rule label`, async () => {
      size(width)
      const chart = await draw(SEEDED)
      const texts = textBoxes(chart)
      expect(texts.some((box) => box.text === 'Lot GLU-L2-2608')).toBe(true)
      expect(texts.some((box) => box.text === 'Lot GLU-L2-2611')).toBe(true)
      // Only the current lot's lines are labelled (right of the plot).
      expect(
        texts
          .filter((box) => /^[+−]\d SD |^Mean /.test(box.text))
          .map((box) => box.text)
          .sort(),
      ).toEqual(
        [
          '+1 SD 15.4',
          '+2 SD 15.8',
          '+3 SD 16.2',
          'Mean 15.0',
          '−1 SD 14.6',
          '−2 SD 14.2',
          '−3 SD 13.8',
        ].sort(),
      )
      const { drawn, rejects } = expectClearLabels(chart, SEEDED)
      // The 2-2s, the reopened 1-3s and the reopened 1-2s.
      expect(rejects).toBe(3)
      // Most warnings find a clear place even on the long range.
      expect(drawn).toBeGreaterThan(0)
      // No two texts anywhere in the chart overlap.
      const overlaps: string[] = []
      texts.forEach((a, i) => {
        for (const b of texts.slice(i + 1))
          if (overlap(a, b)) overlaps.push(`${a.text} × ${b.text}`)
      })
      expect(overlaps).toEqual([])
    })
  }

  it('labels the warning just past +2 SD on 30 days: a clear place exists, so it is not left off', async () => {
    size(1060)
    const chart = await draw(SEEDED.slice(-30))
    const { drawn, expected } = expectClearLabels(chart, SEEDED.slice(-30))
    expect(expected).toBe(1)
    expect(drawn).toBe(1)
    expect(screen.queryByText(/left off/)).not.toBeInTheDocument()
  })
})
