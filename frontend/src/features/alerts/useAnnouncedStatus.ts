import { useEffect, useState } from 'react'

/**
 * How long a wait must already have lasted, after the empty region has been drawn, before it is
 * announced (S3.6 review, in S3.7). A wait that ends sooner is never announced at all.
 */
export const ANNOUNCE_DELAY_MS = 200

/**
 * The words a polite live region shows for `message` (S3.6 review). A status region must be in
 * the page before its message is inserted (W3C technique ARIA22), so the region renders empty
 * first and the message follows only after a real rendering opportunity: an effect asks for the
 * next animation frame, and from inside that frame's callback sets a time-out. Frame callbacks run
 * just before the browser draws that frame, so the time-out cannot run until the frame holding the
 * empty region has been drawn, even when the region and the wait arrive in the same task (a first
 * visit). The time-out also keeps quiet about a wait that ends at once (`ANNOUNCE_DELAY_MS`).
 *
 * A pending hand-over is cancelled when the message changes (the list arrived, or the user moved to
 * another tab) and when the page unmounts. Every render shows the current message or nothing, and
 * any change of message empties the region first, so a line for a wait that is over, or for a tab
 * that was left, is never shown, and a message that comes back is handed over afresh, never shown
 * at once.
 */
export function useAnnouncedStatus(message: string): string {
  // The message the hand-over below is for, and the message it has handed over.
  const [watched, setWatched] = useState(message)
  const [published, setPublished] = useState('')
  if (watched !== message) {
    // Adjusted while rendering (not in an effect), so no render shows an earlier hand-over.
    setWatched(message)
    setPublished('')
  }
  useEffect(() => {
    if (message === '') return
    let timer: ReturnType<typeof setTimeout> | undefined
    const frame = requestAnimationFrame(() => {
      timer = setTimeout(() => setPublished(message), ANNOUNCE_DELAY_MS)
    })
    return () => {
      cancelAnimationFrame(frame)
      if (timer !== undefined) clearTimeout(timer)
    }
  }, [message])
  return watched === message && published === message ? published : ''
}
