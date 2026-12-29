import { screen } from '@testing-library/react'
import type userEvent from '@testing-library/user-event'
import { expect, vi } from 'vitest'

/*
 * The cursor pager's steps in page tests (main-application plan M1.16a, Amendment 10).
 */

/**
 * An unavailable step (Amendment 10, Change 4): exposed with the link role and its disabled
 * state (`getByRole('link', …)` finds it), not an anchor and without an address, and not in
 * the tab order.
 */
export function expectUnavailableStep(step: HTMLElement) {
  expect(step).toHaveAttribute('role', 'link')
  expect(step).toHaveAttribute('aria-disabled', 'true')
  expect(step.tagName).not.toBe('A')
  expect(step).not.toHaveAttribute('href')
  expect(step).not.toHaveAttribute('tabindex')
  expect(step.tabIndex).toBe(-1)
}

/** An available step: a real link with an address, in the tab order. */
export function expectAvailableStep(step: HTMLElement) {
  expect(step.tagName).toBe('A')
  expect(step).toHaveAttribute('href')
  expect(step).not.toHaveAttribute('aria-disabled')
}

/**
 * A temporarily unavailable link (Amendment 12, Change 2; M1-U6 Codex round 3): while a request is
 * pending, a pager step or "Go to the first page" stays an anchor in the tab order, with the link
 * role and `aria-disabled`, and without an address, so nothing native can follow it (the browser's
 * "Open link in new tab" included); it never claims to be the current page.
 */
export function expectPendingLink(link: HTMLElement) {
  expect(link.isConnected).toBe(true)
  expect(link.tagName).toBe('A')
  expect(link).not.toHaveAttribute('href')
  expect(link).toHaveAttribute('role', 'link')
  expect(link).toHaveAttribute('aria-disabled', 'true')
  expect(link).not.toHaveAttribute('aria-current')
  expect(link.tabIndex).toBe(0)
  // The link role in the accessibility tree: found as a link by its name.
  expect(screen.getAllByRole('link', { name: link.textContent ?? '' })).toContain(link)
}

/**
 * A router to watch: its location, its history's changes, and its navigation methods.
 *
 * Why `navigate` and `commitLocation` (TanStack Router 1.170.46, `router-core/dist/esm/router.js`
 * and `react-router/dist/esm/link.js`): a `Link` click calls `router.navigate`; `navigate` goes
 * through `buildAndCommitLocation` to `commitLocation` (or, for a full-page `reloadDocument`
 * navigation, to a document navigation); and `commitLocation` is where every in-app navigation
 * ends, whoever started it (`navigate`, `buildAndCommitLocation`, a route's `useNavigate`).
 * For an address equal to the current one, `commitLocation` calls `load()` WITHOUT a history push,
 * so history subscribers are not told and the address stays the same (M1-U6 Codex round 4): the
 * history count alone cannot show that no navigation happened. Spying on both methods counts every
 * navigation, to the same address included.
 */
interface WatchedRouter {
  state: { location: { href: string } }
  history: { subscribe: (listener: () => void) => () => void }
  navigate: (...args: never[]) => unknown
  commitLocation: (...args: never[]) => unknown
}

/**
 * No paging control on the page claims to be the current page (M1-U6 Codex round 3): no
 * `aria-current` in the pager or on "Go to the first page", settled or while a request is pending.
 */
export function expectNoCurrentPage() {
  const main = screen.getByRole('main')
  const marked = Array.from(main.querySelectorAll('[aria-current]')).map(
    (element) => element.textContent,
  )
  expect(marked).toEqual([])
}

/** The texts the live regions hold now (status, alert, aria-live), non-empty ones only. */
export function liveTexts(): string[] {
  return Array.from(document.querySelectorAll('[role="status"], [role="alert"], [aria-live]'))
    .map((region) => (region.textContent ?? '').trim())
    .filter((text) => text !== '')
}

/**
 * The link pressed while its request is held (Amendment 12, Change 2): focus is still on that very
 * node, it is temporarily unavailable, and a second click, Enter, a Ctrl-click and a middle click on
 * it start no request, change no address and start NO router navigation: the router's history is
 * watched (M1-U6 Codex round 3), and its `navigate` and `commitLocation` are spied on, since a
 * navigation to the current address changes neither history nor address (round 4; see
 * `WatchedRouter`). `requests` counts the list requests sent.
 */
export async function expectHeldLink(
  link: HTMLElement,
  user: ReturnType<typeof userEvent.setup>,
  requests: () => number,
  router: WatchedRouter,
) {
  expect(document.activeElement).toBe(link)
  expectPendingLink(link)
  const sent = requests()
  const at = router.state.location.href
  let navigations = 0
  const stop = router.history.subscribe(() => {
    navigations += 1
  })
  // Pass-through spies on the router the page renders with: they count, they change nothing.
  const navigate = vi.spyOn(router, 'navigate')
  const commitLocation = vi.spyOn(router, 'commitLocation')
  let navigateCalls: number
  let commitCalls: number
  try {
    await user.click(link)
    await user.keyboard('{Enter}')
    await user.keyboard('{Control>}')
    await user.click(link)
    await user.keyboard('{/Control}')
    await user.pointer({ keys: '[MouseMiddle]', target: link })
  } finally {
    stop()
    navigateCalls = navigate.mock.calls.length
    commitCalls = commitLocation.mock.calls.length
    navigate.mockRestore()
    commitLocation.mockRestore()
  }
  expect(navigateCalls, 'router.navigate calls').toBe(0)
  expect(commitCalls, 'router.commitLocation calls').toBe(0)
  expect(navigations).toBe(0)
  expect(requests()).toBe(sent)
  expect(router.state.location.href).toBe(at)
  expect(document.activeElement).toBe(link)
  expect(document.activeElement).not.toBe(document.body)
}

/** The pager's short position line ("51 to 100 of 2,047"), or null without one. */
export function pagerLine(): HTMLElement | null {
  return document.querySelector('[data-slot="pager-position"]')
}

/**
 * Every text the pager's short line shows from now on, in order, each change once. Watched on
 * the document, not on one element: a screen may replace its pager while it loads (QC runs at a
 * lot boundary). Moments without a pager are not recorded.
 */
export function watchPagerLine() {
  const current = () => pagerLine()?.textContent ?? null
  const texts: string[] = []
  const first = current()
  if (first !== null) texts.push(first)
  const observer = new MutationObserver(() => {
    const text = current()
    if (text !== null && texts.at(-1) !== text) texts.push(text)
  })
  observer.observe(document.body, { childList: true, subtree: true, characterData: true })
  return {
    texts,
    stop: () => observer.disconnect(),
  }
}
