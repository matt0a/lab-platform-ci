/*
 * Where the Levey-Jennings rule labels go, in pixels, once the chart is laid
 * out (S2.9a UI review, rounds 3-4; decision D57).
 *
 * Reject labels (and "Reopened") are placed first and are never left off.
 * Each label looks for the clear position nearest its marker: beside it
 * (right or left) at any height in 2 px steps, stepping further out
 * sideways, or centred above or below it. A position is clear when its box
 * keeps 3 px from every SD or mean line of every lot crossing its span and
 * does not touch any marker, any label placed before it, the fixed texts
 * (SD values on the right, lot names, stretch labels) or the plot's edges.
 * Among clear positions, one inside the ±3 SD band and off the readings line
 * is preferred. A label further than 8 px from its marker gets a 1 px leader
 * line back to it; a leader crosses no text and no other marker.
 *
 * Lot-change lines are vertical obstacles with the same 3 px clearance, for
 * label boxes and leader lines alike (a leader across one would tie the
 * label to the other lot), and a label stays on its reading's side of them
 * where it can (S2.16). A label
 * on the readings line costs more than an out-of-band position with a leader
 * (S2.16): the readings line is the thing being read.
 *
 * Warning labels keep off the 14 px around reject markers and around rejects'
 * placed labels (never flush above or below one), never share a
 * row with a reject's placed label (S2.16: a warning box may not overlap a
 * reject label box vertically while the horizontal gap between the two is
 * under 60 px, so "1-2s  2-2s" never reads as one label), and stay within
 * 40 px of their marker; with no clear position they are left off (the
 * marker, legend, summary and Readings table still carry the warning).
 * A reject label with no clear position relaxes the rules step by step
 * (lines first, then the readings line and markers, then other texts) and is
 * drawn where it does least harm, with the white halo.
 */

export interface Box {
  left: number
  top: number
  right: number
  bottom: number
}

/** A horizontal limit line from x1 to x2 at height y (pixels). */
export interface HLine {
  x1: number
  x2: number
  y: number
}

/** A vertical line at x from y1 to y2 (pixels): a lot change. */
export interface VLine {
  x: number
  y1: number
  y2: number
}

/** A straight piece of the readings line, or a leader line. */
export interface Segment {
  x1: number
  y1: number
  x2: number
  y2: number
}

/** A marker: centre and radius (pixels). */
export interface Marker {
  x: number
  y: number
  r: number
}

export type LabelKind = 'reject' | 'reopened' | 'warning'

export interface LabelRequest {
  /** Index of the reading the label belongs to. */
  index: number
  text: string
  kind: LabelKind
  /** The reading's marker (the label is placed around it). */
  marker: Marker
}

export interface LayoutInput {
  plot: Box
  lines: readonly HLine[]
  /** Lot-change lines: kept clear like limit lines; a label prefers its reading's side. */
  dividers?: readonly VLine[]
  markers: readonly Marker[]
  segments: readonly Segment[]
  /** Text already on the chart that labels must not touch. */
  fixed: readonly Box[]
  labels: readonly LabelRequest[]
}

export interface Placement {
  index: number
  kind: LabelKind
  /** Centre of the label's box, in pixels. */
  x: number
  y: number
  box: Box
  /** Pixels from the marker's edge to the box. */
  distance: number
  /** 1 px line from the marker's edge to the box, when the box is more than 8 px away. */
  leader: Segment | null
  /** Placed against the rules (a reject with no clear position): what it gave up. */
  relaxed: 'none' | 'lines' | 'markers' | 'texts'
}

export interface LayoutResult {
  placed: Placement[]
  /** Warning labels left off: no clear position near their marker. Never a reject. */
  leftOff: number[]
}

/** Average advance of a 12 px semibold Public Sans character, generous. */
export const LABEL_CHAR_PX = 7
/** Height of a label's box: 12 px text, its line height and the 3 px halo. */
export const LABEL_HEIGHT_PX = 16
/** Gap between a marker's edge and its label. */
const GAP_PX = 4
/** Clear space required between a label's box and a limit line through its span. */
export const LINE_CLEARANCE_PX = 3
/** Clear space kept inside the plot's edges. */
const EDGE_PX = 2
/** Beyond this distance from its marker, a label gets a leader line. */
export const LEADER_AFTER_PX = 8
/** A warning label further than this from its marker is left off instead. */
export const WARNING_MAX_PX = 40
/** Space around a reject marker that warning labels may not take. */
export const REJECT_GUARD_PX = 14
/**
 * A warning label in the same row as a reject's placed label (their boxes
 * overlap vertically) must be at least this far from it sideways (S2.16).
 */
export const ROW_GAP_PX = 60
/** Vertical and horizontal search steps. */
const SLIDE_PX = 2
const STEP_PX = 6
const SIDE_STEPS = 10
/**
 * Preferences, in pixels of distance: inside the ±3 SD band; off the readings
 * line; on the reading's own side of a lot change. A label on the readings
 * line costs more than any out-of-band position a warning may take (within
 * 40 px, so with a leader): the band is a preference, the line is data.
 */
export const OUTSIDE_BAND_COST = 40
export const ON_DATA_LINE_COST = OUTSIDE_BAND_COST + WARNING_MAX_PX
export const OTHER_SIDE_COST = 40

/** The width of a label's box for its text. */
export function labelWidth(text: string): number {
  return text.length * LABEL_CHAR_PX + 4
}

export function boxesMeet(a: Box, b: Box): boolean {
  return a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
}

function grow(box: Box, by: number): Box {
  return { left: box.left - by, top: box.top - by, right: box.right + by, bottom: box.bottom + by }
}

function markerBox(marker: Marker): Box {
  return {
    left: marker.x - marker.r,
    top: marker.y - marker.r,
    right: marker.x + marker.r,
    bottom: marker.y + marker.r,
  }
}

/** The two boxes overlap vertically and lie less than ROW_GAP_PX apart sideways. */
export function sharesRow(a: Box, b: Box): boolean {
  const vertical = a.top < b.bottom && b.top < a.bottom
  const gap = Math.max(b.left - a.right, a.left - b.right)
  return vertical && gap < ROW_GAP_PX
}

function lineTooClose(box: Box, line: HLine): boolean {
  const spans = line.x1 < box.right && box.left < line.x2
  return spans && line.y > box.top - LINE_CLEARANCE_PX && line.y < box.bottom + LINE_CLEARANCE_PX
}

function dividerTooClose(box: Box, line: VLine): boolean {
  const spans = line.y1 < box.bottom && box.top < line.y2
  return spans && line.x > box.left - LINE_CLEARANCE_PX && line.x < box.right + LINE_CLEARANCE_PX
}

/** The leader line meets the lot-change line (S2.16 browser review). */
export function leaderCrossesDivider(leader: Segment, line: VLine): boolean {
  const low = Math.min(leader.x1, leader.x2)
  const high = Math.max(leader.x1, leader.x2)
  if (line.x < low || line.x > high) return false
  const t = leader.x2 === leader.x1 ? 0 : (line.x - leader.x1) / (leader.x2 - leader.x1)
  const y = leader.y1 + t * (leader.y2 - leader.y1)
  return y >= line.y1 && y <= line.y2
}

/** A lot-change line lies between the marker and the box: the label is across the change. */
function acrossDivider(box: Box, marker: Marker, lines: readonly VLine[]): boolean {
  const centre = (box.left + box.right) / 2
  const [low, high] = centre < marker.x ? [centre, marker.x] : [marker.x, centre]
  return lines.some((line) => line.x > low && line.x < high)
}

/** Liang-Barsky: does the segment pass through the box? */
export function segmentCrosses(box: Box, segment: Segment): boolean {
  const dx = segment.x2 - segment.x1
  const dy = segment.y2 - segment.y1
  let t0 = 0
  let t1 = 1
  const clip = (p: number, q: number) => {
    if (p === 0) return q >= 0
    const t = q / p
    if (p < 0) {
      if (t > t1) return false
      if (t > t0) t0 = t
    } else {
      if (t < t0) return false
      if (t < t1) t1 = t
    }
    return true
  }
  return (
    clip(-dx, segment.x1 - box.left) &&
    clip(dx, box.right - segment.x1) &&
    clip(-dy, segment.y1 - box.top) &&
    clip(dy, box.bottom - segment.y1) &&
    t0 <= t1
  )
}

/** The point of the box nearest to (x, y). */
function nearestPoint(box: Box, x: number, y: number): [number, number] {
  return [Math.min(Math.max(x, box.left), box.right), Math.min(Math.max(y, box.top), box.bottom)]
}

/** Pixels from the marker's edge to the box (0 when they touch). */
export function distanceToMarker(box: Box, marker: Marker): number {
  const [px, py] = nearestPoint(box, marker.x, marker.y)
  return Math.max(0, Math.hypot(px - marker.x, py - marker.y) - marker.r)
}

function leaderFor(box: Box, marker: Marker): Segment {
  const [px, py] = nearestPoint(box, marker.x, marker.y)
  const length = Math.hypot(px - marker.x, py - marker.y) || 1
  return {
    x1: marker.x + ((px - marker.x) / length) * marker.r,
    y1: marker.y + ((py - marker.y) / length) * marker.r,
    x2: px,
    y2: py,
  }
}

/** Every box the label could take, nearest its marker first. */
export function candidateBoxes(request: LabelRequest, plot: Box): Box[] {
  const { marker } = request
  const width = labelWidth(request.text)
  const h = LABEL_HEIGHT_PX
  const boxes: Box[] = []
  const bottom = plot.bottom - EDGE_PX
  // The 2 px grid of heights runs through the box level with the marker.
  const level = marker.y - h / 2
  const top = level - Math.floor((level - (plot.top + EDGE_PX)) / SLIDE_PX) * SLIDE_PX
  // Beside the marker, right or left, stepping out sideways, at every height in 2 px steps.
  for (let step = 0; step <= SIDE_STEPS; step++) {
    const offset = marker.r + GAP_PX + step * STEP_PX
    for (const [left, right] of [
      [marker.x + offset, marker.x + offset + width],
      [marker.x - offset - width, marker.x - offset],
    ]) {
      for (let y = top; y + h <= bottom; y += SLIDE_PX) {
        boxes.push({ left, right, top: y, bottom: y + h })
      }
    }
  }
  // Centred above or below the marker, sliding further away.
  for (let y = top; y + h <= bottom; y += SLIDE_PX) {
    const box = { left: marker.x - width / 2, right: marker.x + width / 2, top: y, bottom: y + h }
    if (box.bottom <= marker.y - marker.r - GAP_PX || box.top >= marker.y + marker.r + GAP_PX) {
      boxes.push(box)
    }
  }
  // Nearest first; at equal distance, the box most nearly level with the marker first.
  const offLevel = (box: Box) => Math.abs((box.top + box.bottom) / 2 - marker.y)
  return boxes
    .map((box) => ({ box, distance: distanceToMarker(box, marker), off: offLevel(box) }))
    .sort((a, b) => a.distance - b.distance || a.off - b.off)
    .map(({ box }) => box)
}

/** The box lies beyond the outermost lines (±3 SD) spanning it. */
function outsideBand(box: Box, lines: readonly HLine[]): boolean {
  const spanning = lines.filter((line) => line.x1 < box.right && box.left < line.x2)
  if (spanning.length === 0) return false
  const highest = Math.min(...spanning.map((line) => line.y))
  const lowest = Math.max(...spanning.map((line) => line.y))
  return box.bottom <= highest || box.top >= lowest
}

type Strictness = Placement['relaxed']
const STRICTNESS: readonly Strictness[] = ['none', 'lines', 'markers', 'texts']

/**
 * Place every label: rejects and "Reopened" first (never left off), then
 * warnings (left off when nothing clear is near).
 */
export function layoutRuleLabels(input: LayoutInput): LayoutResult {
  const placedBoxes: Box[] = []
  const placedLeaders: Segment[] = []
  const placed: Placement[] = []
  const leftOff: number[] = []
  const markerBoxes = input.markers.map(markerBox)
  const order = (kind: LabelKind) => (kind === 'warning' ? 1 : 0)
  const labels = [...input.labels].sort(
    (a, b) => order(a.kind) - order(b.kind) || a.marker.x - b.marker.x,
  )
  // Warnings keep off the space around every reject marker.
  const guarded = input.labels
    .filter((label) => label.kind !== 'warning')
    .map((label) => grow(markerBox(label.marker), REJECT_GUARD_PX))
  const inside = (box: Box) =>
    box.left >= input.plot.left + EDGE_PX &&
    box.right <= input.plot.right - EDGE_PX &&
    box.top >= input.plot.top + EDGE_PX &&
    box.bottom <= input.plot.bottom - EDGE_PX

  // ... out of the same space around every reject's placed label (so a warning never sits
  // flush above or below it), and out of its row (S2.16, `sharesRow`).
  const rejectLabels: Box[] = []
  const rejectLabelGuards: Box[] = []
  const dividers = input.dividers ?? []

  for (const request of labels) {
    const warning = request.kind === 'warning'
    const others = warning ? [...placedBoxes, ...guarded, ...rejectLabelGuards] : placedBoxes
    const own = markerBox(request.marker)
    const boxes = candidateBoxes(request, input.plot).filter(inside)
    let choice: Placement | null = null
    for (const strictness of warning ? (['none'] as const) : STRICTNESS) {
      const level = STRICTNESS.indexOf(strictness)
      let best: { box: Box; distance: number; cost: number } | null = null
      for (const box of boxes) {
        const distance = distanceToMarker(box, request.marker)
        if (warning && distance > WARNING_MAX_PX) break
        // Sorted by distance: nothing further can beat the best cost found.
        if (best && distance >= best.cost) break
        if (boxesMeet(box, own)) continue
        if (level < 1 && input.lines.some((line) => lineTooClose(box, line))) continue
        // A reject that must relax its rules may draw a leader across a lot change before its
        // box may touch the line (S2.16, round 2).
        if (level < 2 && dividers.some((line) => dividerTooClose(box, line))) continue
        if (level < 2 && markerBoxes.some((marker) => boxesMeet(box, marker))) continue
        if (level < 3 && input.fixed.some((other) => boxesMeet(box, other))) continue
        if (level < 3 && others.some((other) => boxesMeet(box, other))) continue
        if (warning && rejectLabels.some((other) => sharesRow(box, other))) continue
        // Leader lines cross no text and no other marker, and no label sits on one.
        if (level < 3 && placedLeaders.some((leader) => segmentCrosses(box, leader))) continue
        if (level < 3 && distance > LEADER_AFTER_PX) {
          const leader = leaderFor(box, request.marker)
          if ([...input.fixed, ...placedBoxes].some((other) => segmentCrosses(other, leader))) {
            continue
          }
          // A leader never crosses a lot change: the label would seem to belong to the other lot.
          if (level < 1 && dividers.some((line) => leaderCrossesDivider(leader, line))) continue
          if (
            level < 2 &&
            markerBoxes.some((marker) => !boxesMeet(marker, own) && segmentCrosses(marker, leader))
          ) {
            continue
          }
        }
        const cost =
          distance +
          (outsideBand(box, input.lines) ? OUTSIDE_BAND_COST : 0) +
          (input.segments.some((segment) => segmentCrosses(box, segment)) ? ON_DATA_LINE_COST : 0) +
          (acrossDivider(box, request.marker, dividers) ? OTHER_SIDE_COST : 0)
        if (!best || cost < best.cost) best = { box, distance, cost }
      }
      if (best) {
        choice = {
          index: request.index,
          kind: request.kind,
          x: (best.box.left + best.box.right) / 2,
          y: (best.box.top + best.box.bottom) / 2,
          box: best.box,
          distance: best.distance,
          leader: best.distance > LEADER_AFTER_PX ? leaderFor(best.box, request.marker) : null,
          relaxed: strictness,
        }
        break
      }
    }
    if (!choice && !warning) {
      // Nothing at all fits inside the plot (a tiny chart): beside the marker, kept inside.
      const width = labelWidth(request.text)
      const left = Math.min(
        Math.max(request.marker.x + request.marker.r + GAP_PX, input.plot.left),
        Math.max(input.plot.left, input.plot.right - width),
      )
      const top = Math.min(
        Math.max(request.marker.y - LABEL_HEIGHT_PX / 2, input.plot.top),
        Math.max(input.plot.top, input.plot.bottom - LABEL_HEIGHT_PX),
      )
      const box = { left, right: left + width, top, bottom: top + LABEL_HEIGHT_PX }
      const distance = distanceToMarker(box, request.marker)
      choice = {
        index: request.index,
        kind: request.kind,
        x: left + width / 2,
        y: top + LABEL_HEIGHT_PX / 2,
        box,
        distance,
        leader: distance > LEADER_AFTER_PX ? leaderFor(box, request.marker) : null,
        relaxed: 'texts',
      }
    }
    if (choice) {
      placed.push(choice)
      placedBoxes.push(choice.box)
      if (!warning) {
        rejectLabels.push(choice.box)
        rejectLabelGuards.push(grow(choice.box, REJECT_GUARD_PX))
      }
      if (choice.leader) placedLeaders.push(choice.leader)
    } else {
      leftOff.push(request.index)
    }
  }
  return { placed, leftOff }
}
