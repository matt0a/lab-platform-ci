import type { ParsedLocation } from '@tanstack/react-router'
import { z } from 'zod'

import type { SessionEndReason } from '@/api/session'

import { safeRedirect } from './safeRedirect'

/**
 * `/login` search params. Unknown or malformed values are dropped (never an
 * error page): `redirect` is only followed after `safeRedirect` accepts it.
 */
export const loginSearchSchema = z.object({
  redirect: z.string().optional().catch(undefined),
  reason: z.enum(['session-ended']).optional().catch(undefined),
})

export type LoginSearch = z.infer<typeof loginSearchSchema>

/**
 * Search params for sending someone to `/login` from `location`: the safe
 * return path, and the "session ended" notice when it ended without the user
 * signing out. After a sign-out there is no return path.
 */
export function loginSearchFor(
  location: Pick<ParsedLocation, 'href'>,
  endReason: SessionEndReason | null,
): LoginSearch {
  if (endReason === 'signed-out') return {}
  const redirect = safeRedirect(location.href) ?? undefined
  const sessionEnded = endReason === 'expired' || endReason === 'unauthorized'
  return {
    ...(redirect && redirect !== '/' ? { redirect } : {}),
    ...(sessionEnded ? { reason: 'session-ended' as const } : {}),
  }
}
