import type { ComponentProps, ReactNode } from 'react'

import { ORGANISMS_CARD, ORGANISMS_CONTENT } from './amrChartSpecs'

type OrganismsCardProps = Omit<ComponentProps<'section'>, 'className' | 'children'> & {
  children: ReactNode
}

/**
 * The top organisms card, the same structure loading, failed and loaded
 * (browser review, S3b.9c, round 3). Beside the positivity chart (two
 * columns, from 1280 px) the card stretches to the grid row and its content
 * is laid out of flow (`absolute inset-0`), so the card can never make the
 * row taller: the positivity card sets the row's height, and the table
 * scrolls inside the rest of the card under its sticky header. In one column
 * the content is in flow and the table at most 24rem high.
 */
export function OrganismsCard({ children, ...props }: OrganismsCardProps) {
  return (
    <section {...props} className={ORGANISMS_CARD}>
      <div data-slot="amr-top-organisms-content" className={ORGANISMS_CONTENT}>
        {children}
      </div>
    </section>
  )
}
