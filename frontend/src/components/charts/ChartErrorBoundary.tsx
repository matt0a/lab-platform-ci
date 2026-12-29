import { Component, type ReactNode } from 'react'

import { ChartLoadError } from './chartLoader'

/**
 * - `load`: the chart code could not be loaded; only a page reload helps.
 * - `draw`: drawing these figures failed; other figures may draw.
 */
export type ChartFailure = 'load' | 'draw'

interface ChartErrorBoundaryProps {
  /** Shown instead of the chart when it fails: plain text and a way to recover. */
  fallback: (failure: ChartFailure) => ReactNode
  /**
   * The chart's inputs (its spec: figures and period). When they change, a
   * drawing failure is cleared and the chart is tried again with them. A
   * loading failure stays: React keeps the failed import.
   */
  resetKeys: readonly unknown[]
  children: ReactNode
}

interface ChartErrorBoundaryState {
  failure: ChartFailure | null
  resetKeys: readonly unknown[]
}

const sameKeys = (a: readonly unknown[], b: readonly unknown[]) =>
  a.length === b.length && a.every((key, index) => Object.is(key, b[index]))

/**
 * Keeps a chart's failure inside the chart (S2.8a review): the page's
 * figures and navigation stay usable. Suspense covers loading, not failure.
 */
export class ChartErrorBoundary extends Component<
  ChartErrorBoundaryProps,
  ChartErrorBoundaryState
> {
  constructor(props: ChartErrorBoundaryProps) {
    super(props)
    this.state = { failure: null, resetKeys: props.resetKeys }
  }

  static getDerivedStateFromError(error: unknown): Partial<ChartErrorBoundaryState> {
    return { failure: error instanceof ChartLoadError ? 'load' : 'draw' }
  }

  static getDerivedStateFromProps(
    props: ChartErrorBoundaryProps,
    state: ChartErrorBoundaryState,
  ): Partial<ChartErrorBoundaryState> | null {
    if (sameKeys(props.resetKeys, state.resetKeys)) return null
    return {
      resetKeys: props.resetKeys,
      failure: state.failure === 'load' ? 'load' : null,
    }
  }

  render() {
    const { failure } = this.state
    return failure ? this.props.fallback(failure) : this.props.children
  }
}
