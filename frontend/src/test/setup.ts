import '@testing-library/jest-dom/vitest'
import { cleanup, configure } from '@testing-library/react'
import { afterEach } from 'vitest'

// findBy*/waitFor give up after 1 s by default. The first render of a lazily loaded
// route can take longer than that on a loaded machine (seen as an intermittent
// "Unable to find heading Results" in ResultsPage.test.tsx while backend tests ran).
// A longer wait only tolerates slowness: every assertion is unchanged, and a wrong
// or missing element still fails, just later. 3 s is the limit per wait; each whole
// test is still bound by Vitest's 5 s timeout, so several slow waits fail the test.
configure({ asyncUtilTimeout: 3000 })

// jsdom has no layout, so window.scrollTo only logs "Not implemented". The router's
// scroll restoration calls it on every navigation; make it a silent no-op in tests.
if (typeof window !== 'undefined') {
  window.scrollTo = () => {}

  // jsdom has no canvas either: getContext logs "Not implemented". ECharts (SVG
  // renderer) only uses a 2D context to measure text and falls back to an
  // estimate when there is none, so report "no context" quietly.
  HTMLCanvasElement.prototype.getContext = (() =>
    null) as unknown as HTMLCanvasElement['getContext']
}

// Vitest globals are off, so Testing Library cannot register its own cleanup.
afterEach(() => {
  cleanup()
})
