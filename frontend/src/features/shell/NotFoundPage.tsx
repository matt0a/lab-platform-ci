import { NotFoundContent } from './NotFoundContent'
import { StandalonePage } from './StandalonePage'

/** Unknown address outside the signed-in area. */
export function NotFoundPage() {
  return (
    <StandalonePage>
      <NotFoundContent />
    </StandalonePage>
  )
}
