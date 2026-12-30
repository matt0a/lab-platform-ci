import type { ErrorComponentProps } from '@tanstack/react-router'

import { PageError } from './PageError'
import { StandalonePage } from './StandalonePage'

/** Root error page: used when the signed-in shell itself could not load. */
export function StandalonePageError({ error }: ErrorComponentProps) {
  return (
    <StandalonePage>
      <PageError error={error} />
    </StandalonePage>
  )
}
