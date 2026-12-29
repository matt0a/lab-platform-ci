import { CHART_FONT_FAMILY, CHART_FONT_SIZE, CHART_PALETTE, CHART_TOKENS } from './chartTokens'

/*
 * The one ECharts theme (ui-standards "Charts"): palette 1–6, Public Sans at
 * 12px, light grid lines in --border-subtle, axis lines in --border-strong,
 * axis text in --muted, a plain bordered tooltip. No gradients, no shadows,
 * no smoothing, square bar ends. Registered once by the EChart wrapper.
 */

export const CHART_THEME_NAME = 'nphrl'

const axisText = { color: CHART_TOKENS.muted, fontSize: CHART_FONT_SIZE }

const axis = {
  axisLine: { show: true, lineStyle: { color: CHART_TOKENS.borderStrong, width: 1 } },
  axisTick: { show: true, lineStyle: { color: CHART_TOKENS.borderStrong, width: 1 } },
  axisLabel: { ...axisText },
  splitLine: { show: false, lineStyle: { color: CHART_TOKENS.borderSubtle, width: 1 } },
  splitArea: { show: false },
  nameTextStyle: { ...axisText },
}

/** Value axes: no axis line, light horizontal grid lines. */
const valueAxis = {
  ...axis,
  axisLine: { show: false },
  axisTick: { show: false },
  splitLine: { show: true, lineStyle: { color: CHART_TOKENS.borderSubtle, width: 1 } },
}

export const chartTheme = {
  color: [...CHART_PALETTE],
  backgroundColor: CHART_TOKENS.surface,
  textStyle: {
    fontFamily: CHART_FONT_FAMILY,
    fontSize: CHART_FONT_SIZE,
    color: CHART_TOKENS.text,
  },
  legend: {
    textStyle: { color: CHART_TOKENS.text, fontSize: CHART_FONT_SIZE },
    itemGap: 16,
    itemWidth: 24,
    itemHeight: 12,
    // The legend box is invisible; give it token colours rather than ECharts' own.
    backgroundColor: CHART_TOKENS.surface,
    borderColor: CHART_TOKENS.surface,
    borderWidth: 0,
    inactiveColor: CHART_TOKENS.border,
    // A legend explains; it never hides series (mouse-only, and greyed entries fail contrast).
    selectedMode: false,
  },
  tooltip: {
    // The tooltip jumps to the hovered point; no sliding animation.
    transitionDuration: 0,
    backgroundColor: CHART_TOKENS.surface,
    borderColor: CHART_TOKENS.border,
    borderWidth: 1,
    padding: [8, 12],
    textStyle: {
      color: CHART_TOKENS.text,
      fontSize: CHART_FONT_SIZE,
      fontFamily: CHART_FONT_FAMILY,
    },
    // ECharts adds its own drop shadow to tooltips; ours is a plain bordered box.
    extraCssText: 'box-shadow: none; border-radius: 4px; font-variant-numeric: tabular-nums;',
    axisPointer: {
      lineStyle: { color: CHART_TOKENS.borderStrong, width: 1 },
      crossStyle: { color: CHART_TOKENS.borderStrong, width: 1 },
    },
  },
  categoryAxis: axis,
  valueAxis,
  timeAxis: axis,
  line: {
    smooth: false,
    symbol: 'circle',
    symbolSize: 6,
    lineStyle: { width: 2 },
  },
  bar: {
    itemStyle: { borderRadius: 0 },
  },
}
