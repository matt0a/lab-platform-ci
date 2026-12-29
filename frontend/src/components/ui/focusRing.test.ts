import { readdirSync, readFileSync, statSync } from 'node:fs'
import { dirname, join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'

import { describe, expect, it } from 'vitest'

/*
 * One focus ring everywhere (S3.6, from the S3b.15 browser review: "focus ring
 * colour differs between controls"): every outline a control draws on focus
 * takes the focus token (`outline-focus`, --focus), never the current text
 * colour (Tailwind's outline width alone) or another colour such as the
 * primary teal. A source check, line by line (class strings sit on one line),
 * so a new control cannot slip back.
 */

const SRC = join(dirname(fileURLToPath(import.meta.url)), '..', '..')

function sources(folder: string): string[] {
  return readdirSync(folder).flatMap((name) => {
    const path = join(folder, name)
    if (statSync(path).isDirectory()) return sources(path)
    return /\.(ts|tsx)$/.test(name) && !/\.test\.(ts|tsx)$/.test(name) ? [path] : []
  })
}

/** A focus variant's outline utility: "focus-visible:outline-2", "[&:focus-within]:outline-focus". */
const FOCUS_OUTLINE = /[^\s'"`]*focus[^\s'"`]*:-?outline-[a-z0-9-]+/g
const FOCUS_RING = /[^\s'"`]*focus[^\s'"`]*:ring-[a-z0-9-]+/g

/** The problems of one line of source. */
function focusRingProblems(line: string): string[] {
  const outlines = line.match(FOCUS_OUTLINE) ?? []
  const drawn = outlines.filter((utility) => !/:-?outline-(none|offset-|hidden)/.test(utility))
  const coloured = drawn.filter((utility) => !/:outline-\d+$/.test(utility))
  const problems = coloured
    .filter((utility) => !utility.endsWith(':outline-focus'))
    .map((utility) => `${utility} (not the focus token)`)
  if (drawn.length > 0 && coloured.length === 0) {
    problems.push(`${drawn.join(' ')} with no colour (draws in the text colour)`)
  }
  for (const ring of line.match(FOCUS_RING) ?? []) {
    problems.push(`${ring} (use the outline with the focus token)`)
  }
  return problems
}

describe('focus rings use the focus token (S3.6)', () => {
  const files = sources(SRC)

  it('the check finds a wrong colour, a missing colour and a ring utility', () => {
    expect(focusRingProblems("'focus-visible:outline-2 focus-visible:outline-focus'")).toEqual([])
    expect(focusRingProblems("'focus-visible:outline-2 focus-visible:outline-primary'")).toEqual([
      'focus-visible:outline-primary (not the focus token)',
    ])
    expect(focusRingProblems("'focus-visible:outline-2 focus-visible:outline-offset-2'")).toEqual([
      'focus-visible:outline-2 with no colour (draws in the text colour)',
    ])
    expect(focusRingProblems("'focus:ring-2 focus:ring-primary'")).toHaveLength(2)
    expect(focusRingProblems("'focus-visible:outline-none'")).toEqual([])
  })

  it('every focus outline in the app names the focus token', () => {
    expect(files.length).toBeGreaterThan(50)
    let checked = 0
    const problems: string[] = []
    for (const file of files) {
      const where = relative(SRC, file).replace(/\\/g, '/')
      readFileSync(file, 'utf8')
        .split('\n')
        .forEach((line, index) => {
          if ((line.match(FOCUS_OUTLINE) ?? []).length > 0) checked++
          for (const problem of focusRingProblems(line)) {
            problems.push(`${where}:${index + 1}: ${problem}`)
          }
        })
    }
    expect(checked).toBeGreaterThan(10)
    expect(problems).toEqual([])
  })
})

/*
 * No colour flash on focus (S3.6, polish batch 3 browser review): Tailwind v4's
 * `transition-colors` (and `transition`) include outline-color, so a control whose outline
 * colour changed on focus faded for 150 ms from its text colour (teal or white) to the focus
 * blue. Every element therefore has the focus colour as its outline colour at rest too (the
 * base layer of index.css), and no class sets another outline colour outside a focus state.
 * jsdom applies neither Tailwind's layers nor transitions, so these are source checks; in a
 * browser: focus a control by keyboard and read getComputedStyle(el).outlineColor on the
 * first animation frame: it equals the --focus colour.
 */

const INDEX_CSS = join(SRC, 'index.css')

/** The declarations of the base layer's universal rule (`* { ... }`), comments removed. */
function universalBaseRule(css: string): string | null {
  const plain = css.replace(/\/\*[\s\S]*?\*\//g, '')
  const base = plain.indexOf('@layer base')
  if (base < 0) return null
  return /(?:^|[{}])\s*\*\s*\{([^}]*)\}/.exec(plain.slice(base + '@layer base'.length))?.[1] ?? null
}

/** Outline utilities that set no colour: width, style, offset, none, hidden. */
const NO_COLOUR = /^-?outline(-(none|hidden|solid|dashed|dotted|double|\d+|offset-[a-z0-9-]+))?$/

/** Outline colour utilities of one line that apply outside a focus state. */
function restingOutlineColours(line: string): string[] {
  return (line.match(/[^\s'"`]*outline-[a-z0-9-]+/g) ?? []).filter((utility) => {
    const cut = utility.lastIndexOf(':')
    const variants = cut < 0 ? '' : utility.slice(0, cut)
    return !variants.includes('focus') && !NO_COLOUR.test(utility.slice(cut + 1))
  })
}

describe('the focus ring appears in the focus colour on its first frame (S3.6)', () => {
  it('every element has the focus colour as its outline colour at rest', () => {
    const rule = universalBaseRule(readFileSync(INDEX_CSS, 'utf8'))
    expect(rule).not.toBeNull()
    expect(rule).toMatch(/(^|;)\s*outline-color:\s*var\(--focus\)\s*(;|$)/)
    // A colour only: no outline is drawn at rest.
    expect(rule).not.toMatch(/outline(-style|-width)?\s*:/)
  })

  it('the check finds an outline colour set outside a focus state', () => {
    expect(restingOutlineColours("'focus-visible:outline-2 focus-visible:outline-focus'")).toEqual(
      [],
    )
    expect(restingOutlineColours("'[&[type=date]:focus-within]:outline-focus'")).toEqual([])
    expect(restingOutlineColours("'outline-none -outline-offset-2 outline-2'")).toEqual([])
    expect(restingOutlineColours("'outline-primary hover:outline-text'")).toEqual([
      'outline-primary',
      'hover:outline-text',
    ])
  })

  it('no class sets an outline colour outside a focus state', () => {
    const problems: string[] = []
    for (const file of sources(SRC)) {
      const where = relative(SRC, file).replace(/\\/g, '/')
      readFileSync(file, 'utf8')
        .split('\n')
        .forEach((line, index) => {
          for (const utility of restingOutlineColours(line)) {
            problems.push(`${where}:${index + 1}: ${utility}`)
          }
        })
    }
    expect(problems).toEqual([])
  })
})
