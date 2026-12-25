import { defineConfig, devices } from '@playwright/test'

/**
 * E2E tests (see e2e/README.md).
 * By default `npm run e2e` starts the Vite dev server on port 5173 unless one is
 * already running. With E2E_BASE_URL set (e.g. CI serving the build with
 * `vite preview`, or a dev server another session started on 518x), Playwright
 * starts nothing and tests that address instead.
 *
 * Tests tagged `@dev` use the development-only showcase (/dev/components),
 * which a production build answers with "not found". They run only in the
 * `dev-showcase` project, which exists only with E2E_DEV_SHOWCASE=1 against a
 * dev server; the default project never runs them, so the suite passes
 * against `vite preview`.
 *
 * One worker: the journeys share one backend and its eight logins. The server
 * allows one unresolved save per user, department and kind, so two specs saving
 * as haemchem.entry at once break each other, and the results journeys time a
 * page load and compare row counts that a parallel save would disturb.
 */
const externalBaseUrl = process.env.E2E_BASE_URL
const baseURL = externalBaseUrl ?? 'http://localhost:5173'
const devShowcase = process.env.E2E_DEV_SHOWCASE === '1'
const DEV_ONLY = /@dev/

const desktop = { ...devices['Desktop Chrome'], viewport: { width: 1366, height: 768 } }

export default defineConfig({
  testDir: './e2e',
  workers: 1,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: [['html', { open: 'never' }], ['list']],
  use: {
    baseURL,
    viewport: { width: 1366, height: 768 },
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'chromium', grepInvert: DEV_ONLY, use: desktop },
    ...(devShowcase ? [{ name: 'dev-showcase', grep: DEV_ONLY, use: desktop }] : []),
  ],
  webServer: externalBaseUrl
    ? undefined
    : {
        command: 'npm run dev',
        url: baseURL,
        reuseExistingServer: !process.env.CI,
        timeout: 60_000,
      },
})
