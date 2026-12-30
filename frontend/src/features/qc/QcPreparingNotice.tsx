import { preparingRetryMs } from '@/api/dashboard'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { QC_PREPARING_TEXT } from '@/features/dashboard/QcKpi'

interface QcPreparingNoticeProps {
  /** The 503 answer, for its Retry-After wait. */
  error: unknown
  onRetry: () => void
  /** A request is on its way: the button waits for it. */
  checking?: boolean
}

/**
 * The calm state while QC results are being prepared (plan S2.5 QC
 * readiness contract): a 503 with Retry-After from a QC read. Never shown
 * as an error, never with data from an earlier answer; the page asks again
 * by itself after the wait, and the button asks at once.
 */
export function QcPreparingNotice({ error, onRetry, checking = false }: QcPreparingNoticeProps) {
  const seconds = Math.round(preparingRetryMs(error) / 1000)
  return (
    <div
      data-slot="qc-preparing"
      className="flex max-w-(--form-max-width) flex-col items-start gap-4"
    >
      <Alert variant="info" role="status" title={QC_PREPARING_TEXT}>
        The QC readings are being checked against the Westgard rules after a restart or a data load.
        This page tries again in {seconds} seconds.
      </Alert>
      {/* Never disabled: the button keeps focus while a check is on its way. */}
      <Button
        type="button"
        variant="secondary"
        onClick={() => {
          if (!checking) onRetry()
        }}
      >
        {checking ? 'Checking…' : 'Check again now'}
      </Button>
    </div>
  )
}
