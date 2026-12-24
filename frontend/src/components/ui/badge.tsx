import * as React from 'react'
import { cva, type VariantProps } from 'class-variance-authority'

import { cn } from '@/lib/utils'

/*
 * shadcn Badge restyled to NPHRL tokens: 2px radius (never pill-shaped), 12px
 * semibold text, semantic background + text colour. Status is always carried by
 * the text ("Pass", "Warning", "Reject", "High"); colour only reinforces it.
 */
const badgeVariants = cva(
  'inline-flex w-fit shrink-0 items-center rounded-sm border px-2 py-0.5 text-xs font-semibold whitespace-nowrap',
  {
    variants: {
      variant: {
        neutral: 'border-border bg-subtle text-text',
        success: 'border-success bg-success-bg text-success',
        warning: 'border-warning bg-warning-bg text-warning',
        error: 'border-error bg-error-bg text-error',
        info: 'border-info bg-info-bg text-info',
      },
    },
    defaultVariants: {
      variant: 'neutral',
    },
  },
)

type BadgeProps = Omit<React.ComponentProps<'span'>, 'children'> &
  VariantProps<typeof badgeVariants> & {
    /** The status in words. Required: a badge never relies on colour alone. */
    children: React.ReactNode
  }

function Badge({ className, variant, ...props }: BadgeProps) {
  return (
    <span
      data-slot="badge"
      data-variant={variant ?? 'neutral'}
      className={cn(badgeVariants({ variant }), className)}
      {...props}
    />
  )
}

export { Badge }
