import { useQueries } from '@tanstack/react-query'

import { wholeLotQueryOptions, type QcLeveyJennings } from '@/api/qc'
import { columnDecimals } from '@/components/charts/chartSpec'

/**
 * Decimals for every value of a lot: the largest precision recorded in the
 * lot, and at least the test's display decimals. Read from all of the lot's
 * readings, so a reading shows the same decimals on every page, period and
 * filter (S2.9a UI review, round 4).
 */
export function wholeLotDecimals(chart: QcLeveyJennings, displayDecimals: number): number {
  return columnDecimals(
    chart.points.map((point) => point.value),
    displayDecimals,
  )
}

/**
 * Every reading of each of these lots (numeric lots only), one query per lot,
 * for `wholeLotDecimals`. The caller watches the queries with
 * `useFreshAfterPreparing` and handles their errors like its own.
 */
export function useWholeLots(department: string, lotIds: readonly string[]) {
  const ids = [...new Set(lotIds)].sort()
  const options = ids.map((id) => wholeLotQueryOptions(department, id))
  const queries = useQueries({ queries: options })
  return {
    ids,
    queries,
    watched: options.map((option, index) => ({ key: option.queryKey, query: queries[index]! })),
  }
}
