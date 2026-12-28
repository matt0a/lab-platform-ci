import * as React from 'react'

import { cn } from '@/lib/utils'

import { controlClasses } from './input'

/** shadcn Textarea restyled to NPHRL tokens: same border, radius and focus ring as Input. */
function Textarea({ className, rows = 4, ...props }: React.ComponentProps<'textarea'>) {
  return (
    <textarea
      data-slot="textarea"
      rows={rows}
      className={cn(controlClasses, 'block px-3 py-2', className)}
      {...props}
    />
  )
}

export { Textarea }
