import path from 'node:path'

import { type Locator, type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import {
  mainNavigation,
  navGroupButton,
  openAllNavGroups,
  openNavGroup,
} from './support/navigation.ts'

/*
 * Sign-in and app shell (plan S1.12) against a running backend with the six
 * seeded role logins (see e2e/README.md). The password is never in the repo:
 * E2E_PASSWORD holds the fake, test-only value the backend was seeded with.
 * Without it these journeys are skipped locally and fail in CI.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the sign-in journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the backend to run the sign-in journeys.')

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage1-s1.12')

/** Console errors and warnings; `allowed` lists messages a test expects. */
function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

async function signIn(page: Page, login: string, password = PASSWORD) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in' }).click()
}

/** Sign in and return the access token the backend issued (for storage checks only). */
async function signInForToken(page: Page, login: string): Promise<string> {
  const response = page.waitForResponse(
    (r) => r.url().endsWith('/api/v1/auth/login') && r.request().method() === 'POST',
  )
  await signIn(page, login)
  const body = (await (await response).json()) as { accessToken: string }
  return body.accessToken
}

/** Every value in sessionStorage, localStorage and document.cookie. */
async function storageSnapshot(page: Page) {
  return page.evaluate(() => {
    const values = (storage: Storage) =>
      Array.from({ length: storage.length }, (_, i) => storage.getItem(storage.key(i)!) ?? '')
    return {
      session: values(window.sessionStorage),
      local: values(window.localStorage),
      cookie: document.cookie,
      sessionKey: window.sessionStorage.getItem('nphrl.session'),
    }
  })
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

function navigation(page: Page) {
  return page.getByRole('navigation', { name: 'Main navigation' })
}

/** The nav's department groups, in order (retries until the shell has rendered). */
async function expectNavGroups(page: Page, groups: string[]) {
  await expect(navigation(page).getByRole('heading')).toHaveText(groups)
}

test.describe('sign-in and app shell', () => {
  test('the sign-in page has the banner, labelled fields and no navigation', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await page.goto('/login')

    await expect(page.getByRole('heading', { level: 1, name: 'Sign in' })).toBeVisible()
    await expect(page.getByRole('note', { name: 'Environment' })).toHaveText(
      'Synthetic data, not for clinical use.',
    )
    await expect(page.getByLabel('Username')).toBeVisible()
    await expect(page.getByLabel('Password')).toHaveAttribute('type', 'password')
    await expect(navigation(page)).toHaveCount(0)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.entry lands on the Haem/Chem dashboard and sees only Haem/Chem', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')

    await expect(page).toHaveURL('/d/haem-chem')
    await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
    // The entry action sits in the page header (the figures below: dashboard.spec.ts).
    await expect(
      page.getByRole('main').getByRole('link', { name: 'Enter result', exact: true }),
    ).toBeVisible()
    await expect(page.getByRole('group', { name: 'Signed in as' })).toContainText(
      'Data entry, Haematology/Chemistry',
    )
    await expectNavGroups(page, ['Haematology/Chemistry'])
    await expect(navigation(page).getByRole('link', { name: 'Dashboard' })).toHaveAttribute(
      'aria-current',
      'page',
    )
    await expect(page.getByText('Serology')).toHaveCount(0)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('serology.entry has no Haem/Chem link and gets not found on its results', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry')

    await expect(page).toHaveURL('/d/serology')
    await expectNavGroups(page, ['Serology'])
    await expect(page.getByRole('link', { name: /Haematology|Chemistry/ })).toHaveCount(0)
    await expectNoBannedStyles(page)

    await page.goto('/d/haem-chem/results')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await expect(page.getByText(/Haematology|Chemistry/)).toHaveCount(0)
    // Still signed in, inside the shell.
    await expectNavGroups(page, ['Serology'])
    await expectNoBannedStyles(page)

    // Unknown addresses keep the shell too, with the same page.
    await page.goto('/no/such/page')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await expectNavGroups(page, ['Serology'])
    await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible()
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('director lands on the hub and sees every department on the index', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director')

    // From stage 2 the Director lands on the hub (S2.10b); the index stays one click away.
    await expect(page).toHaveURL('/hub')
    await expect(page.getByRole('heading', { level: 1, name: 'Director hub' })).toBeVisible()
    await navigation(page).getByRole('link', { name: 'Departments' }).click()
    await expect(page).toHaveURL('/departments')
    await expect(page.getByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
    const main = page.getByRole('main')
    await expect(main.getByRole('link', { name: 'Dashboard, Haematology/Chemistry' })).toBeVisible()
    await expect(main.getByRole('link', { name: 'Dashboard, Serology' })).toBeVisible()
    // S3b.2: Microbiology (restricted, D54) is covered by the Director's grant.
    await expect(main.getByRole('link', { name: 'Dashboard, Microbiology' })).toBeVisible()
    await expectNavGroups(page, [
      'Overview',
      'Haematology/Chemistry',
      'Microbiology',
      'Serology',
      'Administration',
    ])
    await expect(page.getByRole('group', { name: 'Signed in as' })).toContainText(
      'Director, all departments',
    )
    await expectNoBannedStyles(page)

    await main.getByRole('link', { name: 'Results, Serology' }).click()
    await expect(page).toHaveURL('/d/serology/results')
    await expect(page.getByText('Results entered in Serology.')).toBeVisible()
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('a wrong password shows the generic message', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    // serology.head only: a failed attempt counts towards that login's per-minute limit.
    await signIn(page, 'serology.head', 'not-the-right-fake-password')

    const summary = page.getByRole('region', { name: 'There is a problem' })
    await expect(summary).toContainText(
      'The username or password is incorrect. Check both and try again.',
    )
    await expect(summary).toBeFocused()
    await expect(page).toHaveURL('/login')
    await expect(page.getByLabel('Password')).toHaveValue('')
    await expectNoBannedStyles(page)
    // The browser itself reports the refused request; nothing else may be logged.
    expect(consoleProblems.filter((text) => !/status of 401/.test(text))).toEqual([])
  })

  test('sign-out ends the session', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    const token = await signInForToken(page, 'haemchem.entry')
    await expect(page).toHaveURL('/d/haem-chem')

    // The token lives only in the tab's sessionStorage entry.
    const signedIn = await storageSnapshot(page)
    expect(signedIn.sessionKey).not.toBeNull()
    expect(signedIn.session.filter((value) => value.includes(token))).toHaveLength(1)
    expect(signedIn.local.some((value) => value.includes(token))).toBe(false)
    expect(signedIn.cookie.includes(token)).toBe(false)

    await page.getByRole('button', { name: 'Sign out' }).click()
    await expect(page).toHaveURL('/login')
    await expect(page.getByRole('heading', { level: 1, name: 'Sign in' })).toBeVisible()
    await expect(page.getByRole('main')).toBeFocused()

    const signedOut = await storageSnapshot(page)
    expect(signedOut.sessionKey).toBeNull()
    expect(
      [...signedOut.session, ...signedOut.local, signedOut.cookie].some((value) =>
        value.includes(token),
      ),
    ).toBe(false)

    await page.goto('/d/haem-chem/results')
    await expect(page.getByRole('heading', { level: 1, name: 'Sign in' })).toBeVisible()
    await expect(page).toHaveURL(/\/login\?redirect=/)
    expect(consoleProblems).toEqual([])
  })

  test('a token the backend rejects returns to sign-in with the session-ended notice', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await page.goto('/login')
    await page.evaluate(() =>
      window.sessionStorage.setItem(
        'nphrl.session',
        JSON.stringify({ accessToken: 'not-a-valid-token', expiresAt: Date.now() + 3_600_000 }),
      ),
    )
    await page.goto('/d/serology/results')

    await expect(page).toHaveURL(/\/login\?/)
    await expect(
      page.getByRole('status').filter({ hasText: 'Your session has ended. Sign in again.' }),
    ).toBeVisible()
    expect(await page.evaluate(() => window.sessionStorage.getItem('nphrl.session'))).toBeNull()
    await expectNoBannedStyles(page)
    // The browser reports the refused /me request; nothing else may be logged.
    expect(consoleProblems.filter((text) => !/status of 401/.test(text))).toEqual([])
  })
})

/*
 * The Director's and Admin's department groups (plan S3.6a, D90): each opens
 * and closes with the button in its heading; only the group holding the
 * current page opens by itself; nothing is remembered after a reload.
 */
test.describe('department groups in the navigation (S3.6a)', () => {
  async function expectExpanded(page: Page, expected: Record<string, boolean>) {
    for (const [name, open] of Object.entries(expected)) {
      await expect(navGroupButton(page, name)).toHaveAttribute('aria-expanded', String(open))
    }
  }

  /** `#main-content`'s place and width: opening groups must never move it. */
  async function mainBox(page: Page) {
    const box = await page.locator('#main-content').boundingBox()
    expect(box).not.toBeNull()
    return { x: box!.x, y: box!.y, width: box!.width }
  }

  test('the Director opens and closes groups by keyboard, and the page never moves', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director')
    await expect(page).toHaveURL('/hub')
    await expect(page.getByRole('heading', { level: 1, name: 'Director hub' })).toBeVisible()
    await expectExpanded(page, {
      'Haematology/Chemistry': false,
      Microbiology: false,
      Serology: false,
    })
    const closedBox = await mainBox(page)
    await expectNoBannedStyles(page)

    // Tab from the last Overview link reaches the first department's button, with a visible ring.
    const haemChem = navGroupButton(page, 'Haematology/Chemistry')
    await mainNavigation(page).getByRole('link', { name: 'Departments' }).focus()
    await page.keyboard.press('Tab')
    await expect(haemChem).toBeFocused()
    expect(
      await haemChem.evaluate((element) => {
        const style = getComputedStyle(element)
        return {
          focusVisible: element.matches(':focus-visible'),
          outlineStyle: style.outlineStyle,
          outlineWidth: style.outlineWidth,
        }
      }),
    ).toEqual({ focusVisible: true, outlineStyle: 'solid', outlineWidth: '2px' })

    // Enter opens it and the next Tab lands on its first link; Space closes it, focus stays.
    await page.keyboard.press('Enter')
    await expect(haemChem).toHaveAttribute('aria-expanded', 'true')
    await page.keyboard.press('Tab')
    await expect(
      mainNavigation(page)
        .getByRole('list', { name: 'Haematology/Chemistry', exact: true })
        .getByRole('link', { name: 'Dashboard' }),
    ).toBeFocused()
    await page.keyboard.press('Shift+Tab')
    await expect(haemChem).toBeFocused()
    await page.keyboard.press('Space')
    await expect(haemChem).toHaveAttribute('aria-expanded', 'false')
    await expect(haemChem).toBeFocused()

    // Microbiology has no QC configured: no Quality control link once the list has answered.
    const micro = await openNavGroup(page, 'Microbiology')
    await expect(micro.getByRole('link', { name: 'Dashboard' })).toBeVisible()
    await expect(micro.getByRole('link', { name: 'Results' })).toBeVisible()
    await expect(micro.getByRole('link', { name: 'Quality control' })).toHaveCount(0)

    // Every group open: the main area has not moved and the nav needs no scrollbar at 1366×768.
    await openAllNavGroups(page)
    expect(await mainBox(page)).toEqual(closedBox)
    const nav = await mainNavigation(page).evaluate((element) => ({
      scrollHeight: element.scrollHeight,
      clientHeight: element.clientHeight,
    }))
    expect(nav.scrollHeight).toBeLessThanOrEqual(nav.clientHeight)

    // The longest name stays on one line, with its chevron inside the button, right of the label.
    const haemBox = await haemChem.boundingBox()
    const serologyBox = await navGroupButton(page, 'Serology').boundingBox()
    const labelBox = await haemChem.locator('span').boundingBox()
    const chevronBox = await haemChem.locator('svg').boundingBox()
    expect(haemBox!.height).toBe(serologyBox!.height)
    // A target of at least 32 px (WCAG 2.5.8).
    expect(haemBox!.height).toBeGreaterThanOrEqual(32)
    expect(chevronBox!.x).toBeGreaterThanOrEqual(labelBox!.x + labelBox!.width)
    expect(chevronBox!.x + chevronBox!.width).toBeLessThanOrEqual(haemBox!.x + haemBox!.width)
    expect(chevronBox!.y).toBeGreaterThanOrEqual(haemBox!.y)
    expect(chevronBox!.y + chevronBox!.height).toBeLessThanOrEqual(haemBox!.y + haemBox!.height)

    // Links under a department row start 12 px right of the row's label (text against text),
    // while their bar stays at the nav's edge, where the row's bar is.
    const textLeft = (locator: Locator) =>
      locator.evaluate((element) => {
        const range = document.createRange()
        range.selectNodeContents(element)
        return range.getBoundingClientRect().left
      })
    const haemList = mainNavigation(page).getByRole('list', {
      name: 'Haematology/Chemistry',
      exact: true,
    })
    const firstLink = haemList.getByRole('link').first()
    const indent = (await textLeft(firstLink)) - (await textLeft(haemChem.locator('span')))
    expect(Math.abs(indent - 12)).toBeLessThanOrEqual(1)
    expect((await firstLink.boundingBox())!.x).toBe(haemBox!.x)
    // At the new indent no link wraps or overflows ("Quality control" and the like stay on one line).
    const linkHeights = await mainNavigation(page)
      .getByRole('link')
      .evaluateAll((links) => links.map((link) => link.getBoundingClientRect().height))
    expect(linkHeights.length).toBeGreaterThan(0)
    expect(Math.max(...linkHeights)).toBeLessThanOrEqual(36)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('a page link opens its department group, and after a reload only that group is open', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director')
    await expect(page).toHaveURL('/hub')
    await mainNavigation(page).getByRole('link', { name: 'Departments' }).click()
    await expect(page.getByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
    await expectExpanded(page, {
      'Haematology/Chemistry': false,
      Microbiology: false,
      Serology: false,
    })

    await page.getByRole('main').getByRole('link', { name: 'Results, Serology' }).click()
    await expect(page).toHaveURL('/d/serology/results')
    await expect(page.getByText('Results entered in Serology.')).toBeVisible()
    const serologyOpen = {
      'Haematology/Chemistry': false,
      Microbiology: false,
      Serology: true,
    }
    await expectExpanded(page, serologyOpen)
    await expect(
      mainNavigation(page)
        .getByRole('list', { name: 'Serology', exact: true })
        .getByRole('link', { name: 'Results' }),
    ).toHaveAttribute('aria-current', 'page')

    // Opened before the reload, not remembered after it (memory only, D90).
    await openNavGroup(page, 'Haematology/Chemistry')
    await page.reload()
    await expect(page.getByText('Results entered in Serology.')).toBeVisible()
    await expectExpanded(page, serologyOpen)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('the Admin has no Microbiology, even with every group open', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'admin')
    await expect(page).toHaveURL('/hub')
    await expect(page.getByRole('heading', { level: 1, name: 'Director hub' })).toBeVisible()
    await openAllNavGroups(page)
    await expect(mainNavigation(page).getByRole('button', { expanded: true })).toHaveCount(2)
    await expect(mainNavigation(page)).not.toContainText('Microbiology')
    await expectNavGroups(page, ['Overview', 'Haematology/Chemistry', 'Serology', 'Administration'])
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })
})

/*
 * Screenshots for verify-ui (1366×768 and 1920×1080), only when asked for:
 * E2E_SCREENSHOTS=1. Written to .verification/stage1-s1.12/ (gitignored).
 */
test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`sign-in, departments, results and not found at ${size}`, async ({ browser }) => {
      const context = await browser.newContext({ viewport })
      const page = await context.newPage()
      const shot = async (name: string) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({
          path: path.join(SCREENSHOTS, `${name}-${size}.png`),
          fullPage: true,
        })
      }

      await page.goto('/login')
      await expect(page.getByRole('heading', { level: 1, name: 'Sign in' })).toBeVisible()
      await shot('login')

      await page.getByRole('button', { name: 'Sign in' }).click()
      await expect(page.getByRole('region', { name: 'There is a problem' })).toBeVisible()
      await shot('login-errors')

      // haemchem.head: not used by the journeys above (failed sign-ins are limited per login).
      await signIn(page, 'haemchem.head', 'not-the-right-fake-password')
      await expect(page.getByRole('region', { name: 'There is a problem' })).toContainText(
        'incorrect',
      )
      await shot('login-wrong-password')

      await page.goto('/login?reason=session-ended')
      await expect(page.getByRole('status').filter({ hasText: 'session has ended' })).toBeVisible()
      await shot('login-session-ended')

      await signIn(page, 'director')
      await expect(page.getByRole('heading', { level: 1, name: 'Director hub' })).toBeVisible()
      await page.goto('/departments')
      await expect(page.getByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      await shot('departments-director')

      await page.getByRole('button', { name: 'Sign out' }).click()
      await signIn(page, 'haemchem.entry')
      await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
      await shot('dashboard-haemchem-entry')

      await page.goto('/no/such/page')
      await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      await shot('not-found-signed-in-haemchem-entry')

      await page.getByRole('button', { name: 'Sign out' }).click()
      await signIn(page, 'serology.entry')
      await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
      await shot('dashboard-serology-entry')
      await page.goto('/d/haem-chem/results')
      await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      await shot('not-found-serology-entry')

      await context.close()
    })
  }
})
