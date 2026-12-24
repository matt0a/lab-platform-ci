import type { ComponentType } from 'react'

/**
 * The chart code could not be loaded (a missing chunk after a deployment, a
 * dropped connection). Unlike an error while drawing, it does not go away
 * with new figures: React keeps the failed import, so only a fresh page load
 * fetches the code again (S2.8a review).
 */
export class ChartLoadError extends Error {
  constructor(cause: unknown) {
    super('The chart code could not be loaded', { cause })
    this.name = 'ChartLoadError'
  }
}

/**
 * Load the EChart wrapper for `React.lazy`: its module's `EChart` becomes the
 * default export, and a failed import becomes a ChartLoadError, so the chart
 * panel can tell it apart from an error while drawing.
 */
export function loadChartModule<P>(
  importer: () => Promise<{ EChart: ComponentType<P> }>,
): Promise<{ default: ComponentType<P> }> {
  return importer().then(
    (module) => ({ default: module.EChart }),
    (error: unknown) => {
      throw new ChartLoadError(error)
    },
  )
}
