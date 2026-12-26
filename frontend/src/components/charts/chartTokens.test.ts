// @vitest-environment node
// The chart colours are copies of styles/tokens.css; fail if they drift.
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

import {
  BAND_OPACITY,
  CHART_ANIMATION_MS,
  CHART_FONT_FAMILY,
  CHART_PALETTE,
  CHART_TOKEN_VARIABLES,
  CHART_TOKENS,
  PREVIOUS_PERIOD_COLOUR,
} from './chartTokens'

const tokensCss = readFileSync(
  fileURLToPath(new URL('../../styles/tokens.css', import.meta.url)),
  'utf8',
)

function declared(name: string): string | undefined {
  const escaped = name.replace(/[-/\\^$*+?.()|[\]{}]/g, '\\$&')
  return new RegExp(`(?:^|[\\s;{])${escaped}\\s*:\\s*([^;]+);`, 'm').exec(tokensCss)?.[1]?.trim()
}

describe('chart tokens', () => {
  it.each(CHART_PALETTE.map((hex, index) => [index + 1, hex]))(
    'palette %d (%s) equals --chart-N in tokens.css',
    (n, hex) => {
      expect(declared(`--chart-${n}`)?.toLowerCase()).toBe(hex)
    },
  )

  it.each(Object.entries(CHART_TOKENS))('%s (%s) equals its tokens.css variable', (key, hex) => {
    const variable = CHART_TOKEN_VARIABLES[key as keyof typeof CHART_TOKENS]
    expect(declared(variable)?.toLowerCase()).toBe(hex)
  })

  it('uses palette 6 for the previous period and 15% bands', () => {
    expect(PREVIOUS_PERIOD_COLOUR).toBe('#5e6a71')
    expect(BAND_OPACITY).toBe(0.15)
  })

  it('uses the design font and 150 ms transitions', () => {
    expect(CHART_FONT_FAMILY).toBe(declared('--font-sans'))
    expect(CHART_ANIMATION_MS).toBe(150)
  })
})
