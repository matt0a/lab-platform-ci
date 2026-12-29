import { expect, type Locator, type Page } from '@playwright/test'

import { refuseOffsetPageOfList, type RefusableRoute } from './offsetPage.ts'

/*
 * The cursor pager in the browser (main-application plan M1.16a, Amendment 10):
 * its steps "First page", "Previous page" and "Next page", and its short
 * position line between them ("51 to 100 of 2,047", "50 of 2,047", or
 * nothing). Used by the results, QC, audit and alerts specs.
 */

/** The pager's navigation landmark. */
export const pagerOf = (page: Page): Locator =>
  page.getByRole('main').getByRole('navigation', { name: 'Pages' })

/** The pager's short position line. */
export const pagerLineOf = (page: Page): Locator =>
  pagerOf(page).locator('[data-slot="pager-position"]')

/** A step of the pager by its name. */
export const stepOf = (page: Page, name: 'First page' | 'Previous page' | 'Next page'): Locator =>
  pagerOf(page).getByRole('link', { name, exact: true })

/**
 * The text of each element Tab reaches inside the pager, in order, starting
 * just before it. The navigation is made focusable from script for the start
 * only (tabindex -1, removed again), so nothing is added to the page.
 */
export async function tabStopsInPager(page: Page): Promise<string[]> {
  const pager = pagerOf(page)
  await pager.evaluate((element) => {
    element.setAttribute('tabindex', '-1')
    ;(element as HTMLElement).focus()
  })
  const stops: string[] = []
  try {
    for (let index = 0; index < 8; index += 1) {
      await page.keyboard.press('Tab')
      const reached = await pager.evaluate((element) =>
        element.contains(document.activeElement) && document.activeElement !== element
          ? (document.activeElement?.textContent ?? '')
          : null,
      )
      if (reached === null) break
      stops.push(reached)
    }
  } finally {
    await pager.evaluate((element) => element.removeAttribute('tabindex'))
  }
  return stops
}

/**
 * An unavailable step (Amendment 10, Change 4), by three checks: exposed with
 * the link role and its disabled state; no address and not an anchor; and
 * Tab does not reach it.
 */
export async function expectUnavailableStep(
  page: Page,
  name: 'First page' | 'Previous page' | 'Next page',
) {
  const step = stepOf(page, name)
  await expect(step).toHaveCount(1)
  await expect(step).toHaveAttribute('aria-disabled', 'true')
  await expect(step).not.toHaveAttribute('href')
  expect(await step.evaluate((element) => element.tagName)).not.toBe('A')
  expect(await tabStopsInPager(page)).not.toContain(name)
}

/*
 * Amendment 12 (main-application plan): the steps keep their places (Change 1), and while a request
 * is pending the answer on screen stays as it was, its links temporarily unavailable, focus never
 * on the page body (Change 2).
 */

const STEPS = ['First page', 'Previous page', 'Next page'] as const
type Box = { x: number; y: number; width: number; height: number }

/** The three steps' boxes, in order (to the half pixel). */
export async function stepBoxes(page: Page): Promise<Box[]> {
  const boxes: Box[] = []
  for (const name of STEPS) {
    const box = await stepOf(page, name).boundingBox()
    expect(box, `${name} has a box`).not.toBeNull()
    const half = (value: number) => Math.round(value * 2) / 2
    boxes.push({
      x: half(box!.x),
      y: half(box!.y),
      width: half(box!.width),
      height: half(box!.height),
    })
  }
  return boxes
}

/** Horizontal position and width only: the table above changes height between pages. */
export const horizontal = (boxes: Box[]) => boxes.map(({ x, width }) => ({ x, width }))

/** What the hold reads of a route and how it lets one go on (Playwright's `Route`, in part). */
export interface HoldableRoute extends RefusableRoute {
  fallback(): Promise<void>
}

/**
 * The hold's own logic, without a browser (`hold-refusal.spec.ts` drives it with scripted routes):
 * `handle` is the route handler. While `start`ed, a GET is held until `release`, and `asked` counts
 * the requests held; nothing is answered here, a released request goes on as usual.
 *
 * Except a page number (Amendment 17; code review of unit M1-U7, round 1, finding 1): a GET of one
 * of the four keyset lists that carries the removed parameter, with any value, an empty one
 * included, is refused with the API's 400 at once, before the hold: never held, never counted, and
 * the hold stays as it is. A hold is registered after the fakes, so it runs before them; without
 * this check such a request would wait for `release` and get its 400 only after it.
 */
export function createHold() {
  let on = false
  let open: () => void = () => {}
  let gate = Promise.resolve()
  let asked = 0
  return {
    async handle(route: HoldableRoute) {
      const refused = refuseOffsetPageOfList(route)
      if (refused) return refused
      if (on && route.request().method() === 'GET') {
        asked += 1
        await gate
      }
      await route.fallback()
    },
    start() {
      gate = new Promise<void>((resolve) => {
        open = resolve
      })
      asked = 0
      on = true
    },
    release() {
      on = false
      open()
    },
    asked: () => asked,
  }
}

/**
 * Holds the list's GET requests in this browser while `start`ed, until `release`; `asked` counts
 * the requests held. Only GETs, and nothing is answered here but the refusal of a page number
 * (`createHold`): a released request goes on as usual.
 */
export async function holdList(page: Page, matches: (url: URL) => boolean) {
  const hold = createHold()
  await page.route(
    (url) => matches(url),
    (route) => hold.handle(route),
  )
  return { start: hold.start, release: hold.release, asked: hold.asked }
}

type Holder = Awaited<ReturnType<typeof holdList>>

/**
 * Presses `name` at its centre with the list's answer held, and checks Amendment 12 there: the
 * steps' whole boxes are the same before and during the hold (the content and the scroll position
 * unchanged), and their horizontal places after it; a second press at the same point while held
 * starts no request and leaves the address as the first press made it. Returns that address.
 */
export async function pressHeldAtSamePoint(
  page: Page,
  hold: Holder,
  name: 'First page' | 'Previous page' | 'Next page',
): Promise<string> {
  await stepOf(page, name).scrollIntoViewIfNeeded()
  const before = await stepBoxes(page)
  const target = before[STEPS.indexOf(name)]!
  const x = target.x + target.width / 2
  const y = target.y + target.height / 2
  hold.start()
  await page.mouse.click(x, y)
  await expect(pagerLineOf(page)).toContainText('Updating…')
  await expect.poll(() => hold.asked()).toBe(1)
  const address = page.url()
  // During: the very same boxes, the pressed step now temporarily unavailable.
  expect(await stepBoxes(page)).toEqual(before)
  await expect(stepOf(page, name)).toHaveAttribute('aria-disabled', 'true')
  // A second press at the same point: the same step, which does nothing now.
  await page.mouse.click(x, y)
  await page.keyboard.press('Enter')
  await new Promise((resolve) => setTimeout(resolve, 300))
  expect(page.url()).toBe(address)
  expect(hold.asked()).toBe(1)
  expect(await stepBoxes(page)).toEqual(before)
  hold.release()
  await expect(pagerLineOf(page)).not.toContainText('Updating')
  expect(horizontal(await stepBoxes(page))).toEqual(horizontal(before))
  return address
}

/**
 * The pager with its page-size select on one line, nothing cut off (Amendment 12, Change 1): the
 * navigation beside the select, and neither the short line nor the list of steps wider than its box.
 */
export async function expectPagerOnOneLine(page: Page) {
  const select = page.getByRole('main').getByRole('combobox', { name: /per page$/ })
  const selectBox = await select.boundingBox()
  const navBox = await pagerOf(page).boundingBox()
  expect(selectBox).not.toBeNull()
  expect(navBox).not.toBeNull()
  // Side by side: their vertical ranges overlap.
  expect(navBox!.y).toBeLessThan(selectBox!.y + selectBox!.height)
  expect(selectBox!.y).toBeLessThan(navBox!.y + navBox!.height)
  const cut = await pagerOf(page).evaluate((nav) =>
    [nav.querySelector('ul'), nav.querySelector('[data-slot="pager-position"]')].map((element) =>
      element ? element.scrollWidth > element.clientWidth + 1 : true,
    ),
  )
  expect(cut).toEqual([false, false])
}

/**
 * Narrows the pagination's container so the pager wraps under its page-size select (Amendment 12,
 * Change 1: one run in a container narrow enough to make the pager wrap). Test-only style.
 *
 * What is claimed, and what is not: the container is set to the pager's width plus the measured
 * width of " Updating…" (`room`), so it fits the pager in its widest state. In such a container,
 * wrapped under the select, the steps do not move while a request is held. A container narrower
 * than the pager in its widest state makes the pager overflow; that case is NOT covered here.
 * Returns the widths used, for the report.
 */
export async function narrowPagination(page: Page) {
  const container = page.getByRole('main').locator('[data-slot="results-pagination"]')
  const widths = await container.evaluate((element) => {
    const nav = element.querySelector('nav')!
    const line = nav.querySelector('[data-slot="pager-position"]')!
    // The width " Updating…" adds, measured in the short line's own font.
    const probe = document.createElement('span')
    probe.textContent = ' Updating…'
    probe.style.whiteSpace = 'pre'
    line.appendChild(probe)
    const room = Math.ceil(probe.getBoundingClientRect().width) + 8
    probe.remove()
    const navWidth = Math.ceil(nav.getBoundingClientRect().width)
    // The page-size select's group and the 24 px gap beside it: the pager wraps in any container
    // narrower than wrapsBelow (for the report: where to look at the wrapped state).
    const group = (element.firstElementChild as HTMLElement).getBoundingClientRect().width
    const wrapsBelow = Math.ceil(group) + 24 + navWidth + room
    const before = Math.round(element.getBoundingClientRect().width)
    const maxWidth = navWidth + room
    ;(element as HTMLElement).style.maxWidth = `${maxWidth}px`
    return { containerWidth: before, navWidth, room, wrapsBelow, maxWidth }
  })
  const select = page.getByRole('main').getByRole('combobox', { name: /per page$/ })
  const selectBox = await select.boundingBox()
  const navBox = await pagerOf(page).boundingBox()
  // Wrapped: the navigation is below the select now.
  expect(navBox!.y, JSON.stringify(widths)).toBeGreaterThanOrEqual(
    selectBox!.y + selectBox!.height - 1,
  )
  // For the gate's report: the widths the run used.
  process.stdout.write(`narrow pagination: ${JSON.stringify(widths)}\n`)
  return widths
}

/** What has focus: "body", or the element's tag and text. */
async function focused(page: Page): Promise<string> {
  return page.evaluate(() => {
    const element = document.activeElement
    if (!element || element === document.body) return 'body'
    return `${element.tagName}:${(element.textContent ?? '').trim().slice(0, 40)}`
  })
}

/**
 * Presses `link` with the next list answer held for two seconds, reading the focused element every
 * 250 ms meanwhile (Amendment 12, Change 2); returns the readings, then releases the answer.
 */
export async function focusWhileHeld(page: Page, hold: Holder, link: Locator): Promise<string[]> {
  hold.start()
  await link.click()
  const readings: string[] = []
  for (let elapsed = 0; elapsed <= 2_000; elapsed += 250) {
    readings.push(await focused(page))
    await new Promise((resolve) => setTimeout(resolve, 250))
  }
  hold.release()
  return readings
}

/** An available step: a real link with an address, reached by Tab. */
export async function expectAvailableStep(
  page: Page,
  name: 'First page' | 'Previous page' | 'Next page',
) {
  const step = stepOf(page, name)
  await expect(step).toHaveCount(1)
  await expect(step).not.toHaveAttribute('aria-disabled')
  await expect(step).toHaveAttribute('href', /.+/)
  expect(await tabStopsInPager(page)).toContain(name)
}
