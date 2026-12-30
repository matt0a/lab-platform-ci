import { expect, test } from './support/test.ts'

import { allCursorPages, type CursorPage } from './support/cursorPages.ts'

/*
 * The cursor walker the browser tests use to read a whole list (main-application plan M1.17, part
 * of C49): `resultCount` in concurrent-tabs.spec.ts and `allPages` in demo-story.spec.ts. Its
 * traversal is proven here with scripted pages, not by hoping a seed spans several pages. No
 * backend, database or password, and no page is opened; synthetic rows only.
 */

/** A scripted list: answers each cursor with its page and records every cursor asked for. */
function scripted<T>(pages: Readonly<Record<string, CursorPage<T>>>) {
  const asked: (string | undefined)[] = []
  const fetchPage = async (cursor: string | undefined): Promise<CursorPage<T>> => {
    asked.push(cursor)
    const answer = pages[cursor ?? 'first']
    if (answer === undefined) throw new Error('The scripted list has no such page.')
    return answer
  }
  return { asked, fetchPage }
}

/** Three pages of 2, 2 and 1 rows. */
const THREE_PAGES: Readonly<Record<string, CursorPage<string>>> = {
  first: { items: ['row 1', 'row 2'], nextCursor: 'c-2' },
  'c-2': { items: ['row 3', 'row 4'], nextCursor: 'c-3' },
  'c-3': { items: ['row 5'], nextCursor: null },
}

/** The message of the error a walk ends with; fails if it ends without one. */
async function errorOf(walk: Promise<unknown>): Promise<string> {
  try {
    await walk
  } catch (error) {
    return (error as Error).message
  }
  throw new Error('The walk ended without an error.')
}

test.describe('cursor walker (M1.17)', () => {
  test('three pages of 2, 2 and 1 rows: all five rows once and in order, in three calls', async () => {
    const list = scripted(THREE_PAGES)
    expect(await allCursorPages(list.fetchPage, 40)).toEqual([
      'row 1',
      'row 2',
      'row 3',
      'row 4',
      'row 5',
    ])
    // The first page with no cursor, then each nextCursor as it was served.
    expect(list.asked).toEqual([undefined, 'c-2', 'c-3'])
  })

  test('a limit equal to the number of pages reads them all; one fewer stops with an error', async () => {
    const exact = scripted(THREE_PAGES)
    expect(await allCursorPages(exact.fetchPage, 3)).toHaveLength(5)
    expect(exact.asked).toHaveLength(3)

    const short = scripted(THREE_PAGES)
    await expect(allCursorPages(short.fetchPage, 2)).rejects.toThrow('More than 2 pages')
    expect(short.asked).toEqual([undefined, 'c-2'])
  })

  test('a first page with no rows and no next page: an empty list after one call', async () => {
    const list = scripted<string>({ first: { items: [], nextCursor: null } })
    expect(await allCursorPages(list.fetchPage, 40)).toEqual([])
    expect(list.asked).toEqual([undefined])
  })

  test('a list that never ends stops at the limit with an error', async () => {
    let calls = 0
    const endless = async (): Promise<CursorPage<number>> => {
      calls += 1
      return { items: [calls], nextCursor: `c-${calls}` }
    }
    await expect(allCursorPages(endless, 5)).rejects.toThrow('More than 5 pages')
    expect(calls).toBe(5)
  })

  test('a cursor returned twice stops with an error', async () => {
    const list = scripted<string>({
      first: { items: ['row 1'], nextCursor: 'c-2' },
      'c-2': { items: ['row 2'], nextCursor: 'c-3' },
      'c-3': { items: ['row 3'], nextCursor: 'c-2' },
    })
    await expect(allCursorPages(list.fetchPage, 40)).rejects.toThrow('A cursor was returned twice')
    // Stopped as soon as the repeat was served, without asking for that page again.
    expect(list.asked).toEqual([undefined, 'c-2', 'c-3'])
  })

  test('a page whose next cursor is the one just followed stops with an error', async () => {
    const list = scripted<string>({
      first: { items: ['row 1'], nextCursor: 'c-2' },
      'c-2': { items: ['row 2'], nextCursor: 'c-2' },
    })
    await expect(allCursorPages(list.fetchPage, 40)).rejects.toThrow('A cursor was returned twice')
    expect(list.asked).toEqual([undefined, 'c-2'])
  })

  test('a page without a next cursor field, or with an empty one, stops with an error', async () => {
    for (const nextCursor of [undefined, '']) {
      const page = { items: ['row 1'], nextCursor } as unknown as CursorPage<string>
      expect(await errorOf(allCursorPages(async () => page, 40))).toContain(
        'A page came without a nextCursor',
      )
    }
  })

  test('the errors name no cursor and no row', async () => {
    const repeating = scripted<string>({
      first: { items: ['row-secret'], nextCursor: 'cursor-secret' },
      'cursor-secret': { items: ['row-secret'], nextCursor: 'cursor-secret' },
    })
    let calls = 0
    const endless = async (): Promise<CursorPage<string>> => {
      calls += 1
      return { items: ['row-secret'], nextCursor: `cursor-secret-${calls}` }
    }
    const messages = [
      await errorOf(allCursorPages(repeating.fetchPage, 40)),
      await errorOf(allCursorPages(endless, 2)),
    ]
    expect(messages[0]).toContain('A cursor was returned twice')
    expect(messages[1]).toContain('More than 2 pages')
    for (const message of messages) expect(message).not.toMatch(/secret/)
  })

  test('a limit below one page is refused before any request', async () => {
    let calls = 0
    const empty = async (): Promise<CursorPage<string>> => {
      calls += 1
      return { items: [], nextCursor: null }
    }
    for (const limit of [0, -1, 1.5, Number.NaN]) {
      await expect(allCursorPages(empty, limit)).rejects.toThrow('The page limit')
    }
    expect(calls).toBe(0)
  })
})
