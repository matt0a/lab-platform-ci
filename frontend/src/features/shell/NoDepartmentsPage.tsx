import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'

/** `/` for an account with no department: there is nowhere to send it. */
export function NoDepartmentsPage() {
  return (
    <>
      <title>No departments – NPHRL Lab Data Platform</title>
      <PageHeader title="No departments" />
      <EmptyState
        title="Your account has no departments"
        description="Ask an administrator to give your account access to a department."
      />
    </>
  )
}
