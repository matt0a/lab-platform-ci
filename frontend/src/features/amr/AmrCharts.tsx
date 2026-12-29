import { useCallback, useId, useState } from 'react'
import type { UseQueryResult } from '@tanstack/react-query'

import type { AmrMetricResult } from '@/api/amr'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { ChartPanel, type Drawn } from '@/features/dashboard/ChartPanel'
import { inPeriod } from '@/lib/format'

import {
  hasPositivityData,
  hasResistanceData,
  HINT_SLOT,
  PHENOTYPES,
  POSITIVITY_NOTE_LINES,
  positivityTitle,
  RESISTANCE_NOTE_LINES,
  resistanceCells,
  resistanceSpec,
  resistanceTitle,
  shareHint,
  specimenPositivitySpec,
  topOrganismsTitle,
  wholeShareGiven,
  type Phenotype,
  type ResistanceGrouping,
} from './amrChartSpecs'
import { AmrChartStatus } from './AmrChartStatus'
import type { ResistanceValue, SpecimenValue } from './amrSearch'
import { emptyHint, facilityPhrase } from './amrView'
import { OrganismTrendPanel, type OrganismsQuery } from './OrganismTrendPanel'
import { TopOrganismsTable } from './TopOrganismsTable'

type AmrQuery = Pick<
  UseQueryResult<AmrMetricResult, unknown>,
  'data' | 'error' | 'isPlaceholderData'
> & {
  refetch: () => unknown
}

interface AmrChartsProps {
  /** `amr.priority_resistance` by month and by facility. */
  month: AmrQuery
  facility: AmrQuery
  /** `amr.positivity` by specimen group. */
  specimen: AmrQuery
  /** `amr.organisms` (S3b.15): the table and the organisms-over-time chart, one request. */
  organisms: OrganismsQuery
  /** The organisms chart's specimen tab, from the URL (S3b.15). */
  specimenTab: SpecimenValue
  /** Write a new specimen tab to the URL. */
  onSpecimenTabChange?: (next: SpecimenValue) => void
  /** The URL's facility has changed and its figures are not asked for yet. */
  settling: boolean
  /** The facility asked for (null: every facility), for titles before any figures. */
  requestedFacility: string | null
  /** The range asked for, for titles before any figures: "20 Oct – 18 Nov 2026". */
  requestedRange: string
  facilityNames: ReadonlyMap<string, string>
  /** The resistance tab, from the URL (S3b.9c review round 1). */
  resistance: ResistanceValue
  /** Write a new tab to the URL. */
  onResistanceChange?: (next: ResistanceValue) => void
}

const PHENOTYPE_OF: Readonly<Record<ResistanceValue, Phenotype>> = {
  esbl: 'ESBL',
  cre: 'CRE',
  mrsa: 'MRSA',
}
const VALUE_OF: Readonly<Record<Phenotype, ResistanceValue>> = {
  ESBL: 'esbl',
  CRE: 'cre',
  MRSA: 'mrsa',
}

/**
 * The row of the positivity chart and the top organisms (S3.6 browser review). Closed, from
 * 1280 px: two columns side by side, the organisms card taking the positivity card's height
 * (its content out of flow, ORGANISMS_CARD). While the positivity card's data table is open
 * (`:has()`, CSS only): the positivity card spans the row, and the organisms card, alone in the
 * next row with no height to take, is laid out as below 1280 px: no minimum height, its content
 * in flow (`static`) and its table at most 24rem high, scrolling under its sticky header.
 */
const LOWER_ROW = [
  'grid grid-cols-1 items-stretch gap-6 xl:grid-cols-2',
  'xl:[&>:has([data-slot=chart-data-table]:not([hidden]))]:col-span-2',
  'xl:[&:has([data-slot=chart-data-table]:not([hidden]))>:has(>[data-slot=amr-top-organisms-content])]:min-h-auto',
  'xl:[&:has([data-slot=chart-data-table]:not([hidden]))_[data-slot=amr-top-organisms-content]]:static',
  'xl:[&:has([data-slot=chart-data-table]:not([hidden]))_[data-slot=amr-top-organisms-content]_[data-slot=table-container]]:max-h-96',
].join(' ')

/** Both resistance series for the same period and facility: what the hint may be worked out from. */
interface SettledResistance {
  month: AmrMetricResult
  facility: AmrMetricResult
}

/**
 * The charts of the Microbiology dashboard, below the KPI rows (plan S3b.9c,
 * D65, S3b.15), in this order: culture positivity by specimen beside the top
 * organisms table (by all specimens, blood and urine); the organisms over
 * time (one specimen at a time, chosen with tabs); priority resistance by
 * month and by facility (one phenotype at a time, chosen with tabs), with a
 * hint when most of them have too few screened isolates for a share. Each
 * follows the facility and the range; while new figures load, the old ones
 * stay, named by their own title and dates.
 */
export function AmrCharts({
  month,
  facility,
  specimen,
  organisms,
  specimenTab,
  onSpecimenTabChange,
  settling,
  requestedFacility,
  requestedRange,
  facilityNames,
  resistance,
  onResistanceChange,
}: AmrChartsProps) {
  const headingId = useId()
  const phenotype = PHENOTYPE_OF[resistance]
  const requestedPhrase = facilityPhrase(requestedFacility, facilityNames)
  const updating = (query: AmrQuery) => query.isPlaceholderData || settling

  /*
   * The hint is worked out only from a settled pair (review round 1): both
   * series in, neither the previous one kept while a new one loads, for the
   * same period and facility. Until the next pair settles, the last one's
   * hint stays (React's "adjust state while rendering", settling in one render).
   */
  const pair =
    month.data &&
    facility.data &&
    !updating(month) &&
    !updating(facility) &&
    month.data.range.firstDay === facility.data.range.firstDay &&
    month.data.range.lastDay === facility.data.range.lastDay &&
    month.data.facility === facility.data.facility
      ? { month: month.data, facility: facility.data }
      : null
  const [settled, setSettled] = useState<SettledResistance | null>(pair)
  if (pair && (pair.month !== settled?.month || pair.facility !== settled?.facility)) {
    setSettled(pair)
  }
  const hint = settled
    ? shareHint({
        months: resistanceCells(settled.month, phenotype),
        facilities: resistanceCells(settled.facility, phenotype),
        rangeDays: settled.month.range.days,
        wholeShareGiven: wholeShareGiven(settled.month, phenotype),
        facilityChosen: settled.month.facility != null,
      })
    : null

  return (
    <div className="flex flex-col gap-6" data-slot="amr-charts">
      {/* Stretched rows: the positivity card sets the height, the organisms card takes it (round 2).
          While its data table is open, the positivity card spans the row: the table cannot fit
          half the width at 1366×768 (S3.6 browser review). */}
      <div data-slot="amr-lower-row" className={LOWER_ROW}>
        {specimen.data ? (
          <PositivityPanel
            result={specimen.data}
            updating={updating(specimen)}
            facilityNames={facilityNames}
          />
        ) : (
          <AmrChartStatus
            title={positivityTitle(requestedPhrase)}
            dateRange={requestedRange}
            headingLevel={2}
            kind="chart"
            noteLines={POSITIVITY_NOTE_LINES}
            error={specimen.error ?? undefined}
            onRetry={() => void specimen.refetch()}
          />
        )}
        {organisms.data ? (
          <TopOrganismsTable
            result={organisms.data}
            title={topOrganismsTitle(facilityPhrase(organisms.data.facility, facilityNames))}
            updating={organisms.isPlaceholderData || settling}
          />
        ) : (
          <AmrChartStatus
            title={topOrganismsTitle(requestedPhrase)}
            dateRange={requestedRange}
            headingLevel={2}
            kind="table"
            error={organisms.error ?? undefined}
            onRetry={() => void organisms.refetch()}
          />
        )}
      </div>

      <OrganismTrendPanel
        organisms={organisms}
        updating={organisms.isPlaceholderData || settling}
        specimen={specimenTab}
        onSpecimenChange={onSpecimenTabChange}
        requestedPhrase={requestedPhrase}
        requestedRange={requestedRange}
        facilityNames={facilityNames}
      />

      <section aria-labelledby={headingId} className="flex flex-col gap-3">
        <div className="flex flex-col gap-1">
          <h2 id={headingId} className="text-lg text-text">
            Priority resistance by month and facility
          </h2>
          <p className="max-w-(--form-max-width) text-sm text-muted">
            Screened isolates and those with each resistance, counting each patient’s first isolate
            of an organism in the period. ESBL and CRE are counted among <i>Enterobacterales</i>,
            MRSA among <i>Staphylococcus aureus</i>.
          </p>
        </div>
        <Tabs
          value={phenotype}
          onValueChange={(value) => onResistanceChange?.(VALUE_OF[value as Phenotype])}
        >
          <TabsList aria-label="Resistance shown">
            {PHENOTYPES.map((entry) => (
              <TabsTrigger key={entry} value={entry}>
                {entry}
              </TabsTrigger>
            ))}
          </TabsList>
          {PHENOTYPES.map((entry) => (
            <TabsContent key={entry} value={entry} className="flex flex-col gap-4">
              {entry === phenotype ? (
                <>
                  {/* Reserved from the first frame, hint or not: it never moves the charts. */}
                  <div data-slot="amr-share-hint-slot" className={HINT_SLOT}>
                    {hint ? (
                      <p className="text-text" data-slot="amr-share-hint">
                        {hint}
                      </p>
                    ) : null}
                  </div>
                  {(['month', 'facility'] as const).map((grouping) => {
                    const query = grouping === 'month' ? month : facility
                    const title = resistanceTitle(entry, grouping, requestedPhrase)
                    const size = grouping === 'facility' ? 'tall' : 'default'
                    return query.data ? (
                      <ResistancePanel
                        key={grouping}
                        result={query.data}
                        phenotype={entry}
                        grouping={grouping}
                        updating={updating(query)}
                        facilityNames={facilityNames}
                      />
                    ) : (
                      <AmrChartStatus
                        key={grouping}
                        title={title}
                        dateRange={requestedRange}
                        headingLevel={3}
                        kind="chart"
                        size={size}
                        noteLines={RESISTANCE_NOTE_LINES}
                        error={query.error ?? undefined}
                        onRetry={() => void query.refetch()}
                      />
                    )
                  })}
                </>
              ) : null}
            </TabsContent>
          ))}
        </Tabs>
      </section>
    </div>
  )
}

interface ResistancePanelProps {
  result: AmrMetricResult
  phenotype: Phenotype
  grouping: ResistanceGrouping
  updating: boolean
  facilityNames: ReadonlyMap<string, string>
}

/**
 * One resistance chart, drawn by the dashboard's chart panel (old figures kept while new load).
 * No reserved note lines (S2.16 `reservedNoteLines`): an AMR chart's notes come from its own
 * series alone (no second request, no placement step), so the panel's placeholder and the
 * drawing always carry the same notes and none arrives after the drawing. A resistance chart
 * always has exactly two notes.
 */
function ResistancePanel({
  result,
  phenotype,
  grouping,
  updating,
  facilityNames,
}: ResistancePanelProps) {
  const hasData = useCallback(
    (figures: AmrMetricResult) => hasResistanceData(figures, phenotype),
    [phenotype],
  )
  const titleFor = useCallback(
    (drawn: Drawn<AmrMetricResult>) =>
      resistanceTitle(phenotype, grouping, facilityPhrase(drawn.result.facility, facilityNames)),
    [phenotype, grouping, facilityNames],
  )
  const build = useCallback(
    (drawn: Drawn<AmrMetricResult>) => resistanceSpec(drawn.result, phenotype),
    [phenotype],
  )
  const emptyText = useCallback(
    (dateRange: string) =>
      `No isolates to screen for ${phenotype} ${inPeriod(dateRange)}. ${emptyHint(result.facility != null)}`,
    [phenotype, result.facility],
  )
  return (
    <ChartPanel<AmrMetricResult>
      result={result}
      companion={null}
      hasData={hasData}
      emptyText={emptyText}
      titleFor={titleFor}
      build={build}
      updating={updating}
      headingLevel={3}
      size={grouping === 'facility' ? 'tall' : 'default'}
    />
  )
}

interface PositivityPanelProps {
  result: AmrMetricResult
  updating: boolean
  facilityNames: ReadonlyMap<string, string>
}

/** Culture positivity by specimen group, with the API's Wilson intervals. */
function PositivityPanel({ result, updating, facilityNames }: PositivityPanelProps) {
  const titleFor = useCallback(
    (drawn: Drawn<AmrMetricResult>) =>
      positivityTitle(facilityPhrase(drawn.result.facility, facilityNames)),
    [facilityNames],
  )
  const build = useCallback(
    (drawn: Drawn<AmrMetricResult>) => specimenPositivitySpec(drawn.result),
    [],
  )
  const emptyText = useCallback(
    (dateRange: string) =>
      `No performed cultures ${inPeriod(dateRange)}. ${emptyHint(result.facility != null)}`,
    [result.facility],
  )
  return (
    <ChartPanel<AmrMetricResult>
      result={result}
      companion={null}
      hasData={hasPositivityData}
      emptyText={emptyText}
      titleFor={titleFor}
      build={build}
      updating={updating}
    />
  )
}
