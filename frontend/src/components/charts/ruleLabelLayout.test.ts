import { describe, expect, it } from 'vitest'

import {
  boxesMeet,
  candidateBoxes,
  distanceToMarker,
  LABEL_HEIGHT_PX,
  labelWidth,
  layoutRuleLabels,
  LEADER_AFTER_PX,
  leaderCrossesDivider,
  LINE_CLEARANCE_PX,
  REJECT_GUARD_PX,
  segmentCrosses,
  sharesRow,
  WARNING_MAX_PX,
  type Box,
  type HLine,
  type LabelKind,
  type LabelRequest,
  type LayoutInput,
  type Marker,
  type VLine,
} from './ruleLabelLayout'

/*
 * Rule label placement in pixels (S2.9a UI review, rounds 3-4; D57): the
 * clear position nearest the marker (3 px off limit lines, off markers,
 * earlier labels, fixed texts and the plot's edges), inside the ±3 SD band
 * and off the readings line where possible; a leader line beyond 8 px;
 * warnings kept off the space around rejects and left off when nothing is
 * near; rejects never left off.
 */

const PLOT: Box = { left: 50, top: 60, right: 850, bottom: 300 }

const request = (
  index: number,
  x: number,
  y: number,
  kind: LabelKind = 'warning',
  text = kind === 'warning' ? '1-2s' : '2-2s',
  r = kind === 'warning' ? 6 : 6.5,
): LabelRequest => ({ index, text, kind, marker: { x, y, r } })

const input = (overrides: Partial<LayoutInput>): LayoutInput => ({
  plot: PLOT,
  lines: [],
  markers: [],
  segments: [],
  fixed: [],
  labels: [],
  ...overrides,
})

/** Every placement made under the full rules breaks none of them. */
function expectClear(layout: LayoutInput) {
  const result = layoutRuleLabels(layout)
  for (const placement of result.placed.filter((p) => p.relaxed === 'none')) {
    const { box } = placement
    expect(box.left).toBeGreaterThanOrEqual(PLOT.left)
    expect(box.right).toBeLessThanOrEqual(PLOT.right)
    expect(box.top).toBeGreaterThanOrEqual(PLOT.top)
    expect(box.bottom).toBeLessThanOrEqual(PLOT.bottom)
    for (const line of layout.lines) {
      const spans = line.x1 < box.right && box.left < line.x2
      const tooClose =
        line.y > box.top - LINE_CLEARANCE_PX && line.y < box.bottom + LINE_CLEARANCE_PX
      expect(spans && tooClose, JSON.stringify({ line, box })).toBe(false)
    }
    for (const marker of layout.markers) {
      const markerBox = {
        left: marker.x - marker.r,
        top: marker.y - marker.r,
        right: marker.x + marker.r,
        bottom: marker.y + marker.r,
      }
      expect(boxesMeet(box, markerBox), JSON.stringify({ marker, box })).toBe(false)
    }
    for (const fixed of layout.fixed) expect(boxesMeet(box, fixed)).toBe(false)
    for (const divider of layout.dividers ?? []) {
      const spans = divider.y1 < box.bottom && box.top < divider.y2
      const tooClose =
        divider.x > box.left - LINE_CLEARANCE_PX && divider.x < box.right + LINE_CLEARANCE_PX
      expect(spans && tooClose, JSON.stringify({ divider, box })).toBe(false)
    }
    for (const other of result.placed) {
      if (other !== placement) expect(boxesMeet(box, other.box)).toBe(false)
    }
    // Leader exactly when further than 8 px, crossing no text and no other label.
    expect(placement.leader !== null).toBe(placement.distance > LEADER_AFTER_PX)
    if (placement.leader) {
      for (const other of [...layout.fixed, ...result.placed.map((p) => p.box)]) {
        if (other !== box) expect(segmentCrosses(other, placement.leader)).toBe(false)
      }
    }
    for (const other of result.placed) {
      if (other !== placement && other.leader) expect(segmentCrosses(box, other.leader)).toBe(false)
    }
  }
  return result
}

/** Limit lines every `gap` px across the plot, from y0. */
const limitLines = (y0: number, gap: number, count: number): HLine[] =>
  Array.from({ length: count }, (_, i) => ({ x1: PLOT.left, x2: PLOT.right, y: y0 + i * gap }))

describe('layoutRuleLabels', () => {
  it('puts a lone label right beside its marker, centred on it, with no leader', () => {
    const marker: Marker = { x: 300, y: 150, r: 6 }
    const result = expectClear(input({ markers: [marker], labels: [request(1, 300, 150)] }))
    expect(result.placed).toHaveLength(1)
    expect(result.placed[0]).toMatchObject({ distance: 4, leader: null, relaxed: 'none' })
    expect(result.placed[0]!.box.left).toBe(300 + 6 + 4)
    expect(result.placed[0]!.y).toBe(150)
    expect(result.leftOff).toEqual([])
  })

  it('slides off a limit line through its marker, staying near and inside the band', () => {
    // A 1-2s just past +2 SD (line 4 px below the marker), +3 SD 30 px above, +1 SD 30 px below.
    const lines: HLine[] = [
      { x1: 50, x2: 850, y: 124 },
      { x1: 50, x2: 850, y: 154 },
      { x1: 50, x2: 850, y: 184 },
    ]
    const result = expectClear(
      input({ lines, markers: [{ x: 300, y: 150, r: 6 }], labels: [request(1, 300, 150)] }),
    )
    const [placement] = result.placed
    // In the band between +3 SD and +2 SD (124..154), not beyond +3 SD.
    expect(placement!.box.top).toBeGreaterThanOrEqual(124 + LINE_CLEARANCE_PX)
    expect(placement!.box.bottom).toBeLessThanOrEqual(154 - LINE_CLEARANCE_PX)
    expect(placement!.distance).toBeLessThanOrEqual(LEADER_AFTER_PX)
  })

  it('prefers a position inside the ±3 SD band to a nearer one beyond it', () => {
    // The marker sits just inside +3 SD (line 5 px above it); the band below has room.
    const lines: HLine[] = [
      { x1: 50, x2: 850, y: 95 },
      { x1: 50, x2: 850, y: 145 },
    ]
    const result = expectClear(
      input({
        lines,
        markers: [{ x: 300, y: 100, r: 6 }],
        labels: [request(1, 300, 100, 'reject')],
      }),
    )
    expect(result.placed[0]!.box.top).toBeGreaterThan(95)
  })

  it('checks the lines of every lot, only where they cross the label’s span', () => {
    const lines: HLine[] = [{ x1: 50, x2: 305, y: 150 }]
    const result = expectClear(
      input({ lines, markers: [{ x: 320, y: 150, r: 6 }], labels: [request(1, 320, 150)] }),
    )
    expect(result.placed[0]!.y).toBe(150)
  })

  it('keeps clear of neighbouring markers, earlier labels, fixed texts and the plot’s edges', () => {
    const markers: Marker[] = [
      { x: 300, y: 150, r: 6 },
      { x: 320, y: 150, r: 6 },
      { x: 330, y: 165, r: 2.5 },
      { x: 840, y: 148, r: 6 },
    ]
    const fixed: Box[] = [{ left: 852, top: 140, right: 940, bottom: 156 }]
    const result = expectClear(
      input({
        markers,
        fixed,
        labels: [request(1, 300, 150), request(2, 320, 150), request(3, 840, 148)],
      }),
    )
    expect(result.placed).toHaveLength(3)
  })

  it('draws a 1 px leader line to a label more than 8 px from its marker', () => {
    // Tight bands right around the marker push the label out.
    const lines = limitLines(130, 12, 6)
    const result = expectClear(
      input({
        lines,
        markers: [{ x: 300, y: 150, r: 6.5 }],
        labels: [request(1, 300, 150, 'reject')],
      }),
    )
    const [placement] = result.placed
    expect(placement!.distance).toBeGreaterThan(LEADER_AFTER_PX)
    expect(placement!.leader).not.toBeNull()
    // From the marker's edge to the label's nearest point.
    const { leader, box } = placement!
    expect(Math.hypot(leader!.x1 - 300, leader!.y1 - 150)).toBeCloseTo(6.5, 5)
    expect(leader!.x2).toBeGreaterThanOrEqual(box.left)
    expect(leader!.x2).toBeLessThanOrEqual(box.right)
    expect(leader!.y2).toBeGreaterThanOrEqual(box.top)
    expect(leader!.y2).toBeLessThanOrEqual(box.bottom)
  })

  it('routes a leader line around texts: none crosses a fixed text or another label', () => {
    // Tight bands push both rejects out; a fixed text sits right above them.
    const lines = limitLines(130, 12, 6)
    const fixed: Box[] = [{ left: 280, top: 100, right: 360, bottom: 116 }]
    const result = expectClear(
      input({
        lines,
        fixed,
        markers: [
          { x: 300, y: 150, r: 6.5 },
          { x: 340, y: 160, r: 6.5 },
        ],
        labels: [request(1, 300, 150, 'reject'), request(2, 340, 160, 'reject')],
      }),
    )
    expect(result.placed).toHaveLength(2)
    expect(result.placed.every((p) => p.leader !== null)).toBe(true)
    expect(result.placed.every((p) => p.relaxed === 'none')).toBe(true)
  })

  it('avoids the readings line where it can', () => {
    const marker: Marker = { x: 300, y: 150, r: 6 }
    const result = expectClear(
      input({
        markers: [marker],
        segments: [{ x1: 300, y1: 150, x2: 400, y2: 150 }],
        labels: [request(1, 300, 150)],
      }),
    )
    const { box } = result.placed[0]!
    expect(box.top >= 150 || box.bottom <= 150 || box.right <= 300).toBe(true)
  })

  it('never leaves a reject (or reopened) label off: it relaxes the rules instead', () => {
    // A marker boxed in by limit lines 10 px apart over the whole plot: no 16 px label fits.
    const lines = limitLines(PLOT.top + 1, 10, 25)
    for (const kind of ['reject', 'reopened'] as const) {
      const result = layoutRuleLabels(
        input({
          lines,
          markers: [{ x: 300, y: 150, r: 6.5 }],
          labels: [request(7, 300, 150, kind)],
        }),
      )
      expect(result.leftOff).toEqual([])
      expect(result.placed[0]).toMatchObject({ index: 7, kind, relaxed: 'lines' })
    }
    // Even on a plot too small for any label.
    const tiny = layoutRuleLabels(
      input({
        plot: { left: 0, top: 0, right: 20, bottom: 10 },
        labels: [request(8, 10, 5, 'reject')],
      }),
    )
    expect(tiny.leftOff).toEqual([])
    expect(tiny.placed[0]!.relaxed).toBe('texts')
  })

  it('leaves a warning off when no clear position is near, and only a warning', () => {
    const lines = limitLines(PLOT.top + 1, 10, 25)
    const result = layoutRuleLabels(
      input({
        lines,
        markers: [
          { x: 300, y: 150, r: 6 },
          { x: 600, y: 150, r: 6.5 },
        ],
        labels: [request(1, 300, 150, 'warning'), request(2, 600, 150, 'reject')],
      }),
    )
    expect(result.leftOff).toEqual([1])
    expect(result.placed.map((p) => p.index)).toEqual([2])
  })

  it('keeps warnings within 40 px of their marker', () => {
    // Everything within 40 px of the marker is blocked by a fixed text; further out is free.
    const fixed: Box[] = [{ left: 230, top: 80, right: 370, bottom: 220 }]
    const result = layoutRuleLabels(
      input({ fixed, markers: [{ x: 300, y: 150, r: 6 }], labels: [request(1, 300, 150)] }),
    )
    expect(result.leftOff).toEqual([1])
    expect(WARNING_MAX_PX).toBe(40)
  })

  it('places rejects first and keeps warnings off the space beside a reject marker', () => {
    // The warning comes first in x, but the reject is placed first; the warning cannot use the guard zone.
    const reject: Marker = { x: 320, y: 150, r: 6.5 }
    const warning: Marker = { x: 300, y: 150, r: 6 }
    const result = expectClear(
      input({
        markers: [warning, reject],
        labels: [request(1, 300, 150, 'warning'), request(2, 320, 150, 'reject')],
      }),
    )
    expect(result.placed[0]!.index).toBe(2)
    const guard = {
      left: reject.x - reject.r - REJECT_GUARD_PX,
      right: reject.x + reject.r + REJECT_GUARD_PX,
      top: reject.y - reject.r - REJECT_GUARD_PX,
      bottom: reject.y + reject.r + REJECT_GUARD_PX,
    }
    const warningPlacement = result.placed.find((p) => p.index === 1)
    if (warningPlacement) expect(boxesMeet(warningPlacement.box, guard)).toBe(false)
    else expect(result.leftOff).toEqual([1])
  })

  it('offers candidates nearest the marker first', () => {
    const boxes = candidateBoxes(request(1, 300, 150), PLOT)
    const marker = { x: 300, y: 150, r: 6 }
    const distances = boxes.map((box) => distanceToMarker(box, marker))
    expect(distances).toEqual([...distances].sort((a, b) => a - b))
    expect(distances[0]).toBe(4)
  })

  it('sizes a label from its text', () => {
    expect(labelWidth('1-2s')).toBe(32)
    expect(LABEL_HEIGHT_PX).toBe(16)
  })
})

/*
 * S2.16 (b2), from the S2.9a UI review round 5 and the S2.15b UI review
 * round 1: lot-change lines are vertical obstacles, a label on the readings
 * line costs more than an out-of-band position with a leader, and a warning
 * label never shares a row with a reject's placed label.
 */
describe('layoutRuleLabels: lot changes, the readings line and rows (S2.16)', () => {
  /** A lot-change line from the plot's top to its bottom. */
  const lotChange = (x: number): VLine => ({ x, y1: PLOT.top, y2: PLOT.bottom })
  const clearOf = (box: Box, line: VLine) =>
    box.right + LINE_CLEARANCE_PX <= line.x || box.left - LINE_CLEARANCE_PX >= line.x

  it('keeps 3 px clear of a lot-change line', () => {
    // A reading 10 px right of the change, with a fixed text to its right: the nearest box
    // left of it would touch the line.
    const divider = lotChange(310)
    const result = expectClear(
      input({
        dividers: [divider],
        fixed: [{ left: 328, top: PLOT.top, right: PLOT.right, bottom: PLOT.bottom }],
        markers: [{ x: 320, y: 150, r: 6 }],
        labels: [request(1, 320, 150, 'reject')],
      }),
    )
    const { box } = result.placed[0]!
    expect(clearOf(box, divider)).toBe(true)
  })

  it('prefers the reading’s own side of a lot change to a nearer box across it', () => {
    // Right of the reading is taken by a fixed text; across the line on the left is 22 px away,
    // above the reading on its own side 43.5 px away: its own side wins.
    const divider = lotChange(300)
    const fixed: Box[] = [{ left: 328, top: 100, right: 420, bottom: 200 }]
    const result = expectClear(
      input({
        dividers: [divider],
        fixed,
        markers: [{ x: 320, y: 150, r: 6.5 }],
        labels: [request(1, 320, 150, 'reject')],
      }),
    )
    const { box } = result.placed[0]!
    expect(box.left).toBeGreaterThanOrEqual(divider.x + LINE_CLEARANCE_PX)
    expect(clearOf(box, divider)).toBe(true)
  })

  it('takes the other side of a lot change when its own side has no clear position', () => {
    // Its own side is blocked by fixed texts from the line to the plot's right edge, except a
    // gap around the reading too narrow for a label.
    const divider = lotChange(310)
    const fixed: Box[] = [
      { left: 336, top: PLOT.top, right: PLOT.right, bottom: PLOT.bottom },
      { left: 313, top: PLOT.top, right: 336, bottom: 142 },
      { left: 313, top: 158, right: 336, bottom: PLOT.bottom },
    ]
    const result = expectClear(
      input({
        dividers: [divider],
        fixed,
        markers: [{ x: 330, y: 150, r: 6 }],
        labels: [request(1, 330, 150, 'reject')],
      }),
    )
    const placement = result.placed[0]!
    // Its leader must cross the lot change, which only a reject may do, and only once it relaxes
    // its rules (round 2); its box still keeps 3 px clear of the line.
    expect(placement.relaxed).toBe('lines')
    expect(placement.box.right).toBeLessThanOrEqual(divider.x - LINE_CLEARANCE_PX)
    expect(placement.leader).not.toBeNull()
  })

  it('leaves a warning off rather than send it across a lot change with a leader (round 2)', () => {
    const divider = lotChange(310)
    const fixed: Box[] = [
      { left: 336, top: PLOT.top, right: PLOT.right, bottom: PLOT.bottom },
      { left: 313, top: PLOT.top, right: 336, bottom: 142 },
      { left: 313, top: 158, right: 336, bottom: PLOT.bottom },
    ]
    const result = layoutRuleLabels(
      input({
        dividers: [divider],
        fixed,
        markers: [{ x: 330, y: 150, r: 6 }],
        labels: [request(1, 330, 150, 'warning')],
      }),
    )
    expect(result.leftOff).toEqual([1])
  })

  /*
   * From the browser review, round 2 (haemoglobin level 1, previous lot, near 15 Aug): a 1-2s
   * label placed right of the lot-change line (x 495) with its leader from the reading (x 458)
   * across the line (x 489), as if it belonged to the next lot.
   */
  describe('leader lines and lot changes (round 2)', () => {
    const divider = lotChange(489)
    // Limit lines 10 px apart over the reading's own lot only: no label fits on its side.
    const ownLotLines: HLine[] = Array.from({ length: 11 }, (_, i) => ({
      x1: 50,
      x2: 489,
      y: 100 + i * 10,
    }))
    const marker: Marker = { x: 452, y: 150, r: 6 }

    it('never draws a leader across a lot change: the warning is left off and disclosed', () => {
      const result = expectClear(
        input({
          lines: ownLotLines,
          dividers: [divider],
          markers: [marker],
          labels: [request(1, 452, 150, 'warning')],
        }),
      )
      expect(result.placed).toEqual([])
      expect(result.leftOff).toEqual([1])
    })

    it('a placement made under the full rules never has a leader across the line', () => {
      // A reject is never left off: it may cross only once the rules are relaxed.
      const result = layoutRuleLabels(
        input({
          lines: ownLotLines,
          dividers: [divider],
          markers: [marker],
          labels: [request(1, 452, 150, 'reject')],
        }),
      )
      const placement = result.placed[0]!
      if (placement.leader && placement.relaxed === 'none') {
        expect(leaderCrossesDivider(placement.leader, divider)).toBe(false)
      }
      expect(result.leftOff).toEqual([])
    })

    it('detects a leader meeting the line within its span only', () => {
      expect(leaderCrossesDivider({ x1: 458, y1: 150, x2: 495, y2: 150 }, divider)).toBe(true)
      expect(leaderCrossesDivider({ x1: 458, y1: 150, x2: 480, y2: 150 }, divider)).toBe(false)
      const short = { x: 489, y1: 200, y2: 300 }
      expect(leaderCrossesDivider({ x1: 458, y1: 150, x2: 495, y2: 150 }, short)).toBe(false)
    })
  })

  it('a label on the readings line costs more than an out-of-band position with a leader', () => {
    // ±3 SD at 128 and 172; the readings line runs through every in-band row near the reading.
    const lines: HLine[] = [
      { x1: 50, x2: 850, y: 128 },
      { x1: 50, x2: 850, y: 172 },
    ]
    const segments = [140, 150, 160].map((y) => ({ x1: 200, y1: y, x2: 400, y2: y }))
    const result = expectClear(
      input({
        lines,
        segments,
        markers: [{ x: 300, y: 150, r: 6 }],
        labels: [request(1, 300, 150, 'warning')],
      }),
    )
    const placement = result.placed[0]!
    expect(segments.some((segment) => segmentCrosses(placement.box, segment))).toBe(false)
    expect(placement.box.bottom <= 128 || placement.box.top >= 172).toBe(true)
    expect(placement.leader).not.toBeNull()
  })

  it('never puts a warning label in the same row as a reject’s placed label', () => {
    // From a fixed fixture where the two labels used to sit 2 px apart in one row.
    const lines: HLine[] = [120, 135, 165, 180].map((y) => ({ x1: 50, x2: 850, y }))
    const warning: Marker = { x: 300, y: 150, r: 6 }
    const reject: Marker = { x: 360, y: 120, r: 6.5 }
    const result = expectClear(
      input({
        lines,
        markers: [warning, reject],
        labels: [request(1, 300, 150, 'warning'), request(2, 360, 120, 'reject')],
      }),
    )
    const rejectBox = result.placed.find((p) => p.index === 2)!.box
    const warningPlacement = result.placed.find((p) => p.index === 1)
    if (warningPlacement) expect(sharesRow(warningPlacement.box, rejectBox)).toBe(false)
    else expect(result.leftOff).toEqual([1])
  })

  /*
   * The row rule (S2.16 browser review): a warning label may not overlap a
   * reject's placed label vertically while the gap between the two boxes is
   * under 60 px. From the seeded charts: haemoglobin level 1 had 1-2s labels
   * 21 and 38 px from a 2-2s in one row, creatinine level 1 one 35 px from a 1-3s.
   */
  describe('a warning label and a reject’s placed label in one row', () => {
    // The reject at (300, 150): its label sits right of it, 310.5 to 342.5, rows 142 to 158.
    const reject: Marker = { x: 300, y: 150, r: 6.5 }
    /** A warning whose nearest label (right of it, level with it) starts `gap` px after the reject's. */
    const warningAt = (gap: number): Marker => ({ x: 342.5 + gap - 10, y: 150, r: 6 })
    const layout = (warning: Marker) =>
      expectClear(
        input({
          markers: [reject, warning],
          labels: [request(1, warning.x, warning.y, 'warning'), request(2, 300, 150, 'reject')],
        }),
      )

    it.each([21, 35, 38])('moves or drops a warning that would sit %i px from it', (gap) => {
      const result = layout(warningAt(gap))
      const rejectBox = result.placed.find((p) => p.index === 2)!.box
      expect(rejectBox).toMatchObject({ left: 310.5, top: 142 })
      const warning = result.placed.find((p) => p.index === 1)
      if (warning) {
        // Out of the row: no vertical overlap with the reject's label.
        expect(warning.box.bottom <= rejectBox.top || warning.box.top >= rejectBox.bottom).toBe(
          true,
        )
      } else {
        expect(result.leftOff).toEqual([1])
      }
    })

    it.each([60, 75])('lets a warning %i px away share the row', (gap) => {
      const result = layout(warningAt(gap))
      const rejectBox = result.placed.find((p) => p.index === 2)!.box
      const warning = result.placed.find((p) => p.index === 1)!
      expect(warning.y).toBe(150)
      expect(warning.box.left - rejectBox.right).toBe(gap)
    })

    it('keeps a warning out of the 14 px above and below a reject’s placed label too (round 2)', () => {
      // A warning just above the reject's label: its nearest spot (beside it, 120 – 136) would
      // sit 6 px over the label (142 – 158) and read as one two-line label.
      const warning: Marker = { x: 326, y: 128, r: 6 }
      const result = layout(warning)
      const rejectBox = result.placed.find((p) => p.index === 2)!.box
      expect(rejectBox).toMatchObject({ left: 310.5, top: 142 })
      const guard = {
        left: rejectBox.left - REJECT_GUARD_PX,
        right: rejectBox.right + REJECT_GUARD_PX,
        top: rejectBox.top - REJECT_GUARD_PX,
        bottom: rejectBox.bottom + REJECT_GUARD_PX,
      }
      const placed = result.placed.find((p) => p.index === 1)
      if (placed) {
        expect(boxesMeet(placed.box, guard)).toBe(false)
        expect(sharesRow(placed.box, rejectBox)).toBe(false)
      } else {
        expect(result.leftOff).toEqual([1])
      }
    })

    it('defines the row by vertical overlap and a gap under 60 px', () => {
      const a: Box = { left: 0, right: 32, top: 100, bottom: 116 }
      expect(sharesRow(a, { left: 91, right: 123, top: 110, bottom: 126 })).toBe(true)
      expect(sharesRow(a, { left: 92, right: 124, top: 110, bottom: 126 })).toBe(false)
      expect(sharesRow(a, { left: 40, right: 72, top: 116, bottom: 132 })).toBe(false)
      // Either side, either order.
      expect(sharesRow({ left: 80, right: 112, top: 100, bottom: 116 }, a)).toBe(true)
      expect(sharesRow({ left: -100, right: -60, top: 100, bottom: 116 }, a)).toBe(false)
    })
  })
})
