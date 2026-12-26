import type { Operation } from '@/api/entry'

/*
 * An in-memory model of the S1.13b operations backend for tests: keys are
 * issued per user, department and kind; a create completes its operation
 * (or replays the stored answer); abandon is final for ISSUED; ack only after
 * an outcome. Answers are { status, body } like HTTP. Synthetic data only.
 *
 * The lease (plan M1.5c, modelling the server's M1.5a and M1.5b): it starts
 * at issue, a heartbeat renews it while the save is ISSUED (never shortening
 * it), and `active` is computed when answering. Its clock is `Date.now`, its
 * own, never compared with the display timestamps (`issuedAt` and the rest),
 * as on the server. There is no lapsed default: a test that needs a lapsed
 * lease says so with `lapse(key)`, or lets FAKE_LEASE_MS pass.
 */

/** The server's lease (OperationService.LEASE, 20 s). */
export const FAKE_LEASE_MS = 20_000

/** How long a cancelled save stays in the recently cancelled list (OperationService.RECENT_ABANDON_WINDOW). */
export const FAKE_RECENT_ABANDON_MS = 30 * 60_000
/** The most saves that list gives (OperationService.RECENT_ABANDONED_LISTED). */
export const FAKE_RECENT_ABANDONED_LISTED = 20
/** The most later saves shown (OperationService.LATER_SAVES_SHOWN). */
export const FAKE_LATER_SAVES_SHOWN = 5

export interface FakeAnswer {
  status: number
  body: unknown
}

/** An operation as stored: everything but `active`, which is computed when answering. */
type StoredOperation = Omit<Operation, 'active'>

interface Stored {
  owner: string
  operation: StoredOperation
  answer: FakeAnswer | null
  /** Lease end on the lease clock (epoch ms). */
  activeUntil: number
  /** When it was cancelled, on the lease clock (epoch ms): the server's clock for the recent list. */
  abandonedAt?: number
}

const problem = (status: number, title: string, detail?: string): FakeAnswer => ({
  status,
  body: { status, title, ...(detail ? { detail } : {}) },
})

export const NOT_FOUND = problem(404, 'Not Found', 'No save with this key is available to you.')
export const UNRESOLVED = problem(
  409,
  'Previous save not finished',
  'Finish or check the previous save first.',
)
export const NOT_CANCELLED = problem(
  409,
  'Save not cancelled',
  'This save was not cancelled, so there is nothing to compare it with.',
)
export const CANCELLED = problem(
  409,
  'Save cancelled',
  'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.',
)

/** The kinds of save the API issues keys for (S1.13b; QC runs and corrective actions from S2.6a/b). */
export type FakeKind = Operation['kind']

/** Where the API serves the record a completed save created. */
const RESOURCE_PATHS: Readonly<Record<FakeKind, string>> = {
  sample: 'samples',
  result: 'results',
  qc_run: 'qc/runs',
  qc_corrective_action: 'qc/corrective-actions',
}

export class FakeOperations {
  readonly #stored = new Map<string, Stored>()
  #sequence = 0
  #clock = Date.UTC(2026, 10, 18, 12, 0)
  /** Users who may no longer create in a department (access revoked): `${owner}|${department}`. */
  readonly revoked = new Set<string>()
  /** Every create that reached the server: key and whether it wrote. */
  readonly creates: { key: string; wrote: boolean }[] = []
  /**
   * Users who may not read the records of a department (M1.6a: a later save's
   * `resource` is then null): `${owner}|${department}`.
   */
  readonly unreadable = new Set<string>()

  /** The display clock: one second per event from a fixed date. */
  #now(): string {
    this.#clock += 1000
    return new Date(this.#clock).toISOString()
  }

  /** The operation as the server answers it: `active` while ISSUED and its lease has not ended. */
  #view(stored: Stored): Operation {
    return {
      ...stored.operation,
      active: stored.operation.status === 'ISSUED' && stored.activeUntil > Date.now(),
    }
  }

  #visible(owner: string, key: string): Stored | null {
    const stored = this.#stored.get(key)
    if (!stored || stored.owner !== owner) return null
    if (this.revoked.has(`${owner}|${stored.operation.department}`)) return null
    return stored
  }

  operations(): Operation[] {
    return [...this.#stored.values()].map((stored) => this.#view(stored))
  }

  issue(owner: string, kind: FakeKind, department: string): FakeAnswer {
    const open = [...this.#stored.values()].some(
      (stored) =>
        stored.owner === owner &&
        stored.operation.kind === kind &&
        stored.operation.department === department &&
        (stored.operation.status === 'ISSUED' || stored.operation.acknowledgedAt === null),
    )
    if (open) return UNRESOLVED
    this.#sequence += 1
    const operation: StoredOperation = {
      key: `0193b000-0000-7000-8000-${String(this.#sequence).padStart(12, '0')}`,
      kind,
      department,
      status: 'ISSUED',
      issuedAt: this.#now(),
      resolvedAt: null,
      acknowledgedAt: null,
      statusCode: null,
      resource: null,
    }
    const stored: Stored = {
      owner,
      operation,
      answer: null,
      activeUntil: Date.now() + FAKE_LEASE_MS,
    }
    this.#stored.set(operation.key, stored)
    return { status: 201, body: this.#view(stored) }
  }

  /**
   * A create with `key`. `work` runs only for an ISSUED key and returns the
   * create's own answer; a 2xx completes the operation (resource id from `body.id`).
   */
  create(
    owner: string,
    key: string | null,
    kind: FakeKind,
    department: string,
    work: () => FakeAnswer,
  ): FakeAnswer {
    const stored = key ? this.#visible(owner, key) : null
    if (!key) return problem(400, 'Bad Request')
    if (!stored) return NOT_FOUND
    const { operation } = stored
    if (operation.kind !== kind || operation.department !== department) {
      return problem(400, 'Bad Request')
    }
    if (operation.status === 'ABANDONED') return CANCELLED
    if (operation.status === 'COMPLETED') return stored.answer!
    const answer = work()
    const wrote = answer.status >= 200 && answer.status < 300
    this.creates.push({ key, wrote })
    if (wrote) {
      const id = (answer.body as { id: string }).id
      stored.answer = answer
      stored.operation = {
        ...operation,
        status: 'COMPLETED',
        resolvedAt: this.#now(),
        statusCode: answer.status,
        resource: {
          kind,
          id,
          href: `/api/v1/${RESOURCE_PATHS[kind]}/${id}`,
        },
      }
    }
    return answer
  }

  list(owner: string, department: string): FakeAnswer {
    return {
      status: 200,
      body: [...this.#stored.values()]
        .filter(
          (stored) =>
            stored.owner === owner &&
            stored.operation.department === department &&
            stored.operation.acknowledgedAt === null &&
            !this.revoked.has(`${owner}|${department}`),
        )
        .map((stored) => this.#view(stored)),
    }
  }

  get(owner: string, key: string): FakeAnswer {
    const stored = this.#visible(owner, key)
    return stored ? { status: 200, body: this.#view(stored) } : NOT_FOUND
  }

  /**
   * `POST /operations/{key}/abandon`. With `ifInactive`, an ISSUED save whose
   * lease is still active is left as it is (answered ISSUED, `active: true`).
   */
  abandon(owner: string, key: string, options: { ifInactive?: boolean } = {}): FakeAnswer {
    const stored = this.#visible(owner, key)
    if (!stored) return NOT_FOUND
    if (
      stored.operation.status === 'ISSUED' &&
      !(options.ifInactive && this.#view(stored).active)
    ) {
      stored.operation = { ...stored.operation, status: 'ABANDONED', resolvedAt: this.#now() }
      stored.abandonedAt = Date.now()
    }
    return { status: 200, body: this.#view(stored) }
  }

  /**
   * `GET /operations/{key}/later-saves` (M1.6a): for the caller's ABANDONED
   * save (acknowledged or not), their COMPLETED saves of its kind in its
   * department issued at or after it, itself excluded, oldest first: at most
   * five, and `more` when there is a sixth. 404 as for any key not available;
   * 409 when the save was not cancelled.
   */
  laterSaves(owner: string, key: string): FakeAnswer {
    const anchor = this.#visible(owner, key)
    if (!anchor) return NOT_FOUND
    if (anchor.operation.status !== 'ABANDONED') return NOT_CANCELLED
    const { kind, department, issuedAt } = anchor.operation
    const later = [...this.#stored.values()]
      .filter(
        (stored) =>
          stored.owner === owner &&
          stored.operation.kind === kind &&
          stored.operation.department === department &&
          stored.operation.status === 'COMPLETED' &&
          stored.operation.key !== key &&
          Date.parse(stored.operation.issuedAt) >= Date.parse(issuedAt),
      )
      .sort(
        (a, b) =>
          Date.parse(a.operation.issuedAt) - Date.parse(b.operation.issuedAt) ||
          a.operation.key.localeCompare(b.operation.key),
      )
    const readable = !this.unreadable.has(`${owner}|${department}`)
    return {
      status: 200,
      body: {
        saves: later.slice(0, FAKE_LATER_SAVES_SHOWN).map((stored) => ({
          savedAt: stored.operation.resolvedAt,
          resource: readable ? stored.operation.resource : null,
        })),
        more: later.length > FAKE_LATER_SAVES_SHOWN,
      },
    }
  }

  /**
   * `GET /operations?department=&recentlyAbandoned=true&kind=` (M1.6a): the
   * caller's ABANDONED saves of that kind there, acknowledged or not, cancelled
   * within FAKE_RECENT_ABANDON_MS of now on the lease clock, oldest first, at
   * most 20. A department the caller may no longer create in answers 404.
   */
  recentlyAbandoned(owner: string, department: string, kind: FakeKind): FakeAnswer {
    if (this.revoked.has(`${owner}|${department}`)) return NOT_FOUND
    const since = Date.now() - FAKE_RECENT_ABANDON_MS
    return {
      status: 200,
      body: [...this.#stored.values()]
        .filter(
          (stored) =>
            stored.owner === owner &&
            stored.operation.department === department &&
            stored.operation.kind === kind &&
            stored.operation.status === 'ABANDONED' &&
            (stored.abandonedAt ?? Number.NEGATIVE_INFINITY) >= since,
        )
        .sort(
          (a, b) =>
            Date.parse(a.operation.issuedAt) - Date.parse(b.operation.issuedAt) ||
            a.operation.key.localeCompare(b.operation.key),
        )
        .slice(0, FAKE_RECENT_ABANDONED_LISTED)
        .map((stored) => this.#view(stored)),
    }
  }

  /** `POST /operations/{key}/heartbeat`: 204; renews the lease from now, only while ISSUED, never shorter. */
  heartbeat(owner: string, key: string): FakeAnswer {
    const stored = this.#visible(owner, key)
    if (!stored) return NOT_FOUND
    if (stored.operation.status === 'ISSUED') {
      stored.activeUntil = Math.max(stored.activeUntil, Date.now() + FAKE_LEASE_MS)
    }
    return { status: 204, body: null }
  }

  /** Premise: the window holding this save stopped more than FAKE_LEASE_MS ago (its lease has lapsed). */
  lapse(key: string): void {
    const stored = this.#stored.get(key)
    if (stored) stored.activeUntil = Date.now() - 1
  }

  ack(owner: string, key: string): FakeAnswer {
    const stored = this.#visible(owner, key)
    if (!stored) return NOT_FOUND
    if (stored.operation.status === 'ISSUED') return problem(409, 'Save not finished')
    if (stored.operation.acknowledgedAt === null) {
      stored.operation = { ...stored.operation, acknowledgedAt: this.#now() }
    }
    return { status: 200, body: this.#view(stored) }
  }
}
