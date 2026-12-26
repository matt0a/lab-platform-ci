import { useState } from 'react'

import type { NavGroup } from '@/components/layout/AppShell'

/**
 * Which department groups in the left navigation are open (plan S3.6a, D90).
 *
 * A visit is one pathname: it starts when the pathname changes (by a link or by
 * Back, also back to an earlier page) and lasts while only the search (the time
 * range) changes. The user's toggles are kept as `{open, visit}` per group:
 * - the group holding the current item is open, unless the user closed it on
 *   this visit (it opens again on the next visit, also on a return to the same page);
 * - any other group is open only if the user opened it, until the user closes it;
 *   a group opened only because it held the current page closes once the user leaves it.
 * Several groups may be open at once. Groups that do not collapse are left as they are.
 */
export interface NavGroupToggle {
  open: boolean
  visit: number
}

export type NavGroupToggles = Readonly<Record<string, NavGroupToggle>>

/** The groups with `expanded` set on each collapsible one, by the rule above. */
export function expandedNavigation(
  groups: readonly NavGroup[],
  visit: number,
  toggles: NavGroupToggles,
): NavGroup[] {
  return groups.map((group) => {
    if (!group.collapsible) return group
    const toggle = toggles[group.id]
    const holdsCurrent = group.items.some((item) => item.current)
    const expanded = holdsCurrent
      ? !(toggle !== undefined && !toggle.open && toggle.visit === visit)
      : toggle?.open === true
    return { ...group, expanded }
  })
}

/**
 * The navigation with its open and closed groups, and the toggle for a group's
 * button. State in memory only (no storage, not in the address): it lives as
 * long as the signed-in shell, so it resets on reload, in a new tab and at
 * sign-out.
 */
export function useNavGroups(
  groups: readonly NavGroup[],
  pathname: string,
): { navigation: NavGroup[]; toggleGroup: (id: string) => void } {
  // Pathname and visit in one state, set from this render's own values (no updater
  // function), so StrictMode's double render cannot count a visit twice.
  const [seen, setSeen] = useState({ pathname, visit: 0 })
  const [toggles, setToggles] = useState<NavGroupToggles>({})
  let visit = seen.visit
  if (seen.pathname !== pathname) {
    // React's "adjusting state when a prop changes" pattern: no effect, no extra paint.
    visit = seen.visit + 1
    setSeen({ pathname, visit })
  }
  const navigation = expandedNavigation(groups, visit, toggles)

  // Reads this render's visit and open state (no memo, so never stale).
  const toggleGroup = (id: string) => {
    const group = navigation.find((candidate) => candidate.id === id)
    if (!group?.collapsible) return
    const toggle: NavGroupToggle = { open: !group.expanded, visit }
    setToggles((current) => ({ ...current, [id]: toggle }))
  }

  return { navigation, toggleGroup }
}
