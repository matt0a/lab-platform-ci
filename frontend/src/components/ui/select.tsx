import * as React from 'react'
import { ChevronDown } from 'lucide-react'

import { cn } from '@/lib/utils'

import { controlClasses } from './input'

/**
 * Select, built on shadcn's native-select (a real `<select>`), restyled to NPHRL
 * tokens. Native rather than the Radix listbox: full keyboard and screen reader
 * support from the browser, works with React Hook Form `register`, no portal.
 * Put an empty first option with a prompt ("Choose a test") when there is no default.
 */
function Select({ className, children, ...props }: React.ComponentProps<'select'>) {
  return (
    <div data-slot="select-wrapper" className={cn('relative w-full', className)}>
      <select
        data-slot="select"
        className={cn(controlClasses, 'h-10 cursor-pointer appearance-none pr-9 pl-3')}
        {...props}
      >
        {children}
      </select>
      <ChevronDown
        aria-hidden="true"
        className="pointer-events-none absolute top-1/2 right-3 size-4 -translate-y-1/2 text-muted"
      />
    </div>
  )
}

export { Select }
