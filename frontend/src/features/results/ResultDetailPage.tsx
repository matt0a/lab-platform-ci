import type { ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { ArrowLeft } from 'lucide-react'

import type { DepartmentSummary } from '@/api/auth'
import {
  antibioticListQueryOptions,
  departmentListQueryOptions,
  sampleLookupQueryOptions,
  useDepartmentTests,
} from '@/api/entry'
import { describeApiError, isApiError } from '@/api/problem'
import { resultQueryOptions } from '@/api/results'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { unbrokenName } from '@/features/amr/amrView'
import { OrganismName } from '@/features/amr/OrganismName'
import {
  attributeRows,
  groupTables,
  flagLabel,
  flagVariant,
  interpretationLabel,
  interpretationText,
  hasSusceptibilityLetters,
  NOT_RECORDED,
  resultValue,
  STATUS_LABELS,
  susceptibilityLists,
} from '@/features/results/resultDisplay'
import { SusceptibilityResults } from '@/features/results/SusceptibilityResults'
import { EXACT_ONLY, type ResultsSearch } from '@/features/results/resultsSearch'
import { useFormModels } from '@/features/results/useFormModels'
import { facilityText } from '@/features/samples/facilities'
import { AGE_BANDS, SEX_OPTIONS } from '@/features/samples/sampleForm'
import type { ChartOrigin } from '@/features/qc/qcSearch'
import { NotFoundContent } from '@/features/shell/NotFoundContent'
import { formatDateTime, formatNumber } from '@/lib/format'

interface ResultDetailPageProps {
  department: DepartmentSummary
  /** Internal id of the result (never an accession number or patient code). */
  resultId: string
  /** The table's search params, to go back to the same filters and page. */
  search: ResultsSearch
  /**
   * Where the result was opened from, if an alert (S3.6): the back link returns to the
   * alerts page, on the same tab, as the QC chart's does.
   */
  back?: ChartOrigin
}

/** One term and its description, or nothing when there is no value. */
function row(term: string, description: ReactNode) {
  return (
    <div key={term} className="grid grid-cols-3 gap-4 border-b border-border-subtle py-2">
      <dt className="text-sm font-semibold text-text">{term}</dt>
      <dd className="col-span-2 text-sm text-text">{description}</dd>
    </div>
  )
}

const sectionClass = 'flex min-w-0 flex-col gap-2'
const sectionTitle = 'text-base font-semibold text-text'

/**
 * One result (plan S1.14 row detail): the result as stored, its sample and
 * the values entered on the form. Reached by the result's internal id only;
 * a result of another department, or an unknown id, is "Page not found".
 */
export function ResultDetailPage({
  department,
  resultId,
  search,
  back: origin,
}: ResultDetailPageProps) {
  const code = department.code
  const resultQuery = useQuery(resultQueryOptions(code, resultId))
  const result = resultQuery.data
  const testsQuery = useDepartmentTests(code)
  const forms = useFormModels(code, result ? [result.test] : [])
  // The sample's details: looked up with the accession number in the body, never in a URL (D37).
  const sampleQuery = useQuery({
    ...sampleLookupQueryOptions(code, result?.accessionNo ?? ''),
    enabled: !!result,
  })
  // Whether the department requires a facility (S3b.14): answered before the page renders, so
  // the Sample section never gains its Facility row late.
  const departments = useQuery(departmentListQueryOptions())
  // The antibiotic reference list (S3b.13), only for a culture with susceptibility results:
  // their names come from it by code. The page waits for it, so no code shows without its name.
  const needsAntibiotics = !!result && hasSusceptibilityLetters(result.attributes)
  const antibiotics = useQuery({ ...antibioticListQueryOptions(), enabled: needsAntibiotics })

  // Back where the result was opened from (S3.6): the alerts page, on the same tab, or the results.
  const backClass =
    'mb-4 inline-flex items-center gap-1 text-sm text-primary underline underline-offset-2 hover:no-underline'
  const back = origin ? (
    <Link
      to="/alerts"
      search={origin === 'all-alerts' ? { state: 'all' } : {}}
      className={backClass}
    >
      <ArrowLeft aria-hidden="true" className="size-4" />
      Back to alerts
    </Link>
  ) : (
    <Link
      to="/d/$dept/results"
      params={{ dept: code }}
      search={search}
      activeOptions={EXACT_ONLY}
      className={backClass}
    >
      <ArrowLeft aria-hidden="true" className="size-4" />
      Back to results
    </Link>
  )

  if (resultQuery.isError) {
    if (isApiError(resultQuery.error) && resultQuery.error.status === 404)
      return <NotFoundContent />
    return (
      <>
        <title>{`Result – ${department.name} – NPHRL Lab Data Platform`}</title>
        {back}
        <PageHeader title="Result" />
        <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
          <Alert variant="error" role="alert" title="The result could not be loaded.">
            {describeApiError(resultQuery.error).errors[0]?.message}
          </Alert>
          <Button type="button" variant="secondary" onClick={() => void resultQuery.refetch()}>
            Try again
          </Button>
        </div>
      </>
    )
  }

  if (
    !result ||
    testsQuery.isPending ||
    forms.pending ||
    departments.isPending ||
    // The first load only: asked again after a failure, the section says it is loading.
    (needsAntibiotics && antibiotics.isPending && antibiotics.errorUpdateCount === 0)
  ) {
    return (
      <>
        <title>{`Result – ${department.name} – NPHRL Lab Data Platform`}</title>
        {back}
        <p role="status" className="text-sm text-muted">
          Loading the result…
        </p>
      </>
    )
  }

  const model = forms.byTest.get(result.test) ?? null
  // A retired test is not in the department's list; its form still names it (S2.15).
  const test =
    testsQuery.data?.find((candidate) => candidate.code === result.test) ??
    forms.definitions.get(result.test)
  const { value, unit } = resultValue(result, model, test?.displayDecimals ?? null)
  const interpretation = interpretationText(result, model)
  const sample = sampleQuery.data ?? null
  // The coded result is shown once, as the interpretation; a group (isolates) as its own table.
  const entered = attributeRows(result.attributes, model, result.interpretation)
  const tables = groupTables(result.attributes, model)
  // A culture's susceptibility results per isolate (S3b.13), after the isolates table.
  const susceptibility = susceptibilityLists(
    result.attributes,
    model,
    antibiotics.data?.antibiotics ?? [],
  )
  // Without the reference list the letters would show without names: the section says it is
  // loading, or that it could not be loaded, instead.
  const antibioticsFailed = needsAntibiotics && antibiotics.isError
  const antibioticsLoading = needsAntibiotics && !antibiotics.data && !antibiotics.isError
  const sampleText = (text: (found: NonNullable<typeof sample>) => string) =>
    sample ? text(sample) : sampleQuery.isPending ? 'Loading…' : 'Not available'
  // The sending facility (S3b.14, D87): always where the department requires one, elsewhere
  // only when the sample names one; if the departments request failed, the sample decides.
  const facilityRequired =
    departments.data?.find((candidate) => candidate.code === code)?.facilityRequired ?? false
  const showFacility = facilityRequired || !!sample?.facility

  return (
    <>
      <title>{`${result.testName} result – ${department.name} – NPHRL Lab Data Platform`}</title>
      {back}
      <PageHeader
        title={`${result.testName} result`}
        description={`Accession number ${result.accessionNo}, received ${formatDateTime(result.receivedAt)} (Guyana time).`}
      />
      <div className="grid grid-cols-1 gap-x-8 gap-y-6 xl:grid-cols-2">
        <section aria-labelledby="result-heading" className={sectionClass}>
          <h2 id="result-heading" className={sectionTitle}>
            Result
          </h2>
          <dl>
            {row('Test', result.testName)}
            {value !== null
              ? row(
                  'Value',
                  <span className="tabular-nums">
                    {value}
                    {unit ? ` ${unit}` : ''}
                  </span>,
                )
              : null}
            {interpretation ? row(interpretationLabel(result, model), interpretation) : null}
            {row(
              'Flags',
              result.flags.length === 0 ? (
                'None'
              ) : (
                <span className="flex flex-wrap gap-1">
                  {result.flags.map((flag) => (
                    <Badge key={flag} variant={flagVariant(flag)}>
                      {flagLabel(flag)}
                    </Badge>
                  ))}
                </span>
              ),
            )}
            {row('Status', STATUS_LABELS[result.status])}
            {row('Entered', formatDateTime(result.enteredAt))}
            {row(
              'Released',
              result.releasedAt ? formatDateTime(result.releasedAt) : 'Not released',
            )}
            {row('Form version', formatNumber(result.formSchemaVersion))}
          </dl>
        </section>
        <section aria-labelledby="sample-heading" className={sectionClass}>
          <h2 id="sample-heading" className={sectionTitle}>
            Sample
          </h2>
          <dl>
            {row('Accession number', result.accessionNo)}
            {row(
              'Patient code',
              sampleText((found) => found.patientCode),
            )}
            {row(
              'Sex',
              sampleText(
                (found) =>
                  SEX_OPTIONS.find((option) => option.value === found.sex)?.label ?? found.sex,
              ),
            )}
            {row(
              'Age band',
              sampleText(
                (found) =>
                  AGE_BANDS.find((band) => band.value === found.ageBand)?.label ?? found.ageBand,
              ),
            )}
            {row(
              'Region',
              sampleText((found) => `Region ${found.region}`),
            )}
            {showFacility
              ? row(
                  'Facility',
                  sampleText((found) =>
                    found.facility
                      ? facilityText({
                          code: found.facility.code,
                          name: unbrokenName(found.facility.name),
                        })
                      : 'Not recorded',
                  ),
                )
              : null}
            {row(
              'Collected',
              sampleText((found) =>
                found.collectedAt ? formatDateTime(found.collectedAt) : 'Not recorded',
              ),
            )}
            {row('Received', formatDateTime(result.receivedAt))}
          </dl>
        </section>
        <section aria-labelledby="entered-heading" className={sectionClass}>
          <h2 id="entered-heading" className={sectionTitle}>
            Entered on the form
          </h2>
          {entered.length === 0 && tables.length === 0 ? (
            <p className="text-sm text-muted">No values were entered on the form.</p>
          ) : entered.length > 0 ? (
            <dl>{entered.map((entry) => row(entry.label, entry.text))}</dl>
          ) : null}
        </section>
        {tables.map((table) => (
          <section
            key={table.label}
            aria-labelledby={`group-${table.label}`}
            className={`${sectionClass} xl:col-span-2`}
          >
            <h2 id={`group-${table.label}`} className={sectionTitle}>
              {table.label}
            </h2>
            {table.rows.length === 0 ? (
              <p className="text-sm text-muted">None entered.</p>
            ) : (
              <Table aria-labelledby={`group-${table.label}`}>
                <TableHeader>
                  <TableRow>
                    {table.columns.map((column, position) => (
                      <TableHead key={column} numeric={position === 0}>
                        {column}
                      </TableHead>
                    ))}
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {table.rows.map((cells) => (
                    <TableRow key={cells[0]}>
                      {cells.map((cell, position) =>
                        position === 0 ? (
                          <TableHead key={position} scope="row" numeric>
                            {cell}
                          </TableHead>
                        ) : (
                          <TableCell key={position}>
                            {/* Genus and species in italics, as on the antibiogram (S3.6). */}
                            {position === table.organismColumn && cell !== NOT_RECORDED ? (
                              <OrganismName name={cell} />
                            ) : (
                              cell
                            )}
                          </TableCell>
                        ),
                      )}
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            )}
          </section>
        ))}
        {susceptibility.map((list, index) => (
          <SusceptibilityResults
            key={list.label}
            list={list}
            idPrefix={`susceptibility-${index}`}
            loading={antibioticsLoading}
            failure={
              antibioticsFailed
                ? {
                    message: describeApiError(antibiotics.error).errors[0]?.message ?? '',
                    onRetry: () => void antibiotics.refetch(),
                  }
                : null
            }
          />
        ))}
      </div>
    </>
  )
}
