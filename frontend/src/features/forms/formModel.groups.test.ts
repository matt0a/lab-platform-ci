// @vitest-environment node
// Plan S3b.5: the form model of repeatable groups and multi-selects, read from
// the real micro/culture v1 schema and from small schemas outside what the form
// understands (those are configuration errors: the form is not shown). Plan
// S3b.13: the susceptibility results of culture v3.
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

import { ApiError } from '@/api/problem'
import { D51_BANNED, TREATMENT_WORDS } from '@/test/d51'

import { attributeErrorPaths, attributeErrors } from './ajvResolver'
import {
  applicableOptions,
  buildFormModel,
  dependentFields,
  disabledNote,
  emptyFormValues,
  emptyItemValues,
  ENTRY_KEY,
  entryHasValues,
  FormConfigError,
  inactiveFields,
  keptValues,
  locateField,
  panelRows,
  requiredChoice,
  requiredWhen,
  settleEntry,
  toDocument,
  toFormValues,
  type FormField,
  type FormModel,
  type ItemValues,
} from './formModel'
import {
  CLEARED_LETTERS_NOTE,
  entrySummary,
  fullGroupNote,
  groupKeptNote,
  keptNote,
  LETTER_CHOICES,
  NO_ORGANISM_TEXT,
  NO_PANEL_TEXT,
  URINE_ONLY_TEXT,
} from './groupText'
import { resultRejection } from './saveErrors'

const configDir = fileURLToPath(
  new URL('../../../../backend/src/main/resources/config/', import.meta.url),
)
const read = (file: string) => JSON.parse(readFileSync(join(configDir, file), 'utf8')) as unknown

const culture = buildFormModel(
  read('forms/micro/culture.v1.schema.json'),
  read('forms/micro/culture.v1.ui.json'),
)
const isolates = culture.fields.find((field) => field.name === 'isolates')!
const item = isolates.item!
const phenotypes = item.fields.find((field) => field.name === 'phenotypes')!

describe('the culture form model', () => {
  it('reads the isolates as a group of 1 to 3 "Isolate" entries with organism, screen and phenotypes', () => {
    expect(culture.fields.map((field) => [field.name, field.widget])).toEqual([
      ['specimen', 'radio'],
      ['specimen_other', 'select'],
      ['category', 'radio'],
      ['isolates', 'group'],
    ])
    expect(isolates).toMatchObject({
      type: 'array',
      minItems: 1,
      maxItems: 3,
      itemLabel: 'Isolate',
    })
    expect(item.fields.map((field) => [field.name, field.widget, field.required])).toEqual([
      ['organism', 'select', true],
      ['screen_complete', 'checkbox', true],
      ['phenotypes', 'checkboxes', false],
    ])
    expect(phenotypes).toMatchObject({ maxItems: 6 })
    expect(phenotypes.options?.map((option) => option.value)).toEqual([
      'ESBL',
      'CRE',
      'MBL',
      'MRSA',
      'VRE',
      'ICR',
    ])
    expect(item.fields[0]!.optionGroups?.KLEBSIELLA_PNEUMONIAE).toBe('ENTEROBACTERALES')
  })

  it('orders an isolate’s fields the same whatever the key order the API serves (PostgreSQL jsonb)', () => {
    // jsonb keeps object keys shortest first, then in byte order.
    const asJsonb = (value: unknown): unknown => {
      if (Array.isArray(value)) return value.map(asJsonb)
      if (typeof value !== 'object' || value === null) return value
      return Object.fromEntries(
        Object.entries(value)
          .sort(([a], [b]) => a.length - b.length || (a < b ? -1 : a > b ? 1 : 0))
          .map(([key, inner]) => [key, asJsonb(inner)]),
      )
    }
    const served = buildFormModel(
      asJsonb(read('forms/micro/culture.v1.schema.json')),
      asJsonb(read('forms/micro/culture.v1.ui.json')),
    )
    const order = (model: FormModel) =>
      model.fields.flatMap((field) => [
        field.name,
        ...(field.item?.fields.map((inner) => `${field.name}.${inner.name}`) ?? []),
      ])
    expect(order(served)).toEqual(order(culture))
    expect(order(culture)).toEqual([
      'specimen',
      'specimen_other',
      'category',
      'isolates',
      'isolates.organism',
      'isolates.screen_complete',
      'isolates.phenotypes',
    ])
  })

  it('switches the isolates off until the culture result is "Organism isolated"', () => {
    expect(inactiveFields(culture, {}).has('isolates')).toBe(true)
    expect(inactiveFields(culture, { category: 'NO_GROWTH' }).has('isolates')).toBe(true)
    expect(inactiveFields(culture, { category: 'ORGANISM_ISOLATED' }).has('isolates')).toBe(false)
    expect(requiredWhen(culture, 'isolates')).toBe('the culture result is “Organism isolated”')
    expect(requiredWhen(item, 'phenotypes')).toBe('“Resistance screen complete” is ticked')
    expect(disabledNote(culture, 'isolates')).toBe(
      'Only when the culture result is “Organism isolated”.',
    )
    // A field whose own help already says when it applies gets no second note.
    expect(disabledNote(culture, 'specimen_other')).toBeNull()
  })

  it('sends an empty phenotype list only for a complete screen, and no isolates when there are none', () => {
    expect(
      toDocument(item, { organism: 'ESCHERICHIA_COLI', screen_complete: true, phenotypes: [] }),
    ).toEqual({ organism: 'ESCHERICHIA_COLI', screen_complete: true, phenotypes: [] })
    expect(
      toDocument(item, { organism: 'ESCHERICHIA_COLI', screen_complete: false, phenotypes: [] }),
    ).toEqual({ organism: 'ESCHERICHIA_COLI', screen_complete: false })
    expect(toDocument(culture, { ...emptyFormValues(culture), category: 'NO_GROWTH' })).toEqual({
      category: 'NO_GROWTH',
    })
    // Required and empty: sent, so the form says "Add at least one isolate."
    expect(
      toDocument(culture, { ...emptyFormValues(culture), category: 'ORGANISM_ISOLATED' }),
    ).toEqual({ category: 'ORGANISM_ISOLATED', isolates: [] })
  })

  it('keeps isolates on the form but never sends them while the culture result switches them off', () => {
    const entries = [
      {
        _key: 'entry-a',
        organism: 'ESCHERICHIA_COLI',
        screen_complete: true,
        phenotypes: ['ESBL'],
        _kept_phenotypes: ['MRSA'],
      },
    ]
    expect(
      toDocument(culture, { specimen: 'BLOOD', category: 'NO_GROWTH', isolates: entries }),
    ).toEqual({
      specimen: 'BLOOD',
      category: 'NO_GROWTH',
    })
    // Back to "Organism isolated": sent as entered, without the form's own members (_key, _kept_…).
    expect(
      toDocument(culture, { specimen: 'BLOOD', category: 'ORGANISM_ISOLATED', isolates: entries }),
    ).toEqual({
      specimen: 'BLOOD',
      category: 'ORGANISM_ISOLATED',
      isolates: [{ organism: 'ESCHERICHIA_COLI', screen_complete: true, phenotypes: ['ESBL'] }],
    })
  })

  it('gives every entry its own stable key, never sent', () => {
    const a = emptyItemValues(isolates)
    const b = emptyItemValues(isolates)
    expect(a[ENTRY_KEY]).toEqual(expect.any(String))
    expect(a[ENTRY_KEY]).not.toBe(b[ENTRY_KEY])
    const values = toFormValues(culture, {
      category: 'ORGANISM_ISOLATED',
      isolates: [{ organism: 'ESCHERICHIA_COLI', screen_complete: false }],
    })
    const [entry] = values.isolates as ItemValues[]
    expect(entry![ENTRY_KEY]).toEqual(expect.any(String))
    expect(toDocument(item, entry!)).toEqual({
      organism: 'ESCHERICHIA_COLI',
      screen_complete: false,
    })
  })

  it.each([
    ['', []],
    ['ESCHERICHIA_COLI', ['ESBL', 'CRE', 'MBL']],
    ['SALMONELLA_SPP', ['ESBL', 'CRE', 'MBL']],
    ['PSEUDOMONAS_AERUGINOSA', ['MBL']],
    ['ACINETOBACTER_BAUMANNII', ['MBL']],
    ['STAPHYLOCOCCUS_AUREUS', ['MRSA', 'ICR']],
    ['ENTEROCOCCUS_FAECALIS', ['VRE']],
    ['ENTEROCOCCUS_FAECIUM', ['VRE']],
    ['COAG_NEG_STAPHYLOCOCCI', []],
    ['CANDIDA_ALBICANS', []],
    ['OTHER_ORGANISM', []],
  ])('phenotypes that apply to %s: %j', (organism, expected) => {
    expect(applicableOptions(item, phenotypes, { organism }).map((option) => option.value)).toEqual(
      expected,
    )
  })

  /** The entry after its organism changes to `organism`, settled as the form does it. */
  const withOrganism = (entry: ItemValues, organism: string) =>
    settleEntry(item, { ...entry, organism }, entry)

  it('keeps phenotypes that stop applying when the organism changes, says how to keep them, and brings them back', () => {
    const klebsiella: ItemValues = {
      organism: 'KLEBSIELLA_PNEUMONIAE',
      screen_complete: true,
      phenotypes: ['ESBL', 'CRE'],
    }
    // Another Enterobacterales organism: both still apply, nothing kept.
    const coli = withOrganism(klebsiella, 'ESCHERICHIA_COLI')
    expect(coli).toMatchObject({ phenotypes: ['ESBL', 'CRE'], _kept_phenotypes: [] })
    expect(keptNote(keptValues(item, coli))).toBeNull()

    const aureus = withOrganism(klebsiella, 'STAPHYLOCOCCUS_AUREUS')
    expect(aureus).toMatchObject({
      phenotypes: [],
      _kept_phenotypes: ['ESBL', 'CRE'],
      _kept_from_phenotypes: ['ESBL=KLEBSIELLA_PNEUMONIAE', 'CRE=KLEBSIELLA_PNEUMONIAE'],
    })
    expect(toDocument(item, aureus)).toEqual({
      organism: 'STAPHYLOCOCCUS_AUREUS',
      screen_complete: true,
      phenotypes: [],
    })
    expect(keptNote(keptValues(item, aureus))).toBe(
      'ESBL and CRE do not apply to Staphylococcus aureus and will not be saved. Choose Klebsiella pneumoniae again to keep them.',
    )
    // On to Pseudomonas: MBL would apply, but only what was ticked comes back (nothing here);
    // the organism they were ticked for stays the one named.
    const pseudomonas = withOrganism(aureus, 'PSEUDOMONAS_AERUGINOSA')
    expect(pseudomonas).toMatchObject({ phenotypes: [], _kept_phenotypes: ['ESBL', 'CRE'] })
    expect(keptNote(keptValues(item, pseudomonas))).toBe(
      'ESBL and CRE do not apply to Pseudomonas aeruginosa and will not be saved. Choose Klebsiella pneumoniae again to keep them.',
    )
    // Back to Klebsiella pneumoniae: ESBL and CRE are ticked again, in option order.
    const back = withOrganism(pseudomonas, 'KLEBSIELLA_PNEUMONIAE')
    expect(back).toMatchObject({
      phenotypes: ['ESBL', 'CRE'],
      _kept_phenotypes: [],
      _kept_from_phenotypes: [],
    })
    expect(keptNote(keptValues(item, back))).toBeNull()

    // Part applies: CRE kept, MBL shown.
    const mixed = withOrganism(
      { ...klebsiella, phenotypes: ['CRE', 'MBL'] },
      'PSEUDOMONAS_AERUGINOSA',
    )
    expect(mixed).toMatchObject({ phenotypes: ['MBL'], _kept_phenotypes: ['CRE'] })
    expect(keptNote(keptValues(item, mixed))).toBe(
      'CRE does not apply to Pseudomonas aeruginosa and will not be saved. Choose Klebsiella pneumoniae again to keep it.',
    )
    // No organism: labels after the first in lower case (acronyms keep their capitals).
    const none = withOrganism(
      { ...klebsiella, organism: 'STAPHYLOCOCCUS_AUREUS', phenotypes: ['MRSA', 'ICR'] },
      '',
    )
    expect(keptNote(keptValues(item, none))).toBe(
      'MRSA and inducible clindamycin resistance will not be saved until the organism is chosen. Choose Staphylococcus aureus again to keep them.',
    )
    // Kept from two organisms: each named with what it brings back.
    const twice = withOrganism(
      { ...withOrganism({ ...aureus, phenotypes: ['MRSA'] }, 'ENTEROCOCCUS_FAECALIS') },
      'ENTEROCOCCUS_FAECALIS',
    )
    expect(keptNote(keptValues(item, twice))).toBe(
      'ESBL and CRE do not apply to Enterococcus faecalis and will not be saved. Choose Klebsiella pneumoniae again to keep them. MRSA does not apply to Enterococcus faecalis and will not be saved. Choose Staphylococcus aureus again to keep it.',
    )
  })

  it('keeps phenotypes while the screen is unticked and brings them back when it is ticked again', () => {
    const complete: ItemValues = {
      organism: 'KLEBSIELLA_PNEUMONIAE',
      screen_complete: true,
      phenotypes: ['ESBL', 'CRE'],
    }
    const unticked = settleEntry(item, { ...complete, screen_complete: false }, complete)
    expect(unticked).toMatchObject({ phenotypes: [], _kept_phenotypes: ['ESBL', 'CRE'] })
    expect(toDocument(item, unticked)).toEqual({
      organism: 'KLEBSIELLA_PNEUMONIAE',
      screen_complete: false,
    })
    expect(keptNote(keptValues(item, unticked))).toBe(
      'ESBL and CRE will not be saved until “Resistance screen complete” is ticked.',
    )
    const ticked = settleEntry(item, { ...unticked, screen_complete: true }, unticked)
    expect(ticked).toMatchObject({ phenotypes: ['ESBL', 'CRE'], _kept_phenotypes: [] })
  })

  it('knows which fields of an isolate depend on the screen and on the organism', () => {
    expect([...dependentFields(item, 'screen_complete')]).toEqual(['phenotypes'])
    expect([...dependentFields(item, 'organism')]).toEqual(['phenotypes'])
    expect([...dependentFields(item, 'phenotypes')]).toEqual([])
    expect([...dependentFields(culture, 'category')]).toEqual(['isolates'])
    expect([...dependentFields(culture, 'specimen')]).toEqual(['specimen_other'])
  })

  it('words the group notes', () => {
    const choice = requiredChoice(culture, 'isolates')
    expect(choice?.label).toBe('Organism isolated')
    expect(groupKeptNote(2, 'Isolate', choice)).toBe(
      'These 2 isolates will not be saved with this culture result. Choose “Organism isolated” to use them.',
    )
    expect(groupKeptNote(1, 'Isolate', choice)).toBe(
      'This isolate will not be saved with this culture result. Choose “Organism isolated” to use it.',
    )
    expect(fullGroupNote(3, 3, 'Isolate')).toBe('3 isolates entered. A result can have up to 3.')
    expect(
      entrySummary(item, {
        organism: 'KLEBSIELLA_PNEUMONIAE',
        screen_complete: true,
        phenotypes: ['ESBL', 'CRE'],
      }),
    ).toBe('Klebsiella pneumoniae, resistance screen complete; detected: ESBL, CRE.')
    expect(
      entrySummary(item, {
        organism: 'STAPHYLOCOCCUS_AUREUS',
        screen_complete: true,
        phenotypes: ['MRSA', 'ICR'],
      }),
    ).toBe(
      'Staphylococcus aureus, resistance screen complete; detected: MRSA, inducible clindamycin resistance.',
    )
    expect(
      entrySummary(item, {
        organism: 'STREPTOCOCCUS_PNEUMONIAE',
        screen_complete: true,
        phenotypes: [],
      }),
    ).toBe('Streptococcus pneumoniae, resistance screen complete; none detected.')
    expect(entrySummary(item, { organism: 'ESCHERICHIA_COLI', screen_complete: false })).toBe(
      'Escherichia coli, resistance screen not complete.',
    )
  })

  it.each([
    ['/isolates', 'isolates', null],
    ['/isolates/2/organism', 'isolates.2.organism', 2],
    ['/isolates/0/phenotypes', 'isolates.0.phenotypes', 0],
    ['/isolates/0/phenotypes/1', 'isolates.0.phenotypes', 0],
  ])('locates %s at %s', (pointer, path, index) => {
    const location = locateField(culture, pointer)!
    expect(location.path).toBe(path)
    expect(location.entry?.index ?? null).toBe(index)
  })

  it.each([
    '/isolates/0',
    '/isolates/0/mic',
    '/isolates/first/organism',
    '/isolates/01/organism',
    '/isolates/0/organism/0',
    '/isolates/0/phenotypes/1/0',
    '/category/0',
    '/colony_count',
    'isolates',
  ])('names nothing the form does not show: %s', (pointer) => {
    expect(locateField(culture, pointer)).toBeNull()
  })
})

/*
 * Plan S3b.13 (acceptance row 7, unit half): the susceptibility results of a
 * culture v3 isolate, read from the real schema; and their errors (nested
 * pointers with a code segment, "Field errors").
 */
describe('the culture v3 susceptibility results', () => {
  const v3 = buildFormModel(
    read('forms/micro/culture.v3.schema.json'),
    read('forms/micro/culture.v3.ui.json'),
  )
  const v3Item = v3.fields.find((field) => field.name === 'isolates')!.item!
  const panel = v3Item.fields.find((field) => field.name === 'susceptibility')!
  const fixturesDir = fileURLToPath(
    new URL(
      '../../../../backend/src/test/resources/config-fixtures/micro/culture/v3/',
      import.meta.url,
    ),
  )
  const fixture = (file: string) =>
    JSON.parse(readFileSync(join(fixturesDir, file), 'utf8')) as Record<string, unknown>
  const codesFor = (organism: string) => {
    const rows = panelRows(v3Item, panel, { organism })
    return rows.kind === 'rows' ? rows.members.map((member) => member.name) : rows.kind
  }

  it('reads the susceptibility object as a panel field after the phenotypes, with its hints', () => {
    expect(v3Item.fields.map((field) => [field.name, field.widget, field.required])).toEqual([
      ['organism', 'select', true],
      ['screen_complete', 'checkbox', true],
      ['phenotypes', 'checkboxes', false],
      ['susceptibility', 'panel', false],
    ])
    expect(panel).toMatchObject({ type: 'object', label: 'Susceptibility results' })
    expect(panel.panel!.groups.map((group) => [group.group, group.antibiotics.length])).toEqual([
      ['ENTEROBACTERALES', 11],
      ['P_AERUGINOSA', 4],
      ['A_BAUMANNII', 6],
      ['S_AUREUS', 7],
      ['E_FAECALIS_FAECIUM', 4],
    ])
    expect(panel.panel!.groups[4]!.label).toEqual([
      { text: 'Enterococcus faecalis', italic: true },
      { text: ' and ', italic: false },
      { text: 'E. faecium', italic: true },
    ])
    expect(panel.panel!.urineOnly).toEqual(['NIT', 'NOR', 'FOS'])
    expect(panel.panel!.illustrative).toBe(
      'Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to test, until Microbiology supplies its panels.',
    )
    // One member per antibiotic, named by its code, labelled by its title, S/I/R.
    expect(panel.members!.map((member) => member.name)).toEqual([
      'AMP',
      'CXM',
      'CAZ',
      'IPM',
      'GEN',
      'AMK',
      'CIP',
      'NOR',
      'SXT',
      'NIT',
      'FOS',
      'TZP',
      'OXA',
      'ERY',
      'CLI',
      'VAN',
      'LNZ',
    ])
    const fos = panel.members!.find((member) => member.name === 'FOS')!
    expect(fos).toMatchObject({
      label: 'Fosfomycin (oral)',
      noun: 'FOS',
      memberOf: 'susceptibility',
    })
    expect(fos.options?.map((option) => option.value)).toEqual(['S', 'I', 'R'])
  })

  it('orders the panel the same whatever the key order the API serves (PostgreSQL jsonb)', () => {
    const asJsonb = (value: unknown): unknown => {
      if (Array.isArray(value)) return value.map(asJsonb)
      if (typeof value !== 'object' || value === null) return value
      return Object.fromEntries(
        Object.entries(value)
          .sort(([a], [b]) => a.length - b.length || (a < b ? -1 : a > b ? 1 : 0))
          .map(([key, inner]) => [key, asJsonb(inner)]),
      )
    }
    const served = buildFormModel(
      asJsonb(read('forms/micro/culture.v3.schema.json')),
      asJsonb(read('forms/micro/culture.v3.ui.json')),
    )
    const servedPanel = served.fields[3]!.item!.fields[3]!
    expect(servedPanel.name).toBe('susceptibility')
    expect(servedPanel.members!.map((member) => member.name)).toEqual(
      panel.members!.map((member) => member.name),
    )
    expect(
      panelRows(served.fields[3]!.item!, servedPanel, { organism: 'KLEBSIELLA_PNEUMONIAE' }),
    ).toEqual(panelRows(v3Item, panel, { organism: 'KLEBSIELLA_PNEUMONIAE' }))
  })

  it.each([
    ['', 'no-organism'],
    [
      'ESCHERICHIA_COLI',
      ['AMP', 'CXM', 'CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT', 'NIT', 'FOS'],
    ],
    ['KLEBSIELLA_OXYTOCA', ['CXM', 'CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT', 'NIT']],
    ['ENTEROBACTER_CLOACAE', ['CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT', 'NIT']],
    ['MORGANELLA_MORGANII', ['CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT']],
    ['PROTEUS_MIRABILIS', ['AMP', 'CXM', 'CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'NOR', 'SXT']],
    ['SHIGELLA_SPP', ['AMP', 'CAZ', 'CIP', 'SXT']],
    ['PSEUDOMONAS_AERUGINOSA', ['TZP', 'CAZ', 'IPM', 'CIP']],
    ['ACINETOBACTER_BAUMANNII', ['CAZ', 'IPM', 'GEN', 'AMK', 'CIP', 'SXT']],
    ['STAPHYLOCOCCUS_AUREUS', ['OXA', 'CIP', 'SXT', 'ERY', 'CLI', 'VAN', 'LNZ']],
    ['ENTEROCOCCUS_FAECALIS', ['AMP', 'NIT', 'VAN', 'LNZ']],
    ['COAG_NEG_STAPHYLOCOCCI', 'no-panel'],
    ['CANDIDA_ALBICANS', 'no-panel'],
    ['OTHER_ORGANISM', 'no-panel'],
  ])('rows for %s: %j', (organism, expected) => {
    expect(codesFor(organism)).toEqual(expected)
  })

  it('agrees with the schema: every row accepts a letter and every other code is refused', () => {
    const organisms = Object.keys(v3Item.fields[0]!.optionGroups!)
    expect(organisms).toHaveLength(23)
    for (const organism of organisms) {
      const rows = codesFor(organism)
      for (const member of panel.members!) {
        const document = {
          specimen: 'URINE',
          category: 'ORGANISM_ISOLATED',
          isolates: [{ organism, screen_complete: false, susceptibility: { [member.name]: 'S' } }],
        }
        const accepted = attributeErrors(v3, document).length === 0
        expect(accepted, `${organism} ${member.name}`).toBe(
          Array.isArray(rows) && rows.includes(member.name),
        )
      }
    }
  })

  it('sends susceptibility only with a letter set: never {}, never for an organism without a panel', () => {
    const entry = (susceptibility: Record<string, string>, organism = 'ESCHERICHIA_COLI') => ({
      organism,
      screen_complete: false,
      susceptibility,
    })
    expect(toDocument(v3Item, entry({}))).toEqual({
      organism: 'ESCHERICHIA_COLI',
      screen_complete: false,
    })
    expect(toDocument(v3Item, entry({ CIP: '', GEN: '' }))).toEqual({
      organism: 'ESCHERICHIA_COLI',
      screen_complete: false,
    })
    expect(toDocument(v3Item, entry({ CIP: 'S', GEN: '' }))).toEqual({
      organism: 'ESCHERICHIA_COLI',
      screen_complete: false,
      susceptibility: { CIP: 'S' },
    })
    expect(toDocument(v3Item, entry({ CIP: 'S' }, 'CANDIDA_ALBICANS'))).toEqual({
      organism: 'CANDIDA_ALBICANS',
      screen_complete: false,
    })
    // A new entry holds no letters and sends none.
    const fresh = emptyItemValues(v3.fields[3]!)
    expect(fresh.susceptibility).toEqual({})
    expect(toDocument(v3Item, { ...fresh, organism: 'ESCHERICHIA_COLI' })).toEqual({
      organism: 'ESCHERICHIA_COLI',
      screen_complete: false,
    })
    // Only a restored document that held {} sends {} back (the fixture round trip).
    const restored = toFormValues(v3, fixture('valid-susceptibility-empty.json'))
    expect(toDocument(v3, restored)).toEqual(fixture('valid-susceptibility-empty.json'))
    // No letters is an empty value: such an entry holds nothing the user entered.
    expect(entryHasValues(v3Item, { ...fresh, susceptibility: { CIP: '' } })).toBe(false)
    expect(entryHasValues(v3Item, { ...fresh, susceptibility: { CIP: 'R' } })).toBe(true)
  })

  it('clears letters that are not rows after an organism change, and says so until the next change', () => {
    const coli: ItemValues = {
      organism: 'ESCHERICHIA_COLI',
      screen_complete: false,
      susceptibility: { AMP: 'R', CIP: 'S', FOS: 'S' },
    }
    const klebsiella = settleEntry(v3Item, { ...coli, organism: 'KLEBSIELLA_PNEUMONIAE' }, coli)
    expect(klebsiella.susceptibility).toEqual({ CIP: 'S' })
    expect(klebsiella._cleared_susceptibility).toBe(true)
    // The screen changes: nothing cleared, the note stays.
    const screened = settleEntry(v3Item, { ...klebsiella, screen_complete: true }, klebsiella)
    expect(screened._cleared_susceptibility).toBe(true)
    // Another organism, nothing cleared: the note goes; cleared letters do not come back.
    const back = settleEntry(v3Item, { ...screened, organism: 'ESCHERICHIA_COLI' }, screened)
    expect(back.susceptibility).toEqual({ CIP: 'S' })
    expect(back._cleared_susceptibility).toBe(false)
    // No organism, or one without a panel: every letter is cleared.
    for (const organism of ['', 'CANDIDA_ALBICANS']) {
      const none = settleEntry(v3Item, { ...coli, organism }, coli)
      expect(none.susceptibility).toEqual({})
      expect(none._cleared_susceptibility).toBe(true)
    }
    expect(
      toDocument(v3Item, settleEntry(v3Item, { ...coli, organism: 'CANDIDA_ALBICANS' }, coli)),
    ).toEqual({ organism: 'CANDIDA_ALBICANS', screen_complete: false })
  })

  it.each([
    ['/isolates/1/susceptibility/CIP', 'isolates.1.susceptibility.CIP', 'CIP'],
    ['/isolates/0/susceptibility/OXA', 'isolates.0.susceptibility.OXA', 'OXA'],
    ['/isolates/2/susceptibility', 'isolates.2.susceptibility', 'susceptibility'],
  ])('locates %s at %s', (pointer, path, name) => {
    const location = locateField(v3, pointer)!
    expect(location.path).toBe(path)
    expect(location.field.name).toBe(name)
    expect(location.parent?.name ?? null).toBe(name === 'susceptibility' ? null : 'susceptibility')
  })

  it.each([
    '/isolates/0/susceptibility/XYZ',
    '/isolates/0/susceptibility/cip',
    '/isolates/0/susceptibility/CIP/0',
    '/isolates/0/susceptibility/',
  ])('names no antibiotic the form does not have: %s', (pointer) => {
    expect(locateField(v3, pointer)).toBeNull()
  })

  it.each([
    [
      'susceptibility-bad-letter-second-isolate.json',
      'attributes.isolates.1.susceptibility.CIP',
      'Isolate 2: choose S, I, R or Not tested for CIP.',
    ],
    [
      'susceptibility-off-panel.json',
      'attributes.isolates.0.susceptibility.OXA',
      'Isolate 1: OXA is not on the antibiotic panel for this organism. Reload the page and enter the result again.',
    ],
    [
      'susceptibility-excluded-for-organism.json',
      'attributes.isolates.0.susceptibility.AMP',
      'Isolate 1: AMP is not on the antibiotic panel for this organism. Reload the page and enter the result again.',
    ],
    [
      'susceptibility-on-organism-without-panel.json',
      'attributes.isolates.0.susceptibility',
      'Isolate 1: there is no antibiotic panel for this organism. Reload the page and enter the result again.',
    ],
    [
      'susceptibility-unknown-antibiotic.json',
      null,
      'The form sent a field that is not part of it. Reload the page and enter the result again.',
    ],
  ])('words the browser’s check of %s at %s', (file, field, message) => {
    expect(attributeErrors(v3, fixture(file))).toEqual([{ field, message }])
  })

  it('maps the server’s attributes/isolates/1/susceptibility/CIP to that antibiotic of isolate 2, in the browser’s words', () => {
    const error = new ApiError(
      400,
      {
        status: 400,
        errors: [
          {
            field: 'attributes/isolates/1/susceptibility/CIP',
            message: 'is not one of the allowed values',
          },
          {
            field: 'attributes/isolates/0/susceptibility',
            message: 'contains a field that is not part of this form',
          },
          // CultureEntryIT (U1d): an off-panel letter, as the server words it.
          {
            field: 'attributes/isolates/2/susceptibility/AMP',
            message: 'must be left empty for this result',
          },
        ],
      },
      null,
    )
    expect(resultRejection(error, v3)).toEqual([
      {
        field: 'attributes.isolates.1.susceptibility.CIP',
        message: 'Isolate 2: choose S, I, R or Not tested for CIP.',
        entry: {
          group: 'isolates',
          index: 1,
          field: 'susceptibility.CIP',
          base: 'Choose S, I, R or Not tested for CIP.',
        },
      },
      {
        field: null,
        message:
          'The form sent a field that is not part of it. Reload the page and enter the result again.',
      },
      {
        field: 'attributes.isolates.2.susceptibility.AMP',
        message:
          'Isolate 3: AMP is not on the antibiotic panel for this organism. Reload the page and enter the result again.',
        entry: {
          group: 'isolates',
          index: 2,
          field: 'susceptibility.AMP',
          base: 'AMP is not on the antibiotic panel for this organism. Reload the page and enter the result again.',
        },
      },
    ])
  })

  it('lists every antibiotic of every entry as a place an error can stand', () => {
    const paths = attributeErrorPaths(v3, emptyFormValues(v3))
    expect(paths).toContain('isolates.0.susceptibility')
    expect(paths).toContain('isolates.2.susceptibility.LNZ')
    expect(paths.indexOf('isolates.0.phenotypes')).toBeLessThan(
      paths.indexOf('isolates.0.susceptibility'),
    )
    expect(paths.indexOf('isolates.0.susceptibility.AMP')).toBeLessThan(
      paths.indexOf('isolates.1.organism'),
    )
  })

  it('the panel’s texts name no antibiotic as a choice and give no advice (D51)', () => {
    const texts = [
      panel.label,
      panel.description ?? '',
      panel.panel!.illustrative ?? '',
      NO_ORGANISM_TEXT,
      NO_PANEL_TEXT,
      CLEARED_LETTERS_NOTE,
      URINE_ONLY_TEXT,
      ...LETTER_CHOICES.map((choice) => choice.label),
    ]
    for (const text of texts) {
      expect(text).not.toMatch(D51_BANNED)
      expect(text).not.toMatch(TREATMENT_WORDS)
    }
    expect([NO_ORGANISM_TEXT, NO_PANEL_TEXT, CLEARED_LETTERS_NOTE, URINE_ONLY_TEXT]).toEqual([
      'Choose the organism first.',
      'There is no antibiotic panel for this organism.',
      "Susceptibility results for antibiotics not on this organism's panel were cleared.",
      '(urine isolates)',
    ])
  })
})

describe('susceptibility shapes outside what the form understands are configuration errors', () => {
  const letter = { type: 'string', enum: ['S', 'I', 'R'] }
  const panelOf = (extra: Record<string, unknown> = {}) => ({
    type: 'object',
    additionalProperties: false,
    properties: { CIP: letter, GEN: letter },
    'x-panels': [
      { group: 'G', label: [{ text: 'Group G', italic: false }], antibiotics: ['CIP', 'GEN'] },
    ],
    ...extra,
  })
  const form = (
    susceptibility: unknown,
    kind: unknown = { type: 'string', enum: ['K'], 'x-enum-groups': { K: 'G' } },
  ) => ({
    type: 'object',
    properties: {
      entries: {
        type: 'array',
        maxItems: 2,
        items: {
          type: 'object',
          additionalProperties: false,
          properties: { kind, susceptibility },
        },
      },
    },
  })

  it('accepts the minimal shape', () => {
    const model = buildFormModel(form(panelOf({ 'x-panel-exclusions': { K: ['GEN'] } })), {})
    const item = model.fields[0]!.item!
    const field = item.fields[1]!
    expect(field.widget).toBe('panel')
    expect(panelRows(item, field, { kind: 'K' })).toMatchObject({ kind: 'rows' })
    const rows = panelRows(item, field, { kind: 'K' })
    expect(rows.kind === 'rows' ? rows.members.map((member) => member.name) : []).toEqual(['CIP'])
  })

  it.each([
    ['an object outside a group', { type: 'object', properties: { susceptibility: panelOf() } }],
    ['an open object', form(panelOf({ additionalProperties: true }))],
    ['a lower-case code', form(panelOf({ properties: { cip: letter } }))],
    [
      'a result that is not a string enum',
      form(panelOf({ properties: { CIP: { type: 'number' }, GEN: letter } })),
    ],
    ['no x-panels', form(panelOf({ 'x-panels': undefined }))],
    [
      'a panel naming a code the object does not have',
      form(
        panelOf({
          'x-panels': [{ group: 'G', label: [{ text: 'G', italic: false }], antibiotics: ['XYZ'] }],
        }),
      ),
    ],
    [
      'a label run without italic',
      form(panelOf({ 'x-panels': [{ group: 'G', label: [{ text: 'G' }], antibiotics: ['CIP'] }] })),
    ],
    [
      'an empty label',
      form(panelOf({ 'x-panels': [{ group: 'G', label: [], antibiotics: ['CIP'] }] })),
    ],
    [
      'a blank label',
      form(
        panelOf({
          'x-panels': [{ group: 'G', label: [{ text: ' ', italic: false }], antibiotics: ['CIP'] }],
        }),
      ),
    ],
    [
      'a panel for an unknown group',
      form(
        panelOf({
          'x-panels': [{ group: 'H', label: [{ text: 'H', italic: false }], antibiotics: ['CIP'] }],
        }),
      ),
    ],
    [
      'an exclusion for an unknown organism',
      form(panelOf({ 'x-panel-exclusions': { L: ['CIP'] } })),
    ],
    ['an urine-only code the object does not have', form(panelOf({ 'x-urine-only': ['NIT'] }))],
    ['a panel without a grouped sibling', form(panelOf(), { type: 'string', enum: ['K'] })],
  ])('%s', (_name, schema) => {
    expect(() => buildFormModel(schema, {})).toThrow(FormConfigError)
  })
})

describe('array shapes outside what the form understands are configuration errors', () => {
  const group = (items: Record<string, unknown>, extra: Record<string, unknown> = {}) => ({
    type: 'object',
    properties: { entries: { type: 'array', maxItems: 2, items, ...extra } },
  })
  const entry = (properties: Record<string, unknown>) => ({
    type: 'object',
    additionalProperties: false,
    properties,
  })
  const multi = (extra: Record<string, unknown> = {}) => ({
    type: 'array',
    uniqueItems: true,
    maxItems: 2,
    items: { type: 'string', enum: ['A', 'B'] },
    ...extra,
  })

  it.each([
    ['a multi-select outside a group', { type: 'object', properties: { tags: multi() } }],
    [
      'a group inside a group',
      group(entry({ inner: { type: 'array', maxItems: 1, items: entry({}) } })),
    ],
    ['a group without maxItems', group(entry({}), { maxItems: undefined })],
    ['minItems above maxItems', group(entry({}), { minItems: 3 })],
    ['a multi-select without uniqueItems', group(entry({ tags: multi({ uniqueItems: false }) }))],
    [
      'a list of numbers',
      group(entry({ tags: { type: 'array', maxItems: 2, items: { type: 'number' } } })),
    ],
    [
      'eligibility without a grouped sibling',
      group(entry({ tags: multi({ 'x-eligible-groups': { A: ['G'], B: ['G'] } }) })),
    ],
    [
      'eligibility missing an option',
      group(
        entry({
          kind: { type: 'string', enum: ['K'], 'x-enum-groups': { K: 'G' } },
          tags: multi({ 'x-eligible-groups': { A: ['G'] } }),
        }),
      ),
    ],
    [
      'a group missing an option',
      group(entry({ kind: { type: 'string', enum: ['K', 'L'], 'x-enum-groups': { K: 'G' } } })),
    ],
    ['a widget on a list', group(entry({}))],
  ])('%s', (name, schema) => {
    const ui = name === 'a widget on a list' ? { widgets: { entries: 'select' } } : {}
    expect(() => buildFormModel(schema, ui)).toThrow(FormConfigError)
  })

  it('accepts a minimal group with a multi-select and its eligibility', () => {
    const model: FormModel = buildFormModel(
      group(
        entry({
          kind: { type: 'string', enum: ['K', 'L'], 'x-enum-groups': { K: 'G', L: 'H' } },
          tags: multi({ 'x-eligible-groups': { A: ['G'], B: ['G', 'H'] } }),
        }),
      ),
      {},
    )
    const entries: FormField = model.fields[0]!
    expect(entries).toMatchObject({
      widget: 'group',
      minItems: 0,
      maxItems: 2,
      itemLabel: 'entries',
    })
    const tags = entries.item!.fields[1]!
    expect(applicableOptions(entries.item!, tags, { kind: 'L' }).map((o) => o.value)).toEqual(['B'])
  })
})
