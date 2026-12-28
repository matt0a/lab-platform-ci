// The built stylesheet holds the rules that the layout relies on but that no unit test can see
// (plan M1.1, C40): jsdom applies no CSS, so a class name in the markup proves nothing about
// what Tailwind emitted. Run after `vite build` (`npm run build` runs it); exits 1 if a rule is
// missing. Usage: node scripts/check-built-css.mjs [dist folder, default "dist"]
import { readdirSync, readFileSync } from 'node:fs'
import { join, resolve } from 'node:path'

/** Each class the app uses, with the declaration its built rule must hold. */
const REQUIRED = [
  {
    // AppShell's main content: the scrollbar's room is kept on a short page (S3.6).
    selector: 'scrollbar-gutter-stable',
    declaration: /scrollbar-gutter\s*:\s*stable/,
  },
]

const dist = resolve(process.argv[2] ?? 'dist')
const assets = join(dist, 'assets')

let names
try {
  names = readdirSync(assets).filter((name) => name.endsWith('.css'))
} catch {
  console.error(`check-built-css: no ${assets} folder. Run "vite build" first.`)
  process.exit(1)
}
if (names.length === 0) {
  console.error(`check-built-css: no stylesheet in ${assets}.`)
  process.exit(1)
}

const css = names.map((name) => readFileSync(join(assets, name), 'utf8')).join('\n')
const missing = REQUIRED.filter(({ selector, declaration }) => {
  // The class's own rule (it may share the rule with other selectors listed after it).
  const rule = new RegExp(`\\.${selector}(?![\\w-])[^{}]*\\{([^}]*)\\}`, 'g')
  return ![...css.matchAll(rule)].some((match) => declaration.test(match[1]))
})

if (missing.length > 0) {
  for (const { selector, declaration } of missing) {
    console.error(`check-built-css: .${selector} has no rule with ${declaration.source}.`)
  }
  process.exit(1)
}
console.log(
  `check-built-css: ${REQUIRED.length} required rule(s) found in ${names.length} stylesheet(s).`,
)
