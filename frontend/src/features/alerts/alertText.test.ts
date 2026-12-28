import { describe, expect, it } from 'vitest'

import { formatDateTime } from '@/lib/format'
import { creAlert, DIRECTOR_WITH_MICRO, LOTS, MICRO_HEAD, qcAlert } from '@/test/alertsBackend'
import { ME_FIXTURES } from '@/test/meFixtures'
import { asRead } from '@/test/text'

import {
  alertName,
  alertsDescription,
  alertSourcesFor,
  compareAlerts,
  controlLabel,
  meaningsHeading,
  ruleColumnHeading,
  ruleLabel,
  ruleMeaning,
  sortedRuleCodes,
  subjectName,
  testLabel,
  testName,
  whatRaisesAlerts,
} from './alertText'

const RUN_AT = '2026-11-18T14:57:00Z'
/** "level 1" is kept on one line with a no-break space. */
const NBSP = String.fromCharCode(0xa0)

describe('alert words (S3.4)', () => {
  it("names a QC run's alert by its test, run time (Guyana time) and rule", () => {
    const alert = qcAlert(1, { runAt: RUN_AT })
    expect(testName(alert)).toBe('Glucose')
    expect(formatDateTime(RUN_AT)).toMatch(/10:57$/)
    expect(subjectName(alert)).toBe(`Glucose QC run of ${formatDateTime(RUN_AT)}`)
    expect(alertName(alert)).toBe(`Glucose QC run of ${formatDateTime(RUN_AT)}, rule 1-3s`)
  })

  it('adds the control to the test when it is named', () => {
    const alert = qcAlert(1)
    expect(testLabel(alert, 'level 2')).toBe('Glucose (level 2)')
    expect(testLabel(alert, undefined)).toBe('Glucose')
    expect(
      testLabel({ ...alert, subject: { type: 'QC_RUN', runId: 'r' } }, 'level 1'),
    ).toBeUndefined()
  })

  it('names the level of a numeric control, but none for rules that span the levels of a run', () => {
    const [level1, level2] = LOTS
    expect(controlLabel(qcAlert(1, { ruleCode: '1-3s' }), level1)).toBe(`level${NBSP}1`)
    expect(controlLabel(qcAlert(1, { ruleCode: '4-1s' }), level2)).toBe(`level${NBSP}2`)
    expect(controlLabel(qcAlert(1, { ruleCode: '10x' }), level2)).toBe(`level${NBSP}2`)
    // R-4s is about two levels of one run; 2-2s may be (two levels in one run).
    expect(controlLabel(qcAlert(1, { ruleCode: 'R-4s' }), level1)).toBeUndefined()
    expect(controlLabel(qcAlert(1, { ruleCode: '2-2s' }), level1)).toBeUndefined()
    expect(controlLabel(qcAlert(1), undefined)).toBeUndefined()
  })

  it('names a kit control as the hub does, in lower case mid-sentence', () => {
    const kit = LOTS[2]!
    const alert = qcAlert(1, { ruleCode: 'KIT_CONTROL_MISMATCH' })
    expect(controlLabel(alert, kit)).toBe('positive control')
    expect(controlLabel(alert, { ...kit, controlName: 'Negative control' })).toBe(
      'negative control',
    )
    expect(controlLabel(alert, { ...kit, controlName: 'NS1 control' })).toBe('NS1 control')
    expect(controlLabel(alert, { ...kit, controlName: null })).toBeUndefined()
    expect(
      testLabel(
        {
          ...alert,
          subject: { ...alert.subject, test: { code: 'dengue_ns1', name: 'Dengue NS1 antigen' } },
        },
        controlLabel(alert, { ...kit, controlName: 'Negative control' }),
      ),
    ).toBe('Dengue NS1 antigen (negative control)')
  })

  it('names a limit control by its name mid-sentence, never by its level (S3.13 U4b1b)', () => {
    const limit = {
      ...LOTS[0]!,
      department: 'serology',
      test: 'hiv_elisa',
      controlType: 'limit' as const,
      controlName: 'Antigen positive control',
      level: 4,
      targetMean: null,
      targetSd: null,
      limitSide: 'above' as const,
      limitValue: 0.9,
      unit: 'OD',
      displayDecimals: 3,
    }
    const alert = qcAlert(1, {
      ruleCode: 'KIT_LIMIT',
      subject: {
        type: 'QC_RUN',
        runId: 'r',
        runAt: RUN_AT,
        test: { code: 'hiv_elisa', name: 'HIV Ag/Ab ELISA' },
      },
    })
    expect(controlLabel(alert, limit)).toBe('antigen positive control')
    expect(testLabel(alert, controlLabel(alert, limit))).toBe(
      'HIV Ag/Ab ELISA (antigen positive control)',
    )
    expect(alertName(alert)).toBe(
      `HIV Ag/Ab ELISA QC run of ${formatDateTime(RUN_AT)}, rule Outside kit limit`,
    )
  })

  it('does without a test name or run time', () => {
    const alert = qcAlert(1, { ruleCode: '2-2s', subject: { type: 'QC_RUN', runId: 'r' } })
    expect(testName(alert)).toBeUndefined()
    expect(subjectName(alert)).toBe('QC run')
    expect(alertName(alert)).toBe('QC run, rule 2-2s')
  })

  it("names a result's alert by its test, its finding and when it was raised (S3b.11 UI review)", () => {
    const alert = qcAlert(1, {
      ruleCode: 'CRITICAL',
      subject: { type: 'RESULT', resultId: 'x', test: { code: 'potassium', name: 'Potassium' } },
    })
    const raised = formatDateTime(alert.createdAt)
    expect(subjectName(alert)).toBe(`Potassium result with CRITICAL raised ${raised}`)
    // A finding is not a rule: no ", rule …" after it.
    expect(alertName(alert)).toBe(`Potassium result with CRITICAL raised ${raised}`)
    expect(subjectName({ ...alert, subject: { type: 'RESULT', resultId: 'x' } })).toBe(
      `Result with CRITICAL raised ${raised}`,
    )
  })
})

describe('rule words (S3.4, lab-qc-statistics)', () => {
  it.each([
    ['1-3s', 'One reading more than 3 SD from the mean.'],
    [
      '2-2s',
      'Two readings beyond the same 2 SD limit: two in a row of the same control lot and level across runs, or two levels in one run.',
    ],
    ['R-4s', 'In one run, one level above +2 SD and another below −2 SD.'],
    [
      '4-1s',
      'Four readings in a row of the same control lot and level across runs, beyond the same 1 SD limit.',
    ],
    [
      '10x',
      'Ten readings in a row of the same control lot and level across runs, on the same side of the mean.',
    ],
    ['KIT_CONTROL_MISMATCH', 'A kit control did not give its expected result.'],
    // S3.13: the ELISA's limit controls.
    [
      'KIT_LIMIT',
      "A control's optical density was outside the kit's limit, so the run is not valid.",
    ],
    // S3b.11: the phenotype as the culture form labels it (D73); no advice (D51).
    [
      'CRE',
      'An isolate in this culture was recorded with CRE (carbapenemase or carbapenem resistance).',
    ],
  ])('explains %s in one line', (code, meaning) => {
    expect(ruleMeaning(code)).toBe(meaning)
  })

  it('shows codes as they are, except the kit control mismatch; unknown codes have no meaning', () => {
    expect(ruleLabel('1-3s')).toBe('1-3s')
    expect(ruleLabel('KIT_CONTROL_MISMATCH')).toBe('Kit control mismatch')
    expect(ruleLabel('KIT_LIMIT')).toBe('Outside kit limit')
    expect(ruleLabel('NEW_RULE')).toBe('NEW_RULE')
    expect(ruleMeaning('NEW_RULE')).toBeUndefined()
  })

  it('lists CRE after every QC rule, and before unknown codes (S3b.11)', () => {
    expect(ruleLabel('CRE')).toBe('CRE')
    expect(sortedRuleCodes(['CRE', 'ZZ', '1-2s', 'KIT_CONTROL_MISMATCH', '10x', '1-3s'])).toEqual([
      '1-3s',
      '10x',
      'KIT_CONTROL_MISMATCH',
      '1-2s',
      'CRE',
      'ZZ',
    ])
  })

  it('lists the kit limit after the kit control mismatch, before 1-2s and CRE (S3.13 U4b1b)', () => {
    expect(sortedRuleCodes(['CRE', '1-2s', 'KIT_LIMIT', 'KIT_CONTROL_MISMATCH', '1-3s'])).toEqual([
      '1-3s',
      'KIT_CONTROL_MISMATCH',
      'KIT_LIMIT',
      '1-2s',
      'CRE',
    ])
  })

  it("lists distinct rules in the charts' order, unknown codes last", () => {
    expect(sortedRuleCodes(['10x', 'ZZ', '1-3s', '4-1s', '2-2s', '1-3s', 'R-4s'])).toEqual([
      '1-3s',
      '2-2s',
      'R-4s',
      '4-1s',
      '10x',
      'ZZ',
    ])
  })
})

describe('alert order (S3.4)', () => {
  it('newest first; at the same moment newest run first, then by rule', () => {
    const raised = '2026-11-18T15:00:00Z'
    const late = '2026-11-18T14:50:00Z'
    const early = '2026-11-18T14:40:00Z'
    const at = (id: number, rule: string, runAt: string, createdAt = raised) =>
      qcAlert(id, { ruleCode: rule, runAt, createdAt })
    const alerts = [
      at(1, '10x', late),
      at(2, '1-3s', early),
      at(3, '2-2s', late),
      at(4, '1-3s', late),
      at(5, '1-3s', late, '2026-11-18T15:05:00Z'),
    ]
    expect([...alerts].sort(compareAlerts).map((alert) => alert.ruleCode + '@' + alert.id)).toEqual(
      [alerts[4], alerts[3], alerts[2], alerts[0], alerts[1]].map(
        (alert) => alert.ruleCode + '@' + alert.id,
      ),
    )
  })

  it('a CRE alert (no run time) raised at the same moment as QC alerts comes after them, in a fixed order (S3b.11)', () => {
    const raised = '2026-11-18T15:00:00Z'
    const cre = creAlert(1, { createdAt: raised })
    const kit = qcAlert(2, { ruleCode: 'KIT_CONTROL_MISMATCH', createdAt: raised })
    const glucose = qcAlert(3, { ruleCode: '1-3s', createdAt: raised })
    const newer = creAlert(4, { createdAt: '2026-11-18T15:01:00Z' })
    const expected = [newer, glucose, kit, cre].map((alert) => alert.id)
    for (const given of [
      [cre, kit, glucose, newer],
      [newer, glucose, cre, kit],
      [kit, cre, newer, glucose],
    ]) {
      expect([...given].sort(compareAlerts).map((alert) => alert.id)).toEqual(expected)
    }
  })
})

describe('alert order is one order whatever the input (S3b.11 code review)', () => {
  /** Every ordering of `items`. */
  const permutations = <T>(items: readonly T[]): T[][] =>
    items.length <= 1
      ? [[...items]]
      : items.flatMap((item, index) =>
          permutations([...items.slice(0, index), ...items.slice(index + 1)]).map((rest) => [
            item,
            ...rest,
          ]),
        )

  it('a QC alert with an unknown rule on the later run, a 1-3s on an earlier run and a CRE alert, raised together', () => {
    const raised = '2026-11-18T15:00:00Z'
    // Without the subject type first these three form a cycle: by run time the unknown rule
    // precedes the 1-3s, by rule the 1-3s precedes the CRE, and by rule the CRE precedes the unknown.
    const unknownLater = qcAlert(1, {
      ruleCode: 'NEW_RULE',
      runAt: '2026-11-18T14:50:00Z',
      createdAt: raised,
    })
    const earlier13s = qcAlert(2, {
      ruleCode: '1-3s',
      runAt: '2026-11-18T14:40:00Z',
      createdAt: raised,
    })
    const cre = creAlert(3, { createdAt: raised })
    const expected = [unknownLater, earlier13s, cre].map((alert) => alert.id)
    const orders = permutations([unknownLater, earlier13s, cre])
    expect(orders).toHaveLength(6)
    for (const given of orders) {
      expect([...given].sort(compareAlerts).map((alert) => alert.id)).toEqual(expected)
    }
    // And the comparison agrees with itself both ways round.
    for (const [a, b] of [
      [unknownLater, earlier13s],
      [earlier13s, cre],
      [unknownLater, cre],
    ] as const) {
      expect(Math.sign(compareAlerts(a, b))).toBe(-Math.sign(compareAlerts(b, a)))
      expect(compareAlerts(a, b)).toBeLessThan(0)
    }
  })

  it('QC alerts without a run time come after those with one, then by rule', () => {
    const raised = '2026-11-18T15:00:00Z'
    const timed = qcAlert(1, { ruleCode: '10x', createdAt: raised })
    const untimed = qcAlert(2, {
      ruleCode: '1-3s',
      createdAt: raised,
      subject: { type: 'QC_RUN', runId: 'r' },
    })
    const cre = creAlert(3, { createdAt: raised })
    for (const given of permutations([cre, untimed, timed])) {
      expect([...given].sort(compareAlerts).map((alert) => alert.id)).toEqual(
        [timed, untimed, cre].map((alert) => alert.id),
      )
    }
  })
})

describe('CRE alert words (S3b.11)', () => {
  it('names the culture by its test, the finding CRE and the minute raised (Guyana time): alerts raised in different minutes have different names; within a minute the row tells them apart', () => {
    const alert = creAlert(1, { createdAt: '2026-11-22T20:13:00Z' })
    expect(testLabel(alert, undefined)).toBe('Culture')
    expect(formatDateTime(alert.createdAt)).toMatch(/16:13$/)
    const name = `Culture result with CRE raised ${formatDateTime(alert.createdAt)}`
    expect(subjectName(alert)).toBe(name)
    expect(alertName(alert)).toBe(name)
    expect(asRead(name)).toBe('Culture result with CRE raised 22 Nov 2026, 16:13')
    // Another culture's alert a minute later has another name; one in the same minute shares it.
    expect(alertName(creAlert(2, { createdAt: '2026-11-22T20:14:00Z' }))).not.toBe(name)
    expect(alertName(creAlert(3, { createdAt: '2026-11-22T20:13:40Z' }))).toBe(name)
    // Without RESULT_READ the API sends no test.
    expect(subjectName({ ...alert, subject: { type: 'RESULT', resultId: 'x' } })).toBe(
      `Result with CRE raised ${formatDateTime(alert.createdAt)}`,
    )
  })

  it('names the rule column and the help under the table for the reader: rules, findings or both', () => {
    const qcOnly = alertSourcesFor(ME_FIXTURES['haemchem.head'])
    const microOnly = alertSourcesFor(MICRO_HEAD)
    const both = alertSourcesFor(DIRECTOR_WITH_MICRO)
    expect(ruleColumnHeading(qcOnly)).toBe('Rule')
    expect(meaningsHeading(qcOnly)).toBe('What the rules mean')
    expect(ruleColumnHeading(both)).toBe('Rule or finding')
    expect(meaningsHeading(both)).toBe('What the rules and findings mean')
    expect(ruleColumnHeading(microOnly)).toBe('Finding')
    expect(meaningsHeading(microOnly)).toBe('What the findings mean')
  })

  it('says what can raise an alert: QC only, Microbiology only, or both', () => {
    expect(alertSourcesFor(ME_FIXTURES['haemchem.head'])).toEqual({ qc: true, cre: undefined })
    expect(alertSourcesFor(MICRO_HEAD)).toEqual({ qc: false, cre: 'Microbiology' })
    expect(alertSourcesFor(DIRECTOR_WITH_MICRO)).toEqual({ qc: true, cre: 'Microbiology' })

    expect(whatRaisesAlerts(alertSourcesFor(MICRO_HEAD))).toBe(
      'An alert appears here when a culture with CRE is saved in Microbiology.',
    )
    expect(whatRaisesAlerts(alertSourcesFor(ME_FIXTURES['haemchem.head']))).toBe(
      'An alert appears here when a QC run in one of your departments is rejected.',
    )
    expect(whatRaisesAlerts(alertSourcesFor(DIRECTOR_WITH_MICRO))).toBe(
      'An alert appears here when a QC run in one of your departments is rejected, or when a culture with CRE is saved in Microbiology.',
    )
  })

  it("describes the page by the user's alerts; QC only keeps the S3.4 line", () => {
    expect(alertsDescription(alertSourcesFor(ME_FIXTURES['haemchem.head']))).toBe(
      'Rejected QC runs in your departments. Acknowledge an alert once you have looked at it.',
    )
    expect(alertsDescription(alertSourcesFor(MICRO_HEAD))).toBe(
      'Cultures with CRE saved in Microbiology. Acknowledge an alert once you have looked at it.',
    )
    expect(alertsDescription(alertSourcesFor(DIRECTOR_WITH_MICRO))).toBe(
      'Rejected QC runs in your departments and cultures with CRE saved in Microbiology. Acknowledge an alert once you have looked at it.',
    )
  })

  it('no CRE text names an antibiotic, ranks one or gives treatment, isolation or prescribing advice (D51)', () => {
    const texts = [
      ruleMeaning('CRE')!,
      alertName(creAlert(1)),
      whatRaisesAlerts(alertSourcesFor(DIRECTOR_WITH_MICRO)),
      alertsDescription(alertSourcesFor(DIRECTOR_WITH_MICRO)),
      ruleColumnHeading(alertSourcesFor(DIRECTOR_WITH_MICRO)),
      meaningsHeading(alertSourcesFor(MICRO_HEAD)),
    ]
    // The one place a drug class may appear: inside the phenotype's own label, as the form records it (D73).
    const FORM_LABEL = 'CRE (carbapenemase or carbapenem resistance)'
    expect(texts[0]).toContain(FORM_LABEL)
    for (const text of texts.map((each) => each.replace(FORM_LABEL, 'CRE'))) {
      expect(text).not.toMatch(
        /penem\b|cillin|cephalo|ceftaz|colistin|tigecycl|vancomycin|antibiotic|treat|prescri|therap|recommend|first[- ]choice|\bisolation\b|should|must/i,
      )
      expect(text).not.toContain('!')
    }
  })
})
