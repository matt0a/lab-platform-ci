import { useId } from 'react'

import { ruleLabel, ruleMeaning } from './alertText'

interface RuleMeaningsProps {
  /** The rule codes on the page, in the order to list them. */
  codes: readonly string[]
  /** "What the rules mean", or the reader's variant with findings (`meaningsHeading`). */
  heading?: string
}

/**
 * One plain line per rule shown on the page (S3.4 UI review), under the
 * table: "1-3s  One reading more than 3 SD from the mean." Codes this page
 * does not know are left out. Nothing when there is nothing to explain.
 */
export function RuleMeanings({ codes, heading = 'What the rules mean' }: RuleMeaningsProps) {
  const headingId = useId()
  const known = codes.flatMap((code) => {
    const meaning = ruleMeaning(code)
    return meaning ? [{ code, meaning }] : []
  })
  if (known.length === 0) return null
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2">
      <h2 id={headingId} className="text-sm font-semibold text-text">
        {heading}
      </h2>
      <dl className="m-0 grid grid-cols-[max-content_minmax(0,1fr)] gap-x-4 gap-y-1 text-sm">
        {known.map(({ code, meaning }) => (
          <div key={code} className="col-span-2 grid grid-cols-subgrid">
            <dt className="font-semibold text-text">{ruleLabel(code)}</dt>
            <dd className="m-0 text-muted">{meaning}</dd>
          </div>
        ))}
      </dl>
    </section>
  )
}
