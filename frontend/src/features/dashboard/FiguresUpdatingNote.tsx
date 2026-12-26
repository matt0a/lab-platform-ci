import { formatTime } from '@/lib/format'

import { useSaveRefresh } from './saveRefresh'

/** The heading of the note, as the plan words it (S2.4b). */
export const FIGURES_UPDATING = 'Figures updating'

/**
 * Said on the dashboard when a result the user saved is still not in the
 * figures 30 s later (plan S2.4b, S2.8b). Static text, no animation; it
 * goes away by itself once the figures include the save. The live region is
 * always there (empty when there is nothing to say), so the sentence is
 * announced when it appears.
 */
export function FiguresUpdatingNote() {
  const { updatingSince } = useSaveRefresh()
  return (
    <div role="status" data-slot="figures-updating">
      {updatingSince == null ? null : (
        <p className="text-sm text-text">
          <span className="font-semibold">{FIGURES_UPDATING}.</span> A result you saved at{' '}
          {formatTime(updatingSince)} is not in these figures yet. This page checks again every 30
          seconds.
        </p>
      )}
    </div>
  )
}
