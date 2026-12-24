/*
 * S2.11 investigation probe (not part of the gate). Reproduces the start of the gate run, where one
 * 90-day Haem/Chem results list hit k6's 30 s timeout about 2 s after setup():
 *
 * 1. the gate's own setup() (six sign-ins, about 930 sample registrations as the result writers);
 * 2. then, at once, the same results list at a steady rate from inside the k6 container (through
 *    Docker Desktop's host.docker.internal forwarding), every request on a NEW connection, as each
 *    of the gate's VUs opens its own, logging start time, status and duration.
 *
 * perf/investigate.sh runs the same request from the host at the same time and samples
 * pg_stat_activity and the Hikari pool, so a hang can be placed in the application or in the
 * Docker forwarding. Logs the request's timing only; nothing identifying.
 */
import http from 'k6/http'
import exec from 'k6/execution'

import { setup as gateSetup } from './mvp-load.js'

const BASE = __ENV.BASE_URL || 'http://host.docker.internal:8294'
const DURATION = __ENV.PROBE_DURATION || '180s'
const RATE = Number(__ENV.PROBE_RATE || 4)

export const options = {
  scenarios: {
    probe: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 20,
      maxVUs: 200,
    },
  },
  setupTimeout: '15m',
  // A new TCP connection for every request, through the Docker forwarding.
  noConnectionReuse: true,
  noVUConnectionReuse: true,
  summaryTrendStats: ['min', 'med', 'max', 'p(95)', 'p(99)', 'count'],
}

export function setup() {
  // The same throwaway-stack guard as the gate (perf/lib.sh): setup() cancels other sessions' saves.
  if (__ENV.PERF_THROWAWAY_STACK !== '1') {
    throw new Error('refusing to run: PERF_THROWAWAY_STACK=1 is not set (throwaway ci stack only).')
  }
  const started = new Date().toISOString()
  if (__ENV.PROBE_SETUP === '0') {
    // Connections only: one sign-in, no registrations.
    const response = http.post(
      `${BASE}/api/v1/auth/login`,
      JSON.stringify({ username: 'haemchem.head', password: __ENV.SEED_USER_PASSWORD }),
      { headers: { 'Content-Type': 'application/json' } },
    )
    console.log(`probe-marker: sign-in only ${started} status=${response.status}`)
    return { token: response.json().accessToken }
  }
  const data = gateSetup()
  console.log(`probe-marker: setup ${started} .. ${new Date().toISOString()}`)
  return { token: data.tokens['haemchem.head'] }
}

/** The gate's failing request: Haem/Chem, the last 90 Guyana days, first page. */
function ninetyDays() {
  const day = 86_400_000
  const offset = 4 * 3_600_000
  const midnight = Math.floor((Date.now() - offset) / day) * day + offset
  return {
    from: new Date(midnight - 89 * day).toISOString(),
    to: new Date(midnight + day).toISOString(),
  }
}

export default function (data) {
  const { from, to } = ninetyDays()
  const url =
    `${BASE}/api/v1/results?department=haem-chem&from=${encodeURIComponent(from)}` +
    `&to=${encodeURIComponent(to)}&size=50&sort=receivedAt%2Cdesc`
  const started = new Date().toISOString()
  const response = http.get(url, {
    headers: { Authorization: `Bearer ${data.token}` },
    timeout: '90s',
    tags: { name: 'GET /api/v1/results (probe)' },
  })
  const t = response.timings
  const error = response.error ? String(response.error).replace(/"[^"]*"/g, '<url>') : ''
  console.log(
    `probe ${started} vu=${exec.vu.idInTest} status=${response.status} ms=${t.duration.toFixed(0)}` +
      ` blocked_ms=${t.blocked.toFixed(0)} connect_ms=${t.connecting.toFixed(0)}` +
      ` sending_ms=${t.sending.toFixed(0)} wait_ms=${t.waiting.toFixed(0)}` +
      `${error ? ` error_code=${response.error_code} error="${error}"` : ''}`,
  )
}
