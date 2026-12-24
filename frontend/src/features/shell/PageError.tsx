import { useRouter } from '@tanstack/react-router'

import { describeApiError } from '@/api/problem'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'

/**
 * A page that could not load: what happened in plain words and a way to try
 * again. Never shows technical details.
 */
export function PageError({ error }: { error: unknown }) {
  const router = useRouter()
  const message = describeApiError(error).errors[0]?.message
  return (
    <>
      <title>Page not loaded – NPHRL Lab Data Platform</title>
      <PageHeader title="This page could not be loaded" />
      <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
        <Alert variant="error" title={message} role="alert" />
        <Button type="button" variant="secondary" onClick={() => void router.invalidate()}>
          Try again
        </Button>
      </div>
    </>
  )
}
