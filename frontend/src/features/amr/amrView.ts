import type { AmrPhenotypeShare } from '@/api/amr'
import type { DashboardKpi, DepartmentDashboard, MetricRange } from '@/api/dashboard'
import { LOW_CONFIDENCE_N } from '@/components/charts/positivityChart'
import { formatNumber, formatPercent } from '@/lib/format'
import { facilityText } from '@/features/samples/facilities'

import { rangeLabel } from '@/features/dashboard/dashboardView'

/*
 * Turns the Microbiology dashboard's AMR KPIs (plan S3b.9a) into what the
 * page shows (S3b.9b). Pure functions, so every case is tested without
 * rendering. The page shows only the API's figures: a share appears only
 * when the API gives one (never a percentage worked out here); a priority
 * phenotype with fewer than 30 screened isolates says "Too few isolates"
 * with its counts. Figures only: no antibiotic is named, ranked or
 * recommended (D51).
 */

/** A count of cultures (`amr.cultures`). */
export interface AmrCountTile {
  type: 'count'
  label: string
  /** Every culture, rejected samples included. */
  count: number
  /** Cultures performed (every category but REJECTED). */
  performed: number
  rejected: number
  /** Headline when there are none: "No cultures received". */
  emptyText: string
  /** What to do when there are none, said in the tile (browser review, S3b.9c); else null. */
  advice: string | null
}

/** A rate over performed cultures (`amr.positivity`, `amr.contamination`). */
export interface AmrRateTile {
  type: 'rate'
  label: string
  /** The API's rate (0–1); null when no culture was performed. */
  rate: number | null
  numerator: number
  denominator: number
  /** The 95% interval when the config asks for it (`ci`) and the API gives one. */
  interval: { lower: number; upper: number } | null
  /** The count behind the rate in words: "12 of 40 performed blood cultures grew an organism." */
  countText: string
  /** Headline with no performed culture: "No blood cultures performed". */
  emptyText: string
  /** What to do with no performed culture, said in the tile (browser review, S3b.9c); else null. */
  advice: string | null
  /** What the denominator counts, plural, for the low-confidence note: "blood cultures". */
  noun: string
  /**
   * The all-facilities figure beside a facility's contamination rate (S3b.9d,
   * D76), from `contaminationReference`; shown last in the tile. Absent or
   * null everywhere else.
   */
  referenceText?: string | null
}

/** One priority resistance phenotype (`amr.priority_resistance`). */
export interface AmrPhenotypeTile {
  type: 'phenotype'
  label: string
  phenotype: AmrPhenotypeShare['phenotype']
  /** The API's share (0–1); null with too few isolates. */
  share: number | null
  tooFewIsolates: boolean
  interval: { lower: number; upper: number } | null
  /** No first isolate at all, screened or not: the headline is "No isolates" (browser review). */
  noIsolates: boolean
  /** "ESBL in 11 of 35 screened isolates." or "No screened isolates."; null with no isolates. */
  countText: string | null
  /** "4 not screened."; null with no isolates. */
  notScreenedText: string | null
  /**
   * What to do without a share, said in the tile it belongs to (browser
   * review, S3b.9c): "Choose another time range." ("… or facility." when one
   * is chosen); null when the tile has a share.
   */
  advice: string | null
}

export type AmrTile = AmrCountTile | AmrRateTile | AmrPhenotypeTile

/** The headline of a phenotype without a share (plan Stage 3b, the 30-isolate rule). */
export const TOO_FEW_ISOLATES = 'Too few isolates'

/** The headline of a phenotype with no first isolate at all in the period. */
export const NO_ISOLATES = 'No isolates'

/*
 * One height per tile row, whatever the state (browser review, S3b.9c, round
 * 2): a range or facility change never moves what is below. Each is the
 * tallest state at 1366×768 (tiles about 200 px wide, five to a row), with a
 * little room:
 * - a culture tile: two label lines, the value, the count in three lines,
 *   the interval in two and the low-confidence note in two (measured 262 px:
 *   seven days at Demo Hospital B); 272 px reserved;
 * - a resistance tile: two label lines, the value, the count in two lines,
 *   the interval in two and "not screened" (measured 222 px: 60 days), or
 *   "Too few isolates" with the count, "not screened" and the advice in two
 *   (218 px); 232 px reserved.
 * At 1920×1080 every state is shorter, so the same heights hold. The tile
 * text never names a facility, so no facility name can wrap it further.
 *
 * Measured again for the 32 px value on a 40 px line (plan S3b.15, U2, with
 * the three culture tiles then on the page; U3 measures the four-tile row):
 * in the browser on a fresh 180-day seed, every preset, the last 180 days
 * and custom ranges of 1 to 14 days, all facilities and each of the 13
 * facilities, the tallest states are
 * - a culture tile, all facilities: 270 px at 1366×768 (one day: the rate
 *   tiles with count, interval and low-confidence note), 230 px at
 *   1920×1080; 280 px reserved (the 8 px of the value line on the 272 px);
 * - a resistance tile: 230 px at 1366×768 (7 and 30 days), 210 px at
 *   1920×1080; 240 px reserved. "Too few isolates" now takes the value's
 *   40 px line too (12 px more than before), and stays below it.
 *
 * Measured again with the four culture tiles (plan S3b.15, U3, "Cultures
 * positive" second; fresh 180-day seed to 23 Nov 2026; every preset, the
 * last 180 days and custom ranges of 1 to 14 days, all facilities and each
 * of the 13): the tallest culture tile, all facilities, is "Cultures
 * positive" on one day (count, interval and low-confidence note): 270 px at
 * 1366×768, 230 px at 1920×1080; the tallest resistance tile is still 230
 * and 210 px. Both reserves hold unchanged.
 *
 * Smaller reserves on wide screens (from 1,840 px, for these two rows and the
 * facility row) were tried on 23 Nov 2026 and withdrawn because two browser
 * measurements disagreed (190 against 209 px for the resistance row at 1920),
 * so each row keeps one reserve at every width. The blank space inside the
 * tiles at wide widths is left for a later polish step.
 */
export const CULTURE_TILE_HEIGHT = 'min-h-70'
export const RESISTANCE_TILE_HEIGHT = 'min-h-60'

/*
 * The culture row on `/d/micro` while a facility is selected (S3b.9d): the
 * contamination tile may end with the all-facilities line. With "All
 * facilities" the row keeps CULTURE_TILE_HEIGHT (272 px then), as before this
 * step: a larger reserve there left most of each tile empty (design review,
 * measured: with 336 px, 182/118/98 px empty at 1366×768 and 202/158/158 px
 * at 1920×1080 over 180 days, against 118/54/34 and 138/94/94 with 272 px).
 * So the row moves once when the user chooses or clears a facility, never
 * when the line arrives or while figures load. The page applies it while the
 * URL names a facility or a facility's figures may still be on screen (the
 * facility asked for has not yet gone back to all facilities), so the line is
 * never shown at the smaller height.
 *
 * Measured in the browser (tile text box 166 px at 1366, 277 px at 1920): the
 * fullest real state, one day at Demo Health Centre C (count line in three
 * lines, interval in two, the facility's low-confidence note in two, the line
 * in three), is 326 px at 1366 and 266 px at 1920; with the line's 4 px top
 * margin, 330 and 270 px. A possible state the seed does not hold (a
 * two-digit numerator puts the count line in four lines, with both
 * low-confidence texts) needs 346 px at 1366, 350 px with the margin: 352 px
 * reserved. One value at every width, since a smaller one from Tailwind's
 * `2xl` (288 px from 1,536 px) does not hold: measured in the browser, the
 * fullest real state is 330 px at 1,536 px wide, 310 px at 1,600 and 1,700,
 * 290 px at 1,800 and 270 px at 1,920 (a simulated worst case: 330, 310, 310,
 * 290 and 290 px). At 1,280 px wide (below the required sizes; text box
 * 149 px) the fullest state is about 366 px and the row grows; accepted.
 *
 * Measured again for the 32 px value on a 40 px line (plan S3b.15, U2, three
 * culture tiles; same sweep as above): the fullest real state is 338 px at
 * 1366×768 (Blood cultures possibly contaminated at BRH, 1 to 4 days, with
 * the line) and 278 px at 1920×1080 (BRH, 7 days to a year); the value line
 * adds 8 px to every state with a figure, so the unseeded worst case above
 * becomes 358 px: 360 px reserved.
 *
 * Measured again with the four culture tiles (S3b.15, U3, same sweep as
 * CULTURE_TILE_HEIGHT's): the fullest real state is still the contamination
 * tile at BRH on one day, 338 px at 1366×768 and 278 px at 1920×1080; the new
 * "Cultures positive" tile needs at most 270 and 230 px with a facility
 * (low confidence at BRH and DEMO-C), as it has no all-facilities line. A
 * tile with no performed blood cultures ("No blood cultures performed" in two
 * lines at 1366) needs 170 px. 360 px holds unchanged.
 */
export const FACILITY_CULTURE_TILE_HEIGHT = 'min-h-90'

/** The organisms each priority phenotype is counted among (plan Stage 3b definitions). */
export const PHENOTYPE_LABELS: Readonly<Record<AmrPhenotypeShare['phenotype'], string>> = {
  ESBL: 'ESBL among Enterobacterales',
  CRE: 'CRE among Enterobacterales',
  MRSA: 'MRSA among Staphylococcus aureus',
}

/** The order of the phenotype tiles, whatever order the API lists them in. */
const PHENOTYPE_ORDER: readonly AmrPhenotypeShare['phenotype'][] = ['ESBL', 'CRE', 'MRSA']

/** "blood cultures", "urine cultures", "cultures" (no specimen limit). */
function culturesOf(specimen: string | null): string {
  switch (specimen) {
    case 'BLOOD':
      return 'blood cultures'
    case 'URINE':
      return 'urine cultures'
    case 'OTHER':
      return 'cultures of other specimens'
    default:
      return 'cultures'
  }
}

const capitalise = (text: string) => text.charAt(0).toUpperCase() + text.slice(1)

/** "1 blood culture", "40 blood cultures". */
function counted(count: number, plural: string): string {
  const singular = plural.replace(/cultures/, 'culture')
  return `${formatNumber(count)} ${count === 1 ? singular : plural}`
}

const intervalOf = (
  ci: boolean,
  lower: number | null | undefined,
  upper: number | null | undefined,
): { lower: number; upper: number } | null =>
  ci && lower != null && upper != null ? { lower, upper } : null

/**
 * The tiles of one AMR KPI, in plain language (S3b.9b brief): one tile for
 * cultures, positivity and contamination; one per phenotype (ESBL, CRE,
 * MRSA) for priority resistance. Empty for anything this row does not show.
 */
export function amrKpiTiles(kpi: DashboardKpi): AmrTile[] {
  const amr = kpi.amr
  if (!amr) return []
  const specimen = amr.specimen ?? kpi.specimen ?? null
  switch (amr.metric) {
    case 'amr.cultures': {
      const count = amr.value.count ?? 0
      const rejected =
        amr.value.categories?.find((entry) => entry.category === 'REJECTED')?.count ?? 0
      const noun = culturesOf(specimen)
      return [
        {
          type: 'count',
          // The count includes rejected samples (not cultured): "received" (UI review round 1).
          label: `${capitalise(noun)} received`,
          count,
          performed: Math.max(0, count - rejected),
          rejected,
          emptyText: `No ${noun} received`,
          advice: count === 0 ? emptyHint(amr.facility != null) : null,
        },
      ]
    }
    case 'amr.positivity':
    case 'amr.contamination': {
      const rate = amr.value.rate
      const numerator = rate?.numerator ?? 0
      const denominator = rate?.denominator ?? 0
      // Contamination is always over performed blood cultures (plan Stage 3b definitions).
      const noun = amr.metric === 'amr.contamination' ? 'blood cultures' : culturesOf(specimen)
      const positivity = amr.metric === 'amr.positivity'
      return [
        {
          type: 'rate',
          label: positivity
            ? `${capitalise(noun)} positive`
            : 'Blood cultures possibly contaminated',
          rate: denominator > 0 ? (rate?.rate ?? null) : null,
          numerator,
          denominator,
          interval: intervalOf(kpi.ci, rate?.lower, rate?.upper),
          countText: positivity
            ? `${formatNumber(numerator)} of ${counted(denominator, `performed ${noun}`)} grew an organism.`
            : `${formatNumber(numerator)} of ${counted(denominator, `performed ${noun}`)} recorded as possible contamination.`,
          emptyText: `No ${noun} performed`,
          advice: denominator > 0 && rate?.rate != null ? null : emptyHint(amr.facility != null),
          noun,
        },
      ]
    }
    case 'amr.priority_resistance': {
      const shares = amr.value.phenotypes ?? []
      return PHENOTYPE_ORDER.flatMap((phenotype): AmrTile[] => {
        const entry = shares.find((candidate) => candidate.phenotype === phenotype)
        if (!entry) return []
        // A share only when the API gives one; never one worked out from the counts.
        const tooFew = entry.tooFewIsolates || entry.share == null
        const none = entry.screened === 0 && entry.notScreened === 0
        return [
          {
            type: 'phenotype',
            label: PHENOTYPE_LABELS[phenotype],
            phenotype,
            share: tooFew ? null : entry.share,
            tooFewIsolates: tooFew,
            interval: tooFew ? null : intervalOf(kpi.ci, entry.lower, entry.upper),
            noIsolates: none,
            countText: none ? null : phenotypeCountText(entry),
            notScreenedText: none ? null : `${formatNumber(entry.notScreened)} not screened.`,
            advice: tooFew ? emptyHint(amr.facility != null) : null,
          },
        ]
      })
    }
    default:
      return []
  }
}

/**
 * The screened isolates behind a phenotype share: "ESBL in 11 of 35
 * screened isolates.", or "No screened isolates." when there are only
 * unscreened ones (with none at all the headline says "No isolates").
 */
function phenotypeCountText(entry: AmrPhenotypeShare): string {
  if (entry.screened === 0) return 'No screened isolates.'
  const noun = entry.screened === 1 ? 'isolate' : 'isolates'
  return `${entry.phenotype} in ${formatNumber(entry.resistant)} of ${formatNumber(entry.screened)} screened ${noun}.`
}

/** True when a tile has no figure to show (no cultures, or no share). */
export function isEmptyTile(tile: AmrTile): boolean {
  if (tile.type === 'count') return tile.count === 0
  if (tile.type === 'rate') return tile.rate == null
  return tile.share == null
}

/**
 * Said once below the KPI row when a tile has no figure (UI review round 1):
 * another facility can help only when one is chosen.
 */
export function emptyHint(facilityChosen: boolean): string {
  return facilityChosen ? 'Choose another time range or facility.' : 'Choose another time range.'
}

/**
 * The URL's facility as the page names it: the text, shortened when long;
 * "no code" when it is empty or blank.
 */
export function facilityShown(facility: string): string {
  const text = facility.trim()
  if (text === '') return 'no code'
  return text.length > 40 ? `${text.slice(0, 40)}…` : text
}

/**
 * The KPI row in two groups: cultures (counts and rates) and priority
 * resistance. `contaminationReferenceText` (from `contaminationReference`)
 * goes on the contamination tile only (S3b.9d, D76); no other tile gets one.
 */
export function amrTiles(
  dashboard: DepartmentDashboard,
  contaminationReferenceText: string | null = null,
): {
  cultures: (AmrCountTile | AmrRateTile)[]
  resistance: AmrPhenotypeTile[]
} {
  const tiles = dashboard.kpis.flatMap((kpi) => {
    const kpiTiles = amrKpiTiles(kpi)
    if (contaminationReferenceText == null || kpi.amr?.metric !== 'amr.contamination') {
      return kpiTiles
    }
    return kpiTiles.map((tile) =>
      tile.type === 'rate' ? { ...tile, referenceText: contaminationReferenceText } : tile,
    )
  })
  return {
    cultures: tiles.filter((tile): tile is AmrCountTile | AmrRateTile => tile.type !== 'phenotype'),
    resistance: tiles.filter((tile): tile is AmrPhenotypeTile => tile.type === 'phenotype'),
  }
}

/** The facility the figures on screen are for (the API's), or null for every facility. */
export function dashboardFacility(dashboard: DepartmentDashboard): string | null {
  return dashboard.kpis.find((kpi) => kpi.amr)?.amr?.facility ?? null
}

/** The contamination KPI's rate as the API gives it, if the dashboard has one. */
const contaminationRate = (dashboard: DepartmentDashboard) =>
  dashboard.kpis.find((kpi) => kpi.amr?.metric === 'amr.contamination')?.amr?.value.rate ?? null

/**
 * The all-facilities line on a facility's contamination tile (S3b.9d, D76):
 * "All facilities: 1.9% (12 of 640 blood cultures).", with " Low
 * confidence." when the all-facilities denominator is under 30 (D64). The
 * figures are the API's all-facilities answer (`reference`), formatted only.
 *
 * Null unless every rule holds, so a tile never mixes two periods or shows a
 * reference without its own figure: both answers are there; `reference` is
 * for all facilities and `shown` for one; their own ranges (`from`, `to`)
 * are the same, whichever of them is an older answer kept while a new one
 * loads; the shown contamination tile has a rate; and the reference has a
 * rate over at least one blood culture.
 */
export function contaminationReference(
  reference: DepartmentDashboard | null | undefined,
  shown: DepartmentDashboard | null | undefined,
): string | null {
  if (!reference || !shown) return null
  if (dashboardFacility(reference) != null || dashboardFacility(shown) == null) return null
  if (reference.range.from !== shown.range.from || reference.range.to !== shown.range.to) {
    return null
  }
  const shownKpi = shown.kpis.find((kpi) => kpi.amr?.metric === 'amr.contamination')
  const shownTile = shownKpi ? amrKpiTiles(shownKpi)[0] : undefined
  if (shownTile?.type !== 'rate' || shownTile.rate == null) return null
  const rate = contaminationRate(reference)
  if (!rate || rate.denominator <= 0 || rate.rate == null) return null
  const line = `All facilities: ${formatPercent(rate.rate)} (${formatNumber(rate.numerator)} of ${counted(rate.denominator, 'blood cultures')}).`
  return rate.denominator < LOW_CONFIDENCE_N ? `${line} Low confidence.` : line
}

/** U+2060 WORD JOINER: no line break next to it, and nothing drawn. */
const WORD_JOINER = '\u2060'

/**
 * A facility name that never breaks at a hyphen between letters: "(made-up)"
 * stays whole in a wrapped title (browser review, S3b.9c). A word joiner
 * after the hyphen forbids the break; the hyphen itself is unchanged.
 *
 * For on-screen titles only. Never use it for anything that leaves the page
 * (exports, AI prompts, emails, the API): the invisible character would be
 * carried into the text. Those take the API's name, or `facilityText` with
 * it (S3b.12).
 */
export function unbrokenName(name: string): string {
  return name.replace(/(\p{L})-(?=\p{L})/gu, `$1-${WORD_JOINER}`)
}

/**
 * "all facilities", or the facility as the registration screen writes it
 * ("GPH – Georgetown Public Hospital"), its name kept whole at a hyphen
 * ("Demo Hospital B (made-up)"); the code alone when its name is not known.
 */
export function facilityPhrase(code: string | null, names: ReadonlyMap<string, string>): string {
  if (code == null) return 'all facilities'
  const name = names.get(code)
  return name ? facilityText({ code, name: unbrokenName(name) }) : code
}

/**
 * While new figures load the old ones stay on screen: name what they are
 * for, so they are never read as the new ones. "Showing 22 Oct – 21 Nov
 * 2026, all facilities, while the new figures load."
 */
export function amrLoadingText(shownRange: MetricRange, shownFacility: string): string {
  return `Showing ${rangeLabel(shownRange)}, ${shownFacility}, while the new figures load.`
}

/**
 * How long a new facility must stay chosen before its figures are asked for
 * (UI review round 1): arrowing through the list asks once, for the last one.
 */
export const FACILITY_DEBOUNCE_MS = 300

/**
 * How long to wait before asking for a newly chosen facility (review round
 * 2): moving between facilities waits, so arrowing asks once; going back to
 * every facility, or leaving a facility that was not found, does not.
 */
export function settleDelay(next: string | null, notFound: boolean): number {
  return next == null || notFound ? 0 : FACILITY_DEBOUNCE_MS
}
