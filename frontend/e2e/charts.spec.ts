import { type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'

/*
 * Rendered checks for the chart components on the development-only showcase
 * (/dev/components, S2.7). Tagged @dev: they run only in the `dev-showcase`
 * project against a dev server (E2E_DEV_SHOWCASE=1, see e2e/README.md),
 * because production builds answer that page with "not found". jsdom has no
 * layout, so clipping, legend behaviour and text contrast are checked here.
 */

const VIEWPORTS = [
  { width: 1366, height: 768 },
  { width: 1920, height: 1080 },
] as const

async function openCharts(page: Page) {
  await page.goto('/dev/components')
  await expect(page.getByRole('heading', { level: 2, name: 'Charts' })).toBeVisible()
  await page.evaluate(() => document.fonts.ready)
  await page.waitForFunction(() => {
    const charts = Array.from(document.querySelectorAll('[data-slot="chart"] [role="img"]'))
    return charts.length > 0 && charts.every((el) => el.getAttribute('data-ready') === 'true')
  })
}

test.describe('chart showcase', { tag: '@dev' }, () => {
  for (const viewport of VIEWPORTS) {
    test.describe(`at ${viewport.width}×${viewport.height}`, () => {
      test.use({ viewport })

      test('draws every text inside the chart, with no banned styles and a clean console', async ({
        page,
      }) => {
        const consoleProblems: string[] = []
        page.on('console', (message) => {
          if (message.type() === 'error' || message.type() === 'warning') {
            consoleProblems.push(message.text())
          }
        })
        page.on('pageerror', (error) => consoleProblems.push(error.message))

        await openCharts(page)

        // No SVG text may start left of (or end right of) its chart drawing:
        // tick labels drawn with tabular numerals are wider than ECharts measures.
        const clipped = await page.evaluate(() => {
          const problems: string[] = []
          for (const figure of Array.from(document.querySelectorAll('[data-slot="chart"]'))) {
            const title = figure.querySelector('h2, h3')?.textContent ?? '?'
            const svg = figure.querySelector('[role="img"] svg')
            if (!svg) {
              problems.push(`${title}: no SVG`)
              continue
            }
            const box = svg.getBoundingClientRect()
            for (const text of Array.from(svg.querySelectorAll('text'))) {
              const r = text.getBoundingClientRect()
              if (r.width === 0 || !text.textContent?.trim()) continue
              const left = r.left - box.left
              const right = box.right - r.right
              if (left < 0 || right < 0) {
                problems.push(
                  `${title}: "${text.textContent}" left ${left.toFixed(1)}px, right ${right.toFixed(1)}px`,
                )
              }
            }
          }
          return problems
        })
        expect(clipped).toEqual([])
        expect(await findBannedRenderedStyles(page)).toEqual([])
        expect(consoleProblems).toEqual([])
      })
    })
  }

  test('every chart text is fully opaque with at least 4.5:1 contrast on the surface', async ({
    page,
  }) => {
    await openCharts(page)
    const problems = await page.evaluate(() => {
      const parse = (colour: string): [number, number, number] | null => {
        const probe = document.createElement('span')
        probe.style.color = colour
        document.body.append(probe)
        const rgb = getComputedStyle(probe).color.match(/\d+(\.\d+)?/g)
        probe.remove()
        return rgb ? [Number(rgb[0]), Number(rgb[1]), Number(rgb[2])] : null
      }
      const luminance = ([r, g, b]: [number, number, number]) => {
        const channel = (c: number) => {
          const s = c / 255
          return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4
        }
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
      }
      const contrast = (a: [number, number, number], b: [number, number, number]) => {
        const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x)
        return (hi + 0.05) / (lo + 0.05)
      }
      const surface = parse(
        getComputedStyle(document.documentElement).getPropertyValue('--surface'),
      )!

      const found: string[] = []
      for (const figure of Array.from(document.querySelectorAll('[data-slot="chart"]'))) {
        const title = figure.querySelector('h2, h3')?.textContent ?? '?'
        const svg = figure.querySelector('[role="img"] svg')
        if (!svg) continue
        for (const text of Array.from(svg.querySelectorAll('text'))) {
          if (!text.textContent?.trim()) continue
          // Multiply opacity and fill-opacity from the text up to the SVG root.
          let opacity = 1
          for (
            let el: Element | null = text;
            el && el !== svg.parentElement;
            el = el.parentElement
          ) {
            const style = getComputedStyle(el)
            opacity *= Number(style.opacity)
            if (el === text) opacity *= Number(style.fillOpacity)
            const fillOpacityAttr = el.getAttribute('fill-opacity')
            if (el !== text && fillOpacityAttr != null) opacity *= Number(fillOpacityAttr)
          }
          const fill = parse(getComputedStyle(text).fill)
          const ratio = fill ? contrast(fill, surface) : 0
          if (opacity < 0.999 || ratio < 4.5) {
            found.push(
              `${title}: "${text.textContent}" opacity ${opacity.toFixed(2)}, contrast ${ratio.toFixed(2)}:1`,
            )
          }
        }
      }
      return found
    })
    expect(problems).toEqual([])
  })

  test('a legend explains the chart; clicking an entry hides nothing', async ({ page }) => {
    await openCharts(page)
    const figure = page.getByRole('figure', { name: 'Glucose level 2 QC, Levey-Jennings' })
    const rejectMarkers = figure.locator('svg path[fill="#b42318"]')
    const before = await rejectMarkers.count()
    expect(before).toBeGreaterThan(0)

    await figure.locator('svg text', { hasText: 'Reject rule' }).click()
    await page.waitForTimeout(300)

    expect(await rejectMarkers.count()).toBe(before)
    // Legend text keeps its colour (no greyed-out "inactive" entry).
    await expect(figure.locator('svg text', { hasText: 'Reject rule' })).toHaveAttribute(
      'fill',
      '#1b1f23',
    )
  })

  test('each data table toggle has a unique name', async ({ page }) => {
    await openCharts(page)
    const names = await page
      .getByRole('button', { name: /^Show data table: / })
      .evaluateAll((buttons) => buttons.map((b) => b.getAttribute('aria-label')))
    expect(names.length).toBeGreaterThan(0)
    expect(new Set(names).size).toBe(names.length)
  })
})
