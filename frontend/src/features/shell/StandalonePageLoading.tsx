import { PageLoading } from './PageLoading'
import { StandalonePage } from './StandalonePage'

/** Loading state before the signed-in shell can render (its `/me` is on the way). */
export function StandalonePageLoading() {
  return (
    <StandalonePage>
      <PageLoading />
    </StandalonePage>
  )
}
