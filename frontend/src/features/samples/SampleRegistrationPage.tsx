import { useQuery } from '@tanstack/react-query'

import type { DepartmentSummary, Me } from '@/api/auth'
import {
  activeFacilitiesQueryOptions,
  departmentListQueryOptions,
  useDepartmentTests,
} from '@/api/entry'
import { describeApiError } from '@/api/problem'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { canInDepartment } from '@/features/auth/access'

import { SampleRegistrationForm } from './SampleRegistrationForm'

interface SampleRegistrationPageProps {
  department: DepartmentSummary
  me: Me
}

/**
 * `/d/$dept/samples/new` (plan S1.13, S1.13b, S3b.3): register a sample. The
 * form waits for whether this department needs a facility (`GET
 * /departments`) and for the active facilities, so a sample is never checked
 * against the wrong rule. Without the department rule, or without the
 * facility list where a facility is required, the page says it could not be
 * loaded and offers to try again; where the facility is optional, the form
 * opens without the list (the field says it is not available). A failed
 * refresh later never takes away a form being filled in: only lists that
 * never loaded count.
 */
export function SampleRegistrationPage({ department, me }: SampleRegistrationPageProps) {
  const departments = useQuery(departmentListQueryOptions())
  const facilities = useQuery(activeFacilitiesQueryOptions())
  // Only for the "Enter a result" link; the form never waits for it. Asked for only with
  // RESULT_READ here (the endpoint's permission); without it the link shows as before.
  const tests = useDepartmentTests(
    department.code,
    canInDepartment(me, department.code, 'RESULT_READ'),
  )

  const header = (
    <>
      <title>{`Register sample – ${department.name} – NPHRL Lab Data Platform`}</title>
      <PageHeader
        title="Register sample"
        description={`Register a sample received in ${department.name}, with its coded patient.`}
      />
    </>
  )
  const loading = (
    <>
      {header}
      <p role="status" className="text-sm text-muted">
        Loading the registration form…
      </p>
    </>
  )
  const failed = (error: unknown) => (
    <>
      {header}
      <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
        <Alert variant="error" role="alert" title="The registration form could not be loaded.">
          {describeApiError(error).errors[0]?.message}
        </Alert>
        <Button
          type="button"
          variant="secondary"
          onClick={() => {
            if (!departments.data) void departments.refetch()
            if (!facilities.data) void facilities.refetch()
          }}
        >
          Try again
        </Button>
      </div>
    </>
  )

  if (!departments.data) return departments.error ? failed(departments.error) : loading
  const facilityRequired =
    departments.data.find((candidate) => candidate.code === department.code)?.facilityRequired ??
    false
  if (!facilities.data) {
    if (!facilities.error) return loading
    if (facilityRequired) return failed(facilities.error)
  }
  return (
    <>
      {header}
      <SampleRegistrationForm
        department={department}
        me={me}
        facilities={facilities.data ?? null}
        facilityRequired={facilityRequired}
        // Hidden only for a list that loaded empty and is not in error (a failed refresh keeps old data).
        hasTests={!(tests.isSuccess && tests.data.length === 0)}
      />
    </>
  )
}
