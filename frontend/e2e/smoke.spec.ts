import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'

// Smoke test without the backend: the sign-in page (S1.12; the S1.2 placeholder
// page it replaces had the same checks) loads with our tokens and font.
test('sign-in page loads in Public Sans with NPHRL tokens', async ({ page }) => {
  const consoleProblems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') {
      consoleProblems.push(message.text())
    }
  })

  await page.goto('/login')

  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Sign in')
  await expect(page.getByRole('note', { name: 'Environment' })).toHaveText(
    'Synthetic data, not for clinical use.',
  )
  await page.evaluate(() => document.fonts.ready)

  const styles = await page.evaluate(() => {
    const root = getComputedStyle(document.documentElement)
    const body = getComputedStyle(document.body)
    const h1 = getComputedStyle(document.querySelector('h1')!)
    const banner = getComputedStyle(document.querySelector('[role="note"]')!)
    // Resolve the variable through the cascade, as a component would use it.
    const probe = document.createElement('span')
    probe.style.color = 'var(--primary)'
    document.body.append(probe)
    const primaryResolved = getComputedStyle(probe).color
    probe.remove()
    return {
      primary: root.getPropertyValue('--primary').trim(),
      primaryResolved,
      radiusSm: root.getPropertyValue('--radius-sm').trim(),
      radius: root.getPropertyValue('--radius').trim(),
      ring: root.getPropertyValue('--ring').trim(),
      bodyFont: body.fontFamily,
      bodyNumeric: body.fontVariantNumeric,
      h1Size: h1.fontSize,
      h1Weight: h1.fontWeight,
      bannerBg: banner.backgroundColor,
      bannerColor: banner.color,
      publicSansLoaded: document.fonts.check('16px "Public Sans Variable"'),
    }
  })

  expect(styles.primary).toBe('#0f4c5c')
  expect(styles.primaryResolved).toBe('rgb(15, 76, 92)')
  expect(styles.radiusSm).toBe('2px')
  expect(styles.radius).toBe('4px')
  // shadcn's --ring resolves to our focus colour
  expect(styles.ring).toBe('#1f6feb')
  expect(styles.bodyFont).toContain('Public Sans')
  expect(styles.publicSansLoaded).toBe(true)
  expect(styles.bodyNumeric).toBe('tabular-nums')
  expect(styles.h1Size).toBe('24px')
  expect(styles.h1Weight).toBe('600')
  expect(styles.bannerBg).toBe('rgb(255, 244, 214)')
  expect(styles.bannerColor).toBe('rgb(138, 92, 0)')
  expect(consoleProblems).toEqual([])
})

test('sign-in page renders no gradients, blur, shadows or large radii', async ({ page }) => {
  await page.goto('/login')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()

  expect(await findBannedRenderedStyles(page)).toEqual([])
})

test('the rendered-style check exempts only browser-drawn radio buttons', async ({ page }) => {
  await page.setContent(`
    <input type="radio" name="r" id="native-radio">
    <input type="radio" name="r" id="custom-radio" style="appearance: none; border-radius: 50%; width: 20px; height: 20px">
    <div id="round-box" style="border-radius: 50%; width: 20px; height: 20px"></div>
    <div id="pill" style="border-radius: 9999px; width: 40px; height: 20px"></div>
  `)

  const problems = await findBannedRenderedStyles(page)
  const flagged = new Set(problems.map((line) => line.split(':')[0]))
  expect(flagged).toEqual(new Set(['input#custom-radio', 'div#round-box', 'div#pill']))
})
