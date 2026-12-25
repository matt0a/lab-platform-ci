import { expect, test } from './support/test.ts'

import { OFFSET_PAGE_REFUSED } from '../src/test/fakeCursor.ts'
import { KEYSET_LISTS } from './support/offsetPage.ts'
import { createHold, type HoldableRoute } from './support/pager.ts'

/*
 * The pager's hold refuses a page number before it holds (Amendment 17; code review of unit M1-U7,
 * round 1, finding 1). A hold is registered after the browser tests' fakes, so it runs before them:
 * a GET of a keyset list that carries the removed parameter must get the API's 400 at once, while
 * the hold is still closed, without being held or counted. Driven with scripted routes: no browser,
 * no backend, no database, no password. Synthetic addresses only.
 */

const ORIGIN = 'http://localhost:4187'

/** A route as the hold sees it, recording how it was answered. */
function scriptedRoute(method: string, url: string) {
  const answered: { status: number; contentType: string; body: string }[] = []
  let fellBack = 0
  const route: HoldableRoute = {
    request: () => ({ method: () => method, url: () => url }),
    fulfill: async (response) => {
      answered.push(response)
    },
    fallback: async () => {
      fellBack += 1
    },
  }
  return { route, answered, fellBack: () => fellBack }
}

/** A list address with the removed parameter, of this value (written by its name, never spelt). */
function withPageNumber(path: string, value: string): string {
  const query = new URLSearchParams({ department: 'haem-chem' })
  query.append(OFFSET_PAGE_REFUSED.field, value)
  return `${ORIGIN}${path}?${query}`
}

/** 'settled' if the handler finishes within 100 ms with nothing released, else 'pending'. */
function within100ms(handling: Promise<unknown>): Promise<'settled' | 'pending'> {
  return Promise.race([
    handling.then(() => 'settled' as const),
    new Promise<'pending'>((resolve) => setTimeout(() => resolve('pending'), 100)),
  ])
}

test.describe('the hold refuses a page number before it holds (M1-U7 review, finding 1)', () => {
  for (const path of KEYSET_LISTS) {
    for (const [kind, value] of [
      ['a page number', '2'],
      ['an empty value', ''],
    ] as const) {
      test(`${path}, ${kind}: the API's 400 at once, while the hold is closed, not counted`, async () => {
        const hold = createHold()
        hold.start()
        const refused = scriptedRoute('GET', withPageNumber(path, value))

        expect(await within100ms(hold.handle(refused.route))).toBe('settled')
        expect(refused.answered).toHaveLength(1)
        const [answer] = refused.answered
        expect(answer!.status).toBe(400)
        expect(answer!.contentType).toBe('application/problem+json')
        // The API's validation answer (Problems.invalid) with its one field error.
        expect(JSON.parse(answer!.body)).toEqual({
          type: 'about:blank',
          title: 'Invalid request',
          status: 400,
          detail: 'Check the highlighted fields.',
          errors: [{ field: 'page', message: OFFSET_PAGE_REFUSED.message }],
        })
        expect(refused.fellBack()).toBe(0)
        expect(hold.asked()).toBe(0)

        // The hold is still closed: the next ordinary GET of the list is held and counted, and
        // goes on only once released.
        const ordinary = scriptedRoute('GET', `${ORIGIN}${path}?department=haem-chem`)
        const handling = hold.handle(ordinary.route)
        expect(await within100ms(handling)).toBe('pending')
        expect(hold.asked()).toBe(1)
        expect(ordinary.fellBack()).toBe(0)
        hold.release()
        await handling
        expect(ordinary.fellBack()).toBe(1)
        expect(ordinary.answered).toEqual([])
      })
    }
  }

  test('a hold that is not started refuses a page number too, and lets an ordinary GET go on', async () => {
    const hold = createHold()
    const refused = scriptedRoute('GET', withPageNumber('/api/v1/results', '0'))
    await hold.handle(refused.route)
    expect(refused.answered.map((answer) => answer.status)).toEqual([400])
    expect(refused.fellBack()).toBe(0)

    const ordinary = scriptedRoute('GET', `${ORIGIN}/api/v1/results?department=haem-chem`)
    expect(await within100ms(hold.handle(ordinary.route))).toBe('settled')
    expect(ordinary.fellBack()).toBe(1)
    expect(hold.asked()).toBe(0)
  })

  test('only a GET of a keyset list is refused: a POST goes on, another address is held', async () => {
    const hold = createHold()
    hold.start()
    const post = scriptedRoute('POST', withPageNumber('/api/v1/results', '2'))
    expect(await within100ms(hold.handle(post.route))).toBe('settled')
    expect(post.answered).toEqual([])
    expect(post.fellBack()).toBe(1)
    expect(hold.asked()).toBe(0)

    const other = scriptedRoute('GET', withPageNumber('/api/v1/hub', '2'))
    const handling = hold.handle(other.route)
    expect(await within100ms(handling)).toBe('pending')
    expect(hold.asked()).toBe(1)
    hold.release()
    await handling
    expect(other.answered).toEqual([])
    expect(other.fellBack()).toBe(1)
  })
})
