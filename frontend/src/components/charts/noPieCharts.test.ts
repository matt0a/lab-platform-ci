// @vitest-environment node
// ui-standards: no pie or donut charts for comparisons, and charts only through EChart.
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

const srcDir = fileURLToPath(new URL('../..', import.meta.url))

const sources = readdirSync(srcDir, { recursive: true, encoding: 'utf8' })
  .map((file) => file.replaceAll('\\', '/'))
  .filter((file) => /\.(ts|tsx)$/.test(file) && !/\.test\.(ts|tsx)$/.test(file))
  .filter((file) => !file.endsWith('.d.ts') && file !== 'routeTree.gen.ts')

describe('chart sources', () => {
  it('finds the chart sources', () => {
    expect(sources).toEqual(expect.arrayContaining(['components/charts/EChart.tsx']))
  })

  it.each(sources)('%s has no pie or donut series', (file) => {
    const text = readFileSync(join(srcDir, file), 'utf8')
    expect(text).not.toMatch(/PieChart|type:\s*['"]pie['"]/)
  })

  it.each(sources.filter((file) => file !== 'components/charts/EChart.tsx'))(
    '%s does not call ECharts directly (only the EChart wrapper does)',
    (file) => {
      const text = readFileSync(join(srcDir, file), 'utf8')
      // Type-only imports (option types for the builders) are fine.
      expect(text).not.toMatch(/^import (?!type )[^\n]*from 'echarts/m)
      expect(text).not.toMatch(/echarts\.init|echarts-for-react/)
    },
  )
})
