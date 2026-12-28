import { Link } from '@tanstack/react-router'

import { PageHeader } from '@/components/layout/PageHeader'

/**
 * "Page not found", as page content. Used for unknown addresses and for
 * departments the user cannot access: the wording is the same for both, so
 * it never confirms that a department exists.
 */
export function NotFoundContent() {
  return (
    <>
      <title>Page not found – NPHRL Lab Data Platform</title>
      <PageHeader
        title="Page not found"
        description="Check the web address, or go to the home page."
      />
      <Link to="/" className="text-sm text-primary underline underline-offset-2 hover:no-underline">
        Go to the home page
      </Link>
    </>
  )
}
