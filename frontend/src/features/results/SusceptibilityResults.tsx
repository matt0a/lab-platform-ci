import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { OrganismName } from '@/features/amr/OrganismName'
import { URINE_ONLY_TEXT } from '@/features/forms/groupText'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'

import { NO_LETTERS_TEXT, type SusceptibilityList } from './resultDisplay'

/*
 * The tables take the page's width, as the isolates table above them does (browser review of
 * U2); the Antibiotic column is 20rem wide, which holds the longest label ("Fosfomycin (oral)
 * FOS (urine isolates)", "Trimethoprim-sulfamethoxazole SXT") on one line, so the Result
 * column stays next to it rather than at the far edge of a wide screen.
 */
const ANTIBIOTIC_COLUMN = 'w-80'

interface SusceptibilityResultsProps {
  list: SusceptibilityList
  /** Distinguishes the ids when a page shows more than one list. */
  idPrefix: string
  /**
   * The antibiotic reference list did not load: the letters would have no names, so the
   * section shows the page's error treatment (what happened, Try again) instead of them.
   */
  failure?: { message: string; onRetry: () => void } | null
  /** The reference list is being asked for again (after a failure): no letter shows meanwhile. */
  loading?: boolean
}

/**
 * A saved culture's susceptibility results (plan S3b.13, "Renderer"): the
 * illustrative-panel line, then per isolate a table "Antibiotic" | "Result"
 * in the panel's fixed order, or "No susceptibility results recorded.". The
 * Antibiotic cell is built like the form's row label: the name alone in the
 * `antibiogram-agent-name` slot, then the muted code, then a muted
 * "(urine isolates)" for urine-only agents. Results as recorded only: no
 * colour, sort or emphasis by result.
 */
export function SusceptibilityResults({
  list,
  idPrefix,
  failure,
  loading = false,
}: SusceptibilityResultsProps) {
  const headingId = `${idPrefix}-heading`
  return (
    <section
      aria-labelledby={headingId}
      data-slot="susceptibility-results"
      className="flex min-w-0 flex-col gap-2 xl:col-span-2"
    >
      <h2 id={headingId} className="text-base font-semibold text-text">
        {list.label}
      </h2>
      {failure ? (
        <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
          <Alert
            variant="error"
            role="alert"
            title="The susceptibility results could not be loaded."
          >
            {failure.message}
          </Alert>
          <Button type="button" variant="secondary" onClick={failure.onRetry}>
            Try again
          </Button>
        </div>
      ) : loading ? (
        <p role="status" className="text-sm text-muted">
          Loading the susceptibility results…
        </p>
      ) : (
        <SusceptibilityTables list={list} idPrefix={idPrefix} />
      )}
    </section>
  )
}

/** The illustrative line and one table per isolate. */
function SusceptibilityTables({ list, idPrefix }: SusceptibilityResultsProps) {
  return (
    <>
      {list.illustrative ? (
        <p data-slot="illustrative-panel" className="text-sm text-muted">
          {list.illustrative}
        </p>
      ) : null}
      <div className="flex flex-col gap-4">
        {list.isolates.map((isolate, index) => {
          const isolateId = `${idPrefix}-${index}`
          return (
            <div key={isolateId} data-slot="isolate-susceptibility" className="flex flex-col gap-1">
              <h3 id={isolateId} className="text-sm font-semibold text-text">
                {isolate.label}
                {/* Genus and species in italics, as on the antibiogram (S3.6). */}
                {isolate.organism ? (
                  <>
                    : <OrganismName name={isolate.organism} />
                  </>
                ) : null}
              </h3>
              {isolate.rows.length === 0 ? (
                <p className="text-sm text-muted">{NO_LETTERS_TEXT}</p>
              ) : (
                <Table aria-labelledby={isolateId}>
                  <TableHeader>
                    <TableRow>
                      <TableHead className={ANTIBIOTIC_COLUMN}>Antibiotic</TableHead>
                      <TableHead>Result</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {isolate.rows.map((row) => (
                      <TableRow key={row.code}>
                        <TableHead scope="row" className="font-normal">
                          {row.name ? (
                            <>
                              <span data-slot="antibiogram-agent-name">{row.name}</span>{' '}
                            </>
                          ) : null}
                          <span className="text-muted">{row.code}</span>
                          {row.urineOnly ? (
                            <>
                              {' '}
                              <span className="text-muted">{URINE_ONLY_TEXT}</span>
                            </>
                          ) : null}
                        </TableHead>
                        <TableCell>{row.result}</TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              )}
            </div>
          )
        })}
      </div>
    </>
  )
}
