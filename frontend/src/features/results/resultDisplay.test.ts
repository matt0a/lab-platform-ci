import { readFileSync } from 'node:fs'
import { join } from 'node:path'

import { describe, expect, it } from 'vitest'

import { buildFormModel, type FormModel } from '@/features/forms/formModel'
import { configuredAntibiotics, configuredForms, resultFixture } from '@/test/entryBackend'

import {
  attributeRows,
  entryLines,
  groupTables,
  emptyRangeText,
  flagLabel,
  flagVariant,
  interpretationLabel,
  interpretationText,
  resultValue,
  STATUS_LABELS,
  hasSusceptibilityLetters,
  letterText,
  susceptibilityLists,
} from './resultDisplay'

/** The real current form of a test, from backend/src/main/resources/config. */
function model(department: string, test: string): FormModel {
  const form = configuredForms(department).find((candidate) => candidate.test.code === test)
  if (!form) throw new Error(`no form for ${test}`)
  return buildFormModel(form.schema, form.ui)
}

const serologyResult = (overrides: Parameters<typeof resultFixture>[0]) =>
  resultFixture({
    department: 'serology',
    resultType: 'qualitative',
    unit: null,
    flags: [],
    valueNumeric: null,
    ...overrides,
  })

describe('result values', () => {
  it('shows a measured value with the test’s decimals and unit', () => {
    expect(resultValue(resultFixture({ valueNumeric: 7.2 }), null, 1)).toEqual({
      value: '7.2',
      unit: 'mmol/L',
    })
    expect(resultValue(resultFixture({ valueNumeric: 7 }), null, 1).value).toBe('7.0')
  })

  it('rounds for display only, half away from zero, with thousands separators', () => {
    const creatinine = resultFixture({ test: 'creatinine', unit: 'µmol/L', valueNumeric: 1284.5 })
    expect(resultValue(creatinine, null, 0)).toEqual({ value: '1,285', unit: 'µmol/L' })
  })

  it('uses a sensible precision when the test has none configured', () => {
    expect(resultValue(resultFixture({ valueNumeric: 5 }), null, null).value).toBe('5')
    expect(resultValue(resultFixture({ valueNumeric: 5.456 }), null, null).value).toBe('5.46')
  })

  it('shows nothing for a numeric result without a value, or its text', () => {
    expect(resultValue(resultFixture({ valueNumeric: null }), null, 1)).toEqual({
      value: null,
      unit: null,
    })
  })

  it('shows an RPR titre as 1:n, without a unit', () => {
    const rpr = serologyResult({
      test: 'syphilis_rpr',
      interpretation: 'REACTIVE',
      valueNumeric: 8,
    })
    expect(resultValue(rpr, model('serology', 'syphilis_rpr'), null)).toEqual({
      value: '1:8',
      unit: null,
    })
  })

  it('shows a Dengue NS1 index value with its decimals and unit', () => {
    const dengue = serologyResult({ test: 'dengue_ns1', interpretation: 'POS', valueNumeric: 2.4 })
    expect(resultValue(dengue, model('serology', 'dengue_ns1'), null)).toEqual({
      value: '2.40',
      unit: 'ratio',
    })
  })

  it('shows no value for a qualitative result without a number (RDT)', () => {
    const hiv = serologyResult({ test: 'hiv_screen', interpretation: 'NON_REACTIVE' })
    expect(resultValue(hiv, model('serology', 'hiv_screen'), null)).toEqual({
      value: null,
      unit: null,
    })
  })
})

describe('interpretations, flags and status as text', () => {
  it.each([
    ['dengue_ns1', 'POS', 'Positive'],
    ['dengue_ns1', 'NEG', 'Negative'],
    ['dengue_ns1', 'EQV', 'Equivocal'],
    ['hiv_screen', 'NON_REACTIVE', 'Non-reactive'],
    ['hiv_screen', 'INDETERMINATE', 'Indeterminate'],
    ['syphilis_rpr', 'REACTIVE', 'Reactive'],
  ])('%s %s reads "%s"', (test, code, text) => {
    const result = serologyResult({ test, interpretation: code })
    expect(interpretationText(result, model('serology', test))).toBe(text)
  })

  it('falls back to the code when the form is not available, and to nothing without one', () => {
    expect(interpretationText(serologyResult({ interpretation: 'POS' }), null)).toBe('POS')
    expect(interpretationText(resultFixture({ interpretation: null }), null)).toBeNull()
  })

  it.each([
    ['HIGH', 'High', 'warning'],
    ['LOW', 'Low', 'warning'],
    ['CRITICAL_HIGH', 'Critical high', 'error'],
    ['CRITICAL_LOW', 'Critical low', 'error'],
  ])('flag %s reads "%s" (%s colour, never colour alone)', (flag, text, variant) => {
    expect(flagLabel(flag)).toBe(text)
    expect(flagVariant(flag)).toBe(variant)
  })

  it('shows an unknown flag code as it is', () => {
    expect(flagLabel('DELTA')).toBe('DELTA')
  })

  it('names statuses in sentence case', () => {
    expect(STATUS_LABELS).toEqual({ ENTERED: 'Entered', VERIFIED: 'Verified' })
  })
})

describe('entered form values', () => {
  it('lists the fields in form order with labels, units and option labels', () => {
    const dengue = model('serology', 'dengue_ns1')
    const rows = attributeRows(
      { comment: 'Repeat requested', result: 'POS', method: 'ELISA', index_value: 2.4 },
      dengue,
    )
    const formOrder = dengue.fields
      .filter((field) => ['comment', 'result', 'method', 'index_value'].includes(field.name))
      .map((field) => field.label)
    expect(rows.map((row) => row.label)).toEqual(formOrder)
    expect(rows).toEqual(
      expect.arrayContaining([
        { label: 'Result', text: 'Positive' },
        { label: 'Method', text: 'ELISA' },
        { label: 'Index value (ratio)', text: '2.40 ratio' },
      ]),
    )
  })

  it('lists properties the current form no longer has by name, after the known ones', () => {
    const rows = attributeRows({ value: 7.2, legacy_field: 'x' }, model('haem-chem', 'glucose'))
    expect(rows.at(-1)).toEqual({ label: 'legacy_field', text: 'x' })
  })

  const CULTURE = {
    specimen: 'BLOOD',
    category: 'ORGANISM_ISOLATED',
    isolates: [
      { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['ESBL', 'CRE'] },
      { organism: 'STREPTOCOCCUS_PNEUMONIAE', screen_complete: true, phenotypes: [] },
      { organism: 'ESCHERICHIA_COLI', screen_complete: false },
    ],
  }

  it('shows a culture’s isolates as a table, not as form rows, and its result only once (S3b.5)', () => {
    const culture = model('micro', 'culture')
    // The culture result is the interpretation the page shows already.
    expect(attributeRows(CULTURE, culture, 'ORGANISM_ISOLATED')).toEqual([
      { label: 'Specimen type', text: 'Blood' },
    ])
    expect(groupTables(CULTURE, culture)).toEqual([
      {
        label: 'Isolates',
        // The organism's names are set in italics on the page (S3.6).
        organismColumn: 1,
        columns: [
          'Isolate',
          'Organism',
          'Resistance screen complete',
          'Resistance phenotypes detected',
        ],
        rows: [
          ['1', 'Klebsiella pneumoniae', 'Yes', 'ESBL, CRE'],
          ['2', 'Streptococcus pneumoniae', 'Yes', 'None'],
          ['3', 'Escherichia coli', 'No', 'Not recorded'],
        ],
      },
    ])
  })

  it('lists a culture’s isolates one line each for the saved notice', () => {
    expect(entryLines(CULTURE, model('micro', 'culture'))).toEqual([
      'Isolate 1: Klebsiella pneumoniae, resistance screen complete; detected: ESBL, CRE.',
      'Isolate 2: Streptococcus pneumoniae, resistance screen complete; none detected.',
      'Isolate 3: Escherichia coli, resistance screen not complete.',
    ])
    expect(entryLines({ value: 7.2 }, model('haem-chem', 'glucose'))).toEqual([])
  })

  /*
   * Plan S3b.13, acceptance row 8: the susceptibility results of a saved
   * culture, per isolate, in panel order with the illustrative line, or
   * "No susceptibility results recorded.". Names come from the antibiotic
   * reference list by code (`GET /config/antibiotics`; here the config file
   * as the fake API serves it), never from the form (U2 code review).
   */
  const REFERENCE = configuredAntibiotics().antibiotics
  const REFERENCE_NAMES: Readonly<Record<string, string>> = Object.fromEntries(
    REFERENCE.map(({ code, name }) => [code, name]),
  )

  /** The current culture form as a later version might publish it: one antibiotic taken off. */
  function cultureWithout(code: string): FormModel {
    const form = configuredForms('micro').find((candidate) => candidate.test.code === 'culture')!
    const schema = JSON.parse(JSON.stringify(form.schema)) as {
      properties: {
        isolates: { items: { properties: { susceptibility: Record<string, unknown> } } }
      }
    }
    const panel = schema.properties.isolates.items.properties.susceptibility as {
      properties: Record<string, unknown>
      'x-panels': { antibiotics: string[] }[]
      'x-panel-exclusions': Record<string, string[]>
      'x-urine-only': string[]
    }
    delete panel.properties[code]
    for (const group of panel['x-panels']) {
      group.antibiotics = group.antibiotics.filter((each) => each !== code)
    }
    for (const organism of Object.keys(panel['x-panel-exclusions'])) {
      panel['x-panel-exclusions'][organism] = panel['x-panel-exclusions'][organism]!.filter(
        (each) => each !== code,
      )
    }
    panel['x-urine-only'] = panel['x-urine-only'].filter((each) => each !== code)
    return buildFormModel(schema, form.ui)
  }
  const V3_FIXTURES = join(
    process.cwd(),
    '..',
    'backend/src/test/resources/config-fixtures/micro/culture/v3',
  )
  const v3Fixture = (file: string) =>
    JSON.parse(readFileSync(join(V3_FIXTURES, file), 'utf8')) as Record<string, unknown>

  it('lists each isolate’s susceptibility results in its panel order, never by result (S3b.13)', () => {
    const [list, ...others] = susceptibilityLists(
      v3Fixture('valid-susceptibility-three-isolates.json'),
      model('micro', 'culture'),
      REFERENCE,
    )
    expect(others).toEqual([])
    expect(list!.label).toBe('Susceptibility results')
    expect(list!.illustrative).toBe(
      'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.',
    )
    expect(list!.isolates.map((isolate) => [isolate.label, isolate.organism])).toEqual([
      ['Isolate 1', 'Escherichia coli'],
      ['Isolate 2', 'Staphylococcus aureus'],
      ['Isolate 3', 'Enterococcus faecium'],
    ])
    const [coli, aureus, faecium] = list!.isolates
    // The panel's order, with AMK (not tested) left out.
    expect(coli!.rows.map((row) => [row.code, row.result, row.urineOnly])).toEqual([
      ['AMP', 'Resistant (R)', false],
      ['CXM', 'Resistant (R)', false],
      ['CAZ', 'Susceptible (S)', false],
      ['IPM', 'Susceptible (S)', false],
      ['GEN', 'Intermediate (I)', false],
      ['CIP', 'Resistant (R)', false],
      ['NOR', 'Resistant (R)', true],
      ['SXT', 'Resistant (R)', false],
      ['NIT', 'Susceptible (S)', true],
      ['FOS', 'Susceptible (S)', true],
    ])
    expect(aureus!.rows.map((row) => row.code)).toEqual(['OXA', 'CIP', 'ERY', 'CLI', 'VAN', 'LNZ'])
    expect(faecium!.rows.map((row) => row.code)).toEqual(['AMP', 'VAN', 'LNZ'])
    for (const row of list!.isolates.flatMap((isolate) => isolate.rows)) {
      expect(row.name, row.code).toBe(REFERENCE_NAMES[row.code])
    }
  })

  it('keeps the panel order whatever order the letters were stored in, then the list’s order, then unknown codes', () => {
    const stored = {
      specimen: 'BLOOD',
      category: 'ORGANISM_ISOLATED',
      isolates: [
        {
          organism: 'KLEBSIELLA_PNEUMONIAE',
          screen_complete: false,
          // Stored out of order. Not on this organism's panel: FOS and AMP (excluded for it, as
          // an older panel might have had them) and VAN (another group's), which follow the
          // panel's own in the reference list's order; a code no list holds comes last.
          susceptibility: { ZZZ: 'S', SXT: 'S', VAN: 'S', FOS: 'S', AMP: 'R', CIP: 'S', CXM: 'I' },
        },
        { organism: 'CANDIDA_ALBICANS', screen_complete: false },
        { organism: 'ESCHERICHIA_COLI', screen_complete: false, susceptibility: {} },
      ],
    }
    const [list] = susceptibilityLists(stored, model('micro', 'culture'), REFERENCE)
    expect(list!.isolates[0]!.rows.map((row) => [row.code, row.name, row.result])).toEqual([
      ['CXM', 'Cefuroxime', 'Intermediate (I)'],
      ['CIP', 'Ciprofloxacin', 'Susceptible (S)'],
      ['SXT', 'Trimethoprim-sulfamethoxazole', 'Susceptible (S)'],
      ['AMP', 'Ampicillin', 'Resistant (R)'],
      ['FOS', 'Fosfomycin (oral)', 'Susceptible (S)'],
      ['VAN', 'Vancomycin', 'Susceptible (S)'],
      // A code missing from the reference list (the API's foreign key rules it out): its code
      // alone, still in words.
      ['ZZZ', null, 'Susceptible (S)'],
    ])
    expect(list!.isolates[1]!.rows).toEqual([])
    expect(list!.isolates[2]!.rows).toEqual([])
  })

  it('names an antibiotic the current form no longer has from the reference list, with its full wording (U2 review)', () => {
    // A later version takes FOS off every panel; a result saved earlier still holds FOS: S.
    const later = cultureWithout('FOS')
    expect(later.fields[3]!.item!.fields[3]!.members!.map((member) => member.name)).not.toContain(
      'FOS',
    )
    const [list] = susceptibilityLists(
      {
        specimen: 'URINE',
        category: 'ORGANISM_ISOLATED',
        isolates: [
          {
            organism: 'ESCHERICHIA_COLI',
            screen_complete: false,
            susceptibility: { FOS: 'S', CIP: 'R', NIT: 'I' },
          },
        ],
      },
      later,
      REFERENCE,
    )
    expect(list!.isolates[0]!.rows).toEqual([
      { code: 'CIP', name: 'Ciprofloxacin', urineOnly: false, result: 'Resistant (R)' },
      { code: 'NIT', name: 'Nitrofurantoin', urineOnly: true, result: 'Intermediate (I)' },
      // Off the current panel: after the panel's own, named and worded from the list.
      { code: 'FOS', name: 'Fosfomycin (oral)', urineOnly: false, result: 'Susceptible (S)' },
    ])
  })

  it('takes the reference list’s name when it differs from the current form’s title (a renamed entry)', () => {
    const renamed = REFERENCE.map((antibiotic) =>
      antibiotic.code === 'CIP' ? { ...antibiotic, name: 'Ciprofloxacin (renamed)' } : antibiotic,
    )
    const [list] = susceptibilityLists(
      v3Fixture('valid-susceptibility-without-screen.json'),
      model('micro', 'culture'),
      renamed,
    )
    expect(list!.isolates[0]!.rows.map((row) => [row.code, row.name])).toEqual([
      ['TZP', 'Piperacillin-tazobactam'],
      ['CAZ', 'Ceftazidime'],
      ['IPM', 'Imipenem'],
      ['CIP', 'Ciprofloxacin (renamed)'],
    ])
  })

  it('words S, I and R the same whatever the form holds, and shows anything else as recorded', () => {
    expect(['S', 'I', 'R', 'SDD'].map(letterText)).toEqual([
      'Susceptible (S)',
      'Intermediate (I)',
      'Resistant (R)',
      'SDD',
    ])
  })

  it('knows when a result needs the reference list: only with a letter recorded', () => {
    expect(hasSusceptibilityLetters(v3Fixture('valid-susceptibility-three-isolates.json'))).toBe(
      true,
    )
    expect(hasSusceptibilityLetters(v3Fixture('valid-susceptibility-empty.json'))).toBe(false)
    expect(hasSusceptibilityLetters(CULTURE)).toBe(false)
    expect(hasSusceptibilityLetters({ value: 7.2 })).toBe(false)
  })

  it('lists no letters for a culture entered on an older version, and nothing for other tests', () => {
    const culture = model('micro', 'culture')
    const [list] = susceptibilityLists(CULTURE, culture, REFERENCE)
    expect(list!.isolates.map((isolate) => isolate.rows)).toEqual([[], [], []])
    expect(susceptibilityLists({ ...CULTURE, isolates: [] }, culture, REFERENCE)).toEqual([])
    expect(susceptibilityLists({ value: 7.2 }, model('haem-chem', 'glucose'), REFERENCE)).toEqual(
      [],
    )
    expect(susceptibilityLists(CULTURE, null, REFERENCE)).toEqual([])
  })

  it('counts an isolate’s susceptibility results in the saved notice, never naming one', () => {
    expect(
      entryLines(v3Fixture('valid-susceptibility-three-isolates.json'), model('micro', 'culture')),
    ).toEqual([
      'Isolate 1: Escherichia coli, resistance screen complete; detected: ESBL; susceptibility results recorded: 10.',
      'Isolate 2: Staphylococcus aureus, resistance screen complete; detected: MRSA, inducible clindamycin resistance; susceptibility results recorded: 6.',
      'Isolate 3: Enterococcus faecium, resistance screen complete; detected: VRE; susceptibility results recorded: 3.',
    ])
    expect(
      entryLines(v3Fixture('valid-susceptibility-without-screen.json'), model('micro', 'culture')),
    ).toEqual([
      'Isolate 1: Pseudomonas aeruginosa, resistance screen not complete; susceptibility results recorded: 4.',
    ])
  })

  it('names the interpretation by its form field, unless that is the bare "Result"', () => {
    const culture = resultFixture({
      department: 'micro',
      test: 'culture',
      interpretation: 'ORGANISM_ISOLATED',
      attributes: CULTURE,
    })
    expect(interpretationLabel(culture, model('micro', 'culture'))).toBe('Culture result')
    const dengue = serologyResult({ interpretation: 'POS', attributes: { result: 'POS' } })
    expect(interpretationLabel(dengue, model('serology', 'dengue_ns1'))).toBe('Interpretation')
    expect(interpretationLabel(culture, null)).toBe('Interpretation')
  })

  it('keeps a coded result in the form rows when it is not the interpretation', () => {
    const dengue = model('serology', 'dengue_ns1')
    expect(attributeRows({ result: 'POS' }, dengue, null)).toEqual([
      { label: 'Result', text: 'Positive' },
    ])
    expect(attributeRows({ result: 'POS', method: 'ELISA' }, dengue, 'POS')).toEqual([
      { label: 'Method', text: 'ELISA' },
    ])
  })

  it('reads booleans and empty values in words', () => {
    expect(attributeRows({ haemolysed: true, note: '' }, null)).toEqual([
      { label: 'haemolysed', text: 'Yes' },
      { label: 'note', text: 'Not entered' },
    ])
  })
})

describe('empty range text', () => {
  it('names the range and what to do', () => {
    expect(emptyRangeText(undefined, undefined, '20 Oct – 18 Nov 2026')).toBe(
      'No results received in 20 Oct – 18 Nov 2026. Choose another time range.',
    )
  })

  it('names the filters and offers to clear them', () => {
    expect(emptyRangeText('Glucose', 'entered', '12 Nov – 18 Nov 2026')).toBe(
      'No Glucose results received in 12 Nov – 18 Nov 2026 have the status Entered. Choose another time range or show all tests and statuses.',
    )
  })

  it('says "on" for a single day, as the dashboards do (S3.6)', () => {
    expect(emptyRangeText(undefined, undefined, '18 Nov 2026')).toBe(
      'No results received on 18 Nov 2026. Choose another time range.',
    )
  })
})
