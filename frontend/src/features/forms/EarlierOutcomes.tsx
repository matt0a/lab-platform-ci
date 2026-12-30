import { useEffect, useRef, type ReactNode } from 'react'

interface EarlierOutcomesProps {
  /** How many outcomes the recovery gate has settled (0 renders nothing). */
  count: number
  /**
   * Another element reports these outcomes and takes the focus (a press of Save
   * was refused): stay on screen, but do not take the focus from it.
   */
  quiet?: boolean
  children: ReactNode
}

/**
 * The outcomes of earlier saves found when an entry page opens ("Saved
 * earlier", "did not go through"), above the form. Whenever one appears, the
 * page scrolls to the top and focus moves here, so it is seen at 1366×768
 * (ui review round 2) and read out before the user carries on.
 */
export function EarlierOutcomes({ count, quiet = false, children }: EarlierOutcomesProps) {
  const ref = useRef<HTMLDivElement>(null)

  useEffect(() => {
    if (count === 0) return
    const main = document.getElementById('main-content')
    if (main) main.scrollTop = 0
    if (!quiet) ref.current?.focus({ preventScroll: true })
  }, [count, quiet])

  if (count === 0) return null
  return (
    <div
      ref={ref}
      tabIndex={-1}
      role="group"
      aria-label="Earlier saves"
      data-slot="earlier-outcomes"
      className="flex flex-col gap-3 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
    >
      {children}
    </div>
  )
}
