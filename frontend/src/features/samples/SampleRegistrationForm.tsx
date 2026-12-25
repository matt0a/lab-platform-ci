import {
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type FormEvent,
  type KeyboardEvent,
} from 'react'
import { zodResolver } from '@hookform/resolvers/zod'
import { useQueryClient } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useForm, useWatch } from 'react-hook-form'

import type { DepartmentSummary, Me } from '@/api/auth'
import { entryKeys, type Facility, type RegisterSampleRequest, type Sample } from '@/api/entry'
import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import { fieldIdFor, type FieldError } from '@/components/form/fieldErrors'
import { SaveStatus, type SaveState } from '@/components/form/SaveStatus'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import { Select } from '@/components/ui/select'
import {
  CHECKPOINT_WORDS,
  SAME_ACCESSION,
  SAMPLE_FAILED_BODY_GENERATED,
  SAMPLE_FAILED_BODY_TYPED,
} from '@/features/forms/checkpointText'
import { EarlierOutcomes } from '@/features/forms/EarlierOutcomes'
import { notSavedEarlierTitle, savedEarlierTitle } from '@/features/forms/earlierOutcomeText'
import { setHandoff } from '@/features/forms/entryMemory'
import { scrollPageToTop } from '@/features/forms/pageTop'
import { saveApi } from '@/features/forms/saveApi'
import type { SaveView } from '@/features/forms/saveFlow'
import {
  isRefusedByEarlierSave,
  notSavedReason,
  refusedSaveDescription,
  sampleRejection,
} from '@/features/forms/saveErrors'
import { SaveCheckpoint } from '@/features/forms/SaveCheckpoint'
import { SaveProgressNotice } from '@/features/forms/SaveProgressNotice'
import { useSaveFlow } from '@/features/forms/useSaveFlow'
import { formatDate, formatDateTime, isCalendarDate } from '@/lib/format'

import { sampleFacilityLine } from './facilities'
import { FacilityField } from './FacilityField'
import {
  AGE_BANDS,
  emptySampleValues,
  PRIORITIES,
  REGIONS,
  SAMPLE_FIELD_LABELS,
  SAMPLE_FIELD_ORDER,
  SAMPLE_SERVER_FIELDS,
  sampleConflictField,
  sampleSchema,
  sampleServerMessage,
  SEX_OPTIONS,
  toSampleRequest,
  type ParsedSampleValues,
  type SampleValues,
} from './sampleForm'

interface SampleRegistrationFormProps {
  department: DepartmentSummary
  me: Me
  /**
   * The active facilities (S3b.3); null when the list could not be loaded,
   * which the page allows only where the facility is optional.
   */
  facilities: readonly Facility[] | null
  /** Every sample registered here names a facility (the department's `facilityRequired`). */
  facilityRequired: boolean
  /**
   * The department has tests to enter results for. With none set up yet
   * (Microbiology before its culture test), no "Enter a result" link is offered.
   */
  hasTests: boolean
}

const FIX_PROBLEMS = 'fix the problems listed at the top of the form.'

/**
 * Why the last press was not saved. `subject` names the sample only when the
 * server refused that sample; a problem found in the browser names nothing, so
 * it is never read as being about the sample registered before it (the S2.9b
 * approach, plan S3.6).
 */
interface NotSaved {
  reason: string
  subject: string | null
}

const toUpper = (event: FormEvent<HTMLInputElement>) => {
  const input = event.currentTarget
  const upper = input.value.toUpperCase()
  if (upper === input.value) return
  const { selectionStart, selectionEnd } = input
  input.value = upper
  input.setSelectionRange(selectionStart, selectionEnd)
}

/** Enter on the last field (a select) saves, like Enter in a text field. */
const submitOnEnter = (event: KeyboardEvent<HTMLSelectElement>) => {
  if (event.key !== 'Enter') return
  event.preventDefault()
  event.currentTarget.form?.requestSubmit()
}

/** "16 Nov 2026" under a date input, whatever format the browser shows it in. */
function resolvedDate(value: string, fallback?: string): string | undefined {
  return isCalendarDate(value) ? formatDate(value) : fallback
}

function sampleSubject(accessionNo: string): string {
  return accessionNo ? `sample ${accessionNo}` : 'the new sample'
}

/**
 * A sample listed by the check (Amendment 8): the fields the plan's table names,
 * "NPHRL-261208-0012: patient P-7F3K9Q, received 8 Dec 2026, 10:30."
 */
function checkpointItem(sample: Sample): string {
  return `${sample.accessionNo}: patient ${sample.patientCode}, received ${formatDateTime(sample.receivedAt)}.`
}

function statusLine(view: SaveView<Sample>, notSaved: NotSaved | null): SaveState {
  const subject = view.data ? `sample ${view.data.accessionNo}` : (view.subject ?? undefined)
  // The check before a save (Amendment 8), beside the button where "Saving…" shows (M1-U2d).
  if (view.phase === 'checking-since') {
    return { status: 'checking', text: CHECKPOINT_WORDS.sample.checking }
  }
  if (view.phase === 'saving') return { status: 'saving' }
  if (view.phase === 'saved' && !notSaved) {
    return { status: 'saved', savedAt: view.savedAt ?? undefined, subject }
  }
  if (notSaved) {
    return { status: 'not-saved', reason: notSaved.reason, subject: notSaved.subject ?? undefined }
  }
  return { status: 'idle' }
}

/**
 * The sample registration form (plan S1.13, S1.13b, S3b.3): a sample with its
 * coded patient and the facility that sent it (required where the department
 * says so). The form stays locked until the recovery gate has settled this
 * user's earlier saves here; each save gets a server-issued key. After "Saved"
 * the form is emptied for the next sample and focus returns to its first
 * field; pressing Register again before anything is changed sends nothing and
 * moves focus to the sample just registered. "Enter a result" opens the result
 * form with the accession number, handed over in memory only.
 */
export function SampleRegistrationForm({
  department,
  me,
  facilities,
  facilityRequired,
  hasTests,
}: SampleRegistrationFormProps) {
  const queryClient = useQueryClient()
  const [serverErrors, setServerErrors] = useState<FieldError[]>([])
  // A press refused because another session's save came first: the summary names this sample.
  const [refused, setRefused] = useState<{ title: string; errors: FieldError[] } | null>(null)
  const [failures, setFailures] = useState(0)
  const [notSaved, setNotSaved] = useState<NotSaved | null>(null)
  const [registered, setRegistered] = useState<Sample | null>(null)
  const registeredRef = useRef<HTMLDivElement>(null)
  /**
   * Nothing has been changed since the last sample was registered: Register
   * does nothing but move focus to that sample, so a press never reads as a
   * problem with the sample already saved (S2.9b, plan S3.6).
   */
  const untouched = useRef(false)
  // Register was pressed again on the untouched form: a visible line says the sample is saved.
  const [pressedAgain, setPressedAgain] = useState(false)
  const focusPending = useRef(true)
  // Bumped after each save: a fast save can lock and unlock within one render.
  const [focusTick, setFocusTick] = useState(0)
  /**
   * The accession number of the last press of Register (null: left blank, so
   * generated), for the check's facts and its failure text (Amendment 8). The
   * form shows the same value; nothing else of the entry is kept here.
   */
  const [pressedAccession, setPressedAccession] = useState<string | null>(null)
  // "Already registered, discard this one": the notice that says nothing was saved takes focus.
  const [discarded, setDiscarded] = useState(0)
  const discardedRef = useRef<HTMLDivElement>(null)
  // "Back to the form": the Register button takes focus once the form is unlocked again.
  const focusRegister = useRef(false)
  const registerButton = useRef<HTMLButtonElement>(null)
  const api = useMemo(() => saveApi.sample(department.code), [department.code])
  const resolver = useMemo(
    () =>
      zodResolver(
        sampleSchema(Date.now, { required: facilityRequired, facilities: facilities ?? [] }),
      ),
    [facilityRequired, facilities],
  )

  const form = useForm<SampleValues, unknown, ParsedSampleValues>({
    resolver,
    defaultValues: emptySampleValues(),
    shouldFocusError: false,
  })
  const {
    register,
    handleSubmit,
    reset,
    control,
    subscribe,
    formState: { errors },
  } = form
  const [receivedDate, collectedDate] = useWatch({
    control,
    name: ['receivedDate', 'collectedDate'],
  })

  const save = useSaveFlow<RegisterSampleRequest, SampleValues, Sample>({
    owner: me.username,
    kind: 'sample',
    department: department.code,
    // Amendment 8 (M1.6d): after an earlier registration that was not made, the next press asks first.
    checkpoint: true,
    api,
    // A fact the client can state: a typed accession number equal to a listed sample's.
    sameEntry: (body, sample) =>
      body.accessionNo !== undefined && body.accessionNo === sample.accessionNo,
    onDiscarded: () => {
      // Nothing was sent: the form is emptied as after a save, and a notice says so.
      setRegistered(null)
      setServerErrors([])
      setRefused(null)
      setNotSaved(null)
      setPressedAccession(null)
      reset(emptySampleValues())
      untouched.current = false
      setPressedAgain(false)
      setDiscarded((count) => count + 1)
    },
    onRestore: (values) => reset(values),
    onSaved: (sample, earlier, wasRefused) => {
      // Not while this form is still working on its own sample (its press of Save was refused).
      if (sample && !wasRefused) setHandoff(me.username, department.code, sample.accessionNo)
      void queryClient.invalidateQueries({ queryKey: entryKeys.department(department.code) })
      if (earlier) return
      setRegistered(sample)
      setServerErrors([])
      setNotSaved(null)
      // Ready for the next sample.
      reset(emptySampleValues())
      untouched.current = true
      setPressedAgain(false)
      focusPending.current = true
      setFocusTick((tick) => tick + 1)
    },
    onNotSaved: (error, subject) => {
      // A refusal about one field without a field list (a duplicate accession number) is shown there.
      const conflictField = sampleConflictField(error)
      const found = sampleRejection(
        error,
        SAMPLE_SERVER_FIELDS,
        SAMPLE_FIELD_LABELS,
        sampleServerMessage,
      ).map((item) =>
        item.field === null && conflictField ? { ...item, field: conflictField } : item,
      )
      // The sample registered before is not what this press was about.
      setRegistered(null)
      setServerErrors(found)
      setRefused(
        isRefusedByEarlierSave(error) && subject
          ? { title: `Not saved (${subject})`, errors: found }
          : null,
      )
      // The server refused the sample this press sent: the line names it.
      setNotSaved({ reason: notSavedReason(found), subject })
      setFailures((count) => count + 1)
    },
  })

  // Focus the first field when the form unlocks: on arrival and after each save.
  // When earlier outcomes are shown on arrival, they take focus instead.
  const earlierCount = save.view.earlier.length
  // After a save the page goes back to the top, as on QC run entry, so the heading and the
  // registered sample are in view (M1.6): before the frame that shows the sample is painted, not
  // when the form unlocks (UI review of 8 Dec, note 6). The field's focus scrolls only if hidden.
  useLayoutEffect(() => {
    if (focusTick > 0) scrollPageToTop()
  }, [focusTick])
  useEffect(() => {
    if (!focusPending.current || save.locked) return
    focusPending.current = false
    if (earlierCount > 0) return
    document.getElementById(fieldIdFor('accessionNo'))?.focus()
  }, [save.locked, focusTick, earlierCount])

  // After a discard (Amendment 8) the page is back at the top and the notice takes focus.
  useLayoutEffect(() => {
    if (discarded === 0) return
    scrollPageToTop()
    discardedRef.current?.focus({ preventScroll: true })
  }, [discarded])
  // "Back to the form": Register takes focus again once it is enabled.
  useEffect(() => {
    if (!focusRegister.current || save.locked) return
    focusRegister.current = false
    registerButton.current?.focus()
  }, [save.locked])

  // "Saved…" and "Not saved…" lines clear as soon as the next entry starts.
  const { dismiss } = save
  useEffect(
    () =>
      subscribe({
        formState: { values: true },
        callback: ({ name }) => {
          if (!name) return
          untouched.current = false
          setPressedAgain(false)
          setNotSaved(null)
          setDiscarded(0)
          dismiss()
        },
      }),
    [subscribe, dismiss],
  )

  const clientErrors: FieldError[] = SAMPLE_FIELD_ORDER.flatMap((field) => {
    const message = errors[field]?.message
    return message ? [{ field, message }] : []
  })
  const summaryErrors = clientErrors.length > 0 ? clientErrors : serverErrors
  const errorFor = (field: keyof SampleValues) =>
    summaryErrors.find((error) => error.field === field)?.message

  const onValid = (values: ParsedSampleValues) => {
    setServerErrors([])
    setNotSaved(null)
    setDiscarded(0)
    const body = toSampleRequest(department.code, values)
    setPressedAccession(body.accessionNo ?? null)
    save.submit(body, form.getValues(), sampleSubject(values.accessionNo))
  }

  const onSubmit = (event: FormEvent<HTMLFormElement>) => {
    // Enter while the form is locked (saving, checking, unknown) must not submit again.
    if (save.locked) {
      event.preventDefault()
      return
    }
    if (untouched.current && registered) {
      // The sample on screen is registered: show it again instead of a problem.
      event.preventDefault()
      setPressedAgain(true)
      registeredRef.current?.focus()
      return
    }
    void handleSubmit(onValid, () => {
      // The sample registered before is not what this press was about.
      setRegistered(null)
      setServerErrors([])
      // A problem in the browser is about what is on the form now, never the sample before.
      setNotSaved({ reason: FIX_PROBLEMS, subject: null })
      setFailures((count) => count + 1)
    })(event)
  }

  const earlier = save.view.earlier
  // A press of Save was refused: the summary on the form reads these outcomes out, and this
  // form's values stay with its own sample, so the notices are neither live nor actionable.
  const pressRefused = save.view.refused
  const noticeRole = pressRefused ? undefined : 'status'
  const refusedShown = refused?.errors === summaryErrors

  return (
    <>
      <div className="flex max-w-(--form-max-width) flex-col gap-6">
        <EarlierOutcomes count={earlier.length} quiet={pressRefused}>
          {earlier.map((outcome) =>
            outcome.status === 'saved' ? (
              <Alert
                key={outcome.key}
                variant="success"
                role={noticeRole}
                title={savedEarlierTitle(
                  'sample',
                  outcome.data ? `sample ${outcome.data.accessionNo}` : null,
                )}
              >
                {outcome.data ? (
                  <>
                    <SampleDetails sample={outcome.data} />
                    {pressRefused || !hasTests ? null : (
                      <p className="mt-1">
                        <EnterResultLink
                          owner={me.username}
                          department={department.code}
                          sample={outcome.data}
                        />
                      </p>
                    )}
                  </>
                ) : null}
              </Alert>
            ) : (
              <Alert
                key={outcome.key}
                variant="info"
                role={noticeRole}
                title={notSavedEarlierTitle(outcome, 'sample', pressRefused)}
              />
            ),
          )}
        </EarlierOutcomes>
        {registered && !save.locked ? (
          <div
            ref={registeredRef}
            tabIndex={-1}
            role="group"
            aria-label="Registered sample"
            // A ring on any focus: pressing Register with the mouse moves focus here too, where
            // :focus-visible does not match (S2.16 browser review S4).
            className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
          >
            <Alert variant="success" title={`Sample registered: ${registered.accessionNo}`}>
              <SampleDetails sample={registered} />
              {hasTests ? (
                <p className="mt-1">
                  <EnterResultLink
                    owner={me.username}
                    department={department.code}
                    sample={registered}
                  />
                </p>
              ) : null}
            </Alert>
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
            <Alert variant="info" title={CHECKPOINT_WORDS.sample.discarded} />
          </div>
        ) : null}
        <SaveProgressNotice
          view={save.view}
          onRetry={save.retryNow}
          onCancelEarlier={save.cancelEarlier}
        />
        <SaveCheckpoint
          view={save.view}
          kind="sample"
          department={department.name}
          describe={checkpointItem}
          fact={(sample) =>
            pressedAccession !== null && sample.accessionNo === pressedAccession
              ? SAME_ACCESSION
              : null
          }
          failureBody={
            pressedAccession !== null ? SAMPLE_FAILED_BODY_TYPED : SAMPLE_FAILED_BODY_GENERATED
          }
          onBack={() => {
            focusRegister.current = true
            save.backToForm()
          }}
          onSave={save.confirmSave}
          onDiscard={save.discardSave}
          onRetry={save.retryCheckpoint}
        />
        <ErrorSummary
          errors={summaryErrors}
          focusKey={failures}
          title={refusedShown ? refused?.title : undefined}
          description={
            refusedShown
              ? refusedSaveDescription(
                  earlier,
                  'sample',
                  (sample) => `sample ${sample.accessionNo}`,
                )
              : undefined
          }
        />
        <form noValidate onSubmit={onSubmit} className="flex flex-col gap-6">
          <fieldset disabled={save.locked} className="m-0 flex min-w-0 flex-col gap-6 border-0 p-0">
            <legend className="sr-only">Sample details</legend>
            <section aria-labelledby="sample-section" className="flex flex-col gap-4">
              <h2 id="sample-section" className="text-lg text-text">
                Sample
              </h2>
              <Field
                id={fieldIdFor('accessionNo')}
                label="Accession number"
                hint="From the sample label, NPHRL-YYMMDD-NNNN. Leave empty and the next number for that day will be used."
                error={errorFor('accessionNo')}
              >
                {(controlProps) => (
                  <Input
                    {...controlProps}
                    {...register('accessionNo')}
                    onInput={toUpper}
                    autoComplete="off"
                    spellCheck={false}
                    className="max-w-60"
                  />
                )}
              </Field>
              <FacilityField
                facilities={facilities}
                required={facilityRequired}
                error={errorFor('facilityCode')}
                registration={register('facilityCode')}
              />
              {/* Side-by-side fields keep fixed columns, so an error never moves them. */}
              <div className="grid grid-cols-[12rem_minmax(0,1fr)] gap-4">
                <Field
                  id={fieldIdFor('receivedDate')}
                  label="Date received"
                  hint={resolvedDate(receivedDate)}
                  error={errorFor('receivedDate')}
                  required
                >
                  {(controlProps) => (
                    <Input {...controlProps} {...register('receivedDate')} type="date" />
                  )}
                </Field>
                <Field
                  id={fieldIdFor('receivedTime')}
                  label="Time received (24-hour, Guyana time)"
                  hint="For example 14:30 or 1430."
                  error={errorFor('receivedTime')}
                  required
                >
                  {(controlProps) => (
                    <Input
                      {...controlProps}
                      {...register('receivedTime')}
                      inputMode="numeric"
                      autoComplete="off"
                      className="w-28"
                    />
                  )}
                </Field>
              </div>
              <div className="grid grid-cols-[12rem_minmax(0,1fr)] gap-4">
                <Field
                  id={fieldIdFor('collectedDate')}
                  label="Date collected"
                  hint={resolvedDate(collectedDate, 'Optional.')}
                  error={errorFor('collectedDate')}
                >
                  {(controlProps) => (
                    <Input {...controlProps} {...register('collectedDate')} type="date" />
                  )}
                </Field>
                <Field
                  id={fieldIdFor('collectedTime')}
                  label="Time collected (24-hour, Guyana time)"
                  hint="Optional. For example 08:15."
                  error={errorFor('collectedTime')}
                >
                  {(controlProps) => (
                    <Input
                      {...controlProps}
                      {...register('collectedTime')}
                      inputMode="numeric"
                      autoComplete="off"
                      className="w-28"
                    />
                  )}
                </Field>
              </div>
              <Field
                id={fieldIdFor('priority')}
                label="Priority"
                error={errorFor('priority')}
                required
                group
              >
                {(controlProps) => (
                  <RadioGroup>
                    {PRIORITIES.map((option, index) => (
                      <RadioGroupItem
                        key={option.value}
                        id={index === 0 ? controlProps.id : `${controlProps.id}-${index}`}
                        aria-invalid={controlProps['aria-invalid']}
                        {...register('priority')}
                        value={option.value}
                        label={option.label}
                      />
                    ))}
                  </RadioGroup>
                )}
              </Field>
            </section>

            <section aria-labelledby="patient-section" className="flex flex-col gap-4">
              <h2 id="patient-section" className="text-lg text-text">
                Patient
              </h2>
              <Field
                id={fieldIdFor('patientCode')}
                label="Patient code"
                hint={
                  <>
                    Leave empty for a new patient; a code will be created. For a returning patient,
                    enter their code, for example{' '}
                    {/* The example code never breaks at its hyphen (S3.6). */}
                    <span className="whitespace-nowrap" data-slot="patient-code-example">
                      P-7F3K9Q
                    </span>
                    . Never a name.
                  </>
                }
                error={errorFor('patientCode')}
              >
                {(controlProps) => (
                  <Input
                    {...controlProps}
                    {...register('patientCode')}
                    onInput={toUpper}
                    autoComplete="off"
                    spellCheck={false}
                    className="max-w-60"
                  />
                )}
              </Field>
              <Field
                id={fieldIdFor('sex')}
                label="Sex"
                hint="Used to choose the reference range."
                error={errorFor('sex')}
                required
                group
              >
                {(controlProps) => (
                  <RadioGroup>
                    {SEX_OPTIONS.map((option, index) => (
                      <RadioGroupItem
                        key={option.value}
                        id={index === 0 ? controlProps.id : `${controlProps.id}-${index}`}
                        aria-invalid={controlProps['aria-invalid']}
                        {...register('sex')}
                        value={option.value}
                        label={option.label}
                      />
                    ))}
                  </RadioGroup>
                )}
              </Field>
              <Field
                id={fieldIdFor('ageBand')}
                label="Age band"
                error={errorFor('ageBand')}
                required
              >
                {(controlProps) => (
                  <Select {...controlProps} {...register('ageBand')} className="max-w-60">
                    <option value="">Choose the age band</option>
                    {AGE_BANDS.map((band) => (
                      <option key={band.value} value={band.value}>
                        {band.label}
                      </option>
                    ))}
                  </Select>
                )}
              </Field>
              <Field
                id={fieldIdFor('region')}
                label="Region"
                hint="Guyana administrative region of the patient. Press Enter to register the sample."
                error={errorFor('region')}
                required
              >
                {(controlProps) => (
                  <Select
                    {...controlProps}
                    {...register('region')}
                    onKeyDown={submitOnEnter}
                    className="max-w-60"
                  >
                    <option value="">Choose the region</option>
                    {REGIONS.map((region) => (
                      <option key={region.value} value={region.value}>
                        {region.label}
                      </option>
                    ))}
                  </Select>
                )}
              </Field>
            </section>
          </fieldset>
          {/* Kept in view at the bottom of the page while the form scrolls (1366×768). */}
          <div
            data-slot="form-actions"
            className="sticky -bottom-6 z-10 -mx-1 flex flex-col gap-1 border-t border-border bg-surface px-1 pt-3 pb-6"
          >
            <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
              <Button ref={registerButton} type="submit" disabled={save.locked}>
                Register sample
              </Button>
              {/* Always in the page, so the line is announced when it appears (UI review S3). */}
              <p role="status" data-slot="already-registered" className="text-sm text-text">
                {pressedAgain && registered
                  ? `${registered.accessionNo} is registered. Fill in the form to register another sample.`
                  : ''}
              </p>
            </div>
            <SaveStatus state={statusLine(save.view, notSaved)} announce={!pressRefused} />
          </div>
        </form>
      </div>
    </>
  )
}

/** The registered sample's patient, time received and facility ("not recorded" when none). */
function SampleDetails({ sample }: { sample: Sample }) {
  return (
    <>
      <p>
        Patient {sample.patientCode}, received {formatDateTime(sample.receivedAt)}.
      </p>
      <p>{sampleFacilityLine(sample.facility)}</p>
    </>
  )
}

interface EnterResultLinkProps {
  owner: string
  department: string
  sample: Sample
}

/** Opens the result form with this sample's accession number (handed over in memory). */
function EnterResultLink({ owner, department, sample }: EnterResultLinkProps) {
  return (
    <Link
      to="/d/$dept/results/new"
      params={{ dept: department }}
      onClick={() => setHandoff(owner, department, sample.accessionNo)}
      className="font-semibold text-primary underline underline-offset-2 hover:no-underline"
    >
      Enter a result for {sample.accessionNo}
    </Link>
  )
}
