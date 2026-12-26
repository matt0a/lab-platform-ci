// @vitest-environment node
// Plan §2.7 and S1.13 (tests first): the Ajv 2020 resolver against the real
// result forms and the shared fixtures the backend validates with networknt
// (backend/src/test/resources/config-fixtures, normalised per its README).
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import type { ErrorObject } from 'ajv'
import { describe, expect, it } from 'vitest'

import {
  attributeErrors,
  attributesResolver,
  compileFormSchema,
  createFormAjv,
  normaliseAjvErrors,
  validateAttributes,
  X_VOCABULARY,
} from './ajvResolver'
import { ApiError } from '@/api/problem'

import {
  buildFormModel,
  nounOf,
  toDocument,
  toFormValues,
  type AttributeValues,
  type FormModel,
} from './formModel'
import { UNKNOWN_FIELD_MESSAGE } from './fieldMessages'
import { alreadyRecordedMessage, resultRejection } from './saveErrors'

const repoRoot = fileURLToPath(new URL('../../../../', import.meta.url))
const configDir = join(repoRoot, 'backend/src/main/resources/config')
const fixturesDir = join(repoRoot, 'backend/src/test/resources/config-fixtures')

function readJson<T = unknown>(file: string): T {
  return JSON.parse(readFileSync(file, 'utf8')) as T
}

interface Manifest {
  department: string
  test: string
  formSchema: string
  fixtures: {
    file: string
    valid: boolean
    description: string
    errors?: { path: string; keyword: string }[]
  }[]
}

const manifests = readdirSync(fixturesDir, { withFileTypes: true })
  .filter((entry) => entry.isDirectory())
  .flatMap((department) =>
    readdirSync(join(fixturesDir, department.name), { withFileTypes: true })
      .filter((entry) => entry.isDirectory())
      .flatMap((test) => {
        // Version 1 in the test folder, each later version N in v<N>/ (config-fixtures README).
        const dir = join(fixturesDir, department.name, test.name)
        const versions = readdirSync(dir, { withFileTypes: true })
          .filter((entry) => entry.isDirectory() && /^v\d+$/.test(entry.name))
          .map((entry) => join(dir, entry.name))
        return [dir, ...versions]
      }),
  )
  .sort()
  .map((dir) => ({ dir, manifest: readJson<Manifest>(join(dir, 'fixtures.json')) }))

function loadForm(formSchema: string): FormModel {
  const schema = readJson(join(configDir, `${formSchema}.schema.json`))
  const ui = readJson(join(configDir, `${formSchema}.ui.json`))
  return buildFormModel(schema, ui)
}

const fixtureCases = manifests.flatMap(({ dir, manifest }) =>
  manifest.fixtures.map((fixture) => ({
    name: `${manifest.formSchema.replace('forms/', '')}/${fixture.file}`,
    formSchema: manifest.formSchema,
    document: readJson<Record<string, unknown>>(join(dir, fixture.file)),
    valid: fixture.valid,
    errors: fixture.errors ?? [],
  })),
)

const byPair = (a: { path: string; keyword: string }, b: { path: string; keyword: string }) =>
  `${a.path} ${a.keyword}`.localeCompare(`${b.path} ${b.keyword}`)

describe('Ajv set-up (plan §2.7)', () => {
  it('registers exactly the x- annotation keywords of the backend', () => {
    expect([...X_VOCABULARY]).toEqual([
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
    ])
  })

  it('finds every form version of the demo tests in the shared fixtures', () => {
    expect(manifests.map(({ manifest }) => manifest.formSchema)).toEqual([
      'forms/haem-chem/creatinine.v1',
      'forms/haem-chem/creatinine.v2',
      'forms/haem-chem/glucose.v1',
      'forms/haem-chem/haemoglobin.v1',
      'forms/haem-chem/wbc.v1',
      'forms/micro/culture.v1',
      // S3.13 U2: culture v2 (the bench worksheets' wording) next to the published v1.
      'forms/micro/culture.v2',
      // S3b.13 U1c: culture v3 (the susceptibility results).
      'forms/micro/culture.v3',
      // S2.15: dengue IgM and HIV rapid, next to the retired Dengue NS1 and HIV screen.
      'forms/serology/dengue_igm.v1',
      'forms/serology/dengue_ns1.v1',
      'forms/serology/dengue_ns1.v2',
      // S3.13 U4a3 (D107): the HIV Ag/Ab ELISA.
      'forms/serology/hiv_elisa.v1',
      'forms/serology/hiv_rapid.v1',
      'forms/serology/hiv_screen.v1',
      'forms/serology/syphilis_rpr.v1',
    ])
  })

  it('each manifest names the version of its folder', () => {
    for (const { dir, manifest } of manifests) {
      const folder = /[\\/](v\d+)$/.exec(dir)?.[1] ?? 'v1'
      expect(manifest.formSchema.endsWith(`.${folder}`), dir).toBe(true)
    }
  })

  it.each(manifests.map(({ manifest }) => manifest.formSchema))(
    '%s compiles under strict: true with the x- vocabulary',
    (formSchema) => {
      const schema = readJson<object>(join(configDir, `${formSchema}.schema.json`))
      expect(() => createFormAjv().compile(schema)).not.toThrow()
      expect(typeof compileFormSchema(schema)).toBe('function')
    },
  )

  it('is strict: an unknown keyword is refused', () => {
    expect(() =>
      createFormAjv().compile({
        type: 'object',
        properties: { value: { type: 'number', 'x-colour': 'red' } },
      }),
    ).toThrow(/strict mode|unknown keyword/)
  })

  it('reuses one compiled validator for the same published version', () => {
    const schema = readJson<object>(join(configDir, 'forms/haem-chem/glucose.v1.schema.json'))
    const copy = JSON.parse(JSON.stringify(schema)) as object
    expect(compileFormSchema(copy)).toBe(compileFormSchema(schema))
  })
})

describe('shared fixtures: accepted and rejected exactly as the backend does', () => {
  it('covers every fixture file of the demo tests', () => {
    expect(fixtureCases.length).toBeGreaterThanOrEqual(100)
  })

  it.each(manifests.map(({ manifest }) => manifest.formSchema))(
    '%s builds a form model',
    (formSchema) => {
      expect(() => loadForm(formSchema)).not.toThrow()
    },
  )

  it.each(fixtureCases)('$name', ({ formSchema, document, valid, errors }) => {
    const found = validateAttributes(loadForm(formSchema), document)
    if (valid) {
      expect(found).toEqual([])
    } else {
      expect([...found].sort(byPair)).toEqual([...errors].sort(byPair))
    }
  })

  // The form's controls hold every valid document and send it back unchanged (lists included).
  it.each(fixtureCases.filter((fixture) => fixture.valid))(
    '$name round-trips through the form controls',
    ({ formSchema, document }) => {
      const model = loadForm(formSchema)
      expect(toDocument(model, toFormValues(model, document))).toEqual(document)
    },
  )
})

describe('normaliseAjvErrors (config-fixtures README rules)', () => {
  const error = (overrides: Partial<ErrorObject>): ErrorObject => ({
    instancePath: '',
    schemaPath: '#',
    keyword: 'type',
    params: {},
    ...overrides,
  })

  it('puts required and additionalProperties errors on the property itself', () => {
    expect(
      normaliseAjvErrors([
        error({ keyword: 'required', params: { missingProperty: 'value' } }),
        error({ keyword: 'additionalProperties', params: { additionalProperty: 'extra' } }),
        error({ keyword: 'maximum', instancePath: '/value' }),
      ]),
    ).toEqual([
      { path: '/value', keyword: 'required' },
      { path: '/extra', keyword: 'additionalProperties' },
      { path: '/value', keyword: 'maximum' },
    ])
  })

  it('ignores the if summary and names a false subschema "false"', () => {
    expect(
      normaliseAjvErrors([
        error({ keyword: 'false schema', instancePath: '/titre' }),
        error({ keyword: 'if', params: { failingKeyword: 'else' } }),
      ]),
    ).toEqual([{ path: '/titre', keyword: 'false' }])
  })

  it('drops duplicates and accepts no errors at all', () => {
    expect(
      normaliseAjvErrors([
        error({ keyword: 'type', instancePath: '/value' }),
        error({ keyword: 'type', instancePath: '/value' }),
      ]),
    ).toEqual([{ path: '/value', keyword: 'type' }])
    expect(normaliseAjvErrors(null)).toEqual([])
    expect(normaliseAjvErrors(undefined)).toEqual([])
  })
})

describe('attributesResolver (React Hook Form)', () => {
  const dengue = loadForm('forms/serology/dengue_ns1.v1')
  const glucose = loadForm('forms/haem-chem/glucose.v1')
  const rpr = loadForm('forms/serology/syphilis_rpr.v1')

  async function resolve(model: FormModel, attributes: AttributeValues) {
    const resolver = attributesResolver<{ attributes: AttributeValues }>(model)
    return resolver({ attributes }, undefined, {
      fields: {},
      shouldUseNativeValidation: false,
    })
  }

  it('maps the Dengue NS1 elisa-no-index conditional requirement to index_value', async () => {
    const document = readJson<Record<string, unknown>>(
      join(fixturesDir, 'serology/dengue_ns1/elisa-no-index.json'),
    )
    const { errors } = await resolve(dengue, toFormValues(dengue, document))
    expect(Object.keys(errors)).toEqual(['attributes'])
    const attributes = errors.attributes as Record<string, { type: string; message: string }>
    expect(Object.keys(attributes)).toEqual(['index_value'])
    expect(attributes.index_value).toMatchObject({
      type: 'required',
      message: 'Enter the index value.',
    })
  })

  it('passes valid values through with no errors', async () => {
    const result = await resolve(glucose, { value: ' 7.2 ', comment: '' })
    expect(result.errors).toEqual({})
    expect(result.values).toEqual({ attributes: { value: ' 7.2 ', comment: '' } })
  })

  it('reports text in a number field as the wrong type, never as zero', async () => {
    const { errors } = await resolve(glucose, { value: 'high', comment: '' })
    expect(errors).toEqual({
      attributes: {
        value: {
          type: 'type',
          message: 'Enter a glucose value between 0.5 and 60.0 mmol/L.',
        },
      },
    })
  })

  it('says to use a full stop for a decimal comma', async () => {
    const { errors } = await resolve(glucose, { value: '7,2', comment: '' })
    expect(errors).toEqual({
      attributes: {
        value: { type: 'type', message: 'Glucose: use a full stop for decimals, for example 5.4.' },
      },
    })
  })

  it('reports a titre on a non-reactive RPR result as "leave empty"', async () => {
    const { errors } = await resolve(rpr, {
      result: 'NON_REACTIVE',
      titre: '8',
      kit_lot: 'RPR-2611',
      comment: '',
    })
    expect(errors).toEqual({
      attributes: {
        titre: { type: 'false', message: 'Leave the titre empty for a non-reactive result.' },
      },
    })
  })

  it('lists errors in layout order, one per field', () => {
    expect(
      attributeErrors(dengue, { method: 'ELISA', kit_lot: 'bad lot', days_since_onset: 99 }),
    ).toEqual([
      { field: 'attributes.result', message: 'Choose the result.' },
      { field: 'attributes.index_value', message: 'Enter the index value.' },
      {
        field: 'attributes.kit_lot',
        message: 'Kit lot number must be 3 to 20 capital letters, digits or hyphens.',
      },
      {
        field: 'attributes.days_since_onset',
        message: 'Enter the days since symptom onset as a whole number between 0 and 60.',
      },
    ])
  })

  it('reports an unknown property on the form, never echoing its name', () => {
    const errors = attributeErrors(glucose, { value: 5.4, patient_name: 'x' })
    expect(errors).toEqual([
      {
        field: null,
        message:
          'The form sent a field that is not part of it. Reload the page and enter the result again.',
      },
    ])
    expect(JSON.stringify(errors)).not.toContain('patient_name')
  })
})

describe('server field errors read like the browser’s own (resultRejection)', () => {
  it('maps the Dengue NS1 v2 RDT rule on attributes/index_value', () => {
    const model = loadForm('forms/serology/dengue_ns1.v2')
    const error = new ApiError(
      400,
      {
        status: 400,
        errors: [
          { field: 'attributes/index_value', message: 'must be left empty for this result' },
        ],
      },
      null,
    )
    expect(resultRejection(error, model)).toEqual([
      { field: 'attributes.index_value', message: 'Leave the index value empty for RDT.' },
    ])
  })

  /** ResultService.fieldError's fixed message per keyword (backend CultureEntryIT.MESSAGES). */
  const SERVER_MESSAGES: Readonly<Record<string, string>> = {
    required: 'is required',
    additionalProperties: 'contains a field that is not part of this form',
    type: 'has the wrong type',
    enum: 'is not one of the allowed values',
    false: 'must be left empty for this result',
    uniqueItems: 'lists the same value more than once',
    maxItems: 'has too many entries',
    minItems: 'needs at least one entry',
  }

  /** The 400 the backend sends for a fixture: nested pointers, an unknown member on its parent. */
  function serverRejection(errors: readonly { path: string; keyword: string }[]) {
    return new ApiError(
      400,
      {
        status: 400,
        errors: errors.map(({ path, keyword }) => ({
          field: `attributes${keyword === 'additionalProperties' ? path.slice(0, path.lastIndexOf('/')) : path}`,
          message: SERVER_MESSAGES[keyword],
        })),
      },
      null,
    )
  }

  const sorted = (errors: readonly { field: string | null; message: string }[]) =>
    errors
      .map(({ field, message }) => ({ field, message }))
      .sort((a, b) =>
        `${a.field ?? ''} ${a.message}`.localeCompare(`${b.field ?? ''} ${b.message}`),
      )

  it.each(
    fixtureCases.filter(
      (fixture) => !fixture.valid && fixture.formSchema === 'forms/micro/culture.v2',
    ),
  )(
    '$name: the server’s nested errors land on the same fields, in the same words, as the browser’s',
    ({ formSchema, document, errors }) => {
      const model = loadForm(formSchema)
      // With the attributes that were sent, as the entry form passes them.
      expect(sorted(resultRejection(serverRejection(errors), model, undefined, document))).toEqual(
        sorted(attributeErrors(model, document)),
      )
    },
  )

  it('maps attributes/isolates/0/phenotypes/1 to the first isolate’s phenotypes, tied to that entry', () => {
    const model = loadForm('forms/micro/culture.v2')
    const error = serverRejection([{ path: '/isolates/0/phenotypes/1', keyword: 'enum' }])
    // Without what was sent: the phenotype cannot be named.
    expect(resultRejection(error, model)).toEqual([
      {
        field: 'attributes.isolates.0.phenotypes',
        message: 'Isolate 1: tick only the options that apply to the organism.',
        entry: {
          group: 'isolates',
          index: 0,
          field: 'phenotypes',
          base: 'Tick only the options that apply to the organism.',
        },
      },
    ])
    const sent = {
      specimen: 'BLOOD',
      category: 'ORGANISM_ISOLATED',
      isolates: [
        { organism: 'STAPHYLOCOCCUS_AUREUS', screen_complete: true, phenotypes: ['MRSA', 'VRE'] },
      ],
    }
    expect(resultRejection(error, model, undefined, sent)[0]).toMatchObject({
      message: 'Isolate 1: VRE does not apply to Staphylococcus aureus. Untick it.',
    })
  })

  it('never names a value that is not an option of the form', () => {
    const model = loadForm('forms/micro/culture.v2')
    const sent = {
      category: 'ORGANISM_ISOLATED',
      isolates: [
        { organism: 'ESCHERICHIA_COLI', screen_complete: true, phenotypes: ['ESBL', 'P-7F3K9Q'] },
      ],
    }
    const [error] = resultRejection(
      serverRejection([{ path: '/isolates/0/phenotypes/1', keyword: 'enum' }]),
      model,
      undefined,
      sent,
    )
    expect(error!.message).toBe('Isolate 1: tick only the options that apply to the organism.')
  })

  it.each([
    'attributes/isolates/x/organism',
    'attributes/isolates/0/mic',
    'attributes/isolates/0',
    'attributes/isolates/0/organism/0',
    'attributes/colony_count',
  ])('never names a member the form does not have (%s)', (field) => {
    const model = loadForm('forms/micro/culture.v2')
    const error = new ApiError(
      400,
      { status: 400, errors: [{ field, message: 'is not one of the allowed values' }] },
      null,
    )
    expect(resultRejection(error, model)).toEqual([{ field: null, message: UNKNOWN_FIELD_MESSAGE }])
  })

  it.each([
    ['Glucose', 'This sample already has a glucose result. Check the accession number and test.'],
    [
      'HIV screen',
      'This sample already has an HIV screen result. Check the accession number and test.',
    ],
    // Capitals as configured (S2.15b UI review): never "dengue IgM ELISA".
    [
      'Dengue IgM ELISA',
      'This sample already has a Dengue IgM ELISA result. Check the accession number and test.',
    ],
    [
      'HIV rapid test',
      'This sample already has an HIV rapid test result. Check the accession number and test.',
    ],
    [
      'Syphilis RPR',
      'This sample already has a Syphilis RPR result. Check the accession number and test.',
    ],
    [
      'White blood cell count',
      'This sample already has a white blood cell count result. Check the accession number and test.',
    ],
  ])('names the test in a duplicate-result 409 (%s)', (testName, message) => {
    const error = new ApiError(409, { status: 409, title: 'Result already recorded' }, null)
    expect(resultRejection(error, loadForm('forms/haem-chem/glucose.v1'), testName)).toEqual([
      { field: null, message },
    ])
  })

  describe('after a check (M1.6d, Amendment 8: "The result refusal after a check")', () => {
    const error = new ApiError(409, { status: 409, title: 'Result already recorded' }, null)
    const model = () => loadForm('forms/haem-chem/glucose.v1')
    /** Entered at 14:41 UTC: 10:41 in Guyana. */
    const listed = {
      savedAt: '2026-12-08T14:41:00Z',
      record: { accessionNo: 'NPHRL-261208-0012', test: 'glucose', value: 5.4 },
    }

    it('the list held the same sample and test: when that result was entered, and to compare first', () => {
      expect(
        resultRejection(error, model(), 'Glucose', undefined, {
          saves: [listed],
          same: listed,
          failure: null,
        }),
      ).toEqual([
        {
          field: null,
          message:
            'This sample already has a glucose result, entered at 10:41 after the earlier save was not made. Compare its value with the one in the form before doing anything else. If they differ, do not enter it again: find out which value is right first.',
        },
      ])
    })

    it.each([
      ['an empty answer', { saves: [], same: null, failure: null }],
      ['a list without it', { saves: [listed], same: null, failure: null }],
      ['a failed check, saved anyway', { saves: [], same: null, failure: 'retry' as const }],
      [
        'an anchor not available, saved anyway',
        { saves: [], same: null, failure: 'unavailable' as const },
      ],
    ])('after %s: it may have been entered in another window', (_case, afterCheckpoint) => {
      expect(resultRejection(error, model(), 'Glucose', undefined, afterCheckpoint)).toEqual([
        {
          field: null,
          message:
            'This sample already has a glucose result. It may have been entered in another window after the earlier save was not made. Compare its value with the one in the form before doing anything else. If they differ, do not enter it again: find out which value is right first.',
        },
      ])
    })

    it('never says the task is done or which value is wrong, and never blames the accession number', () => {
      for (const afterCheckpoint of [
        { saves: [listed], same: listed, failure: null },
        { saves: [], same: null, failure: null },
      ]) {
        const [refusal] = resultRejection(error, model(), 'Glucose', undefined, afterCheckpoint)
        expect(refusal!.message).not.toMatch(
          /already saved|already entered\b|nothing (more |else )?to do|no need|is wrong|is right\.|is correct|Check the accession number/i,
        )
      }
    })

    it('without a check the text of before', () => {
      expect(alreadyRecordedMessage('Glucose')).toBe(
        'This sample already has a glucose result. Check the accession number and test.',
      )
    })
  })
})

/**
 * The control a fixture's error belongs to (React Hook Form path), read from
 * the schema's structure: a top-level field; a field of a group entry
 * (`/isolates/1/organism`); a multi-select, also when one of its values is
 * named (`/isolates/0/phenotypes/1`); one antibiotic of an isolate's
 * susceptibility results, by a code the form has (`/isolates/1/susceptibility/CIP`,
 * plan S3b.13 "Field errors"). Null for anything else (an unknown member or
 * antibiotic code), which the form reports once for the whole form.
 */
function expectedField(model: FormModel, path: string): string | null {
  const [name, ...rest] = path.slice(1).split('/')
  const field = model.fields.find((candidate) => candidate.name === name)
  if (!field) return null
  if (rest.length === 0) return `attributes.${name}`
  if (field.widget !== 'group' || !/^\d+$/.test(rest[0]!)) return null
  const [index, innerName, ...more] = rest
  const inner = field.item?.fields.find((candidate) => candidate.name === innerName)
  if (!inner) return null
  if (inner.widget === 'panel' && more.length === 1) {
    const known = inner.members?.some((member) => member.name === more[0])
    return known ? `attributes.${name}.${index}.${innerName}.${more[0]}` : null
  }
  const valueNamed = more.length === 1 && inner.widget === 'checkboxes' && /^\d+$/.test(more[0]!)
  if (more.length > 0 && !valueNamed) return null
  return `attributes.${name}.${index}.${innerName}`
}

/**
 * The short labels of the options of every multi-select in a form ("ESBL",
 * "MRSA"): the words a message may use to name a ticked value. They come from
 * the form's own schema, never from what was sent.
 */
function optionLabelsOf(model: FormModel): Set<string> {
  const fields = model.fields.flatMap((field) => [field, ...(field.item?.fields ?? [])])
  return new Set(
    fields
      .filter((field) => field.widget === 'checkboxes')
      .flatMap((field) => (field.options ?? []).map((option) => nounOf(option.label))),
  )
}

/** Every string in a document, nested values included. */
function stringsIn(value: unknown): string[] {
  if (typeof value === 'string') return [value]
  if (Array.isArray(value)) return value.flatMap(stringsIn)
  if (typeof value === 'object' && value !== null) return Object.values(value).flatMap(stringsIn)
  return []
}

describe('messages for every invalid fixture', () => {
  const invalid = fixtureCases.filter((fixture) => !fixture.valid)

  it.each(invalid)(
    '$name: one readable message per expected field',
    ({ formSchema, document, errors }) => {
      const model = loadForm(formSchema)
      const messages = attributeErrors(model, document)
      const expectedFields = [...new Set(errors.map((error) => expectedField(model, error.path)))]
      expect(messages.map((message) => message.field).sort()).toEqual(
        expectedFields.sort((a, b) => String(a).localeCompare(String(b))),
      )
      for (const { message } of messages) {
        // A sentence: capital first, full stop last, no exclamation mark.
        expect(message).toMatch(/^[A-Z].*\.$/)
        expect(message).not.toContain('!')
        // Never a raw validator keyword or a submitted value (nested values included).
        expect(message).not.toMatch(
          /\b(?:additionalProperties|maxLength|enum|false schema|uniqueItems|maxItems|minItems)\b/,
        )
        // A phenotype that does not apply is named by its label from the form ("MRSA"), which
        // for these codes reads the same as what was sent; anything else is never repeated.
        const named = optionLabelsOf(model)
        for (const value of stringsIn(document)) {
          if (value.length > 3 && !named.has(value)) expect(message).not.toContain(value)
        }
      }
    },
  )

  it.each([
    ['missing-category.json', 'attributes.category', 'Choose the culture result.'],
    ['missing-specimen.json', 'attributes.specimen', 'Choose the specimen type.'],
    [
      'other-specimen-without-type.json',
      'attributes.specimen_other',
      'Choose the other specimen type.',
    ],
    [
      'specimen-type-with-blood.json',
      'attributes.specimen_other',
      'Leave the other specimen type empty unless the specimen type is “Other”.',
    ],
    ['organism-isolated-without-isolates.json', 'attributes.isolates', 'Add at least one isolate.'],
    ['organism-isolated-empty-isolates.json', 'attributes.isolates', 'Add at least one isolate.'],
    ['four-isolates.json', 'attributes.isolates', 'Record at most 3 isolates.'],
    [
      'isolates-with-no-growth.json',
      'attributes.isolates',
      'Leave the isolates empty unless the culture result is “Organism isolated”.',
    ],
    ['missing-organism.json', 'attributes.isolates.0.organism', 'Isolate 1: choose the organism.'],
    [
      'unknown-organism.json',
      'attributes.isolates.1.organism',
      'Isolate 2: choose the organism from the list.',
    ],
    [
      'screen-complete-without-phenotypes.json',
      'attributes.isolates.0.phenotypes',
      'Isolate 1: tick the resistance phenotypes detected, or leave them all unticked if none.',
    ],
    [
      'phenotypes-with-partial-screen.json',
      'attributes.isolates.0.phenotypes',
      'Isolate 1: untick the resistance phenotypes detected, or tick “Resistance screen complete”.',
    ],
    [
      'duplicate-phenotype.json',
      'attributes.isolates.0.phenotypes',
      'Isolate 1: tick each of the resistance phenotypes detected only once.',
    ],
    [
      'ineligible-phenotype.json',
      'attributes.isolates.0.phenotypes',
      'Isolate 1: MRSA does not apply to Escherichia coli. Untick it.',
    ],
    [
      'ineligible-phenotype-second-isolate.json',
      'attributes.isolates.1.phenotypes',
      'Isolate 2: VRE does not apply to Staphylococcus aureus. Untick it.',
    ],
    [
      'cre-on-pseudomonas.json',
      'attributes.isolates.0.phenotypes',
      'Isolate 1: CRE does not apply to Pseudomonas aeruginosa. Untick it.',
    ],
    [
      'phenotype-on-organism-without-phenotypes.json',
      'attributes.isolates.0.phenotypes',
      'Isolate 1: ESBL does not apply to Candida albicans. Untick it.',
    ],
    // A code that is not on the list is never named.
    [
      'unknown-phenotype.json',
      'attributes.isolates.0.phenotypes',
      'Isolate 1: tick only the options that apply to the organism.',
    ],
    [
      'screen-not-boolean.json',
      'attributes.isolates.0.screen_complete',
      'Isolate 1: tick or leave unticked “Resistance screen complete”.',
    ],
    ['extra-isolate-property.json', null, UNKNOWN_FIELD_MESSAGE],
  ])('micro/culture.v1 %s → %s "%s"', (file, field, message) => {
    const fixture = fixtureCases.find((c) => c.name === `micro/culture.v1/${file}`)!
    const model = loadForm(fixture.formSchema)
    expect(attributeErrors(model, fixture.document)).toContainEqual({ field, message })
  })

  it.each([
    ['haem-chem/glucose.v1', 'missing-value.json', 'Enter the glucose result in mmol/L.'],
    [
      'haem-chem/glucose.v1',
      'out-of-range-high.json',
      'Enter a glucose value between 0.5 and 60.0 mmol/L.',
    ],
    [
      'haem-chem/wbc.v1',
      'out-of-range-low.json',
      'Enter a white blood cell count value between 0.0 and 500.0 ×10⁹/L.',
    ],
    [
      'haem-chem/creatinine.v1',
      'comment-too-long.json',
      'Comment must be 500 characters or fewer.',
    ],
    [
      'haem-chem/creatinine.v2',
      'out-of-range-high.json',
      'Enter a creatinine value between 0.10 and 35.00 mg/dL.',
    ],
    ['serology/dengue_ns1.v1', 'bad-enum.json', 'Choose the result from the options shown.'],
    ['serology/dengue_ns1.v1', 'out-of-range.json', 'Enter an index value between 0.00 and 50.00.'],
    ['serology/hiv_screen.v1', 'missing-kit-lot.json', 'Enter the kit lot number.'],
    ['serology/syphilis_rpr.v1', 'reactive-no-titre.json', 'Choose the titre.'],
    ['serology/syphilis_rpr.v1', 'titre-not-a-dilution.json', 'Choose the titre from the list.'],
    ['serology/dengue_ns1.v2', 'rdt-with-index.json', 'Leave the index value empty for RDT.'],
    ['serology/dengue_ns1.v2', 'elisa-no-index.json', 'Enter the index value.'],
  ])('%s %s → "%s"', (test, file, message) => {
    const fixture = fixtureCases.find((c) => c.name === `${test}/${file}`)!
    const model = loadForm(fixture.formSchema)
    expect(attributeErrors(model, fixture.document).map((error) => error.message)).toContain(
      message,
    )
  })
})
