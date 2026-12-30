import type { Page } from '@playwright/test'

import { refuseOffsetPage } from './offsetPage.ts'

/*
 * Synthetic alerts lists answered in the browser (M1.16): the shape of `GET /notifications`,
 * paged by keyset cursor as the API pages it since M1.13. For route handlers of GET requests
 * only; nothing reaches the server. Synthetic records only: no patient identifier.
 *
 * The paging mirrors the API's rule (`NotificationService.scroll`, M1.13): a recipient's alerts
 * newest first by creation time, then id (both descending); a cursor is only a position, its time
 * and id compared with the signed-in recipient's own rows, never one of them looked up. "after"
 * reads the rows created before the cursor's time, or at that time with a smaller id; "before"
 * the rows created after it, or at that time with a larger id, the nearest ones. So a cursor made
 * from another recipient's alert reads this recipient's own rows beyond that position, or none.
 */

/** A synthetic alert's sort key, as the API's keyset reads it (M1.13): its time and id. */
export interface AlertKey {
  id: string
  createdAt: string
  state?: string
}

/** A keyset cursor in the API's text form for a synthetic alert (M1.16). */
export function alertCursor(dir: 'after' | 'before', alert: AlertKey): string {
  return Buffer.from(JSON.stringify({ v: 1, dir, at: alert.createdAt, id: alert.id })).toString(
    'base64url',
  )
}

/** Newest first: by creation time, then id, both descending (ids compared as the database's uuid order). */
function newestFirst(a: AlertKey, b: AlertKey): number {
  const byTime = Date.parse(b.createdAt) - Date.parse(a.createdAt)
  if (byTime !== 0) return byTime
  return a.id < b.id ? 1 : a.id > b.id ? -1 : 0
}

/**
 * One page of a recipient's synthetic alerts (50 a page) by cursor, as the API pages it since
 * M1.13: the rows after or before the cursor's position (compared by time, then id), with the
 * cursors of the pages either side (null at each end). Built in the browser's route handlers
 * only, for GETs; nothing reaches the server.
 */
export function alertsPageOf<T extends AlertKey>(alerts: readonly T[], query: URLSearchParams) {
  const listed = [...alerts].sort(newestFirst)
  const text = query.get('cursor')
  let start = 0
  let end = Math.min(50, listed.length)
  if (text) {
    const cursor = JSON.parse(Buffer.from(text, 'base64url').toString('utf8')) as {
      dir: 'after' | 'before'
      at: string
      id: string
    }
    const position: AlertKey = { id: cursor.id, createdAt: cursor.at }
    if (cursor.dir === 'after') {
      // The first row that comes after the position in the list's order.
      const first = listed.findIndex((alert) => newestFirst(position, alert) < 0)
      start = first < 0 ? listed.length : first
      end = Math.min(start + 50, listed.length)
    } else {
      // The rows that come before the position; the nearest 50 of them.
      const beyond = listed.findIndex((alert) => newestFirst(position, alert) <= 0)
      end = beyond < 0 ? listed.length : beyond
      start = Math.max(0, end - 50)
    }
  }
  const items = listed.slice(start, end)
  return {
    items,
    size: 50,
    totalItems: listed.length,
    nextCursor:
      items.length > 0 && end < listed.length ? alertCursor('after', items.at(-1)!) : null,
    previousCursor: items.length > 0 && start > 0 ? alertCursor('before', items[0]!) : null,
  }
}

/**
 * Answer one signed-in recipient's alerts list and header count in this page's browser (GETs
 * only): their own `alerts`, open or all as asked, paged as above; a page number is refused with
 * the API's 400 before anything else (`refuseOffsetPage`). Each browser context stands
 * for one recipient, as the API scopes every page to the signed-in caller. Returns the list
 * queries asked, for checks.
 */
export async function answerRecipientAlerts<T extends AlertKey>(page: Page, alerts: readonly T[]) {
  const asked: Record<string, string>[] = []
  await page.route(
    (url) => url.pathname === '/api/v1/notifications/summary',
    (route) =>
      route.request().method() === 'GET'
        ? route.fulfill({
            json: { open: alerts.filter((alert) => (alert.state ?? 'OPEN') === 'OPEN').length },
          })
        : route.fallback(),
  )
  await page.route(
    (url) => url.pathname === '/api/v1/notifications',
    (route) => {
      const refused = refuseOffsetPage(route)
      if (refused) return refused
      if (route.request().method() !== 'GET') return route.fallback()
      const query = new URL(route.request().url()).searchParams
      asked.push(Object.fromEntries(query))
      const state = query.get('state') ?? 'open'
      const listed = alerts.filter((alert) => state === 'all' || (alert.state ?? 'OPEN') === 'OPEN')
      return route.fulfill({ json: alertsPageOf(listed, query) })
    },
  )
  return asked
}
