import { describe, expect, it } from 'vitest'

import { ACTION_LABELS, actionText, entityText } from './auditDisplay'
import { auditEventsQueryOptions } from '@/api/audit'
import { encodeFakeCursor } from '@/test/fakeCursor'

import {
  AUDIT_ACTIONS,
  auditSearchSchema,
  isFiltered,
  toAuditQuery,
  withAuditFilters,
  withAuditPlace,
} from './auditSearch'

const parse = (raw: Record<string, unknown>) => auditSearchSchema.parse(raw)
/** The parsed search without keys whose value is undefined (what ends up in the URL). */
const inUrl = (search: object) =>
  Object.fromEntries(Object.entries(search).filter(([, value]) => value !== undefined))
/** A cursor as the API writes it (synthetic position). */
const CURSOR = encodeFakeCursor({
  dir: 'after',
  at: '2026-11-10T12:00:00Z',
  id: '0193a1b2-0000-7000-8000-000000000051',
})

describe('auditSearchSchema (plan S3.5, M1.15)', () => {
  it('keeps valid filters, a cursor and a row', () => {
    expect(
      inUrl(
        parse({
          department: 'haem-chem',
          action: 'EXPORT_CREATED',
          from: '2026-11-01',
          to: '2026-11-16',
          cursor: CURSOR,
          row: '51',
        }),
      ),
    ).toEqual({
      department: 'haem-chem',
      action: 'EXPORT_CREATED',
      from: '2026-11-01',
      to: '2026-11-16',
      cursor: CURSOR,
      row: 51,
    })
  })

  it('the first and last days survive a round trip beside a cursor and row: `from` and `row` are separate keys (Amendment 5)', () => {
    const raw = { from: '2026-10-01', to: '2026-10-31', cursor: CURSOR, row: 101 }
    const parsed = parse(raw)
    expect(inUrl(parsed)).toEqual(raw)
    expect(inUrl(parse(inUrl(parsed)))).toEqual(raw)
    expect(parsed.from).toBe('2026-10-01')
  })

  it.each([
    ['missing', {}],
    ['not a number', { row: 'abc' }],
    ['zero', { row: 0 }],
    ['negative', { row: -2 }],
    ['a fraction', { row: 1.5 }],
  ])('drops a row that is %s, keeping the cursor', (_, extra) => {
    const parsed = parse({ cursor: CURSOR, ...extra })
    expect(parsed.cursor).toBe(CURSOR)
    expect(parsed.row).toBeUndefined()
  })

  it('drops a row without a cursor, and the old page key', () => {
    expect(inUrl(parse({ row: 51, action: 'EXPORT_CREATED' }))).toEqual({
      action: 'EXPORT_CREATED',
    })
    expect(inUrl(parse({ page: '3' }))).toEqual({})
  })

  it('drops each unusable value on its own, so an odd address never shows an error page', () => {
    expect(
      inUrl(
        parse({
          department: 'Haem Chem',
          action: 'DELETED_EVERYTHING',
          from: '2026-02-30',
          to: '16/11/2026',
          cursor: 'not a cursor',
          row: 51,
        }),
      ),
    ).toEqual({})
    expect(parse({ cursor: `${CURSOR}==` }).cursor).toBeUndefined()
    expect(parse({ from: '1999-12-31' }).from).toBeUndefined()
  })

  it('drops both days when the last is before the first, and keeps one open end', () => {
    expect(parse({ from: '2026-11-16', to: '2026-11-01' })).toMatchObject({
      from: undefined,
      to: undefined,
    })
    expect(parse({ from: '2026-11-16', to: '2026-11-16' })).toMatchObject({
      from: '2026-11-16',
      to: '2026-11-16',
    })
    const openStart = parse({ to: '2026-11-16' })
    expect(openStart.from).toBeUndefined()
    expect(openStart.to).toBe('2026-11-16')
  })

  it('accepts every audited action', () => {
    for (const action of AUDIT_ACTIONS) expect(parse({ action }).action).toBe(action)
  })
})

describe('the API query', () => {
  it('sends only the filters set and the cursor; never a page or the row', () => {
    expect(toAuditQuery({})).toEqual({})
    expect(
      toAuditQuery({
        department: 'serology',
        action: 'RESULT_RECORDED',
        from: '2026-11-01',
        to: '2026-11-02',
        cursor: CURSOR,
        row: 51,
      }),
    ).toEqual({
      department: 'serology',
      action: 'RESULT_RECORDED',
      from: '2026-11-01',
      to: '2026-11-02',
      cursor: CURSOR,
    })
  })

  it('the row cannot affect data: identical API parameters and query keys for any row or none', () => {
    const at = (row: unknown) => {
      const query = toAuditQuery(parse({ action: 'EXPORT_CREATED', cursor: CURSOR, row }))
      return { query, key: auditEventsQueryOptions(query).queryKey }
    }
    const without = at(undefined)
    for (const row of [51, 101, 999_999, 'abc']) expect(at(row)).toEqual(without)
    expect(without.query).not.toHaveProperty('row')
    for (const part of without.key) {
      if (typeof part === 'object' && part !== null) expect(part).not.toHaveProperty('row')
    }
  })

  it('starts new filters at the first page, without cursor and row', () => {
    const search = { department: 'serology', cursor: CURSOR, row: 151 }
    expect(inUrl(withAuditFilters(search, { action: 'EXPORT_CREATED' }))).toEqual({
      action: 'EXPORT_CREATED',
    })
    expect(inUrl(withAuditFilters(search, { department: 'serology', from: '2026-11-01' }))).toEqual(
      { department: 'serology', from: '2026-11-01' },
    )
    expect(isFiltered({ cursor: CURSOR })).toBe(false)
    expect(isFiltered({ to: '2026-11-16' })).toBe(true)
  })

  it('moves between pages by cursor; the first page has neither cursor nor row', () => {
    const search = { department: 'serology', from: '2026-11-01' }
    expect(inUrl(withAuditPlace(search, { cursor: CURSOR, row: 51 }))).toEqual({
      department: 'serology',
      from: '2026-11-01',
      cursor: CURSOR,
      row: 51,
    })
    expect(inUrl(withAuditPlace({ ...search, cursor: CURSOR, row: 51 }, { row: 51 }))).toEqual(
      search,
    )
  })
})

describe('words for the table', () => {
  it('names every action in sentence case, and an unknown one from its code', () => {
    for (const action of AUDIT_ACTIONS) {
      const label = ACTION_LABELS[action]
      expect(label.charAt(0)).toBe(label.charAt(0).toUpperCase())
      expect(label.slice(1)).not.toMatch(/\b[A-Z][a-z]/)
    }
    expect(actionText('EXPORT_CREATED')).toBe('Export created')
    expect(actionText('AUDIT_PURGED')).toBe('Old audit records removed')
    // Main-application plan M3.10: the session store's two actions.
    expect(actionText('SIGNED_IN')).toBe('Signed in')
    expect(actionText('SIGNED_OUT')).toBe('Session ended')
    expect(AUDIT_ACTIONS).toEqual(expect.arrayContaining(['SIGNED_IN', 'SIGNED_OUT']))
    // M3.11: a refused sign-in of a known account.
    expect(actionText('SIGN_IN_REFUSED')).toBe('Sign-in refused')
    expect(AUDIT_ACTIONS).toContain('SIGN_IN_REFUSED')
    expect(actionText('USER_DISABLED')).toBe('User disabled')
  })

  it('lists a reference list loaded at start-up as an action filter, in words (main-application plan M6.1c)', () => {
    expect(AUDIT_ACTIONS).toContain('REFERENCE_RELEASE_LOADED')
    expect(auditSearchSchema.parse({ action: 'REFERENCE_RELEASE_LOADED' }).action).toBe(
      'REFERENCE_RELEASE_LOADED',
    )
    expect(actionText('REFERENCE_RELEASE_LOADED')).toBe('Reference list loaded')
    // The record kind in the same words as its action (UI review of unit M3-U3, finding 2), not the fallback's.
    expect(entityText('REFERENCE_RELEASE')).toBe('Reference list')
  })

  it('lists a file recorded as a load as an action filter, just before the reads (main-application plan S5.10h)', () => {
    const reads = AUDIT_ACTIONS.indexOf('SAMPLE_VIEWED')
    expect(AUDIT_ACTIONS.indexOf('IMPORT_BATCH_STAGED')).toBe(reads - 1)
    const action = auditSearchSchema.parse({ action: 'IMPORT_BATCH_STAGED' }).action
    expect(action).toBe('IMPORT_BATCH_STAGED')
    expect(actionText('IMPORT_BATCH_STAGED')).toBe('File uploaded')
    expect(entityText('LOAD')).toBe('Load')
  })

  it('lists the purge of old audit records as an action filter (M4.2)', () => {
    expect(AUDIT_ACTIONS.at(-2)).toBe('AUDIT_PURGED')
    expect(auditSearchSchema.parse({ action: 'AUDIT_PURGED' }).action).toBe('AUDIT_PURGED')
  })

  it('lists the retention purge as an action filter, in words (M4.16a)', () => {
    expect(AUDIT_ACTIONS.at(-1)).toBe('RETENTION_PURGED')
    expect(auditSearchSchema.parse({ action: 'RETENTION_PURGED' }).action).toBe('RETENTION_PURGED')
    expect(actionText('RETENTION_PURGED')).toBe('Old working records removed')
  })

  it('lists the four patient-level reads as action filters, in words (M4.5)', () => {
    const reads = ['SAMPLE_VIEWED', 'SAMPLE_LOOKED_UP', 'RESULTS_LISTED', 'RESULT_VIEWED'] as const
    expect(AUDIT_ACTIONS.slice(-6, -2)).toEqual(reads)
    for (const action of reads) {
      expect(auditSearchSchema.parse({ action }).action).toBe(action)
    }
    expect(reads.map(actionText)).toEqual([
      'Sample viewed',
      'Sample looked up',
      'Results listed',
      'Result viewed',
    ])
  })

  it('names the kinds of record, and an unknown one from its code', () => {
    expect(entityText('AUDIT_LOG')).toBe('Audit log')
    // M4.16a: the retention purges' rows.
    expect(entityText('RETENTION')).toBe('Retention')
    expect(entityText('QC_MEASUREMENT')).toBe('QC reading')
    expect(entityText('NOTIFICATION')).toBe('Alert')
    expect(entityText('USER_SESSION')).toBe('Session')
    expect(entityText('SEED_BATCH')).toBe('Seed batch')
  })
})
