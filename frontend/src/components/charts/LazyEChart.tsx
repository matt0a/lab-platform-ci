import { lazy } from 'react'

import { loadChartModule } from './chartLoader'

/**
 * The EChart wrapper, loaded on first use: ECharts is the largest part of
 * the app, so a page shows its text and KPI figures first and draws its
 * charts as soon as the chart code arrives. Wrap it in `<Suspense>` and a
 * `<ChartErrorBoundary>`: a failed load rejects with a ChartLoadError.
 */
export const LazyEChart = lazy(() => loadChartModule(() => import('./EChart')))
