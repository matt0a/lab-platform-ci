import { useEffect, useRef, useState } from 'react'
import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query'
import { Outlet, useRouter, useRouterState } from '@tanstack/react-router'

import { meQueryOptions } from '@/api/auth'
import { departmentListQueryOptions, departmentTestsQueryOptions } from '@/api/entry'
import { notificationSummaryQueryOptions, useNotificationsEnabled } from '@/api/notifications'
import { sessionStore } from '@/api/session'
import { AppShell, type ShellAnnouncement, type ShellLinkProps } from '@/components/layout/AppShell'
import {
  ALERTS_PATH,
  canInDepartment,
  canReadAlerts,
  navigationFor,
  shellUserFor,
} from '@/features/auth/access'

import { departmentsWithoutQc } from './departmentsWithoutQc'
import { useNavGroups } from './navGroups'
import { PageReadyProvider } from './PageReadyProvider'
import { ShellRouterLink } from './ShellRouterLink'

/** What a same-page refresh says through the shell's live region (M1.4). */
const PAGE_REFRESHED = 'Page refreshed'

/** A message in the shell's live region and the screen it was made for (`useScreen`). */
interface PageAnnouncement extends ShellAnnouncement {
  screen: string
}

const screenOf = (navigations: number, href: string) => `${navigations} ${href}`

/**
 * What is on screen, as one string (M1.4, review round 1): the number of history changes the
 * shell has seen (every push, replace, back, forward and go, each one a navigation, also back to
 * the same address) and the full address (path, search and hash: the range, the tab, the page).
 * `shown` is the value for this render; `current()` reads it at the moment it is called, for a
 * refresh that ends after the click.
 */
function useScreen() {
  const router = useRouter()
  const href = useRouterState({ select: (state) => state.location.href })
  const counted = useRef(0)
  const [navigations, setNavigations] = useState(0)
  useEffect(
    () =>
      router.history.subscribe(() => {
        counted.current += 1
        setNavigations(counted.current)
      }),
    [router],
  )
  return {
    shown: screenOf(navigations, href),
    current: () => screenOf(counted.current, router.state.location.href),
  }
}

/**
 * The signed-in frame: AppShell fed from `/me` (loaded by the route guard).
 * The navigation lists only the user's departments; "Sign out" ends the
 * session and the SessionWatcher takes the user to the sign-in page.
 * "Enter result" is left out for a department whose test list has loaded
 * empty (no tests set up yet); while it loads, or if it cannot be read, the
 * link stays, so it appears by itself once a test is configured. The list is
 * asked for only where the user also holds RESULT_READ (the endpoint's
 * permission); without it "Enter result" follows RESULT_ENTER alone.
 * "Quality control" is left out for a department that the departments list
 * (`GET /departments`, shared with the pages that read it) says has no QC
 * configured (Microbiology, S3.6a); while the list loads, or if it cannot be
 * read, the link follows QC_READ alone.
 * For users with two or more departments each department group opens and
 * closes (S3.6a, D90): the group holding the current page opens on each visit,
 * the others only when the user opens them (`useNavGroups`, in memory only).
 * Alert recipients (S3.4, D63: Lab head and Director) get "Alerts (2)" in the header: the open count,
 * asked for again every minute and after acknowledging; nobody else asks.
 * A count that could not be read is shown as such, never as a number.
 * A link to the page shown refreshes it (ShellRouterLink); once every answer
 * of that refresh is back, for the same screen, the shell's polite live region
 * says "Page refreshed" (M1.4), each time as a new message. The message is
 * dropped as soon as the screen changes (another page, range or tab, or any
 * navigation), so it is never left behind on, or brought back to, another view.
 */
export function SignedInLayout() {
  const { data: me } = useSuspenseQuery(meQueryOptions())
  const pathname = useRouterState({ select: (state) => state.location.pathname })
  const screen = useScreen()
  const [announcement, setAnnouncement] = useState<PageAnnouncement>()
  // Dropped during the render that shows another screen (React's "adjust state on a prop change").
  if (announcement && announcement.screen !== screen.shown) setAnnouncement(undefined)
  const announceRefreshed = (refreshed: string) =>
    setAnnouncement((last) => ({
      id: (last?.id ?? 0) + 1,
      text: PAGE_REFRESHED,
      screen: refreshed,
    }))
  const renderRouterLink = (props: ShellLinkProps) => (
    <ShellRouterLink {...props} currentScreen={screen.current} onRefreshed={announceRefreshed} />
  )
  const entryDepartments = me.departments
    .map((department) => department.code)
    .filter(
      (code) =>
        canInDepartment(me, code, 'RESULT_ENTER') && canInDepartment(me, code, 'RESULT_READ'),
    )
  const withoutTests = useQueries({
    queries: entryDepartments.map((code) => departmentTestsQueryOptions(code)),
    combine: (results) =>
      new Set(
        results.flatMap((result, index) =>
          // Only a list that loaded empty and is not in error (a failed refresh keeps the old data).
          result.isSuccess && result.data.length === 0 ? [entryDepartments[index]!] : [],
        ),
      ),
  })
  // Only from a list that loaded and is not in error (a failed refresh keeps the old data); the
  // same rule as the QC addresses' guard.
  const withoutQc = departmentsWithoutQc(useQuery(departmentListQueryOptions()))
  const { navigation, toggleGroup } = useNavGroups(
    navigationFor(me, pathname, withoutTests, withoutQc),
    pathname,
  )
  const seesAlerts = canReadAlerts(me)
  // Stops at once when the session ends, also while a navigation is still running.
  const active = useNotificationsEnabled()
  const summary = useQuery({ ...notificationSummaryQueryOptions(), enabled: seesAlerts && active })

  return (
    <AppShell
      user={shellUserFor(me)}
      navigation={navigation}
      onToggleGroup={toggleGroup}
      onSignOut={() => sessionStore.end('signed-out')}
      renderLink={renderRouterLink}
      announcement={announcement}
      alerts={
        seesAlerts
          ? {
              href: ALERTS_PATH,
              open: summary.data?.open ?? null,
              failed: summary.isError,
              current: pathname === ALERTS_PATH,
            }
          : undefined
      }
    >
      <PageReadyProvider>
        <Outlet />
      </PageReadyProvider>
    </AppShell>
  )
}
