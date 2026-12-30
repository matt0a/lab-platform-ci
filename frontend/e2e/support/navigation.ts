import { expect, type Locator, type Page } from '@playwright/test'

/*
 * The left navigation's department groups (plan S3.6a, D90). For users with two
 * or more departments (the Director, the Admin) each department is a group
 * that opens and closes with the button in its heading; only the group holding
 * the current page opens by itself. A spec that follows a link in another
 * department, or checks that a link is absent, opens the group(s) first, so a
 * closed group never makes a link look absent. Used by login.spec.ts,
 * dashboard.spec.ts, entry.spec.ts and micro-entry.spec.ts.
 */

/** The main navigation landmark. */
export function mainNavigation(page: Page): Locator {
  return page.getByRole('navigation', { name: 'Main navigation' })
}

/** The department group's button, named exactly as the department. */
export function navGroupButton(page: Page, department: string): Locator {
  return mainNavigation(page).getByRole('button', { name: department, exact: true })
}

/**
 * Open the department's group: it must have a button; it is clicked only if
 * closed. Returns the group's list once it says it is open and the list is shown.
 */
export async function openNavGroup(page: Page, department: string): Promise<Locator> {
  const button = navGroupButton(page, department)
  await expect(button).toBeVisible()
  if ((await button.getAttribute('aria-expanded')) !== 'true') await button.click()
  await expect(button).toHaveAttribute('aria-expanded', 'true')
  const list = mainNavigation(page).getByRole('list', { name: department, exact: true })
  await expect(list).toBeVisible()
  return list
}

/** Open every closed department group in the navigation. */
export async function openAllNavGroups(page: Page): Promise<void> {
  const nav = mainNavigation(page)
  await expect(nav).toBeVisible()
  const closed = nav.locator('button[aria-expanded="false"]')
  // By name: nth-based locators would shift as each group opens.
  const names = await closed.allTextContents()
  for (const name of names) await openNavGroup(page, name.trim())
  await expect(closed).toHaveCount(0)
}
