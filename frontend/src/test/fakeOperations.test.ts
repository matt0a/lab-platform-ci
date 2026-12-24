import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Operation } from '@/api/entry'

import { FAKE_LEASE_MS, FakeOperations, NOT_FOUND } from './fakeOperations'

/*
 * The fake's operation lease (plan M1.5c) models the server's (M1.5a, M1.5b):
 * started at issue, renewed by a heartbeat while ISSUED and never shortened,
 * `active` computed when answering, and an abandon with `ifInactive` that
 * leaves an active save as it is. Its lease clock is `Date.now`.
 */

const OWNER = 'haemchem.entry'
const DEPARTMENT = 'haem-chem'

function issued(server: FakeOperations): Operation {
  return server.issue(OWNER, 'result', DEPARTMENT).body as Operation
}

function current(server: FakeOperations, key: string): Operation {
  return server.get(OWNER, key).body as Operation
}

describe('FakeOperations: the operation lease (M1.5c)', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('is the server constant, 20 s', () => {
    expect(FAKE_LEASE_MS).toBe(20_000)
  })

  it('an issued save is active until FAKE_LEASE_MS has passed: true at FAKE_LEASE_MS - 1, false at FAKE_LEASE_MS', () => {
    const server = new FakeOperations()
    const operation = issued(server)
    expect(operation).toMatchObject({ status: 'ISSUED', active: true })
    vi.advanceTimersByTime(FAKE_LEASE_MS - 1)
    expect(current(server, operation.key).active).toBe(true)
    expect(server.list(OWNER, DEPARTMENT).body).toMatchObject([{ active: true }])
    vi.advanceTimersByTime(1)
    expect(current(server, operation.key).active).toBe(false)
    expect(server.list(OWNER, DEPARTMENT).body).toMatchObject([{ active: false }])
    expect(server.operations()).toMatchObject([{ active: false }])
  })

  it('a heartbeat answers 204 and renews from now; it never shortens a later end', () => {
    const server = new FakeOperations()
    const { key } = issued(server)
    vi.advanceTimersByTime(15_000)
    expect(server.heartbeat(OWNER, key)).toEqual({ status: 204, body: null })
    // Renewed at 15 s: active until 35 s.
    vi.advanceTimersByTime(FAKE_LEASE_MS - 1)
    expect(current(server, key).active).toBe(true)
    vi.advanceTimersByTime(1)
    expect(current(server, key).active).toBe(false)
    // A lapsed lease is renewed by the next heartbeat.
    server.heartbeat(OWNER, key)
    expect(current(server, key).active).toBe(true)
  })

  it('a heartbeat after the lease clock went back keeps the later end: active until its original end, not 20 s from the earlier now', () => {
    const server = new FakeOperations()
    const issuedAt = Date.now()
    const { key } = issued(server)
    // The lease clock goes back 10 s: "now + 20 s" would be 10 s earlier than the current end.
    vi.setSystemTime(issuedAt - 10_000)
    expect(server.heartbeat(OWNER, key)).toEqual({ status: 204, body: null })
    vi.setSystemTime(issuedAt + FAKE_LEASE_MS - 1)
    expect(current(server, key).active).toBe(true)
    vi.setSystemTime(issuedAt + FAKE_LEASE_MS)
    expect(current(server, key).active).toBe(false)
  })

  it('lapse(key) is an explicit premise: the window holding it stopped more than 20 s ago', () => {
    const server = new FakeOperations()
    const { key } = issued(server)
    server.lapse(key)
    expect(current(server, key).active).toBe(false)
  })

  it('a heartbeat on a COMPLETED or ABANDONED save changes nothing; on an unknown key it is the fixed 404', () => {
    const server = new FakeOperations()
    const completed = issued(server)
    server.create(OWNER, completed.key, 'result', DEPARTMENT, () => ({
      status: 201,
      body: { id: 'r-1' },
    }))
    server.ack(OWNER, completed.key)
    const abandoned = issued(server)
    server.abandon(OWNER, abandoned.key)
    for (const key of [completed.key, abandoned.key]) {
      const before = current(server, key)
      expect(server.heartbeat(OWNER, key)).toEqual({ status: 204, body: null })
      expect(current(server, key)).toEqual(before)
      expect(before.active).toBe(false)
    }
    expect(server.heartbeat(OWNER, '0193b000-0000-7000-8000-00000000ffff')).toEqual(NOT_FOUND)
    expect(server.heartbeat('haemchem.head', completed.key)).toEqual(NOT_FOUND)
  })

  it('abandon with ifInactive leaves an active save ISSUED, and abandons it once its lease has lapsed', () => {
    const server = new FakeOperations()
    const { key } = issued(server)
    expect(server.abandon(OWNER, key, { ifInactive: true })).toMatchObject({
      status: 200,
      body: { key, status: 'ISSUED', active: true },
    })
    vi.advanceTimersByTime(FAKE_LEASE_MS)
    expect(server.abandon(OWNER, key, { ifInactive: true })).toMatchObject({
      status: 200,
      body: { key, status: 'ABANDONED', active: false },
    })
  })

  it('abandon without ifInactive is unchanged: an active save is abandoned', () => {
    const server = new FakeOperations()
    const { key } = issued(server)
    expect(server.abandon(OWNER, key)).toMatchObject({
      status: 200,
      body: { status: 'ABANDONED', active: false },
    })
  })

  it('the lease clock is never compared with the display timestamps', () => {
    const server = new FakeOperations()
    const first = issued(server)
    // The display clock steps one second per event from a fixed date; the lease clock is Date.now.
    vi.setSystemTime(Date.UTC(2020, 0, 1))
    const { key } = server.issue(OWNER, 'sample', DEPARTMENT).body as Operation
    expect(current(server, key).active).toBe(true)
    expect(Date.parse(current(server, key).issuedAt)).toBeGreaterThan(Date.parse(first.issuedAt))
  })
})
