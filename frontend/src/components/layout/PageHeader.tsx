import type { ReactNode } from 'react'

import { cn } from '@/lib/utils'

interface PageHeaderProps {
  /** Sentence case, left-aligned, 24px. */
  title: ReactNode
  /** One line, 14px muted. */
  description?: ReactNode
  /** Page-level actions on the right; at most one primary button. */
  actions?: ReactNode
  className?: string
}

/** Page title, one-line description and page actions (ui-standards "Layout"). */
export function PageHeader({ title, description, actions, className }: PageHeaderProps) {
  return (
    <div
      data-slot="page-header"
      className={cn('mb-6 flex items-start justify-between gap-4', className)}
    >
      <div className="min-w-0">
        <h1 className="text-xl text-text">{title}</h1>
        {description ? <p className="mt-1 text-sm text-muted">{description}</p> : null}
      </div>
      {actions ? <div className="flex shrink-0 items-center gap-2">{actions}</div> : null}
    </div>
  )
}
