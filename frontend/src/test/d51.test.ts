import { describe, expect, it } from 'vitest'

import { configuredAntibiotics } from './entryBackend'
import {
  CULTURE_FORM_NAME_SLOTS,
  D51_BANNED,
  DASHBOARD_NAME_SLOTS,
  referenceAntibioticNames,
  RESULT_PAGE_NAME_SLOTS,
  d51Hits,
  namesIn,
  textOutsideAgentNames,
  TREATMENT_WORDS,
  withoutJoiners,
  type AgentNameSlots,
} from './d51'

/*
 * The narrowed D51 scan's helpers (plan S3b.13, "D51 scans: narrowed, not weakened"; U5
 * review): a name slot is allowed only directly in one of the page's permitted containers and
 * only holding exactly a reference name, else the scan fails; its text is then left out, and
 * the rest is scanned with its whitespace normalised. Synthetic markup only.
 */

const NAMES = referenceAntibioticNames()
const DASHBOARD: AgentNameSlots = { names: NAMES, permitted: DASHBOARD_NAME_SLOTS }

const slot = (text: string) => `<span data-slot="antibiogram-agent-name">${text}</span>`
/** The antibiogram section with one key line and one header holding the given slot texts. */
const section = (keyName = 'Ciprofloxacin', headerName = 'Ciprofloxacin', extra = '') => `
  <section data-slot="amr-antibiogram">
    <h2>Antibiogram</h2>
    <table>
      <caption><h3>Enterobacterales</h3></caption>
      <thead><tr><th><span data-slot="antibiogram-header-name">${slot(headerName)}, CIP, Watch</span></th></tr></thead>
      <tbody><tr><td>86.2%</td></tr></tbody>
    </table>
    <ul data-slot="antibiogram-key"><li data-slot="antibiogram-key-line">CIP ${slot(keyName)} Watch</li></ul>
    ${extra}
  </section>`

function markup(html: string): Element {
  const root = document.createElement('main')
  root.innerHTML = html
  return root
}

describe('referenceAntibioticNames', () => {
  it('reads every name of antibiotics.json, in its order', () => {
    expect(NAMES).toEqual(configuredAntibiotics().antibiotics.map((entry) => entry.name))
    expect(NAMES).toContain('Fosfomycin (oral)')
    expect(NAMES).toContain('Trimethoprim-sulfamethoxazole')
  })
})

describe('textOutsideAgentNames on the dashboard', () => {
  it('leaves out the permitted slots holding a reference name, keeping the words apart', () => {
    const root = markup(`<h2>Cultures</h2>${section()}`)
    const outside = textOutsideAgentNames(root, DASHBOARD)
    expect(outside).toBe('Cultures Antibiogram Enterobacterales , CIP, Watch 86.2% CIP Watch')
    expect(outside).not.toMatch(D51_BANNED)
    // The page itself is untouched.
    expect(root.textContent).toContain('Ciprofloxacin')
  })

  it('puts a space where a slot was, so the words either side never join', () => {
    // A permitted key line with no whitespace of its own around the slot.
    const root = markup(
      `<section data-slot="amr-antibiogram"><ul data-slot="antibiogram-key"><li data-slot="antibiogram-key-line">CIP${slot('Ciprofloxacin')}Watch</li></ul></section>`,
    )
    expect(textOutsideAgentNames(root, DASHBOARD)).toBe('CIP Watch')
  })

  it('keeps a name written outside any slot', () => {
    const outside = textOutsideAgentNames(markup(`${section()}<p>and ciprofloxacin</p>`), DASHBOARD)
    expect(outside).toMatch(D51_BANNED)
  })

  it('refuses a slot elsewhere on the Microbiology page', () => {
    const root = markup(
      `<section aria-label="Priority resistance"><p>${slot('Imipenem')}</p></section>${section()}`,
    )
    expect(() => textOutsideAgentNames(root, DASHBOARD)).toThrow(
      /outside the permitted places, in <p data-slot="">: "Imipenem"/,
    )
  })

  it.each([
    ['a note', `<p data-slot="antibiogram-note">${slot('Imipenem')}</p>`],
    ['a caption', `<h3>${slot('Imipenem')}</h3>`],
    ['a cell', `<table><tbody><tr><td>${slot('Imipenem')}</td></tr></tbody></table>`],
    [
      'a key line, nested',
      `<ul data-slot="antibiogram-key"><li data-slot="antibiogram-key-line"><b>${slot('Imipenem')}</b></li></ul>`,
    ],
    [
      'a key line outside a key',
      `<div><p data-slot="antibiogram-key-line">${slot('Imipenem')}</p></div>`,
    ],
  ])('refuses a slot elsewhere inside the antibiogram section: %s', (_, extra) => {
    expect(() =>
      textOutsideAgentNames(markup(section(undefined, undefined, extra)), DASHBOARD),
    ).toThrow(/outside the permitted places/)
  })

  it('refuses a key line or header line outside the antibiogram section', () => {
    const elsewhere = `<ul data-slot="antibiogram-key"><li data-slot="antibiogram-key-line">${slot('Imipenem')}</li></ul>`
    expect(() => textOutsideAgentNames(markup(`${section()}${elsewhere}`), DASHBOARD)).toThrow(
      /outside the permitted places/,
    )
  })

  it.each([
    ['a name plus words', 'Ciprofloxacin, first choice'],
    ['a name plus a word', 'Ciprofloxacin preferred'],
    ['a different case', 'ciprofloxacin'],
    ['a space around it', ' Ciprofloxacin'],
    ['advice alone', 'recommended'],
  ])('refuses a permitted slot holding %s', (_, text) => {
    expect(() => textOutsideAgentNames(markup(section(text)), DASHBOARD)).toThrow(
      /not exactly a reference name, in <li data-slot="antibiogram-key-line">/,
    )
    expect(() => textOutsideAgentNames(markup(section(undefined, text)), DASHBOARD)).toThrow(
      /not exactly a reference name, in <span data-slot="antibiogram-header-name">/,
    )
  })

  it('refuses a slot whose name is not on the list given', () => {
    expect(() =>
      textOutsideAgentNames(markup(section()), {
        names: ['Imipenem'],
        permitted: DASHBOARD_NAME_SLOTS,
      }),
    ).toThrow(/not exactly a reference name/)
  })

  it.each([
    ['repeated spaces', 'first  choice'],
    ['a newline', 'first\nchoice'],
    ['a tab and a newline', 'first\t\n choice'],
    ['a no-break space', 'first\u00a0choice'],
    ['a word joiner', 'first-\u2060choice'],
  ])('normalises whitespace before the lists: %s', (_, phrase) => {
    const outside = textOutsideAgentNames(
      markup(`${section()}<p>The ${phrase} here.</p>`),
      DASHBOARD,
    )
    expect(d51Hits(outside)).not.toEqual([])
    expect(outside).not.toMatch(/[\t\n\u00a0]| {2}/)
  })

  it('matches with the word joiners kept as well as removed (U5 review)', () => {
    const scanned = (phrase: string) =>
      textOutsideAgentNames(markup(`${section()}<p>${phrase}</p>`), DASHBOARD)
    // Kept: a joiner is not a letter, so "should" stays a word; removed, it would read "shouldnot".
    const should = scanned('You should\u2060not choose a drug.')
    expect(should).toContain('\u2060')
    expect(TREATMENT_WORDS.test(withoutJoiners(should))).toBe(false)
    expect(d51Hits(should)).toEqual(['should'])
    // Kept: "of choice" before the joiner; removed, it would read "of choicehere".
    const ofChoice = scanned('The agent of choice\u2060here.')
    expect(TREATMENT_WORDS.test(withoutJoiners(ofChoice))).toBe(false)
    expect(d51Hits(ofChoice)).toEqual(['of choice'])
    // Removed: "first-" and a joiner before "choice" reads "first-choice"; kept, it is split.
    const firstChoice = scanned('The first-\u2060choice drug.')
    expect(D51_BANNED.test(firstChoice)).toBe(false)
    expect(d51Hits(firstChoice)).toEqual(['first-choice'])
    // Clean text has no hit either way.
    expect(d51Hits(scanned('Escherichia coli\u2060 86.2%'))).toEqual([])
  })

  it('normalises the joiner-free variant again: a joiner between two spaces (U5 review)', () => {
    const scanned = (phrase: string) =>
      textOutsideAgentNames(markup(`${section()}<p>${phrase}</p>`), DASHBOARD)
    // Space, joiner, space: removing the joiner leaves two spaces, made one again.
    expect(withoutJoiners('first \u2060 choice')).toBe('first choice')
    expect(d51Hits(scanned('The first \u2060 choice drug.'))).toEqual(['first choice'])
    expect(d51Hits(scanned('The agent of \u2060 choice here.'))).toEqual(['of choice'])
  })

  /*
   * The other places a joiner can sit, each giving exactly what both variants normalised alike
   * give: kept, a joiner is a non-word character between words; removed, the words close up
   * and the whitespace is made one space again.
   */
  it.each([
    ['a joiner at the start', '\u2060should we', ['should']],
    ['a joiner at the end', 'we should\u2060', ['should']],
    ['a space and a joiner at the end', 'first-choice \u2060', ['first-choice']],
    ['several joiners in a row, no space', 'first-\u2060\u2060\u2060choice', ['first-choice']],
    ['several joiners between spaces', 'of \u2060\u2060 \u2060 choice', ['of choice']],
    ['a joiner inside a word', 'sho\u2060uld', ['should']],
    ['a joiner between a hyphen and a word', 'first-\u2060choice', ['first-choice']],
    ['a joiner before a hyphen', 'first\u2060-choice', ['first-choice']],
    ['a joiner after a no-break space', 'first\u00a0\u2060choice', ['first choice']],
    ['a joiner before a no-break space', 'first\u2060\u00a0choice', ['first choice']],
    ['no-break spaces either side of a joiner', 'first\u00a0\u2060\u00a0choice', ['first choice']],
    ['joiners only, no words', '\u2060 \u2060', []],
    ['words a joiner keeps apart with no space', 'of\u2060choice', []],
  ])('%s', (_, phrase, hits) => {
    const outside = textOutsideAgentNames(markup(`<p>${phrase}</p>`), DASHBOARD)
    expect(d51Hits(outside)).toEqual(hits)
    // The joiner-free variant is normalised: no doubled, leading or trailing space.
    expect(withoutJoiners(outside)).not.toMatch(/ {2}|^ | $|[\t\n\u00a0\u2060]/)
  })

  it('finds a reference name with or without word joiners, in any case', () => {
    expect(namesIn('Cipro\u2060floxacin here', NAMES)).toEqual(['Ciprofloxacin'])
    expect(namesIn('and ciprofloxacin', NAMES)).toEqual(['Ciprofloxacin'])
    expect(namesIn('CIP Watch', NAMES)).toEqual([])
  })

  it('normalises whitespace before the treatment words too', () => {
    const outside = textOutsideAgentNames(markup(`<p>of\u00a0\n choice</p>`), DASHBOARD)
    expect(outside).toBe('of choice')
    expect(outside).toMatch(TREATMENT_WORDS)
  })
})

describe('textOutsideAgentNames on the culture form and the result page', () => {
  const formRow = (text: string) =>
    `<div data-slot="susceptibility-row"><span data-slot="susceptibility-label">${slot(text)} <span>FOS</span> <span>(urine isolates)</span></span></div>`
  const resultTable = (text: string) =>
    `<section data-slot="susceptibility-results"><div data-slot="isolate-susceptibility"><table><thead><tr><th>Antibiotic</th></tr></thead><tbody><tr><th>${slot(text)} <span>FOS</span></th><td>Susceptible (S)</td></tr></tbody></table></div></section>`

  it('allows the form row label with CULTURE_FORM_NAME_SLOTS only', () => {
    const root = markup(formRow('Fosfomycin (oral)'))
    expect(textOutsideAgentNames(root, { names: NAMES, permitted: CULTURE_FORM_NAME_SLOTS })).toBe(
      'FOS (urine isolates)',
    )
    expect(() => textOutsideAgentNames(root, DASHBOARD)).toThrow(/outside the permitted places/)
    expect(() =>
      textOutsideAgentNames(markup(formRow('Fosfomycin (oral) first-line')), {
        names: NAMES,
        permitted: CULTURE_FORM_NAME_SLOTS,
      }),
    ).toThrow(/not exactly a reference name/)
  })

  it('allows the result page Antibiotic cell with RESULT_PAGE_NAME_SLOTS only', () => {
    const root = markup(resultTable('Fosfomycin (oral)'))
    expect(textOutsideAgentNames(root, { names: NAMES, permitted: RESULT_PAGE_NAME_SLOTS })).toBe(
      // Cells join with no space, as textContent (and toHaveTextContent) read them.
      'Antibiotic FOSSusceptible (S)',
    )
    expect(() => textOutsideAgentNames(root, DASHBOARD)).toThrow(/outside the permitted places/)
    expect(() =>
      textOutsideAgentNames(root, { names: NAMES, permitted: CULTURE_FORM_NAME_SLOTS }),
    ).toThrow(/outside the permitted places/)
  })
})
