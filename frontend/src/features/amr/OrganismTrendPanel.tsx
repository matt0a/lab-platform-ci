import { useCallback, useId } from 'react'

import type { AmrOrganismsResult } from '@/api/amr'
import type { ChartSpec } from '@/components/charts/chartSpec'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { ChartPanel, type Drawn } from '@/features/dashboard/ChartPanel'

import { AmrChartStatus } from './AmrChartStatus'
import type { SpecimenValue } from './amrSearch'
import { facilityPhrase } from './amrView'
import { OrganismName } from './OrganismName'
import {
  canDrawTrend,
  ORGANISM_NOTE_LINES,
  ORGANISM_TREND_DESCRIPTION,
  ORGANISM_TREND_HEADING,
  organismTrendEmptyText,
  organismTrendSpec,
  organismTrendTitle,
  PART_MONTH_NOTE,
  SPECIMEN_TABS,
} from './organismView'

/** The `amr.organisms` query, as the page holds it. */
export interface OrganismsQuery {
  data: AmrOrganismsResult | undefined
  error: unknown
  isPlaceholderData: boolean
  refetch: () => unknown
}

interface OrganismTrendPanelProps {
  organisms: OrganismsQuery
  /** The figures on screen are an older range's or facility's while the new ones load. */
  updating: boolean
  /** The specimen tab, from the URL. */
  specimen: SpecimenValue
  /** Write a new tab to the URL (replacing the history entry); sends no request. */
  onSpecimenChange?: (next: SpecimenValue) => void
  /** The facility asked for, as titles say it, for the title before any figures. */
  requestedPhrase: string
  /** The range asked for, for the title before any figures. */
  requestedRange: string
  facilityNames: ReadonlyMap<string, string>
}

const isSpecimen = (value: string): value is SpecimenValue =>
  SPECIMEN_TABS.some((tab) => tab.value === value)

/**
 * "Organisms over time" (plan S3b.15): the five organisms with the most
 * first isolates for the chosen specimen, by month, from the same
 * `amr.organisms` answer as the table, so changing the tab asks for nothing.
 * The tabs keep the specimen in the URL. Loading, failure (one retry serves
 * the table too) and updating are those of the other AMR charts.
 */
export function OrganismTrendPanel({
  organisms,
  updating,
  specimen,
  onSpecimenChange,
  requestedPhrase,
  requestedRange,
  facilityNames,
}: OrganismTrendPanelProps) {
  const headingId = useId()
  return (
    <section
      aria-labelledby={headingId}
      className="flex flex-col gap-3"
      data-slot="amr-organism-trend"
    >
      <div className="flex flex-col gap-1">
        <h2 id={headingId} className="text-lg text-text">
          {ORGANISM_TREND_HEADING}
        </h2>
        <p className="max-w-(--form-max-width) text-sm text-muted">{ORGANISM_TREND_DESCRIPTION}</p>
      </div>
      <Tabs
        value={specimen}
        onValueChange={(value) => {
          if (isSpecimen(value)) onSpecimenChange?.(value)
        }}
      >
        <TabsList aria-label="Specimen shown">
          {SPECIMEN_TABS.map((tab) => (
            <TabsTrigger key={tab.value} value={tab.value}>
              {tab.label}
            </TabsTrigger>
          ))}
        </TabsList>
        {SPECIMEN_TABS.map((tab) => (
          <TabsContent key={tab.value} value={tab.value}>
            {tab.value === specimen ? (
              organisms.data ? (
                <TrendChart
                  result={organisms.data}
                  specimen={tab.value}
                  updating={updating}
                  facilityNames={facilityNames}
                />
              ) : (
                <AmrChartStatus
                  title={organismTrendTitle(tab.value, requestedPhrase)}
                  dateRange={requestedRange}
                  headingLevel={3}
                  kind="chart"
                  noteLines={ORGANISM_NOTE_LINES}
                  footnotes={[PART_MONTH_NOTE]}
                  error={organisms.error ?? undefined}
                  onRetry={() => void organisms.refetch()}
                />
              )
            ) : null}
          </TabsContent>
        ))}
      </Tabs>
    </section>
  )
}

interface TrendChartProps {
  result: AmrOrganismsResult
  specimen: SpecimenValue
  updating: boolean
  facilityNames: ReadonlyMap<string, string>
}

/** The chart of one tab, drawn by the dashboard's chart panel (old figures kept while new load). */
function TrendChart({ result, specimen, updating, facilityNames }: TrendChartProps) {
  const hasData = useCallback(
    (figures: AmrOrganismsResult) => canDrawTrend(figures, specimen),
    [specimen],
  )
  const titleFor = useCallback(
    (drawn: Drawn<AmrOrganismsResult>) =>
      organismTrendTitle(specimen, facilityPhrase(drawn.result.facility, facilityNames)),
    [specimen, facilityNames],
  )
  const build = useCallback(
    (drawn: Drawn<AmrOrganismsResult>): ChartSpec => {
      const spec = organismTrendSpec(drawn.result, specimen)
      // The data table's organism names in italics, as in the table above (the legend is plain).
      return {
        ...spec,
        table: {
          ...spec.table,
          columns: spec.table.columns.map((column, index) =>
            index === 0 ? column : { ...column, content: <OrganismName name={column.label} /> },
          ),
        },
      }
    },
    [specimen],
  )
  const emptyText = useCallback(
    (dateRange: string) => organismTrendEmptyText(result, specimen, dateRange),
    [result, specimen],
  )
  return (
    <ChartPanel<AmrOrganismsResult>
      result={result}
      companion={null}
      hasData={hasData}
      emptyText={emptyText}
      titleFor={titleFor}
      build={build}
      updating={updating}
      headingLevel={3}
    />
  )
}
