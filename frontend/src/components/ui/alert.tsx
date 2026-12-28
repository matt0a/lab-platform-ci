import * as React from 'react'
import { CircleAlert, CircleCheck, Info, TriangleAlert } from 'lucide-react'
import { cva, type VariantProps } from 'class-variance-authority'

import { cn } from '@/lib/utils'

/*
 * shadcn Alert restyled as an NPHRL notice: 1px border all round (no coloured
 * left accent), 4px radius, status background, an icon plus a text title so the
 * meaning never depends on colour. No `role` by default: a notice present when
 * the page loads is static content. Pass `role="alert"` (urgent) or
 * `role="status"` only when the notice appears in response to an action.
 */
const alertVariants = cva('flex w-full gap-3 rounded-md border px-4 py-3 text-sm text-text', {
  variants: {
    variant: {
      info: 'border-info bg-info-bg',
      success: 'border-success bg-success-bg',
      warning: 'border-warning bg-warning-bg',
      error: 'border-error bg-error-bg',
    },
  },
  defaultVariants: {
    variant: 'info',
  },
})

const icons = {
  info: { Icon: Info, className: 'text-info' },
  success: { Icon: CircleCheck, className: 'text-success' },
  warning: { Icon: TriangleAlert, className: 'text-warning' },
  error: { Icon: CircleAlert, className: 'text-error' },
} as const

type AlertProps = Omit<React.ComponentProps<'div'>, 'title'> &
  VariantProps<typeof alertVariants> & {
    /** Short statement of what this is about, e.g. "QC run rejected". */
    title: React.ReactNode
  }

function Alert({ className, variant, title, children, ...props }: AlertProps) {
  const { Icon, className: iconClass } = icons[variant ?? 'info']
  return (
    <div
      data-slot="alert"
      data-variant={variant ?? 'info'}
      className={cn(alertVariants({ variant }), className)}
      {...props}
    >
      <Icon aria-hidden="true" className={cn('mt-0.5 size-4 shrink-0', iconClass)} />
      <div className="flex min-w-0 flex-col gap-1">
        <p data-slot="alert-title" className="font-semibold">
          {title}
        </p>
        {children ? <div data-slot="alert-description">{children}</div> : null}
      </div>
    </div>
  )
}

export { Alert }
