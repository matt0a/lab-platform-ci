// @vitest-environment node
// CI guarantee (plan §2.7, review stage1-s1.7 round 2): every result-form schema the backend loads compiles in
// the exact Ajv set-up the forms use, and Ajv rejects every case the backend's strict checks must also reject.
// Reads files only; no DOM, no network.
import { readdirSync, readFileSync } from 'node:fs'
import { join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import Ajv2020 from 'ajv/dist/2020'
import addFormats from 'ajv-formats'
import { describe, expect, it } from 'vitest'

const repoRoot = fileURLToPath(new URL('../../../', import.meta.url))
const formsDir = join(repoRoot, 'backend/src/main/resources/config/forms')
const casesFile = join(
  repoRoot,
  'backend/src/test/resources/schema-conventions/ajv-strict-cases.json',
)

/** The annotation keywords (= backend ConfigContentTest.X_VOCABULARY and FormSchemaDialect.X_VOCABULARY). */
const X_VOCABULARY = [
  'x-unit',
  'x-decimals',
  'x-reference-range',
  'x-critical-range',
  'x-enum-labels',
  'x-illustrative',
  'x-item-label',
  'x-enum-groups',
  'x-eligible-groups',
  // S3b.13: the panel hints of a culture isolate's susceptibility results.
  'x-panels',
  'x-panel-exclusions',
  'x-urine-only',
  'x-breakpoints',
  'x-illustrative-panel',
]

/** The plan §2.7 set-up: Ajv 2020, all errors, strict mode, formats, our vocabulary. */
function newAjv() {
  const ajv = new Ajv2020({ allErrors: true, strict: true })
  addFormats(ajv)
  ajv.addVocabulary(X_VOCABULARY)
  return ajv
}

function readJson(file: string): unknown {
  return JSON.parse(readFileSync(file, 'utf8'))
}

const schemaFiles = readdirSync(formsDir, { recursive: true, encoding: 'utf8' })
  .filter((file) => file.endsWith('.schema.json'))
  .map((file) => relative(formsDir, join(formsDir, file)).replaceAll('\\', '/'))
  .sort()

const { cases } = readJson(casesFile) as { cases: { name: string; schema: object }[] }

describe('result-form schemas in backend config', () => {
  it('finds the demo forms (seven, plus the Microbiology culture from S3b.4)', () => {
    expect(schemaFiles.length).toBeGreaterThanOrEqual(8)
  })

  it.each(schemaFiles)('%s compiles in Ajv 2020 strict mode', (file) => {
    const schema = readJson(join(formsDir, file)) as object
    expect(() => newAjv().compile(schema)).not.toThrow()
  })
})

describe('schemas the backend must refuse (ajv-strict-cases.json)', () => {
  it('has the shared cases', () => {
    expect(cases.length).toBeGreaterThanOrEqual(15)
  })

  it.each(cases.map((c) => [c.name, c.schema] as const))(
    'Ajv strict rejects: %s',
    (_name, schema) => {
      expect(() => newAjv().compile(schema)).toThrow(
        /strict mode|unknown keyword|schema is invalid/,
      )
    },
  )
})
