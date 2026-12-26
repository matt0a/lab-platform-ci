import type { ReactNode } from 'react'

import { EnvironmentBanner } from '@/components/layout/EnvironmentBanner'

/**
 * A page outside the signed-in shell (sign-in, not found, errors before the
 * shell loads): environment banner, platform name in text, content. No navigation.
 */
export function StandalonePage({ children }: { children: ReactNode }) {
  return (
    <div className="flex min-h-dvh flex-col bg-surface text-text">
      <header className="shrink-0 border-b border-border bg-surface">
        <EnvironmentBanner />
        <div className="flex h-(--header-height) items-center px-(--content-padding)">
          <p className="text-base font-semibold">NPHRL Lab Data Platform</p>
        </div>
      </header>
      <main
        id="main-content"
        tabIndex={-1}
        className="p-(--content-padding) focus-visible:outline-none"
      >
        {children}
      </main>
    </div>
  )
}
