import { spawnSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { afterEach, describe, expect, it } from 'vitest'

/*
 * The check `npm run build` runs on the built stylesheet (plan M1.1, C40), tested on
 * stylesheets written here: it passes only when `.scrollbar-gutter-stable` has a rule with
 * `scrollbar-gutter: stable`, and fails without a build.
 */

const SCRIPT = join(
  dirname(fileURLToPath(import.meta.url)),
  '..',
  '..',
  'scripts',
  'check-built-css.mjs',
)

const folders: string[] = []
afterEach(() => {
  for (const folder of folders.splice(0)) rmSync(folder, { recursive: true, force: true })
})

/** A dist folder holding these stylesheets (none: no assets folder at all). */
function dist(stylesheets?: Record<string, string>): string {
  const folder = mkdtempSync(join(tmpdir(), 'check-built-css-'))
  folders.push(folder)
  if (stylesheets) {
    mkdirSync(join(folder, 'assets'))
    for (const [name, css] of Object.entries(stylesheets)) {
      writeFileSync(join(folder, 'assets', name), css)
    }
  }
  return folder
}

function run(folder: string) {
  const result = spawnSync(process.execPath, [SCRIPT, folder], { encoding: 'utf8' })
  return { status: result.status, output: `${result.stdout}${result.stderr}` }
}

describe('check-built-css (M1.1)', () => {
  it('passes a minified build with the rule, inside a layer and in a second stylesheet', () => {
    const folder = dist({
      'index-a1.css': '@layer base{*{outline-color:var(--focus)}}',
      'index-b2.css':
        '@layer utilities{.relative{position:relative}.scrollbar-gutter-stable{scrollbar-gutter:stable}}',
    })
    expect(run(folder)).toEqual({
      status: 0,
      output: expect.stringContaining('1 required rule(s) found in 2 stylesheet(s)'),
    })
  })

  it('passes a rule the minifier shares with another selector', () => {
    const folder = dist({ 'index.css': '.a,.scrollbar-gutter-stable,.b{scrollbar-gutter: stable}' })
    expect(run(folder).status).toBe(0)
  })

  it.each([
    ['the class is missing', '.relative{position:relative}'],
    ['the class sets something else', '.scrollbar-gutter-stable{scrollbar-gutter:auto}'],
    ['only a longer class has it', '.scrollbar-gutter-stable-x{scrollbar-gutter:stable}'],
    ['another class has it', '.x{scrollbar-gutter:stable}.scrollbar-gutter-stable{}'],
  ])('fails when %s', (_case, css) => {
    const result = run(dist({ 'index.css': css }))
    expect(result.status).toBe(1)
    expect(result.output).toContain('.scrollbar-gutter-stable has no rule')
  })

  it('fails without a build, and with no stylesheet in it', () => {
    expect(run(dist())).toEqual({ status: 1, output: expect.stringContaining('Run "vite build"') })
    expect(run(dist({}))).toEqual({
      status: 1,
      output: expect.stringContaining('no stylesheet'),
    })
  })
})
