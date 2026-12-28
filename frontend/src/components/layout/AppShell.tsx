import type { ReactNode } from 'react'
import { Bell, ChevronRight, LogOut } from 'lucide-react'

import { Button, buttonVariants } from '@/components/ui/button'
import { formatNumber } from '@/lib/format'
import { cn } from '@/lib/utils'

import { EnvironmentBanner } from './EnvironmentBanner'

/** The signed-in role login, as shown in the header. */
export interface ShellUser {
  /** Role login, e.g. `haemchem.entry`. */
  login: string
  /** Role display name, e.g. "Data entry". */
  roleName: string
  /** Department(s) in words, e.g. "Haematology and Chemistry" or "All departments". */
  departmentLabel: string
}

export interface NavItem {
  label: string
  href: string
  /** The page being shown: primary text, 2px bar, `aria-current="page"`. */
  current?: boolean
}

/** One department (or the Director hub) in the left navigation. */
export interface NavGroup {
  id: string
  label: string
  items: readonly NavItem[]
  /**
   * A department group that opens and closes with a button in its heading
   * (S3.6a, D90: users with two or more departments). Absent: always shown.
   */
  collapsible?: boolean
  /** Whether a collapsible group's links are shown. */
  expanded?: boolean
}

export interface ShellLinkProps {
  href: string
  className: string
  'aria-current'?: 'page'
  /** Only where the visible text needs words for screen readers (the alerts count). */
  'aria-label'?: string
  children: ReactNode
}

/** The header's link to the alerts page (S3.4), for users who see alerts. */
export interface ShellAlerts {
  href: string
  /** Open alerts; null while the first answer is awaited. */
  open: number | null
  /** The last attempt to read the count failed: any count shown before may be out of date. */
  failed?: boolean
  /** The alerts page is being shown. */
  current?: boolean
}

/**
 * A short message for screen readers from the shell's polite live region (M1.4), e.g.
 * "Page refreshed". Each new `id` is announced, even with the same words as the last.
 */
export interface ShellAnnouncement {
  id: number
  text: string
}

/** Default link renderer; S1.12 passes one that renders the router's Link. */
function PlainLink({ href, children, ...props }: ShellLinkProps) {
  return (
    <a href={href} {...props}>
      {children}
    </a>
  )
}

interface AppShellProps {
  user: ShellUser
  /** Only the groups the user may see, in display order (Director hub first). */
  navigation: readonly NavGroup[]
  onSignOut: () => void
  /** Render navigation and home links (e.g. TanStack Router `Link`). */
  renderLink?: (props: ShellLinkProps) => ReactNode
  homeHref?: string
  /** The link to the alerts page with the open count; absent for users without alerts. */
  alerts?: ShellAlerts
  /** A collapsible group's button was pressed: open or close the group with this id. */
  onToggleGroup?: (id: string) => void
  /** What the shell's polite live region says now; absent: it is empty. */
  announcement?: ShellAnnouncement
  children: ReactNode
}

/**
 * "Alerts (2)", "Alerts (0)": static text, no badge dot or animation (plan
 * S3.4). A count that could not be read says so ("Alerts (count not
 * loaded)") rather than keep a number that may be wrong or look like zero;
 * plain "Alerts" only while the first answer is awaited. Screen readers hear
 * the count in words, starting with the visible label ("Alerts, 2 open").
 */
function alertsLinkText(alerts: ShellAlerts): { text: string; label?: string } {
  if (alerts.failed) {
    return { text: 'Alerts (count not loaded)', label: 'Alerts, open count could not be loaded' }
  }
  if (alerts.open === null) return { text: 'Alerts' }
  if (alerts.open === 0) return { text: 'Alerts (0)', label: 'Alerts, none open' }
  const count = formatNumber(alerts.open)
  return { text: `Alerts (${count})`, label: `Alerts, ${count} open` }
}

/**
 * The heading of a collapsible department group (S3.6a, D90): an `h2` holding
 * a disclosure button named by the department, which shows or hides the
 * group's list at once (no motion). It looks like a navigation row (the
 * links' 14px text, semibold, a pointer), not like the small "Overview"
 * section heading, so it reads as something to press. The chevron follows the
 * name, takes the button's colour, and points right when closed and down when
 * open. A closed group that holds the current page takes the current link's
 * look (primary text and the 2px bar on the left edge), also on hover, so the
 * user can still see where they are; the bar's place is kept transparent on
 * every other button so nothing shifts.
 */
function NavGroupHeading({ group, onToggle }: { group: NavGroup; onToggle: () => void }) {
  const expanded = group.expanded === true
  const holdsCurrent = !expanded && group.items.some((item) => item.current)
  return (
    <h2>
      <button
        type="button"
        id={`nav-${group.id}`}
        aria-expanded={expanded}
        aria-controls={`nav-${group.id}-pages`}
        onClick={onToggle}
        className={cn(
          'flex w-full cursor-pointer items-start gap-2 border-l-2 px-4 py-2 text-left text-sm font-semibold transition-colors hover:bg-border-subtle focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-focus',
          holdsCurrent ? 'border-primary text-primary' : 'border-transparent text-text',
        )}
      >
        <span className="min-w-0 break-words">{group.label}</span>
        {/* mt-0.5 centres the 16px chevron on the first 20px line of the name. */}
        <ChevronRight
          aria-hidden="true"
          className={cn('mt-0.5 size-4 shrink-0', expanded && 'rotate-90')}
        />
      </button>
    </h2>
  )
}

/**
 * Page frame (ui-standards "Layout"): environment banner, 56px header with the
 * platform name in text and the user area, 240px left navigation grouped by
 * department, and a scrolling content area with 24px padding. The header and
 * navigation stay in place; only the content scrolls, and the content area is
 * itself a tab stop so it can always be scrolled by keyboard. Plain props, no fetching.
 */
export function AppShell({
  user,
  navigation,
  onSignOut,
  renderLink = PlainLink,
  homeHref = '/',
  alerts,
  onToggleGroup,
  announcement,
  children,
}: AppShellProps) {
  return (
    <div className="flex h-dvh flex-col bg-surface text-text">
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:absolute focus:top-2 focus:left-2 focus:z-50 focus:rounded-md focus:border focus:border-border-strong focus:bg-surface focus:px-4 focus:py-2 focus:text-sm focus:font-semibold focus:text-primary"
      >
        Skip to main content
      </a>
      <header className="shrink-0 border-b border-border bg-surface">
        <EnvironmentBanner />
        {/*
          The shell's polite live region (M1.4): always in the page, so what is added is read
          out; hidden from view; in the header, outside <main>, so it never takes or moves focus
          and never counts as page content. Each message is a new node (keyed by its id), so the
          same words said twice are announced twice. No role: pages and their tests own the
          "status" role.
        */}
        <div
          aria-live="polite"
          aria-atomic="true"
          className="sr-only"
          data-slot="shell-announcement"
        >
          {announcement ? <span key={announcement.id}>{announcement.text}</span> : null}
        </div>
        <div className="flex h-(--header-height) items-center justify-between gap-4 px-(--content-padding)">
          {renderLink({
            href: homeHref,
            className:
              'text-base font-semibold text-text no-underline hover:text-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus',
            children: 'NPHRL Lab Data Platform',
          })}
          <div className="flex items-center gap-4">
            {alerts
              ? renderLink({
                  href: alerts.href,
                  'aria-current': alerts.current ? 'page' : undefined,
                  'aria-label': alertsLinkText(alerts).label,
                  className: cn(
                    buttonVariants({ variant: 'secondary' }),
                    'tabular-nums no-underline',
                    alerts.current && 'border-primary text-primary',
                  ),
                  children: (
                    <>
                      <Bell aria-hidden="true" />
                      <span data-slot="alerts-count">{alertsLinkText(alerts).text}</span>
                    </>
                  ),
                })
              : null}
            <div className="flex items-center gap-4" aria-label="Signed in as" role="group">
              <div className="flex flex-col items-end text-sm leading-tight">
                <span className="font-semibold">{user.login}</span>
                <span className="text-muted">
                  {user.roleName}, {user.departmentLabel}
                </span>
              </div>
              <Button type="button" variant="secondary" onClick={onSignOut}>
                <LogOut aria-hidden="true" />
                Sign out
              </Button>
            </div>
          </div>
        </div>
      </header>
      <div className="flex min-h-0 flex-1">
        <nav
          aria-label="Main navigation"
          className="w-(--nav-width) shrink-0 overflow-y-auto border-r border-border bg-subtle py-4"
        >
          {navigation.map((group, index) => (
            <div
              key={group.id}
              // A collapsible row carries its own padding, so less space above it keeps
              // every gap between groups the same.
              className={cn(navigation[index + 1]?.collapsible ? 'mb-2' : 'mb-4', 'last:mb-0')}
            >
              {group.collapsible ? (
                <NavGroupHeading group={group} onToggle={() => onToggleGroup?.(group.id)} />
              ) : (
                // The transparent 2px border lines the heading up with the rows and links.
                <h2
                  id={`nav-${group.id}`}
                  className="border-l-2 border-transparent px-4 pb-1 text-xs font-semibold text-muted"
                >
                  {group.label}
                </h2>
              )}
              <ul
                id={group.collapsible ? `nav-${group.id}-pages` : undefined}
                aria-labelledby={`nav-${group.id}`}
                hidden={group.collapsible ? !group.expanded : undefined}
                className="m-0 list-none p-0"
              >
                {group.items.map((item) => (
                  <li key={item.href}>
                    {renderLink({
                      href: item.href,
                      'aria-current': item.current ? 'page' : undefined,
                      className: cn(
                        'block border-l-2 py-2 pr-4 text-sm no-underline transition-colors hover:bg-border-subtle focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-focus',
                        // Links under a department row are indented 12px, so the row
                        // and its pages never read as one list; the bar stays at the edge.
                        group.collapsible ? 'pl-7' : 'pl-4',
                        item.current
                          ? 'border-primary font-semibold text-primary'
                          : 'border-transparent text-text',
                      ),
                      children: item.label,
                    })}
                  </li>
                ))}
              </ul>
            </div>
          ))}
        </nav>
        {/*
          A tab stop of its own (M1.1, D125, D126): while an entry form is locked (saving, or
          checking for earlier saves) nothing inside can take focus, and keyboard users scroll
          the page from here.
          Its focus ring (browser review of M1-U1) is not main's own outline, which sticky bars,
          table headers and charts inside main painted over: it is the overlay after main, in this
          positioned wrapper, above everything main holds (main is `isolate`, so nothing inside it
          can rise above the overlay, whatever its z-index). 2px of the focus token inside the
          edge, shown only while main has keyboard focus (`peer-focus-visible`), never taking the
          pointer, hidden from assistive technology, and out of the layout (no shift).
        */}
        <div className="relative flex min-w-0 flex-1">
          <main
            id="main-content"
            tabIndex={0}
            className="peer relative isolate min-w-0 flex-1 scroll-pt-(--table-header-clearance) scroll-pb-(--form-actions-clearance) scrollbar-gutter-stable overflow-y-auto p-(--content-padding) focus-visible:outline-none"
          >
            {children}
          </main>
          <div
            aria-hidden="true"
            data-slot="main-focus-ring"
            className="pointer-events-none absolute inset-0 z-10 hidden border-2 border-focus peer-focus-visible:block"
          />
        </div>
      </div>
    </div>
  )
}
