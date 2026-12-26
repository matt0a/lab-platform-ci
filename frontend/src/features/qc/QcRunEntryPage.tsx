import { useMemo } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { DepartmentSummary, Me } from '@/api/auth'
import { isPreparing } from '@/api/dashboard'
import { useDepartmentTests, type TestDefinition } from '@/api/entry'
import { describeApiError } from '@/api/problem'
import { qcDepartmentLotsQueryOptions, type QcLot } from '@/api/qc'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button, buttonVariants } from '@/components/ui/button'
import { useFormModels } from '@/features/results/useFormModels'

import { QcPreparingNotice } from './QcPreparingNotice'
import { QcRunForm } from './QcRunForm'
import { testsWithQc } from './qcRunModel'

interface QcRunEntryPageProps {
  department: DepartmentSummary
  me: Me
  /** A test to start with (from the runs list's filter); ignored when it has no QC lots. */
  initialTest?: string
}

const NO_TESTS: readonly TestDefinition[] = []
const NO_LOTS: readonly QcLot[] = []

/**
 * `/d/$dept/qc/new` (plan S2.9b): enter one QC run with all of its controls
 * at once. Loads the department's tests, their control lots and the tests'
 * current forms (the coded readings of kit controls in words, the plausible
 * range of numeric readings), then shows the form.
 * While QC results are being prepared (503 on the lots) the page says so
 * and asks again by itself.
 */
export function QcRunEntryPage({ department, me, initialTest }: QcRunEntryPageProps) {
  const code = department.code
  const testsQuery = useDepartmentTests(code)
  const lotsQuery = useQuery(qcDepartmentLotsQueryOptions(code))
  const lots = lotsQuery.data ?? NO_LOTS
  const tests = useMemo(
    () => testsWithQc(testsQuery.data ?? NO_TESTS, lots),
    [testsQuery.data, lots],
  )
  // The current forms of the tests with QC: a kit control's coded readings in words, and a
  // numeric test's plausible range (S2.16), from the same form version the API checks against.
  const qcTests = useMemo(() => tests.map((test) => test.code), [tests])
  const forms = useFormModels(code, qcTests)

  const header = (
    <>
      <title>{`Enter QC run – ${department.name} – NPHRL Lab Data Platform`}</title>
      <PageHeader
        title="Enter QC run"
        description={`Enter every control of one QC run in ${department.name}. The run is checked as soon as it is saved.`}
      />
    </>
  )

  if (lotsQuery.error && isPreparing(lotsQuery.error)) {
    return (
      <>
        {header}
        <QcPreparingNotice
          error={lotsQuery.error}
          checking={lotsQuery.isFetching}
          onRetry={() => void lotsQuery.refetch()}
        />
      </>
    )
  }
  const error = testsQuery.error ?? lotsQuery.error
  if (error) {
    return (
      <>
        {header}
        <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
          <Alert variant="error" role="alert" title="The QC run form could not be loaded.">
            {describeApiError(error).errors[0]?.message}
          </Alert>
          <Button
            type="button"
            variant="secondary"
            onClick={() => {
              if (testsQuery.isError) void testsQuery.refetch()
              if (lotsQuery.isError) void lotsQuery.refetch()
            }}
          >
            Try again
          </Button>
        </div>
      </>
    )
  }
  if (!testsQuery.isSuccess || !lotsQuery.isSuccess || forms.pending) {
    return (
      <>
        {header}
        <p role="status" className="text-sm text-muted">
          Loading the QC run form…
        </p>
      </>
    )
  }
  if (tests.length === 0) {
    return (
      <>
        {header}
        <EmptyState
          title={`No control lots are set up in ${department.name}.`}
          description="QC runs can be entered once the department's control lots are configured."
          action={
            <Link
              to="/d/$dept/qc"
              params={{ dept: code }}
              className={buttonVariants({ variant: 'secondary' })}
            >
              Back to quality control
            </Link>
          }
        />
      </>
    )
  }
  return (
    <>
      {header}
      <QcRunForm
        department={department}
        me={me}
        tests={tests}
        lots={lots}
        forms={forms.byTest}
        initialTest={tests.some((test) => test.code === initialTest) ? initialTest : undefined}
      />
    </>
  )
}
