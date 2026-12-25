import { readFileSync } from 'node:fs'
import { join } from 'node:path'

import type { Me } from '@/api/auth'
import type {
  AntibioticReferenceList,
  Department,
  Facility,
  FormSchemaResponse,
  RegisterSampleRequest,
  Result,
  Sample,
  TestDefinition,
} from '@/api/entry'

import { heartbeatResponse, jsonResponse, problem, stubFetch } from './fakeApi'
import {
  compareKeys,
  CURSOR_REFUSAL,
  decodeFakeCursor,
  invalidRequest,
  readWindow,
  refusedOffsetPage,
} from './fakeCursor'
import { FakeOperations, type FakeAnswer, type FakeKind } from './fakeOperations'

/*
 * A fake backend for the entry pages (S1.13, S1.13b). It serves the REAL form
 * schemas and layouts from backend/src/main/resources/config, keeps per-user
 * operations (FakeOperations), registers samples and results, and can lose
 * requests or answers on purpose. Synthetic values only.
 */

// Vitest runs from frontend/ (the jsdom environment has no file: import.meta.url).
const repoRoot = join(process.cwd(), '..')
const configDir = join(repoRoot, 'backend/src/main/resources/config')

function readJson<T>(file: string): T {
  return JSON.parse(readFileSync(join(configDir, file), 'utf8')) as T
}

interface DepartmentConfig {
  code: string
  name: string
  facilityRequired?: boolean
  /** S3.6a: a department with QC has at least one QC test here (Microbiology has no `qc`). */
  qc?: { tests: unknown[] }
  tests: {
    code: string
    name: string
    resultType: 'numeric' | 'qualitative'
    formSchema: string
    valueField: string | null
    /** S2.15: retired tests stay in the file for their stored results. */
    retired?: boolean
  }[]
}

export const DEPARTMENT_CODES = ['haem-chem', 'serology'] as const

/** `/departments/{code}/tests` and `/form-schema` answers, built from the config files. */
export function configuredForms(department: string): FormSchemaResponse[] {
  const config = readJson<DepartmentConfig>(`departments/${department}.json`)
  return config.tests.map((test) => {
    const schema = readJson<Record<string, unknown>>(`${test.formSchema}.schema.json`)
    const ui = readJson<Record<string, unknown>>(`${test.formSchema}.ui.json`)
    const version = Number(/\.v(\d+)$/.exec(test.formSchema)?.[1] ?? 1)
    const valueSchema =
      test.resultType === 'numeric' && test.valueField
        ? ((schema.properties as Record<string, Record<string, unknown>>)[test.valueField] ?? {})
        : {}
    const definition: TestDefinition = {
      code: test.code,
      name: test.name,
      resultType: test.resultType,
      formSchemaVersion: version,
      unit: typeof valueSchema['x-unit'] === 'string' ? valueSchema['x-unit'] : null,
      displayDecimals:
        typeof valueSchema['x-decimals'] === 'number' ? valueSchema['x-decimals'] : null,
      retired: test.retired === true,
    }
    return { department, schema, ui, test: definition, version }
  })
}

/**
 * `GET /departments` for the caller's departments, `facilityRequired` (S3b.2) and
 * `qcConfigured` (S3.6a) from the config files.
 */
export function configuredDepartments(me: Me): Department[] {
  return me.departments.map((department) => {
    const config = readJson<DepartmentConfig>(`departments/${department.code}.json`)
    return {
      code: department.code,
      name: department.name,
      facilityRequired: config.facilityRequired ?? false,
      qcConfigured: (config.qc?.tests.length ?? 0) > 0,
    }
  })
}

/**
 * The antibiotic reference list as `GET /config/antibiotics` answers it (S3b.13):
 * every entry of `config/antibiotics.json`, in its fixed order, inactive ones included.
 */
export function configuredAntibiotics(): AntibioticReferenceList {
  const file = readJson<{
    aware: string
    antibiotics: { code: string; name: string; aware: string; active: boolean }[]
  }>('antibiotics.json')
  return {
    edition: file.aware,
    antibiotics: file.antibiotics.map(({ code, name, aware, active }) => ({
      code,
      name,
      awareGroup: aware as AntibioticReferenceList['antibiotics'][number]['awareGroup'],
      active,
    })),
  }
}

/** Every facility in `config/facilities.json` (illustrative list, S3b.2), ordered by name. */
export function configuredFacilities(): Facility[] {
  return readJson<{ facilities: Facility[] }>('facilities.json').facilities.sort((a, b) =>
    a.name.localeCompare(b.name),
  )
}

export function sampleFixture(overrides: Partial<Sample> = {}): Sample {
  return {
    id: '0193a1b2-0000-7000-8000-000000000001',
    accessionNo: 'NPHRL-261118-0001',
    department: 'haem-chem',
    patientCode: 'P-7F3K9Q',
    sex: 'F',
    ageBand: '25-34',
    region: 4,
    priority: 'ROUTINE',
    receivedAt: '2026-11-18T13:05:00Z',
    collectedAt: null,
    facility: null,
    createdAt: '2026-11-18T13:06:00Z',
    ...overrides,
  }
}

export function resultFixture(overrides: Partial<Result> = {}): Result {
  return {
    id: '0193a1b2-0000-7000-8000-0000000000aa',
    accessionNo: 'NPHRL-261118-0001',
    department: 'haem-chem',
    test: 'glucose',
    testName: 'Glucose',
    resultType: 'numeric',
    unit: 'mmol/L',
    formSchemaVersion: 1,
    valueNumeric: 7.2,
    valueText: null,
    interpretation: null,
    flags: ['HIGH'],
    attributes: { value: 7.2 },
    status: 'ENTERED',
    receivedAt: '2026-11-18T13:05:00Z',
    enteredAt: '2026-11-18T14:32:00Z',
    releasedAt: '2026-11-18T14:32:00Z',
    ...overrides,
  }
}

/** What happens to one request on the network. */
export type NetworkMode = 'deliver' | 'lose-request' | 'lose-response' | 'hold'

type Handler = (request: Request) => Response | Promise<Response>

export interface EntryBackendOptions {
  /** The signed-in user for any token without its own entry in `users`. */
  me: Me
  /** Users by access token (A → B → A tests). */
  users?: Record<string, Me>
  /** Samples the lookup finds (any department, as the API does). */
  samples?: Sample[]
  /** The facility list (default: the config file's); `GET /facilities` answers its active ones. */
  facilities?: Facility[]
  /** The antibiotic reference list (default: the config file's); `GET /config/antibiotics` (S3b.13). */
  antibiotics?: AntibioticReferenceList
  /** Results already stored (any department); `GET /results` lists them (S1.14). */
  results?: Result[]
  /** The create's own answer for a sample (default: registered, numbers generated). */
  sampleWork?: (body: RegisterSampleRequest) => FakeAnswer
  /** The create's own answer for a result (default: saved, glucose-like). */
  resultWork?: (body: Record<string, unknown>) => FakeAnswer
  login?: Handler
  /** Shared operations state (to continue after a "reload"). */
  operations?: FakeOperations
  /**
   * `GET /projections/{eventId}` (S2.4b): the status of a saved result's
   * event, PENDING or DONE (default DONE). Events of results this backend did
   * not store are unknown: 404.
   */
  projection?: (eventId: string) => 'PENDING' | 'DONE'
  /**
   * Departments answered as having no tests configured (the empty-department
   * screens of S3b.3; Microbiology's config has its culture test from S3b.4).
   */
  departmentsWithoutTests?: readonly string[]
  /**
   * Retired tests answered as still in use, as before S2.15: only for the
   * form mechanics that no form in use has any more (a method group, a field
   * not used for one method, both on the Dengue NS1 v2 form).
   */
  stillOffered?: readonly string[]
}

export interface SentCreate {
  path: string
  key: string | null
  body: Record<string, unknown>
}

type SaveCall =
  'issue' | 'create' | 'list' | 'get' | 'abandon' | 'ack' | 'later-saves' | 'recently-abandoned'
/** Reads that can be held too, without being listed in `calls`. */
type ReadCall =
  'lookup' | 'fetch' | 'schema' | 'results' | 'departments' | 'facilities' | 'tests' | 'antibiotics'
const READ_CALLS: readonly string[] = [
  'lookup',
  'fetch',
  'schema',
  'results',
  'departments',
  'facilities',
  'tests',
  'antibiotics',
] satisfies ReadCall[]

export function stubEntryBackend(options: EntryBackendOptions) {
  const operations = options.operations ?? new FakeOperations()
  const samples = [...(options.samples ?? [])]
  const facilities = options.facilities ?? configuredFacilities()
  const antibiotics = options.antibiotics ?? configuredAntibiotics()
  const results: Result[] = [...(options.results ?? [])]
  const withoutTests = new Set(options.departmentsWithoutTests ?? [])
  /** The configured forms of a department, or none for one answered as having no tests. */
  const stillOffered = new Set(options.stillOffered ?? [])
  const formsOf = (code: string): FormSchemaResponse[] =>
    withoutTests.has(code)
      ? []
      : configuredForms(code).map((form) =>
          stillOffered.has(form.test.code)
            ? { ...form, test: { ...form.test, retired: false } }
            : form,
        )
  /** Every create request that left the browser: path, key and body. */
  const creates: SentCreate[] = []
  /** Every department whose `/departments/{code}/tests` was asked, in order. */
  const testLists: string[] = []
  /** Every `/projections/{eventId}` asked, in order. */
  const projections: string[] = []
  /** Every operations call that left the browser, in order (heartbeats excepted). */
  const calls: string[] = []
  /** The key of every heartbeat that left the browser, in order (M1.5c). */
  const heartbeats: string[] = []
  /**
   * The kind of every recently-cancelled list that left the browser, in order
   * (Amendment 8, anchor (e)). A surface with the check on asks for it at every
   * recovery, armed or not; it is recorded apart from `calls`, as heartbeats
   * are, so every call-order assertion keeps its meaning (M1.6d).
   */
  const recentlyAbandoned: string[] = []
  /**
   * Every operations call that left the browser, in arrival order, the
   * recently-cancelled list included (heartbeats excepted): the complete log,
   * for a test that pins the order of that list against the others (M1.6d).
   */
  const allCalls: string[] = []
  /** Per-call network behaviour, consumed in order (default: deliver). */
  const network: Record<SaveCall | ReadCall, NetworkMode[]> = {
    lookup: [],
    departments: [],
    facilities: [],
    antibiotics: [],
    tests: [],
    schema: [],
    results: [],
    fetch: [],
    issue: [],
    create: [],
    list: [],
    get: [],
    abandon: [],
    ack: [],
    'later-saves': [],
    'recently-abandoned': [],
  }
  const held: (() => void)[] = []
  let sequence = 0

  const userOf = (request: Request): Me | null => {
    const header = request.headers.get('Authorization')
    if (!header) return null
    const token = header.replace(/^Bearer /, '')
    return options.users?.[token] ?? options.me
  }

  const defaultSampleWork = (body: RegisterSampleRequest): FakeAnswer => {
    sequence += 1
    const sample = sampleFixture({
      id: `0193a1b2-0000-7000-8000-${String(100 + sequence).padStart(12, '0')}`,
      accessionNo: body.accessionNo ?? `NPHRL-261118-${String(sequence).padStart(4, '0')}`,
      department: body.department,
      facility: (() => {
        const facility = facilities.find((candidate) => candidate.code === body.facilityCode)
        return facility ? { code: facility.code, name: facility.name } : null
      })(),
      patientCode: body.patientCode ?? 'P-9KXT4M',
      sex: body.sex,
      ageBand: body.ageBand,
      region: body.region,
      priority: body.priority ?? 'ROUTINE',
      receivedAt: body.receivedAt,
      collectedAt: body.collectedAt ?? null,
    })
    return { status: 201, body: sample }
  }

  const defaultResultWork = (body: Record<string, unknown>): FakeAnswer => {
    sequence += 1
    return {
      status: 201,
      body: resultFixture({
        id: `0193a1b2-0000-7000-8000-${String(900 + sequence).padStart(12, '0')}`,
        eventId: `0193a1b2-0000-7000-8000-${String(500 + sequence).padStart(12, '0')}`,
        accessionNo: String(body.accessionNo),
        department: String(body.department),
        test: String(body.test),
        testName:
          formsOf(String(body.department)).find((form) => form.test.code === body.test)?.test
            .name ?? String(body.test),
        attributes: body.attributes as Record<string, unknown>,
      }),
    }
  }

  const answer = (fake: FakeAnswer) => jsonResponse(fake.status, fake.body)

  /**
   * `GET /results` as the API answers it (S1.8): only the caller's
   * departments (else 404), only the department's tests (else 404), received
   * in [from, to), by status, sorted by received time then id, paged (size
   * 1..200) by `cursor` only (M1.14: `nextCursor` and `previousCursor`, null at
   * each end; a malformed cursor is a 400 with a field error on `cursor`; a
   * blank cursor is none; no cursor is the first page). A page number is
   * refused before this is reached (`refusedOffsetPage`, M1.20). Totals count
   * the filters only.
   */
  function listResults(params: URLSearchParams, sees: (code: string) => boolean): FakeAnswer {
    const code = params.get('department') ?? ''
    if (!sees(code)) return { status: 404, body: problem(404, 'Not Found') }
    const test = params.get('test')
    if (test && !formsOf(code).some((form) => form.test.code === test)) {
      return { status: 404, body: problem(404, 'Not Found') }
    }
    const size = Number(params.get('size') ?? '50')
    if (!Number.isInteger(size) || size < 1 || size > 200) {
      return { status: 400, body: problem(400, 'Bad Request', { errors: [] }) }
    }
    // As `ResultListQuery`: a blank cursor is none.
    const cursorText = params.get('cursor')?.trim() ? params.get('cursor') : null
    const cursor = cursorText === null ? null : decodeFakeCursor(cursorText)
    if (cursorText !== null && cursor === null) {
      return { status: 400, body: CURSOR_REFUSAL }
    }
    const from = params.get('from')
    const to = params.get('to')
    const status = params.get('status')
    const ascending = params.get('sort') === 'receivedAt,asc'
    const matching = results
      .filter((result) => result.department === code)
      .filter((result) => !test || result.test === test)
      .filter((result) => !status || result.status === status)
      .filter((result) => !from || Date.parse(result.receivedAt) >= Date.parse(from))
      .filter((result) => !to || Date.parse(result.receivedAt) < Date.parse(to))
      .sort((a, b) => compareKeys(keyOf(a), keyOf(b), ascending))
    const window = readWindow(matching, keyOf, ascending, size, cursor ? { cursor } : { offset: 0 })
    return {
      status: 200,
      body: {
        items: window.items,
        size,
        totalItems: matching.length,
        nextCursor: window.nextCursor,
        previousCursor: window.previousCursor,
      },
    }
  }

  /** A result's sort key in the results list: received time, then id. */
  function keyOf(result: Result) {
    return { at: result.receivedAt, id: result.id }
  }

  /** Apply the planned network behaviour around one call. */
  async function across(call: SaveCall | ReadCall, work: () => FakeAnswer | Promise<FakeAnswer>) {
    if (!READ_CALLS.includes(call)) allCalls.push(call)
    if (!READ_CALLS.includes(call) && call !== 'recently-abandoned') calls.push(call)
    const mode = network[call].shift() ?? 'deliver'
    if (mode === 'lose-request') throw new TypeError('Failed to fetch')
    if (mode === 'hold') await new Promise<void>((resolve) => held.push(resolve))
    const result = await work()
    if (mode === 'lose-response') throw new TypeError('Failed to fetch')
    return answer(result)
  }

  const fetch = stubFetch(async (request) => {
    const url = new URL(request.url)
    const path = url.pathname
    if (path === '/api/v1/auth/login' && options.login) return options.login(request)
    const me = userOf(request)
    if (!me) return jsonResponse(401, problem(401, 'Unauthorized'))
    // As the API, the 401 comes before the refusal of a page number (M1.19). This fake has no
    // coarse 403 of its own.
    const refused = refusedOffsetPage(url.searchParams)
    if (refused && path === '/api/v1/results' && request.method === 'GET') {
      return jsonResponse(400, invalidRequest([refused]))
    }
    const owner = me.username
    if (path === '/api/v1/me') return jsonResponse(200, me)
    const department = (code: string) => me.departments.find((d) => d.code === code)
    const may = (code: string, permission: string) =>
      department(code)?.permissions.includes(permission) ?? false

    if (path === '/api/v1/departments' && request.method === 'GET') {
      return across('departments', () => ({ status: 200, body: configuredDepartments(me) }))
    }
    if (path === '/api/v1/facilities' && request.method === 'GET') {
      const all = url.searchParams.get('include') === 'inactive'
      return across('facilities', () => ({
        status: 200,
        body: facilities.filter((facility) => all || facility.active),
      }))
    }
    // As the API: any signed-in user, the whole list, inactive entries included.
    if (path === '/api/v1/config/antibiotics' && request.method === 'GET') {
      return across('antibiotics', () => ({ status: 200, body: antibiotics }))
    }
    const tests = /^\/api\/v1\/departments\/([^/]+)\/tests$/.exec(path)
    if (tests && request.method === 'GET') {
      const code = decodeURIComponent(tests[1]!)
      testLists.push(code)
      return across('tests', () => {
        if (!department(code)) return { status: 404, body: problem(404, 'Not Found') }
        // As the API: RESULT_READ in the department.
        if (!may(code, 'RESULT_READ')) return { status: 403, body: problem(403, 'Forbidden') }
        // As the API (S2.15): the test list offers only tests that are not retired.
        return {
          status: 200,
          body: formsOf(code)
            .map((form) => form.test)
            .filter((test) => !test.retired),
        }
      })
    }
    const formSchema = /^\/api\/v1\/departments\/([^/]+)\/form-schema$/.exec(path)
    if (formSchema && request.method === 'GET') {
      const code = decodeURIComponent(formSchema[1]!)
      return across('schema', () => {
        const form = department(code)
          ? formsOf(code).find((candidate) => candidate.test.code === url.searchParams.get('test'))
          : undefined
        return form ? { status: 200, body: form } : { status: 404, body: problem(404, 'Not Found') }
      })
    }
    if (path === '/api/v1/samples/lookup' && request.method === 'POST') {
      const { accessionNo } = (await request.clone().json()) as { accessionNo: string }
      return across('lookup', () => {
        const sample = samples.find(
          (candidate) => candidate.accessionNo === accessionNo && department(candidate.department),
        )
        return sample
          ? { status: 200, body: sample }
          : { status: 404, body: problem(404, 'Not Found', { detail: 'Sample not found.' }) }
      })
    }
    const sampleById = /^\/api\/v1\/samples\/([0-9a-f-]{36})$/.exec(path)
    if (sampleById && request.method === 'GET') {
      return across('fetch', () => {
        const sample = samples.find((candidate) => candidate.id === sampleById[1])
        return sample && department(sample.department)
          ? { status: 200, body: sample }
          : { status: 404, body: problem(404, 'Not Found') }
      })
    }
    if (path === '/api/v1/results' && request.method === 'GET') {
      return across('results', () => listResults(url.searchParams, (code) => !!department(code)))
    }
    const projection = /^\/api\/v1\/projections\/([0-9a-f-]{36})$/.exec(path)
    if (projection && request.method === 'GET') {
      const eventId = projection[1]!
      projections.push(eventId)
      const saved = results.find((candidate) => candidate.eventId === eventId)
      if (!saved || !department(saved.department))
        return jsonResponse(404, problem(404, 'Not Found'))
      return jsonResponse(200, { eventId, status: options.projection?.(eventId) ?? 'DONE' })
    }
    const resultById = /^\/api\/v1\/results\/([0-9a-f-]{36})$/.exec(path)
    if (resultById && request.method === 'GET') {
      return across('fetch', () => {
        const result = results.find((candidate) => candidate.id === resultById[1])
        return result && department(result.department)
          ? { status: 200, body: result }
          : { status: 404, body: problem(404, 'Not Found') }
      })
    }

    // ---- operations (S1.13b) ----
    if (path === '/api/v1/operations' && request.method === 'POST') {
      const body = (await request.clone().json()) as {
        kind: 'sample' | 'result'
        department: string
      }
      const permission = body.kind === 'sample' ? 'SAMPLE_REGISTER' : 'RESULT_ENTER'
      return across('issue', () =>
        may(body.department, permission)
          ? operations.issue(owner, body.kind, body.department)
          : { status: 403, body: problem(403, 'Forbidden') },
      )
    }
    if (path === '/api/v1/operations' && request.method === 'GET') {
      // M1.6a: the recently cancelled saves of one kind (Amendment 8).
      if (url.searchParams.get('recentlyAbandoned') === 'true') {
        recentlyAbandoned.push(url.searchParams.get('kind') ?? '')
        return across('recently-abandoned', () =>
          operations.recentlyAbandoned(
            owner,
            url.searchParams.get('department') ?? '',
            url.searchParams.get('kind') as FakeKind,
          ),
        )
      }
      return across('list', () => operations.list(owner, url.searchParams.get('department') ?? ''))
    }
    const laterSaves = /^\/api\/v1\/operations\/([^/]+)\/later-saves$/.exec(path)
    if (laterSaves && request.method === 'GET') {
      const key = decodeURIComponent(laterSaves[1]!)
      return across('later-saves', () => operations.laterSaves(owner, key))
    }
    const operation = /^\/api\/v1\/operations\/([^/]+?)(\/abandon|\/ack|\/heartbeat)?$/.exec(path)
    if (operation) {
      const key = decodeURIComponent(operation[1]!)
      // M1.5c: recorded apart from `calls`, so every call-order assertion keeps its meaning.
      if (operation[2] === '/heartbeat' && request.method === 'POST') {
        heartbeats.push(key)
        return heartbeatResponse(operations.heartbeat(owner, key))
      }
      if (operation[2] === '/abandon') {
        const ifInactive = url.searchParams.get('ifInactive') === 'true'
        return across('abandon', () => operations.abandon(owner, key, { ifInactive }))
      }
      if (operation[2] === '/ack') return across('ack', () => operations.ack(owner, key))
      return across('get', () => operations.get(owner, key))
    }

    if (request.method === 'POST' && (path === '/api/v1/samples' || path === '/api/v1/results')) {
      const body = (await request.clone().json()) as Record<string, unknown>
      const key = request.headers.get('Idempotency-Key')
      creates.push({ path, key, body })
      const kind = path === '/api/v1/samples' ? 'sample' : 'result'
      return across('create', () =>
        operations.create(owner, key, kind, String(body.department), () => {
          if (kind === 'sample') {
            const fake = (options.sampleWork ?? defaultSampleWork)(
              body as unknown as RegisterSampleRequest,
            )
            if (fake.status === 201) samples.push(fake.body as Sample)
            return fake
          }
          // As the API (S2.15): a retired test takes no new results.
          const retired = formsOf(String(body.department)).find(
            (form) => form.test.code === body.test,
          )?.test.retired
          if (retired) {
            return {
              status: 409,
              body: problem(409, 'Test no longer offered', {
                detail: 'This test is no longer offered.',
              }),
            }
          }
          const fake = (options.resultWork ?? defaultResultWork)(body)
          if (fake.status === 201) results.push(fake.body as Result)
          return fake
        }),
      )
    }
    return jsonResponse(404, problem(404, 'Not Found'))
  })

  return {
    fetch,
    creates,
    testLists,
    projections,
    calls,
    heartbeats,
    recentlyAbandoned,
    allCalls,
    network,
    operations,
    samples,
    results,
    /** Let the oldest held request through. */
    release: () => held.shift()?.(),
  }
}
