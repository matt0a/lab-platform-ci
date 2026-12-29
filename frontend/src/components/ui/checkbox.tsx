import * as React from 'react'

import { cn } from '@/lib/utils'

type CheckboxProps = Omit<React.ComponentProps<'input'>, 'type'> & {
  id: string
  /** Visible label beside the box. */
  label: React.ReactNode
}

/**
 * Checkbox with its label. A native `<input type="checkbox">` coloured with
 * `accent-color: --primary` instead of shadcn's Radix button: the browser draws
 * a square box with no custom radius, Space toggles it, it works with React Hook
 * Form `register`, and the label is the click target (24px minimum, WCAG 2.5.8).
 */
function Checkbox({ id, label, className, ...props }: CheckboxProps) {
  return (
    <div data-slot="checkbox-item" className={cn('flex min-h-6 items-start gap-2', className)}>
      <input
        id={id}
        type="checkbox"
        data-slot="checkbox"
        className="mt-0.5 size-5 shrink-0 cursor-pointer accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus disabled:cursor-not-allowed"
        {...props}
      />
      <label htmlFor={id} className="cursor-pointer text-base text-text">
        {label}
      </label>
    </div>
  )
}

export { Checkbox }
