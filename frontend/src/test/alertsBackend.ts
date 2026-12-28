import type { Me } from '@/api/auth'
import type { Notification } from '@/api/notifications'
import type { QcLot } from '@/api/qc'

import { jsonResponse, problem, stubFetch } from './fakeApi'
import {
  compareKeys,
  CURSOR_REFUSAL,
  decodeFakeCursor,
  invalidRequest,
  readWindow,
  refusedOffsetPage,
} from './fakeCursor'

/*
 * A fake backend for the alerts page and the header count (plan S3.4),
 * answering like the S3.3 endpoints: `GET /notifications?state=&cursor=`
 * (newest first, 50 per page, by cursor since M1.13; a page number refused
 * with a 400, as since M1.19), `GET /notifications/summary` and
 * `POST /notifications/{id}/acknowledge` (404 for an id it does not hold,
 * idempotent). 403 for a user without ALERT_READ. Synthetic: rejected
 * glucose and creatinine QC runs and a culture with CRE (S3b.11), role
 * logins only; no patient code, accession number or facility anywhere.
 */

export const PAGE_SIZE = 50

const uuid = (group: string, n: number) =>
  `00000000-0000-7000-${group}-${String(n).padStart(12, '0')}`

export const HAEM_CHEM_DEPT = { code: 'haem-chem', name: 'Haematology/Chemistry' }
export const SEROLOGY_DEPT = { code: 'serology', name: 'Serology' }
/** Microbiology (S3b.11): CRE alerts on cultures; no QC lots. */
export const MICRO_DEPT = { code: 'micro', name: 'Microbiology' }

/**
 * The Microbiology recipients (S3b.11), from the AMR fixtures (not copied):
 * `micro.head`, and the Director with Microbiology among their departments.
 */
export { DIRECTOR_WITH_MICRO, MICRO_HEAD } from './amrBackend'

/** A rejected QC run's alert; `n` makes ids and times distinct (higher is newer). */
export function qcAlert(
  n: number,
  overrides: Partial<Notification> & { runAt?: string; lotId?: string } = {},
): Notification {
  const { runAt, lotId, ...rest } = overrides
  const raised = new Date(Date.UTC(2026, 10, 18, 14, 0) + n * 60_000).toISOString()
  return {
    id: uuid('b000', n),
    createdAt: raised,
    department: HAEM_CHEM_DEPT,
    message: 'Glucose QC run rejected by rule 1-3s',
    ruleCode: '1-3s',
    state: 'OPEN',
    acknowledgedAt: null,
    subject: {
      type: 'QC_RUN',
      runId: uuid('c000', n),
      lotId: lotId ?? uuid('a000', 1),
      runAt: runAt ?? new Date(Date.parse(raised) - 2 * 60_000).toISOString(),
      test: { code: 'glucose', name: 'Glucose' },
    },
    ...rest,
  }
}

/**
 * A culture with CRE's alert (S3b.11), as the API sends it: a RESULT subject
 * with the result's internal id and the test, no run, lot or run time; the
 * message built by the server. `n` as for `qcAlert` (shared time line).
 */
export function creAlert(n: number, overrides: Partial<Notification> = {}): Notification {
  return {
    id: uuid('b000', n),
    createdAt: new Date(Date.UTC(2026, 10, 18, 14, 0) + n * 60_000).toISOString(),
    department: MICRO_DEPT,
    message: 'CRE detected in a culture',
    ruleCode: 'CRE',
    state: 'OPEN',
    acknowledgedAt: null,
    subject: {
      type: 'RESULT',
      resultId: uuid('d000', n),
      test: { code: 'culture', name: 'Culture' },
    },
    ...overrides,
  }
}

/** Haem/Chem glucose level 1 and 2 lots, and a Serology kit control lot (no chart). */
export const LOTS: QcLot[] = [
  numericLot(1, 1),
  numericLot(2, 2),
  {
    id: uuid('a000', 9),
    department: 'serology',
    test: 'dengue_ns1',
    controlType: 'categorical',
    controlName: 'Positive control',
    expectedValue: 'POS',
    level: null,
    lotNo: 'NS1-POS-2611',
    targetMean: null,
    targetSd: null,
    limitSide: null,
    limitValue: null,
    unit: null,
    displayDecimals: null,
    validFrom: '2026-08-20T04:00:00Z',
    validTo: null,
  },
]

function numericLot(n: number, level: number): QcLot {
  return {
    id: uuid('a000', n),
    department: 'haem-chem',
    test: 'glucose',
    controlType: 'numeric',
    controlName: null,
    expectedValue: null,
    level,
    lotNo: `GLU-L${level}-2611`,
    targetMean: level === 1 ? 5.0 : 15.0,
    targetSd: level === 1 ? 0.15 : 0.4,
    limitSide: null,
    limitValue: null,
    unit: null,
    displayDecimals: null,
    validFrom: '2026-08-20T04:00:00Z',
    validTo: null,
  }
}

type Handler = (request: Request) => Response | undefined | Promise<Response | undefined>

interface AlertsBackendOptions {
  me: Me
  alerts?: Notification[]
  /** Answer a request first; return undefined to let the fake answer. */
  intercept?: Handler
}

/** The fake; `alerts` is its live store (acknowledging changes it), newest first by `createdAt`. */
export function stubAlertsBackend({ me, alerts = [], intercept }: AlertsBackendOptions) {
  const store = [...alerts]
  const allowed = me.permissions.includes('ALERT_READ')
  const fetch = stubFetch(async (request) => {
    const url = new URL(request.url)
    const path = url.pathname
    // As the API, a caller without ALERT_READ gets the 403 (answered below), not the refusal.
    // This fake has no sign-in check of its own for the list, so an unsigned request with a page
    // number is refused here.
    const refused = allowed ? refusedOffsetPage(url.searchParams) : null
    if (refused && path === '/api/v1/notifications' && request.method === 'GET') {
      return jsonResponse(400, invalidRequest([refused]))
    }
    const intercepted = await intercept?.(request)
    if (intercepted) return intercepted
    if (path === '/api/v1/me') {
      if (!request.headers.get('Authorization')) {
        return jsonResponse(401, problem(401, 'Unauthorized'))
      }
      return jsonResponse(200, me)
    }
    if (path.startsWith('/api/v1/notifications') && !allowed) {
      return jsonResponse(403, problem(403, 'Forbidden'))
    }
    // Newest first by creation time, then id, as the API's keyset on (created_at, id).
    const keyOf = (alert: Notification) => ({ at: alert.createdAt, id: alert.id })
    const newestFirst = () => [...store].sort((a, b) => compareKeys(keyOf(a), keyOf(b), false))
    if (path === '/api/v1/qc/lots' && request.method === 'GET') {
      const department = url.searchParams.get('department')
      return jsonResponse(
        200,
        LOTS.filter((lot) => lot.department === department),
      )
    }
    if (path === '/api/v1/notifications/summary' && request.method === 'GET') {
      return jsonResponse(200, { open: store.filter((alert) => alert.state === 'OPEN').length })
    }
    if (path === '/api/v1/notifications' && request.method === 'GET') {
      const state = url.searchParams.get('state') ?? 'open'
      // As the API: a blank cursor is none; no cursor is the first page.
      const cursorText = url.searchParams.get('cursor')?.trim()
        ? url.searchParams.get('cursor')
        : null
      const cursor = cursorText === null ? null : decodeFakeCursor(cursorText)
      if (cursorText !== null && cursor === null) {
        return jsonResponse(400, CURSOR_REFUSAL)
      }
      // Only this recipient's own alerts, on every page: a cursor is only a position.
      const items = newestFirst().filter((alert) => state === 'all' || alert.state === 'OPEN')
      const window = readWindow(items, keyOf, false, PAGE_SIZE, cursor ? { cursor } : { offset: 0 })
      return jsonResponse(200, {
        items: window.items,
        size: PAGE_SIZE,
        totalItems: items.length,
        nextCursor: window.nextCursor,
        previousCursor: window.previousCursor,
      })
    }
    const acknowledge = /^\/api\/v1\/notifications\/([^/]+)\/acknowledge$/.exec(path)
    if (acknowledge && request.method === 'POST') {
      const index = store.findIndex((alert) => alert.id === acknowledge[1])
      if (index < 0) return jsonResponse(404, problem(404, 'Notification not found.'))
      const current = store[index]!
      const updated: Notification =
        current.state === 'OPEN'
          ? { ...current, state: 'ACKNOWLEDGED', acknowledgedAt: new Date().toISOString() }
          : current
      store[index] = updated
      return jsonResponse(200, updated)
    }
    return jsonResponse(404, problem(404, 'Not Found'))
  })
  const requests = (pathname: string, method = 'GET') =>
    fetch.mock.calls
      .map(([input]) => input as Request)
      .filter((request) => new URL(request.url).pathname === pathname && request.method === method)
  return { fetch, store, requests }
}
