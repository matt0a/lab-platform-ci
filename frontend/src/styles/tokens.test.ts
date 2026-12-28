// @vitest-environment node
// File-content checks on our CSS sources; no DOM needed.
import { readdirSync, readFileSync } from 'node:fs'
import { join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

const srcDir = fileURLToPath(new URL('..', import.meta.url))
const read = (file: string) => readFileSync(join(srcDir, file), 'utf8')

const tokensCss = read('styles/tokens.css')
const indexCss = read('index.css')

// Every CSS source file we own under src/ (vendor CSS in node_modules is not ours).
const cssSources: Record<string, string> = Object.fromEntries(
  readdirSync(srcDir, { recursive: true, encoding: 'utf8' })
    .filter((file) => file.endsWith('.css'))
    .map((file) => [relative(srcDir, join(srcDir, file)).replaceAll('\\', '/'), read(file)]),
)

/** Colour tokens from .claude/skills/ui-standards/reference.md. */
const colourTokens: Record<string, string> = {
  '--primary': '#0f4c5c',
  '--primary-hover': '#0b3b47',
  '--primary-subtle': '#e7f0f2',
  '--on-primary': '#ffffff',
  '--text': '#1b1f23',
  '--muted': '#57606a',
  '--border': '#c9ced4',
  '--border-strong': '#8c959f',
  '--border-subtle': '#e5e8eb',
  '--surface': '#ffffff',
  '--subtle': '#f5f6f7',
  '--focus': '#1f6feb',
  '--success': '#176f30',
  '--success-bg': '#e6f4ea',
  '--warning': '#8a5c00',
  '--warning-bg': '#fff4d6',
  '--error': '#b42318',
  '--error-bg': '#fdecea',
  '--info': '#0b5cad',
  '--info-bg': '#e8f1fb',
  '--chart-1': '#0072b2',
  '--chart-2': '#d55e00',
  '--chart-3': '#009e73',
  '--chart-4': '#cc79a7',
  '--chart-5': '#b8860b',
  '--chart-6': '#5e6a71',
}

function declaredValue(css: string, name: string): string | undefined {
  const escaped = name.replace(/[-/\\^$*+?.()|[\]{}]/g, '\\$&')
  const match = new RegExp(`(?:^|[\\s;{])${escaped}\\s*:\\s*([^;]+);`, 'm').exec(css)
  return match?.[1]?.trim()
}

/** Strip comments so prose explaining a ban does not count as a use. */
function withoutComments(css: string): string {
  return css.replace(/\/\*[\s\S]*?\*\//g, '')
}

describe('design tokens', () => {
  it('defines the primary colour as deep teal #0f4c5c', () => {
    expect(declaredValue(tokensCss, '--primary')).toBe('#0f4c5c')
  })

  it.each(Object.entries(colourTokens))('defines %s as %s', (name, hex) => {
    expect(declaredValue(tokensCss, name)?.toLowerCase()).toBe(hex)
  })

  it('uses Public Sans with an Arial metric fallback and no other design font', () => {
    expect(declaredValue(tokensCss, '--font-sans')).toBe(
      "'Public Sans Variable', 'Public Sans', Arial, sans-serif",
    )
    expect(indexCss).toContain("@import '@fontsource-variable/public-sans'")
    expect(withoutComments(indexCss)).not.toMatch(/geist|inter|roboto|system-ui|fonts\.googleapis/i)
  })

  it('keeps every radius at or below 6px', () => {
    expect(declaredValue(tokensCss, '--radius-sm')).toBe('2px')
    expect(declaredValue(tokensCss, '--radius')).toBe('4px')
    const pxRadii = [...tokensCss.matchAll(/--radius[\w-]*\s*:\s*(\d+(?:\.\d+)?)px/g)].map((m) =>
      Number(m[1]),
    )
    expect(pxRadii.length).toBeGreaterThan(0)
    for (const radius of pxRadii) expect(radius).toBeLessThanOrEqual(6)
  })

  it('sets tabular numerals on body and honours reduced motion', () => {
    expect(indexCss).toMatch(/body\s*{[^}]*font-variant-numeric:\s*tabular-nums/)
    expect(indexCss).toMatch(/@media \(prefers-reduced-motion: reduce\)/)
  })

  it('points the shadcn variables at our tokens', () => {
    expect(declaredValue(indexCss, '--background')).toBe('var(--surface)')
    expect(declaredValue(indexCss, '--foreground')).toBe('var(--text)')
    expect(declaredValue(indexCss, '--primary-foreground')).toBe('var(--on-primary)')
    expect(declaredValue(indexCss, '--destructive')).toBe('var(--error)')
    expect(declaredValue(indexCss, '--ring')).toBe('var(--focus)')
    expect(declaredValue(indexCss, '--input')).toBe('var(--border-strong)')
  })
})

describe('CSS sources', () => {
  const entries = Object.entries(cssSources)

  it('finds the CSS sources to check', () => {
    expect(entries.map(([file]) => file)).toEqual(
      expect.arrayContaining(['index.css', 'styles/tokens.css']),
    )
  })

  it.each(entries)('%s has no gradients, blur or glass effects', (_file, css) => {
    const code = withoutComments(css)
    expect(code).not.toMatch(/gradient\s*\(/i)
    expect(code).not.toMatch(/backdrop-filter/i)
    expect(code).not.toMatch(/filter\s*:\s*blur/i)
  })

  it.each(entries)('%s has no shadcn default palette or dark theme', (_file, css) => {
    const code = withoutComments(css)
    expect(code).not.toMatch(/oklch\(/i)
    expect(code).not.toMatch(/\b(zinc|slate|neutral|stone|gray)-\d{2,3}\b/)
    expect(code).not.toMatch(/^\s*\.dark\s*{/m)
  })
})
