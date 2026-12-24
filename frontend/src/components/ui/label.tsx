import * as React from 'react'

import { cn } from '@/lib/utils'

/** shadcn Label restyled to NPHRL tokens: 14px, weight 600, body text colour. */
function Label({ className, ...props }: React.ComponentProps<'label'>) {
  return (
    <label
      data-slot="label"
      className={cn('block text-sm font-semibold text-text', className)}
      {...props}
    />
  )
}

export { Label }
