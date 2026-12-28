import type { ReactNode } from 'react'

import { SaveStatus } from '@/components/form/SaveStatus'
import { AppShell, type NavGroup, type ShellUser } from '@/components/layout/AppShell'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { formatDate, formatDateTime, formatNumber, formatPercent, formatTime } from '@/lib/format'

import { ChartExamples } from './ChartExamples'
import { ExampleForm } from './ExampleForm'
import { ExampleResultsTable } from './ExampleResultsTable'

const exampleUser: ShellUser = {
  login: 'haemchem.entry',
  roleName: 'Data entry',
  departmentLabel: 'Haematology/Chemistry',
}

const exampleNavigation: readonly NavGroup[] = [
  {
    id: 'haem-chem',
    label: 'Haematology/Chemistry',
    items: [
      { label: 'Results', href: '#results' },
      { label: 'Register sample', href: '#register-sample' },
      { label: 'Enter result', href: '#form-fields', current: true },
    ],
  },
  {
    id: 'serology',
    label: 'Serology',
    items: [{ label: 'Results', href: '#serology-results' }],
  },
]

/** Fixed instants either side of midnight in Guyana (UTC-4). */
const beforeMidnight = '2026-11-17T03:59:00Z'
const atMidnight = '2026-11-17T04:00:00Z'

function ExampleSection({
  id,
  title,
  children,
}: {
  id: string
  title: string
  children: ReactNode
}) {
  return (
    <section aria-labelledby={`${id}-heading`} className="flex flex-col gap-4">
      <h2 id={`${id}-heading`} className="text-lg">
        {title}
      </h2>
      {children}
    </section>
  )
}

/**
 * Development-only page showing every shared building block with synthetic
 * data (role logins and P-XXXXXX patient codes, never names). Route:
 * /dev/components, not linked from the app and not found in production builds.
 */
export function ComponentExamples() {
  return (
    <AppShell user={exampleUser} navigation={exampleNavigation} onSignOut={() => {}}>
      <PageHeader
        title="Component examples, development only"
        description="Shared building blocks for the app shell, forms and charts, shown with synthetic data. Not part of the app navigation."
        actions={
          <Dialog>
            <DialogTrigger asChild>
              <Button variant="secondary">Open example dialog</Button>
            </DialogTrigger>
            <DialogContent>
              <DialogHeader>
                <DialogTitle>Record corrective action</DialogTitle>
                <DialogDescription>
                  Glucose level 2, lot GLU-L2-2611, run on 16 Nov 2026, 14:32.
                </DialogDescription>
              </DialogHeader>
              <p>
                The run was rejected by rule 2-2s. Describe what was done before results from this
                run are released.
              </p>
              <DialogFooter>
                <DialogClose asChild>
                  <Button variant="secondary">Cancel</Button>
                </DialogClose>
                <DialogClose asChild>
                  <Button>Record corrective action</Button>
                </DialogClose>
              </DialogFooter>
            </DialogContent>
          </Dialog>
        }
      />

      <div className="flex flex-col gap-8">
        <ExampleSection id="notices" title="Notices">
          <div className="flex max-w-(--form-max-width) flex-col gap-3">
            <Alert variant="info" title="Reference ranges changed on 2 Nov 2026">
              Results entered before that date keep the range they were entered with.
            </Alert>
            <Alert variant="success" title="Sample registered">
              Accession number NPHRL-261116-0004.
            </Alert>
            <Alert variant="warning" title="Glucose level 2 QC has a 1-2s warning">
              Check the Levey-Jennings chart before releasing results.
            </Alert>
            <Alert variant="error" title="QC run rejected">
              Creatinine level 1 failed rule 1-3s. Record a corrective action.
            </Alert>
          </div>
        </ExampleSection>

        <ExampleSection id="form-fields" title="Form fields, error summary and save status">
          <p className="max-w-(--form-max-width) text-sm text-muted">
            Select Save result with the form empty to see the error summary take focus. Nothing is
            sent to the server.
          </p>
          <ExampleForm />
        </ExampleSection>

        <ExampleSection id="save-outcomes" title="Save outcomes">
          <div className="flex max-w-(--form-max-width) flex-col gap-4">
            <SaveStatus state={{ status: 'saving' }} />
            <SaveStatus state={{ status: 'saved', savedAt: '2026-11-16T18:32:00Z' }} />
            <SaveStatus
              state={{
                status: 'not-saved',
                reason: 'accession number NPHRL-261116-0002 is already registered.',
              }}
            />
            <SaveStatus
              state={{ status: 'unknown', attempts: 3, nextRetryAt: '2026-11-16T18:33:00Z' }}
              onRetry={() => {}}
            />
          </div>
        </ExampleSection>

        <ExampleSection id="badges" title="Status badges">
          <ul className="m-0 flex list-none flex-wrap gap-2 p-0">
            <li>
              <Badge variant="success">Pass</Badge>
            </li>
            <li>
              <Badge variant="warning">Warning</Badge>
            </li>
            <li>
              <Badge variant="error">Reject</Badge>
            </li>
            <li>
              <Badge variant="info">Acknowledged</Badge>
            </li>
            <li>
              <Badge>Open</Badge>
            </li>
          </ul>
        </ExampleSection>

        <ExampleSection id="results" title="Table">
          <ExampleResultsTable />
        </ExampleSection>

        <ExampleSection id="tabs" title="Tabs">
          <Tabs defaultValue="level-1" className="max-w-(--form-max-width)">
            <TabsList aria-label="QC level">
              <TabsTrigger value="level-1">Level 1</TabsTrigger>
              <TabsTrigger value="level-2">Level 2</TabsTrigger>
            </TabsList>
            <TabsContent value="level-1">
              <p className="text-sm">Lot GLU-L1-2611. Mean 5.0 mmol/L, SD 0.15 mmol/L.</p>
            </TabsContent>
            <TabsContent value="level-2">
              <p className="text-sm">Lot GLU-L2-2611. Mean 15.0 mmol/L, SD 0.40 mmol/L.</p>
            </TabsContent>
          </Tabs>
        </ExampleSection>

        <ExampleSection id="empty-state" title="Empty state">
          <EmptyState
            className="max-w-(--form-max-width)"
            headingLevel={3}
            title="No QC readings for this lot in the last 30 days."
            description="Record a reading or choose a longer range."
            action={<Button variant="secondary">Choose a longer range</Button>}
          />
        </ExampleSection>

        <ExampleSection id="charts" title="Charts">
          <ChartExamples />
        </ExampleSection>

        <ExampleSection id="formatting" title="Dates and numbers">
          <dl className="m-0 grid max-w-(--form-max-width) grid-cols-[auto_1fr] gap-x-6 gap-y-2 text-sm">
            <dt className="text-muted">Date (2026-11-17T03:59Z)</dt>
            <dd className="m-0">{formatDate(beforeMidnight)}</dd>
            <dt className="text-muted">Date and time (2026-11-17T03:59Z)</dt>
            <dd className="m-0">{formatDateTime(beforeMidnight)}</dd>
            <dt className="text-muted">Date and time (2026-11-17T04:00Z)</dt>
            <dd className="m-0">{formatDateTime(atMidnight, { withZone: true })}</dd>
            <dt className="text-muted">Time</dt>
            <dd className="m-0">{formatTime(atMidnight)}</dd>
            <dt className="text-muted">Count</dt>
            <dd className="m-0">{formatNumber(1284)}</dd>
            <dt className="text-muted">Creatinine (µmol/L)</dt>
            <dd className="m-0">{formatNumber(88.5)}</dd>
            <dt className="text-muted">Positivity</dt>
            <dd className="m-0">{formatPercent(0.314)}</dd>
          </dl>
        </ExampleSection>
      </div>
    </AppShell>
  )
}
