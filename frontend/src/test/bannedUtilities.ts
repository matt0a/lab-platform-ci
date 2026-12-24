/**
 * Tailwind utilities the NPHRL UI must never use. This is the single list; the
 * source scan in bannedUtilities.test.ts applies it to every .ts/.tsx file.
 * Source of the rules: .claude/skills/ui-standards/SKILL.md ("Banned") and
 * reference.md (radius 2-4px, shadow only on overlays, light theme only, no
 * decorative animation). Change the skill first, then this list.
 */
interface BannedRule {
  reason: string
  /** Tested against the utility with its variants (`hover:`, `md:`) removed. */
  test: (utility: string) => boolean
}

const MAX_RADIUS_PX = 6

/** Arbitrary radius such as `rounded-[8px]` or `rounded-t-[0.5rem]`: true when above the cap. */
function arbitraryRadiusTooLarge(utility: string): boolean {
  const match = /^rounded(?:-[a-z]{1,2})?-\[(\d*\.?\d+)(px|rem|em)?\]$/.exec(utility)
  if (!match) return false
  const value = Number(match[1])
  const px = match[2] === 'rem' || match[2] === 'em' ? value * 16 : value
  return px > MAX_RADIUS_PX
}

export const BANNED_RULES: readonly BannedRule[] = [
  {
    reason: 'gradient',
    test: (u) => /^bg-(linear|radial|conic|gradient)(-|$)/.test(u) || /gradient\(/.test(u),
  },
  { reason: 'gradient colour stop', test: (u) => /^(from|via|to)-/.test(u) },
  { reason: 'backdrop filter (glass effect)', test: (u) => /^backdrop-/.test(u) },
  { reason: 'blur', test: (u) => /^blur(-|$)/.test(u) },
  { reason: 'drop shadow', test: (u) => /^drop-shadow(-|$)/.test(u) },
  {
    reason: 'shadow other than the overlay token',
    test: (u) =>
      /^(inset-|text-)?shadow(-|$)/.test(u) && u !== 'shadow-overlay' && u !== 'shadow-none',
  },
  {
    // Named scale: only rounded, -sm, -md (2-4px tokens). Arbitrary values: cap 6px.
    reason: 'radius above the 2-4px tokens',
    test: (u) =>
      /^rounded(-[a-z]{1,2})?-(lg|xl|2xl|3xl|4xl|full)$/.test(u) || arbitraryRadiusTooLarge(u),
  },
  { reason: 'animation', test: (u) => /^animate-/.test(u) && u !== 'animate-none' },
  {
    reason: 'arbitrary property with a banned effect',
    test: (u) =>
      u.startsWith('[') && /(gradient|shadow|blur|backdrop|filter|border-radius|animation)/.test(u),
  },
]

/** Variants that are banned whatever the utility (light theme only). */
const BANNED_VARIANTS: Readonly<Record<string, string>> = {
  dark: 'dark mode variant',
}

/** Split `hover:md:bg-x` into variants and utility, ignoring colons inside `[...]`. */
function splitVariants(token: string): { variants: string[]; utility: string } {
  const parts: string[] = []
  let depth = 0
  let current = ''
  for (const char of token) {
    if (char === '[' || char === '(') depth++
    if (char === ']' || char === ')') depth = Math.max(0, depth - 1)
    if (char === ':' && depth === 0) {
      parts.push(current)
      current = ''
    } else {
      current += char
    }
  }
  const utility = current.replace(/^!|!$/g, '').replace(/^-/, '')
  return { variants: parts, utility }
}

export interface BannedUse {
  token: string
  reason: string
}

/** Return every banned utility in a whitespace-separated class string. */
export function findBannedUtilities(classes: string): BannedUse[] {
  const found: BannedUse[] = []
  for (const token of classes.split(/\s+/).filter(Boolean)) {
    const { variants, utility } = splitVariants(token)
    const variant = variants.find((v) => v in BANNED_VARIANTS)
    if (variant) {
      found.push({ token, reason: BANNED_VARIANTS[variant] })
      continue
    }
    const rule = BANNED_RULES.find((r) => r.test(utility))
    if (rule) found.push({ token, reason: rule.reason })
  }
  return found
}
