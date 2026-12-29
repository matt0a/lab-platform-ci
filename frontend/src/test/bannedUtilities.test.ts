// @vitest-environment node
// Static check: no banned Tailwind utility (ui-standards) appears in any source string.
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import ts from 'typescript'
import { describe, expect, it } from 'vitest'

import { findBannedUtilities } from './bannedUtilities'

const srcDir = fileURLToPath(new URL('..', import.meta.url))

const sourceFiles = readdirSync(srcDir, { recursive: true, encoding: 'utf8' })
  .map((file) => file.replaceAll('\\', '/'))
  .filter((file) => /\.(ts|tsx)$/.test(file))
  .filter((file) => !/\.test\.(ts|tsx)$/.test(file))
  .filter((file) => !file.endsWith('.d.ts'))
  .filter((file) => file !== 'routeTree.gen.ts')
  .filter((file) => file !== 'test/bannedUtilities.ts')

/** Text of every string and template literal in a file (comments are not literals). */
function stringLiterals(file: string): string[] {
  const text = readFileSync(join(srcDir, file), 'utf8')
  const kind = file.endsWith('.tsx') ? ts.ScriptKind.TSX : ts.ScriptKind.TS
  const source = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, false, kind)
  const literals: string[] = []
  const visit = (node: ts.Node) => {
    if (
      ts.isStringLiteral(node) ||
      ts.isNoSubstitutionTemplateLiteral(node) ||
      ts.isTemplateHead(node) ||
      ts.isTemplateMiddle(node) ||
      ts.isTemplateTail(node)
    ) {
      literals.push(node.text)
    }
    ts.forEachChild(node, visit)
  }
  visit(source)
  return literals
}

describe('banned utility list', () => {
  it.each([
    'bg-linear-to-r',
    'bg-radial',
    'bg-conic-180',
    'bg-gradient-to-r',
    'bg-[linear-gradient(90deg,red,blue)]',
    'from-primary',
    'via-primary-hover',
    'to-primary-hover',
    'backdrop-blur-sm',
    'blur-sm',
    'blur',
    'drop-shadow-md',
    'shadow',
    'shadow-md',
    'hover:shadow-lg',
    'inset-shadow-sm',
    'text-shadow-md',
    'rounded-lg',
    'rounded-xl',
    'rounded-t-2xl',
    'rounded-full',
    'rounded-[8px]',
    'rounded-[0.5rem]',
    'animate-spin',
    'motion-safe:animate-pulse',
    'dark:bg-surface',
    'hover:dark:text-text',
    '[box-shadow:0_0_8px_red]',
    '!shadow-md',
  ])('flags %s', (token) => {
    expect(findBannedUtilities(token)).toHaveLength(1)
  })

  it.each([
    'shadow-overlay',
    'shadow-none',
    'rounded',
    'rounded-sm',
    'rounded-md',
    'rounded-none',
    'rounded-[4px]',
    'rounded-[6px]',
    'animate-none',
    'transition-colors',
    'bg-primary',
    'hover:bg-primary-hover',
    'text-on-primary',
    'border-border-strong',
    'focus-visible:outline-focus',
    '[&_svg:not([class*="size-"])]:size-4',
    'top-0',
  ])('allows %s', (token) => {
    expect(findBannedUtilities(token)).toEqual([])
  })
})

describe('source files', () => {
  it('finds the sources to scan', () => {
    expect(sourceFiles).toEqual(
      expect.arrayContaining(['features/auth/LoginPage.tsx', 'components/ui/button.tsx']),
    )
  })

  it.each(sourceFiles)('%s uses no banned utilities', (file) => {
    const banned = stringLiterals(file).flatMap((literal) =>
      findBannedUtilities(literal).map((use) => `${use.token} (${use.reason})`),
    )
    expect(banned).toEqual([])
  })
})
