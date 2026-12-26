import { useEffect, useLayoutEffect, useMemo, useRef, useState, type FormEvent } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useForm, useWatch, type Resolver } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'

import type { DepartmentSummary, Me } from '@/api/auth'
import type { TestDefinition } from '@/api/entry'
import { qcKeys, type CreateQcRunRequest, type QcLot, type QcRun } from '@/api/qc'
import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import { fieldIdFor, type FieldError } from '@/components/form/fieldErrors'
import { SaveStatus, type SaveState } from '@/components/form/SaveStatus'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Select } from '@/components/ui/select'
import { CHECKPOINT_WORDS, QC_RUN_FAILED_BODY } from '@/features/forms/checkpointText'
import { EarlierOutcomes } from '@/features/forms/EarlierOutcomes'
import { notSavedEarlierTitle, savedEarlierTitle } from '@/features/forms/earlierOutcomeText'
import type { FormModel } from '@/features/forms/formModel'
import { scrollPageToTop } from '@/features/forms/pageTop'
import { saveApi } from '@/features/forms/saveApi'
import type { SaveView } from '@/features/forms/saveFlow'
import {
  isRefusedByEarlierSave,
  notSavedReason,
  refusedSaveDescription,
} from '@/features/forms/saveErrors'
import { SaveCheckpoint } from '@/features/forms/SaveCheckpoint'
import { SaveProgressNotice } from '@/features/forms/SaveProgressNotice'
import { useSaveFlow } from '@/features/forms/useSaveFlow'
import { optionLabel } from '@/features/results/resultDisplay'
import { formatDate, formatDateTime, isCalendarDate } from '@/lib/format'

import { QcControlField } from './QcControlField'
import { RUN_STATUS_LABELS, testNameInSentence } from './qcDisplay'
import { qcPlausibleRangeOf, type QcPlausibleRange } from './qcPlausibleRange'
import { QcRunOutcome } from './QcRunOutcome'
import { useWholeLots, wholeLotDecimals } from './useWholeLots'
import {
  controlsFor,
  emptyQcRunValues,
  qcRunFieldOrder,
  qcRunRejection,
  qcRunSchema,
  qcRunSubject,
  readingField,
  runInstant,
  takesNumber,
  toQcRunRequest,
  withControlNames,
  type ParsedQcRunValues,
  type QcRunValues,
} from './qcRunModel'

interface QcRunFormProps {
  department: DepartmentSummary
  me: Me
  /** The department's tests that have control lots. */
  tests: readonly TestDefinition[]
  lots: readonly QcLot[]
  /** Current forms of the tests: kit controls' coded readings in words, numeric plausible ranges. */
  forms: ReadonlyMap<string, FormModel>
  initialTest?: string
}

const FIX_PROBLEMS = 'fix the problems listed at the top of the form.'

/**
 * Why the last press was not saved. `subject` names the run only when the
 * server refused that run; a problem found in the browser names nothing, so
 * it is never read as being about the run saved before it (S2.9b UI review,
 * round 2).
 */
interface NotSaved {
  reason: string
  subject: string | null
}

function statusLine(view: SaveView<QcRun>, notSaved: NotSaved | null): SaveState {
  // The check before a save (Amendment 8), beside the button where "Saving…" shows (M1-U2d).
  if (view.phase === 'checking-since') {
    return { status: 'checking', text: CHECKPOINT_WORDS.qc_run.checking }
  }
  if (view.phase === 'saving') return { status: 'saving' }
  if (view.phase === 'saved' && !notSaved) {
    return {
      status: 'saved',
      savedAt: view.savedAt ?? undefined,
      subject: view.subject ?? undefined,
    }
  }
  if (notSaved) {
    return { status: 'not-saved', reason: notSaved.reason, subject: notSaved.subject ?? undefined }
  }
  return { status: 'idle' }
}

/**
 * The QC run form (plan S2.9b), locked until the recovery gate has settled
 * this user's earlier QC run saves in the department (S1.13b). Every
 * control of the chosen test is entered at once and sent in one request
 * with a server-issued key; the outcome is Saved (with the run's verdict
 * from the server: status, review and the rules each reading broke), Not
 * saved (with the field errors, values kept) or Save status unknown (locked,
 * retried with the same key).
 */
export function QcRunForm({ department, me, tests, lots, forms, initialTest }: QcRunFormProps) {
  const code = department.code
  const queryClient = useQueryClient()
  const [serverErrors, setServerErrors] = useState<FieldError[]>([])
  const [refused, setRefused] = useState<{ title: string; errors: FieldError[] } | null>(null)
  const [failures, setFailures] = useState(0)
  const [notSaved, setNotSaved] = useState<NotSaved | null>(null)
  /**
   * Nothing has been changed since the last run was saved: Save does nothing
   * but show that run's verdict again, so a press never reads as a problem
   * with the run already saved, and it is never entered twice by mistake.
   */
  const untouched = useRef(false)
  const [saved, setSaved] = useState<QcRun | null>(null)
  const savedRef = useRef<HTMLDivElement>(null)
  const [savedTick, setSavedTick] = useState(0)
  const focusPending = useRef(true)
  // "Already entered, discard this one" (Amendment 8): the notice that says nothing was saved.
  const [discarded, setDiscarded] = useState(0)
  const discardedRef = useRef<HTMLDivElement>(null)
  // "Back to the form": Save QC run takes focus again once it is enabled.
  const focusSave = useRef(false)
  const saveButton = useRef<HTMLButtonElement>(null)
  // The lots offered while the date or time cannot be read: those in use when the page opened.
  const [openedAt] = useState(() => Date.now())
  const api = useMemo(() => saveApi.qcRun(code), [code])
  const testsByCode = useMemo(() => new Map(tests.map((test) => [test.code, test])), [tests])

  // Each numeric test's plausible range, read from its current form (S2.16, D69).
  const ranges = useMemo(() => {
    const found = new Map<string, QcPlausibleRange>()
    for (const test of tests) {
      const range = qcPlausibleRangeOf(test, forms.get(test.code))
      if (range) found.set(test.code, range)
    }
    return found
  }, [tests, forms])
  const resolver = useMemo(
    () =>
      zodResolver(qcRunSchema(lots, tests, Date.now, ranges)) as Resolver<
        QcRunValues,
        unknown,
        ParsedQcRunValues
      >,
    [lots, tests, ranges],
  )
  const form = useForm<QcRunValues, unknown, ParsedQcRunValues>({
    resolver,
    defaultValues: emptyQcRunValues(initialTest),
    shouldFocusError: false,
  })
  const { register, handleSubmit, reset, control, subscribe, setValue, clearErrors, formState } =
    form
  const { errors } = formState
  const [testCode, runDate, runTime, readings] = useWatch({
    control,
    name: ['test', 'runDate', 'runTime', 'readings'],
  })
  const test = testsByCode.get(testCode)
  const at = runInstant({ runDate, runTime })
  const controls = useMemo(
    () => (testCode ? controlsFor(lots, testCode, at ?? openedAt) : []),
    [lots, testCode, at, openedAt],
  )

  /**
   * A run listed by the check (Amendment 8): the fields the plan's table names,
   * "Glucose run of 8 Dec 2026, 10:15: rejected."
   */
  const checkpointItem = (run: QcRun) =>
    `${testsByCode.get(run.test)?.name ?? run.test} run of ${formatDateTime(run.runAt)}: ${RUN_STATUS_LABELS[run.status].toLowerCase()}.`

  const codeText = (testOfRun: string) => (value: string) =>
    optionLabel(forms.get(testOfRun) ?? null, value) ?? value

  const save = useSaveFlow<CreateQcRunRequest, QcRunValues, QcRun>({
    owner: me.username,
    kind: 'qc_run',
    department: code,
    // Amendment 8 (M1.6e): after an earlier QC run save that was not made, the next press asks first.
    checkpoint: true,
    api,
    onDiscarded: () => {
      // Nothing was sent: the form is emptied as after a save, and a notice says so.
      setSaved(null)
      setServerErrors([])
      setRefused(null)
      setNotSaved(null)
      reset(emptyQcRunValues())
      untouched.current = false
      setDiscarded((count) => count + 1)
    },
    onRestore: (values) => reset(values),
    onSaved: (run, earlier) => {
      void queryClient.invalidateQueries({ queryKey: qcKeys.all(code) })
      if (earlier) return
      setSaved(run)
      setServerErrors([])
      setNotSaved(null)
      // Ready for the next run; the verdict above takes focus.
      reset(emptyQcRunValues())
      untouched.current = true
      setSavedTick((tick) => tick + 1)
    },
    onNotSaved: (error, subject) => {
      const values = form.getValues()
      const sent = values.test
        ? toQcRunRequest(code, values as ParsedQcRunValues, lots).controls
        : []
      const found = qcRunRejection(error, sent)
      setServerErrors(found)
      setRefused(
        isRefusedByEarlierSave(error) && subject
          ? { title: `Not saved (${subject})`, errors: found }
          : null,
      )
      setNotSaved({ reason: notSavedReason(found), subject })
      setFailures((count) => count + 1)
    },
  })

  // Every reading of the lots on the page, so a saved value reads with its lot's precision, as
  // in the runs list (5.620, not 5.62; S2.9b UI review). Read ahead, while the form is filled in.
  const outcomeRuns = [
    ...(saved ? [saved] : []),
    ...save.view.earlier.flatMap((outcome) =>
      outcome.status === 'saved' && outcome.data ? [outcome.data] : [],
    ),
  ]
  const wholeLots = useWholeLots(code, [
    ...controls.flatMap((item) => (takesNumber(item) && item.lot ? [item.lot.id] : [])),
    ...outcomeRuns.flatMap((run) =>
      run.readings.flatMap((reading) => (reading.valueNumeric == null ? [] : [reading.lotId])),
    ),
  ])
  const lotDecimals = new Map<string, number>()
  wholeLots.queries.forEach((query, index) => {
    if (!query.data) return
    // A limit control's decimals are its lot's (3 for optical densities, S3.13).
    const display =
      query.data.lot.displayDecimals ?? testsByCode.get(query.data.test)?.displayDecimals ?? 0
    lotDecimals.set(wholeLots.ids[index]!, wholeLotDecimals(query.data, display))
  })

  // The verdict of a run just saved takes focus, so it is read out and seen at 1366×768.
  useEffect(() => {
    if (savedTick === 0) return
    scrollPageToTop()
    savedRef.current?.focus({ preventScroll: true })
  }, [savedTick])

  // After a discard (Amendment 8) the page is back at the top and the notice takes focus.
  useLayoutEffect(() => {
    if (discarded === 0) return
    scrollPageToTop()
    discardedRef.current?.focus({ preventScroll: true })
  }, [discarded])
  // "Back to the form": Save QC run takes focus again once the form unlocks.
  useEffect(() => {
    if (!focusSave.current || save.locked) return
    focusSave.current = false
    saveButton.current?.focus()
  }, [save.locked])

  // The first field has focus when the form first unlocks (unless earlier outcomes take it).
  const earlierCount = save.view.earlier.length
  useEffect(() => {
    if (!focusPending.current || save.locked) return
    focusPending.current = false
    if (earlierCount > 0) return
    document.getElementById(fieldIdFor('test'))?.focus()
  }, [save.locked, earlierCount])

  // "Saved…" and "Not saved…" lines clear as soon as the next entry starts.
  const { dismiss } = save
  useEffect(
    () =>
      subscribe({
        formState: { values: true },
        callback: ({ name }) => {
          if (!name) return
          untouched.current = false
          setNotSaved(null)
          setDiscarded(0)
          dismiss()
        },
      }),
    [subscribe, dismiss],
  )

  /**
   * Another test chosen: its controls start empty, and nothing said about the
   * readings of the test before (the browser's errors, the server's, the
   * summary and "Not saved") is shown on them.
   */
  const changeTest = () => {
    setValue('readings', {})
    clearErrors('readings')
    setServerErrors([])
    setRefused(null)
    setNotSaved(null)
  }

  const fieldError = (field: string): string | undefined => {
    if (field.startsWith('readings.')) {
      return errors.readings?.[field.slice('readings.'.length)]?.message
    }
    return errors[field as 'test' | 'runDate' | 'runTime']?.message
  }
  const clientErrors: FieldError[] = qcRunFieldOrder(controls).flatMap((field) => {
    const message = fieldError(field)
    return message ? [{ field, message }] : []
  })
  const summaryErrors = clientErrors.length > 0 ? clientErrors : serverErrors
  const errorFor = (field: string) => summaryErrors.find((error) => error.field === field)?.message

  const onValid = (values: ParsedQcRunValues) => {
    setServerErrors([])
    setNotSaved(null)
    setSaved(null)
    setDiscarded(0)
    const { request } = toQcRunRequest(code, values, lots)
    const name = testsByCode.get(values.test)?.name ?? values.test
    save.submit(request, form.getValues(), qcRunSubject(name, request.runAt))
  }

  const onSubmit = (event: FormEvent<HTMLFormElement>) => {
    if (save.locked) {
      event.preventDefault()
      return
    }
    if (untouched.current && saved) {
      // The run on screen is saved: show its verdict again instead of a problem.
      event.preventDefault()
      savedRef.current?.focus()
      return
    }
    void handleSubmit(onValid, () => {
      // The verdict of the previous run is not about what is on the form now.
      setSaved(null)
      setServerErrors([])
      setNotSaved({ reason: FIX_PROBLEMS, subject: null })
      setFailures((count) => count + 1)
    })(event)
  }

  const earlier = save.view.earlier
  const pressRefused = save.view.refused
  const noticeRole = pressRefused ? undefined : 'status'
  const refusedShown = refused?.errors === summaryErrors
  const lotsDay = at !== null ? formatDate(at) : null
  const runsLink = (run: QcRun) => (
    <p>
      <Link
        to="/d/$dept/qc"
        params={{ dept: code }}
        search={{ test: run.test }}
        className="font-semibold text-primary underline underline-offset-2 hover:no-underline"
      >
        Show the {testNameInSentence(testsByCode.get(run.test)?.name ?? run.test)} QC runs
      </Link>
    </p>
  )

  return (
    <div className="flex max-w-(--form-max-width) flex-col gap-6">
      <EarlierOutcomes count={earlier.length} quiet={pressRefused}>
        {earlier.map((outcome) =>
          outcome.status === 'saved' ? (
            outcome.data ? (
              <QcRunOutcome
                key={outcome.key}
                run={outcome.data}
                test={testsByCode.get(outcome.data.test)}
                heading="Saved earlier"
                codeText={codeText(outcome.data.test)}
                lotDecimals={lotDecimals}
                lots={lots}
                role={noticeRole}
              >
                {pressRefused ? null : runsLink(outcome.data)}
              </QcRunOutcome>
            ) : (
              <Alert
                key={outcome.key}
                variant="success"
                role={noticeRole}
                title={savedEarlierTitle('qc_run', null)}
              />
            )
          ) : (
            <Alert
              key={outcome.key}
              variant="info"
              role={noticeRole}
              title={notSavedEarlierTitle(outcome, 'qc_run', pressRefused)}
            />
          ),
        )}
      </EarlierOutcomes>
      {saved ? (
        <div
          ref={savedRef}
          tabIndex={-1}
          role="group"
          aria-label="Saved QC run"
          // A ring on any focus: pressing Save with the mouse moves focus here too, where
          // :focus-visible does not match (S2.16 browser review S4).
          className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
        >
          <QcRunOutcome
            run={saved}
            test={testsByCode.get(saved.test)}
            heading="Saved"
            codeText={codeText(saved.test)}
            lotDecimals={lotDecimals}
            lots={lots}
          >
            {runsLink(saved)}
          </QcRunOutcome>
        </div>
      ) : null}
      {discarded > 0 && !save.locked ? (
        <div
          ref={discardedRef}
          tabIndex={-1}
          role="status"
          data-slot="save-discarded"
          className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
        >
          <Alert variant="info" title={CHECKPOINT_WORDS.qc_run.discarded} />
        </div>
      ) : null}
      <SaveProgressNotice
        view={save.view}
        onRetry={save.retryNow}
        onCancelEarlier={save.cancelEarlier}
      />
      <SaveCheckpoint
        view={save.view}
        kind="qc_run"
        department={department.name}
        describe={checkpointItem}
        failureBody={QC_RUN_FAILED_BODY}
        onBack={() => {
          focusSave.current = true
          save.backToForm()
        }}
        onSave={save.confirmSave}
        onDiscard={save.discardSave}
        onRetry={save.retryCheckpoint}
      />
      <ErrorSummary
        errors={withControlNames(summaryErrors, controls)}
        focusKey={failures}
        title={refusedShown ? refused?.title : undefined}
        description={
          refusedShown
            ? refusedSaveDescription(earlier, 'qc_run', (run) =>
                qcRunSubject(testsByCode.get(run.test)?.name ?? run.test, run.runAt),
              )
            : undefined
        }
      />
      <form noValidate onSubmit={onSubmit} className="flex flex-col gap-6">
        <fieldset disabled={save.locked} className="m-0 flex min-w-0 flex-col gap-6 border-0 p-0">
          <legend className="sr-only">QC run</legend>
          <section aria-labelledby="run-section" className="flex flex-col gap-4">
            <h2 id="run-section" className="text-lg text-text">
              Run
            </h2>
            <Field id={fieldIdFor('test')} label="Test" error={errorFor('test')} required>
              {(controlProps) => (
                <Select
                  {...controlProps}
                  {...register('test', {
                    // Values typed for another test's controls never carry over, nor do
                    // their errors (S2.16 browser review B1).
                    onChange: changeTest,
                  })}
                  className="max-w-60"
                >
                  <option value="">Choose the test</option>
                  {tests.map((candidate) => (
                    <option key={candidate.code} value={candidate.code}>
                      {candidate.name}
                    </option>
                  ))}
                </Select>
              )}
            </Field>
            {/* Side-by-side fields keep fixed columns, so an error never moves them. */}
            <div className="grid grid-cols-[12rem_minmax(0,1fr)] gap-4">
              <Field
                id={fieldIdFor('runDate')}
                label="Date of the run"
                hint={isCalendarDate(runDate) ? formatDate(runDate) : undefined}
                error={errorFor('runDate')}
                required
              >
                {(controlProps) => <Input {...controlProps} {...register('runDate')} type="date" />}
              </Field>
              <Field
                id={fieldIdFor('runTime')}
                label="Time of the run (24-hour, Guyana time)"
                hint="For example 08:30 or 0830."
                error={errorFor('runTime')}
                required
              >
                {(controlProps) => (
                  <Input
                    {...controlProps}
                    {...register('runTime')}
                    inputMode="numeric"
                    autoComplete="off"
                    className="w-28"
                  />
                )}
              </Field>
            </div>
          </section>

          <section aria-labelledby="readings-section" className="flex flex-col gap-4">
            <div className="flex flex-col gap-1">
              <h2 id="readings-section" className="text-lg text-text">
                Control readings
              </h2>
              <p className="text-sm text-muted">
                {test
                  ? `Every control of the ${testNameInSentence(test.name)} run, from the lots in use${lotsDay ? ` on ${lotsDay}` : ''}.`
                  : 'Choose the test to see its controls.'}
              </p>
            </div>
            {test
              ? controls.map((item) => (
                  <QcControlField
                    key={`${test.code}-${item.key}`}
                    control={item}
                    test={test}
                    form={forms.get(test.code)}
                    range={ranges.get(test.code) ?? null}
                    value={readings?.[item.key] ?? ''}
                    error={errorFor(readingField(item.key))}
                    register={register}
                  />
                ))
              : null}
          </section>
        </fieldset>
        {/* Kept in view at the bottom of the page while the form scrolls (1366×768). */}
        <div
          data-slot="form-actions"
          className="sticky -bottom-6 z-10 -mx-1 flex flex-col gap-1 border-t border-border bg-surface px-1 pt-3 pb-6"
        >
          <div>
            <Button ref={saveButton} type="submit" disabled={save.locked}>
              Save QC run
            </Button>
          </div>
          <SaveStatus state={statusLine(save.view, notSaved)} announce={!pressRefused} />
        </div>
      </form>
    </div>
  )
}
