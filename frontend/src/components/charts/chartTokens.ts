/*
 * Colour and type values for ECharts. ECharts draws SVG attributes and works
 * out hover colours itself, so it needs real colour values, not CSS
 * variables. These are copies of styles/tokens.css (ui-standards reference.md);
 * chartTokens.test.ts fails if any of them drifts from tokens.css.
 */

/** Chart palette 1–6 (Okabe-Ito based, all >= 3:1 on white). 6 is the previous period. */
export const CHART_PALETTE = [
  '#0072b2',
  '#d55e00',
  '#009e73',
  '#cc79a7',
  '#b8860b',
  '#5e6a71',
] as const

/** Token colours used by charts: text, axes, grid lines and QC limit lines. */
export const CHART_TOKENS = {
  text: '#1b1f23',
  muted: '#57606a',
  border: '#c9ced4',
  borderStrong: '#8c959f',
  borderSubtle: '#e5e8eb',
  surface: '#ffffff',
  warning: '#8a5c00',
  error: '#b42318',
} as const

/** The CSS variable each chart colour copies, for the drift test. */
export const CHART_TOKEN_VARIABLES: Readonly<Record<keyof typeof CHART_TOKENS, string>> = {
  text: '--text',
  muted: '--muted',
  border: '--border',
  borderStrong: '--border-strong',
  borderSubtle: '--border-subtle',
  surface: '--surface',
  warning: '--warning',
  error: '--error',
}

/** Previous-period comparison series: palette 6, dashed. */
export const PREVIOUS_PERIOD_COLOUR = CHART_PALETTE[5]

/** Confidence bands: the series colour at 15% opacity, no border. */
export const BAND_OPACITY = 0.15

export const CHART_FONT_FAMILY = "'Public Sans Variable', 'Public Sans', Arial, sans-serif"

/** Axis ticks, labels, legend and tooltip text: --text-xs (12px). */
export const CHART_FONT_SIZE = 12

/** State-change transitions only: 150 ms (none under prefers-reduced-motion). */
export const CHART_ANIMATION_MS = 150
