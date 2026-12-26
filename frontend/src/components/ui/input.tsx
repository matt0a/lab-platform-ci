import * as React from 'react'

import { cn } from '@/lib/utils'

/**
 * Shared look for text-like controls (input, textarea, select): 2px radius,
 * --border-strong outline (3:1 non-text contrast), 16px text, 2px focus ring,
 * error border when `aria-invalid` is set. Colour transitions only.
 */
export const controlClasses =
  'w-full min-w-0 rounded-sm border border-border-strong bg-surface text-base text-text transition-colors placeholder:text-muted focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus disabled:cursor-not-allowed disabled:bg-subtle disabled:text-muted aria-invalid:border-2 aria-invalid:border-error'

/**
 * Date fields (S2.16, UI review S2.9b round 3): the browser's calendar button
 * is a tab stop of its own. While it has focus, Chrome's field matches
 * `:focus-within` but neither `:focus` nor `:focus-visible`, and the button
 * takes no author outline (measured on the production build), so the field
 * keeps the 2px ring through `:focus-within`: the ring stays on the field at
 * every stop inside it, the calendar button included.
 */
export const dateFieldClasses =
  '[&[type=date]:focus-within]:outline-2 [&[type=date]:focus-within]:outline-offset-2 [&[type=date]:focus-within]:outline-focus'

/** shadcn Input restyled to NPHRL tokens: 40px high. Pair it with a visible label (see form/Field). */
function Input({ className, type = 'text', ...props }: React.ComponentProps<'input'>) {
  return (
    <input
      type={type}
      data-slot="input"
      className={cn(controlClasses, 'h-10 px-3', type === 'date' && dateFieldClasses, className)}
      {...props}
    />
  )
}

export { Input }
