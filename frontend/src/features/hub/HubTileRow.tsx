import type { ReactNode } from 'react'

/**
 * One row of tiles in a results panel of the hub. Its height is shared with
 * the same row of the other results panels (each is a three-row subgrid,
 * S2.10b). The Microbiology panel is not part of those rows: it renders its
 * own one-row grid (S3b.10, D80).
 */
export function HubTileRow({ children }: { children: ReactNode }) {
  return (
    <div data-slot="hub-row" className="grid grid-cols-2 gap-4">
      {children}
    </div>
  )
}
