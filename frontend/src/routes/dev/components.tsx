import { createFileRoute, notFound } from '@tanstack/react-router'

import { EnvironmentBanner } from '@/components/layout/EnvironmentBanner'
import { PageHeader } from '@/components/layout/PageHeader'
import { ComponentExamples } from '@/features/dev/ComponentExamples'
import { timeRangeSearchSchema } from '@/lib/timeRange'

// Component examples, development only: not linked from any navigation, and
// "not found" in production builds (the component chunk is loaded lazily).
export const Route = createFileRoute('/dev/components')({
  // The chart examples keep their time range in the URL (?range=30d).
  validateSearch: timeRangeSearchSchema,
  beforeLoad: () => {
    if (!import.meta.env.DEV) throw notFound()
  },
  component: ComponentExamples,
  notFoundComponent: DevPageNotFound,
})

function DevPageNotFound() {
  return (
    <>
      <EnvironmentBanner />
      <main className="p-(--content-padding)">
        <PageHeader
          title="Page not found"
          description="Check the web address, or go to the home page."
        />
        <a href="/" className="text-sm text-primary underline underline-offset-2">
          Go to the home page
        </a>
      </main>
    </>
  )
}
