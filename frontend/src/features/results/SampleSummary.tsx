import type { Sample } from '@/api/entry'
import { AGE_BANDS, SEX_OPTIONS } from '@/features/samples/sampleForm'
import { formatDateTime } from '@/lib/format'

/**
 * The sample a result is being entered for, on one line so the result fields
 * and the save button stay in view at 1366×768 (plan S1.13b UI fixes).
 */
export function SampleSummary({ sample }: { sample: Sample }) {
  const sex = SEX_OPTIONS.find((option) => option.value === sample.sex)?.label ?? sample.sex
  const ageBand = AGE_BANDS.find((band) => band.value === sample.ageBand)?.label ?? sample.ageBand
  const parts = [
    sample.patientCode,
    sex.toLowerCase(),
    ageBand,
    `Region ${sample.region}`,
    `received ${formatDateTime(sample.receivedAt)}`,
    ...(sample.priority === 'URGENT' ? ['urgent'] : []),
  ]
  return (
    <p
      role="group"
      aria-label="Sample found"
      className="m-0 rounded-md border border-border bg-subtle px-3 py-2 text-sm text-text"
    >
      <span className="font-semibold">{sample.accessionNo}</span>: {parts.join(', ')}.
    </p>
  )
}
