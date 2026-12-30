import { act, renderHook } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

import type { NavGroup } from '@/components/layout/AppShell'
import { navigationFor } from '@/features/auth/access'
import { DIRECTOR_WITH_MICRO } from '@/test/amrBackend'
import { ME_FIXTURES } from '@/test/meFixtures'

import { expandedNavigation, useNavGroups, type NavGroupToggles } from './navGroups'

const HAEM = 'department-haem-chem'
const SEROLOGY = 'department-serology'
const MICRO = 'department-micro'

/** The collapsible groups and whether each is open. */
function openState(groups: readonly NavGroup[]): Record<string, boolean | undefined> {
  return Object.fromEntries(
    groups.filter((group) => group.collapsible).map((group) => [group.id, group.expanded]),
  )
}

const director = (pathname: string) => navigationFor(DIRECTOR_WITH_MICRO, pathname)

describe('expandedNavigation (S3.6a, D90)', () => {
  it('opens only the group holding the current item when nothing was toggled', () => {
    expect(openState(expandedNavigation(director('/d/serology/results'), 0, {}))).toEqual({
      [HAEM]: false,
      [MICRO]: false,
      [SEROLOGY]: true,
    })
  })

  it.each(['/hub', '/departments', '/alerts', '/admin/audit', '/no/such/page'])(
    'closes every group on %s, which no department holds',
    (pathname) => {
      expect(openState(expandedNavigation(director(pathname), 0, {}))).toEqual({
        [HAEM]: false,
        [MICRO]: false,
        [SEROLOGY]: false,
      })
    },
  )

  it('opens Haem/Chem on a not-found address under it (Dashboard current by the longest match)', () => {
    expect(openState(expandedNavigation(director('/d/haem-chem/nothing-here'), 0, {}))).toEqual({
      [HAEM]: true,
      [MICRO]: false,
      [SEROLOGY]: false,
    })
  })

  it('keeps the current group closed only by a closure made on this visit', () => {
    const closed: NavGroupToggles = { [SEROLOGY]: { open: false, visit: 4 } }
    expect(openState(expandedNavigation(director('/d/serology'), 4, closed))[SEROLOGY]).toBe(false)
    expect(openState(expandedNavigation(director('/d/serology'), 5, closed))[SEROLOGY]).toBe(true)
  })

  it('opens another group only when the user opened it, on any visit', () => {
    const toggles: NavGroupToggles = {
      [HAEM]: { open: true, visit: 1 },
      [MICRO]: { open: false, visit: 2 },
    }
    expect(openState(expandedNavigation(director('/d/serology'), 7, toggles))).toEqual({
      [HAEM]: true,
      [MICRO]: false,
      [SEROLOGY]: true,
    })
  })

  it('leaves groups that do not collapse as they are', () => {
    const single = navigationFor(ME_FIXTURES['serology.entry'], '/d/serology')
    expect(expandedNavigation(single, 0, {})).toEqual(single)
    const overview = expandedNavigation(director('/hub'), 0, {})[0]!
    expect(overview.id).toBe('overview')
    expect(overview).not.toHaveProperty('expanded')
  })
})

describe('useNavGroups (S3.6a, D90)', () => {
  afterEach(() => {
    window.sessionStorage.clear()
    window.localStorage.clear()
  })

  /** The hook as the layout uses it, under StrictMode (double renders must not count twice). */
  function renderNav(pathname: string) {
    const view = renderHook(({ path }: { path: string }) => useNavGroups(director(path), path), {
      initialProps: { path: pathname },
      reactStrictMode: true,
    })
    return {
      ...view,
      go: (path: string) => view.rerender({ path }),
      open: () => openState(view.result.current.navigation),
      toggle: (id: string) => act(() => view.result.current.toggleGroup(id)),
    }
  }

  it('opens only the current group on the first render', () => {
    const nav = renderNav('/d/serology/results')
    expect(nav.open()).toEqual({ [HAEM]: false, [MICRO]: false, [SEROLOGY]: true })
  })

  it('opens the group of a new page and closes the one opened only because it was current', () => {
    const nav = renderNav('/d/serology/results')
    nav.go('/d/haem-chem')
    expect(nav.open()).toEqual({ [HAEM]: true, [MICRO]: false, [SEROLOGY]: false })
  })

  it('keeps a group the user opened open across pathname changes until the user closes it', () => {
    const nav = renderNav('/hub')
    nav.toggle(MICRO)
    expect(nav.open()).toEqual({ [HAEM]: false, [MICRO]: true, [SEROLOGY]: false })
    nav.go('/d/haem-chem')
    expect(nav.open()).toEqual({ [HAEM]: true, [MICRO]: true, [SEROLOGY]: false })
    nav.go('/departments')
    expect(nav.open()).toEqual({ [HAEM]: false, [MICRO]: true, [SEROLOGY]: false })
    nav.toggle(MICRO)
    expect(nav.open()[MICRO]).toBe(false)
    nav.go('/hub')
    expect(nav.open()[MICRO]).toBe(false)
  })

  it('keeps a closed current group closed while only the search changes, and opens it on the next visit', () => {
    const nav = renderNav('/d/serology/results')
    nav.toggle(SEROLOGY)
    expect(nav.open()[SEROLOGY]).toBe(false)
    // The same pathname again (a time range change): still the same visit.
    nav.go('/d/serology/results')
    nav.rerender({ path: '/d/serology/results' })
    expect(nav.open()[SEROLOGY]).toBe(false)
    nav.go('/d/serology')
    expect(nav.open()[SEROLOGY]).toBe(true)
  })

  it('finds a group closed on page P1 open again on return from P2 in the same group', () => {
    const nav = renderNav('/d/serology/results')
    nav.toggle(SEROLOGY)
    nav.go('/d/serology/qc')
    expect(nav.open()[SEROLOGY]).toBe(true)
    nav.go('/d/serology/results')
    expect(nav.open()[SEROLOGY]).toBe(true)
  })

  it('finds a group closed on page P1 open again on return from another group', () => {
    const nav = renderNav('/d/serology/results')
    nav.toggle(SEROLOGY)
    nav.go('/d/haem-chem/results')
    expect(nav.open()).toEqual({ [HAEM]: true, [MICRO]: false, [SEROLOGY]: false })
    nav.go('/d/serology/results')
    expect(nav.open()).toEqual({ [HAEM]: false, [MICRO]: false, [SEROLOGY]: true })
  })

  it('opens a closed current group again when the user asks, on the same visit', () => {
    const nav = renderNav('/d/serology/results')
    nav.toggle(SEROLOGY)
    nav.toggle(SEROLOGY)
    expect(nav.open()[SEROLOGY]).toBe(true)
  })

  it('lets several groups be open at once', () => {
    const nav = renderNav('/d/serology')
    nav.toggle(HAEM)
    nav.toggle(MICRO)
    expect(nav.open()).toEqual({ [HAEM]: true, [MICRO]: true, [SEROLOGY]: true })
  })

  it('starts again from the default after a remount (as on reload), and stores nothing in the browser', () => {
    const first = renderNav('/d/serology/results')
    first.toggle(HAEM)
    first.toggle(SEROLOGY)
    expect(first.open()).toEqual({ [HAEM]: true, [MICRO]: false, [SEROLOGY]: false })
    expect(window.sessionStorage.length).toBe(0)
    expect(window.localStorage.length).toBe(0)
    first.unmount()

    const again = renderNav('/d/serology/results')
    expect(again.open()).toEqual({ [HAEM]: false, [MICRO]: false, [SEROLOGY]: true })
  })
})
