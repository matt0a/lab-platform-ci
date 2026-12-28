import * as React from 'react'

import { cn } from '@/lib/utils'

/**
 * Radio options. Native `<input type="radio">` coloured with `accent-color:
 * --primary` instead of shadcn's Radix radio: the browser draws the circle (our
 * radius rule bans custom round shapes), arrow keys move between options of the
 * same `name`, and each item works with React Hook Form `register`.
 * Wrap the group in a fieldset with a legend (form/Field with `group`), which
 * names the group for assistive technology.
 */
function RadioGroup({ className, ...props }: React.ComponentProps<'div'>) {
  return <div data-slot="radio-group" className={cn('flex flex-col gap-2', className)} {...props} />
}

type RadioGroupItemProps = Omit<React.ComponentProps<'input'>, 'type'> & {
  id: string
  /** Visible label beside the option. */
  label: React.ReactNode
}

function RadioGroupItem({ id, label, className, ...props }: RadioGroupItemProps) {
  return (
    <div data-slot="radio-group-item" className={cn('flex min-h-6 items-start gap-2', className)}>
      <input
        id={id}
        type="radio"
        data-slot="radio"
        className="mt-0.5 size-5 shrink-0 cursor-pointer accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus disabled:cursor-not-allowed"
        {...props}
      />
      <label htmlFor={id} className="cursor-pointer text-base text-text">
        {label}
      </label>
    </div>
  )
}

export { RadioGroup, RadioGroupItem }
