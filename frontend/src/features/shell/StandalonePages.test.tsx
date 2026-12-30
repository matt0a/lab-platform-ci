import {
  createMemoryHistory,
  createRootRoute,
  createRouter,
  RouterProvider,
} from '@tanstack/react-router'
import { render, screen } from '@testing-library/react'
import type { ReactElement } from 'react'
import { describe, expect, it } from 'vitest'

import { NotFoundPage } from './NotFoundPage'
import { StandalonePageLoading } from './StandalonePageLoading'

/*
 * The pages outside the signed-in shell carry the synthetic-data banner too
 * (plan S3.6: on every page, sign-in and errors included). The sign-in page,
 * the error page and the loading frame are checked through the router in
 * LoginPage.test.tsx and SignedInLayout.test.tsx; the not-found page outside the
 * shell, which no seeded address reaches, is checked here, with the loading frame.
 */

function renderAlone(Page: () => ReactElement) {
  const router = createRouter({
    routeTree: createRootRoute({ component: Page }),
    history: createMemoryHistory({ initialEntries: ['/'] }),
  })
  render(<RouterProvider router={router} />)
}

describe('pages outside the shell (S3.6)', () => {
  it('not found: the banner, the platform name, "Page not found" and a way home', async () => {
    renderAlone(NotFoundPage)
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(screen.getByRole('note', { name: 'Environment' })).toHaveTextContent(
      'Synthetic data, not for clinical use.',
    )
    expect(screen.getByText('NPHRL Lab Data Platform')).toBeVisible()
    expect(screen.getByText('Check the web address, or go to the home page.')).toBeVisible()
    expect(screen.getByRole('link', { name: 'Go to the home page' })).toHaveAttribute('href', '/')
    // No navigation outside the shell.
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument()
  })

  it('keeps the main content out of the tab order: no entry form outside the shell (M1.1)', async () => {
    renderAlone(NotFoundPage)
    const main = await screen.findByRole('main')
    expect(main).toHaveAttribute('id', 'main-content')
    // Focusable by the skip-link target and by script only, as before M1.1.
    expect(main).toHaveAttribute('tabindex', '-1')
  })

  it('loading: the banner and a loading line, no navigation', async () => {
    renderAlone(StandalonePageLoading)
    expect(await screen.findByRole('status')).toHaveTextContent('Loading…')
    expect(screen.getByRole('note', { name: 'Environment' })).toHaveTextContent(
      'Synthetic data, not for clinical use.',
    )
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument()
  })
})
