import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { DepartmentSummary, Me } from '@/api/auth'
import {
  entryKeys,
  useDepartmentTests,
  useFormSchema,
  type EnterResultRequest,
  type Result,
} from '@/api/entry'
import { describeApiError, isApiError, MESSAGES } from '@/api/problem'
import { problemFieldErrors } from '@/components/form/fieldErrors'
import { Field } from '@/components/form/Field'
import { fieldIdFor } from '@/components/form/fieldErrors'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Select } from '@/components/ui/select'
import { EarlierOutcomes } from '@/features/forms/EarlierOutcomes'
import { notSavedEarlierTitle, savedEarlierTitle } from '@/features/forms/earlierOutcomeText'
import { useSaveRefresh } from '@/features/dashboard/saveRefresh'
import { clearHandoff, peekHandoff, setHandoff } from '@/features/forms/entryMemory'
import { buildFormModel, type FormModel } from '@/features/forms/formModel'
import { saveApi } from '@/features/forms/saveApi'
import {
  CHECKPOINT_WORDS,
  RESULT_FAILED_BODY,
  SAME_SAMPLE_AND_TEST,
} from '@/features/forms/checkpointText'
import { scrollPageToTop } from '@/features/forms/pageTop'
import {
  alreadyRecordedMessage,
  checkpointFacts,
  isRefusedByEarlierSave,
  isResultAlreadyRecorded,
  refusedReason,
  type CheckpointFacts,
} from '@/features/forms/saveErrors'
import { SaveCheckpoint } from '@/features/forms/SaveCheckpoint'
import { SaveProgressNotice } from '@/features/forms/SaveProgressNotice'
import { useSaveFlow } from '@/features/forms/useSaveFlow'
import { useFormModels } from '@/features/results/useFormModels'
import { PageLoading } from '@/features/shell/PageLoading'

import {
  ResultForm,
  type ResultFormHandle,
  type ResultSave,
  type ResultSnapshot,
} from './ResultForm'
import { resultText } from './resultDisplay'
import { SavedResultNotice } from './SavedResultNotice'

interface ResultEntryPageProps {
  department: DepartmentSummary
  me: Me
  /** The test code from the URL (`?test=`). */
  test?: string
  onTestChange: (test: string | undefined) => void
}

/**
 * Why a save was refused, for the page-level notice: the server's own reason
 * when it gave one for the whole save, otherwise a plain line (the field
 * errors belong to a form that is no longer shown).
 */
function pageRejectionReason(
  error: unknown,
  testName: string | null,
  checkpoint: CheckpointFacts | undefined,
): string {
  if (isRefusedByEarlierSave(error)) return refusedReason(error)
  // After a check (Amendment 8) the server's "Check the accession number and test" would blame
  // correct input: the page words it as the form does.
  if (testName && checkpoint && isResultAlreadyRecorded(error)) {
    return alreadyRecordedMessage(testName, checkpoint)
  }
  if (!isApiError(error)) return describeApiError(error).errors[0]?.message ?? MESSAGES.unexpected
  const listed = problemFieldErrors(error.problem)
  const general = listed.find((item) => item.field === null)?.message
  if (general && error.status !== 400) return general
  return 'Some values were not accepted. Enter the result again.'
}

/** A form the screen cannot show safely: a plain line, never the schema's details (S3b.4 privacy review). */
const FORM_UNAVAILABLE =
  'This form cannot be shown. Record the result on paper and tell the Lab Head.'

/**
 * `/d/$dept/results/new` (plan S1.13, S1.13b): choose a test, then enter the
 * result on the form generated from its JSON Schema and layout. The page owns
 * the department's save flow: the recovery gate runs as soon as the page
 * opens (before any test is chosen) and settles this user's earlier saves;
 * the form stays locked, and the test cannot be changed, until it has. A save
 * still held in memory reopens on its own test, locked, and is retried.
 */
export function ResultEntryPage({ department, me, test, onTestChange }: ResultEntryPageProps) {
  const queryClient = useQueryClient()
  const { track: followSave } = useSaveRefresh()
  const formHandle = useRef<ResultFormHandle>(null)
  // The form instance whose save is running: only it receives the outcome.
  const submittedBy = useRef<string | null>(null)
  const restores = useRef(0)
  const testSelect = useRef<HTMLSelectElement>(null)
  const [restored, setRestored] = useState<ResultSnapshot | null>(null)
  const [restoreCount, setRestoreCount] = useState(0)
  const [keptTest, setKeptTest] = useState<string | undefined>(undefined)
  // The result just saved (shown by the page, so it is never lost while the form remounts).
  const [liveSaved, setLiveSaved] = useState<Result | null>(null)
  const liveSavedRef = useRef<HTMLDivElement>(null)
  // A refusal whose form is gone or not the one shown: the page shows it.
  const [pageRejection, setPageRejection] = useState<{
    subject: string | null
    error: unknown
    /**
     * The save followed a check (Amendment 8): only what the words need, never the listed
     * records (M1-U2d privacy review, L1).
     */
    checkpoint?: CheckpointFacts
  } | null>(null)
  // The accession number kept when the test changes ("Enter another test for NPHRL-…").
  const [carriedAccession, setCarriedAccession] = useState<string | null>(null)
  // The accession number handed over from sample registration: memory only, used once.
  const [handedOver, setHandedOver] = useState(() => peekHandoff(me.username, department.code))
  useEffect(() => {
    if (handedOver) clearHandoff()
  }, [handedOver])

  /**
   * The sample and test of the last press of Save, for the check's facts and for
   * the words of a refusal the page shows itself (Amendment 8). Nothing else of
   * the entry is kept here; the form shows the same values.
   */
  const [pressed, setPressed] = useState<{ accessionNo: string; test: string } | null>(null)
  // "Already entered, discard this one": the notice that says nothing was saved takes focus.
  const [discarded, setDiscarded] = useState(0)
  const discardedRef = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    if (discarded === 0) return
    scrollPageToTop()
    discardedRef.current?.focus({ preventScroll: true })
  }, [discarded])

  const api = useMemo(() => saveApi.result(department.code), [department.code])
  const save = useSaveFlow<EnterResultRequest, ResultSnapshot, Result>({
    owner: me.username,
    kind: 'result',
    department: department.code,
    // Amendment 8 (M1.6d): after an earlier result save that was not made, the next press asks first.
    checkpoint: true,
    api,
    // A fact the client can state: the same sample and test as a listed result.
    sameEntry: (body, result) =>
      body.accessionNo === result.accessionNo && body.test === result.test,
    onDiscarded: () => {
      // Nothing was sent: the form is emptied as after a save, and a notice says so.
      setHandedOver(null)
      setLiveSaved(null)
      setPageRejection(null)
      setRestored(null)
      setPressed(null)
      const handle = formHandle.current
      if (handle && handle.origin === submittedBy.current) handle.discarded()
      setDiscarded((count) => count + 1)
    },
    onRestore: (snapshot) => {
      restores.current += 1
      // The kept save now belongs to the form that shows it again.
      submittedBy.current = `${snapshot.test}|${restores.current}`
      setRestored(snapshot)
      setRestoreCount(restores.current)
      setKeptTest(snapshot.test)
    },
    onSaved: (result, earlier, refused) => {
      void queryClient.invalidateQueries({ queryKey: entryKeys.results(department.code) })
      // The dashboard's figures follow once the rollup includes this save (S2.4b, S2.8b).
      if (result?.eventId) followSave(result.eventId)
      if (earlier) {
        // Its accession number goes back into the memory-only handoff, unless this form is
        // still working on its own sample (its press of Save was refused).
        if (result && !refused) setHandoff(me.username, department.code, result.accessionNo)
        return
      }
      setHandedOver(null)
      setLiveSaved(result)
      // A form shown later starts empty; the one shown now is emptied for the next sample.
      setRestored(null)
      const handle = formHandle.current
      if (handle && handle.origin === submittedBy.current) handle.saved()
    },
    onNotSaved: (error, subject, afterCheckpoint) => {
      const handle = formHandle.current
      // Field errors go only to the form that made the save.
      if (handle && handle.origin === submittedBy.current) {
        handle.notSaved(error, subject, afterCheckpoint)
      } else {
        setPageRejection({
          subject,
          error,
          ...(afterCheckpoint ? { checkpoint: checkpointFacts(afterCheckpoint) } : {}),
        })
      }
    },
  })

  const { dismiss: dismissSave } = save
  const dismiss = useCallback(() => {
    setDiscarded(0)
    dismissSave()
  }, [dismissSave])

  const formSave = useMemo(
    () => ({
      ...save,
      submit: (...[body, snapshot, subject, origin]: Parameters<ResultSave['submit']>) => {
        setLiveSaved(null)
        setPageRejection(null)
        setDiscarded(0)
        setPressed({ accessionNo: body.accessionNo, test: body.test })
        submittedBy.current = origin
        save.submit(body, snapshot, subject)
      },
      // Typing the next entry clears the notice of a discard, as it clears "Saved".
      dismiss,
    }),
    [save, dismiss],
  )

  /**
   * Save pressed again on the untouched form after a live save (S2.16): the
   * result just saved takes focus, and the form says it is saved.
   */
  const pressAgain = (): string | null => {
    const notice = liveSavedRef.current
    if (!liveSaved || !notice) return null
    notice.focus()
    return `${liveSaved.testName} for ${liveSaved.accessionNo} is saved. Fill in the form to enter another result.`
  }

  const selected = keptTest ?? test
  useEffect(() => {
    if (keptTest && keptTest !== test) onTestChange(keptTest)
  }, [keptTest, test, onTestChange])

  const tests = useDepartmentTests(department.code)
  const formQuery = useFormSchema(department.code, selected)
  // In the list of tests in use; or, with a list older than the form, a test its form says is in use.
  const testDefinition =
    tests.data?.find((candidate) => candidate.code === selected) ??
    (formQuery.data && formQuery.data.test.code === selected && !formQuery.data.test.retired
      ? formQuery.data.test
      : undefined)

  const model = useMemo((): FormModel | 'invalid' | null => {
    if (!formQuery.data) return null
    try {
      return buildFormModel(formQuery.data.schema, formQuery.data.ui)
    } catch {
      return 'invalid'
    }
  }, [formQuery.data])

  /*
   * The saved results' own forms, so a notice keeps its words ("Positive",
   * "optical density 1.250") after another test is chosen (S2.15b UI review):
   * never the form on screen, which may be another test's. Cached, as each
   * was just loaded to enter the result.
   */
  const savedTests = useMemo(
    () =>
      [
        ...new Set([
          ...(liveSaved ? [liveSaved.test] : []),
          ...save.view.earlier.flatMap((outcome) =>
            outcome.status === 'saved' && outcome.data ? [outcome.data.test] : [],
          ),
          // The results the check lists (Amendment 8), in their own forms' words too.
          ...(save.view.checkpoint?.saves ?? []).flatMap((listed) =>
            listed.record ? [listed.record.test] : [],
          ),
        ]),
      ].sort(),
    [liveSaved, save.view.earlier, save.view.checkpoint],
  )
  const savedForms = useFormModels(department.code, savedTests)
  const savedDecimals = (code: string) =>
    (tests.data?.find((candidate) => candidate.code === code) ?? savedForms.definitions.get(code))
      ?.displayDecimals ?? null

  /** "Enter another test for NPHRL-…": keep the accession number, choose the test. */
  const anotherTest = (accessionNo: string) => {
    setCarriedAccession(accessionNo)
    setKeptTest(undefined)
    focusedTestSelect.current = false
    onTestChange(undefined)
    testSelect.current?.focus()
  }

  const formShown =
    !!selected && !!testDefinition && formQuery.isSuccess && model !== null && model !== 'invalid'
  const testField = tests.isSuccess ? (
    <Field
      id={fieldIdFor('test')}
      label="Test"
      hint={selected ? undefined : 'Choose a test to show its result form.'}
      required
    >
      {(control) => (
        <Select
          {...control}
          ref={testSelect}
          name="test"
          className={formShown ? undefined : 'max-w-80'}
          value={selected ?? ''}
          disabled={save.locked}
          onChange={(event) => {
            // Keep the accession number: another test for the same sample.
            if (formHandle.current) setCarriedAccession(formHandle.current.accession() || null)
            setKeptTest(undefined)
            onTestChange(event.target.value || undefined)
          }}
        >
          <option value="">Choose a test</option>
          {tests.data.map((candidate) => (
            <option key={candidate.code} value={candidate.code}>
              {candidate.name}
            </option>
          ))}
        </Select>
      )}
    </Field>
  ) : null

  // With no test chosen yet, the test list is the first field: focus it once it unlocks.
  const focusedTestSelect = useRef(false)
  useEffect(() => {
    if (selected || save.locked || !tests.isSuccess || focusedTestSelect.current) return
    if (save.view.earlier.length > 0) return
    focusedTestSelect.current = true
    testSelect.current?.focus()
  }, [selected, save.locked, tests.isSuccess, save.view.earlier.length])

  // A press of Save was refused: the summary on the form reads these outcomes out, and this
  // form's values stay with its own sample, so the notices are neither live nor actionable.
  const refused = save.view.refused
  const noticeRole = refused ? undefined : 'status'

  return (
    <>
      <title>{`Enter result – ${department.name} – NPHRL Lab Data Platform`}</title>
      <PageHeader
        title="Enter result"
        description={`Enter a result for a sample registered in ${department.name}.`}
      />
      <div className="flex max-w-(--form-max-width) flex-col gap-6">
        <EarlierOutcomes count={save.view.earlier.length} quiet={refused}>
          {save.view.earlier.map((outcome) =>
            outcome.status === 'saved' ? (
              outcome.data ? (
                <SavedResultNotice
                  key={outcome.key}
                  result={outcome.data}
                  model={savedForms.byTest.get(outcome.data.test) ?? null}
                  decimals={savedDecimals(outcome.data.test)}
                  earlier
                  role={noticeRole}
                  action={
                    refused ? undefined : (
                      <Button
                        type="button"
                        variant="secondary"
                        onClick={() => anotherTest(outcome.data!.accessionNo)}
                      >
                        Enter another test for {outcome.data.accessionNo}
                      </Button>
                    )
                  }
                />
              ) : (
                <Alert
                  key={outcome.key}
                  variant="success"
                  role={noticeRole}
                  title={savedEarlierTitle('result', null)}
                />
              )
            ) : (
              <Alert
                key={outcome.key}
                variant="info"
                role={noticeRole}
                title={notSavedEarlierTitle(outcome, 'result', refused)}
              />
            ),
          )}
        </EarlierOutcomes>
        {liveSaved && save.view.phase !== 'saving' ? (
          <div
            ref={liveSavedRef}
            tabIndex={-1}
            role="group"
            aria-label="Saved result"
            // A ring on any focus: pressing Save with the mouse moves focus here too, where
            // :focus-visible does not match (S2.16 browser review S4).
            className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
          >
            <SavedResultNotice
              result={liveSaved}
              model={savedForms.byTest.get(liveSaved.test) ?? null}
              decimals={savedDecimals(liveSaved.test)}
              action={
                <Button
                  type="button"
                  variant="secondary"
                  onClick={() => anotherTest(liveSaved.accessionNo)}
                >
                  Enter another test for {liveSaved.accessionNo}
                </Button>
              }
            />
          </div>
        ) : null}
        {pageRejection ? (
          <Alert
            variant="error"
            role="alert"
            aria-label={
              pageRejection.subject ? `Not saved (${pageRejection.subject})` : 'Not saved'
            }
            title={pageRejection.subject ? `Not saved (${pageRejection.subject})` : 'Not saved'}
          >
            <p>
              {pageRejectionReason(
                pageRejection.error,
                // The test pressed here; for a save resumed after a return, the restored one.
                tests.data?.find((candidate) => candidate.code === (pressed?.test ?? selected))
                  ?.name ?? null,
                pageRejection.checkpoint,
              )}
            </p>
          </Alert>
        ) : null}
        {discarded > 0 && !save.locked ? (
          <div
            ref={discardedRef}
            tabIndex={-1}
            role="status"
            data-slot="save-discarded"
            className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
          >
            <Alert variant="info" title={CHECKPOINT_WORDS.result.discarded} />
          </div>
        ) : null}
        <SaveProgressNotice
          view={save.view}
          onRetry={save.retryNow}
          onCancelEarlier={save.cancelEarlier}
        />
        <SaveCheckpoint
          view={save.view}
          kind="result"
          department={department.name}
          describe={(result) => {
            const text = resultText(
              result,
              savedForms.byTest.get(result.test) ?? null,
              savedDecimals(result.test),
            )
            const subject = `${result.testName} for ${result.accessionNo}`
            return text ? `${subject}: ${text}.` : `${subject}.`
          }}
          fact={(result) =>
            pressed && result.accessionNo === pressed.accessionNo && result.test === pressed.test
              ? SAME_SAMPLE_AND_TEST
              : null
          }
          failureBody={RESULT_FAILED_BODY}
          onBack={() => {
            save.backToForm()
            formHandle.current?.focusSave()
          }}
          onSave={save.confirmSave}
          onDiscard={save.discardSave}
          onRetry={save.retryCheckpoint}
        />
        {tests.isPending ? (
          <PageLoading />
        ) : tests.isError ? (
          <div className="flex flex-col items-start gap-4">
            <Alert variant="error" role="alert" title="The list of tests could not be loaded.">
              <p>{describeApiError(tests.error).errors[0]?.message}</p>
            </Alert>
            <Button type="button" variant="secondary" onClick={() => void tests.refetch()}>
              Try again
            </Button>
          </div>
        ) : tests.data.length === 0 ? (
          // A department with no tests set up yet (Microbiology before its culture test, S3b.3).
          <Alert variant="info" title={`${department.name} has no tests set up yet.`}>
            <p>Results can be entered once its tests are configured.</p>
          </Alert>
        ) : formShown ? null : (
          testField
        )}

        {selected && tests.isSuccess && !testDefinition ? (
          // Not in the list of tests in use: a retired test (S2.15), whose form still names it, or
          // (only on the API's 404) a code the department never had. Any other failure of the
          // lookup is said as such, with a retry (Codex S2.15b round 1).
          formQuery.isPending ? (
            <PageLoading />
          ) : formQuery.data?.test.retired ? (
            <Alert variant="info" title="This test is no longer offered.">
              <p>
                Choose a test from the list to enter a result. Results entered earlier for{' '}
                {formQuery.data.test.name} stay in the{' '}
                <Link
                  to="/d/$dept/results"
                  params={{ dept: department.code }}
                  // This year: a retired test's results are older than the default 30 days.
                  search={{ test: formQuery.data.test.code, range: 'year' }}
                  className="text-primary underline underline-offset-2 hover:no-underline"
                >
                  results list
                </Link>
                .
              </p>
            </Alert>
          ) : isApiError(formQuery.error) && formQuery.error.status === 404 ? (
            <Alert
              variant="error"
              role="alert"
              title={`${department.name} has no test with that code. Choose a test from the list.`}
            />
          ) : formQuery.isError ? (
            <div className="flex flex-col items-start gap-4">
              <Alert variant="error" role="alert" title="This test could not be looked up.">
                <p>{describeApiError(formQuery.error).errors[0]?.message}</p>
              </Alert>
              <Button type="button" variant="secondary" onClick={() => void formQuery.refetch()}>
                Try again
              </Button>
            </div>
          ) : null
        ) : null}

        {selected && testDefinition ? (
          formQuery.isPending ? (
            <PageLoading />
          ) : formQuery.isError ? (
            <div className="flex flex-col items-start gap-4">
              <Alert
                variant="error"
                role="alert"
                title={`The ${testDefinition.name} form could not be loaded.`}
              >
                <p>{describeApiError(formQuery.error).errors[0]?.message}</p>
              </Alert>
              <Button type="button" variant="secondary" onClick={() => void formQuery.refetch()}>
                Try again
              </Button>
            </div>
          ) : model === 'invalid' || model === null ? (
            <Alert variant="info" role="status" title={FORM_UNAVAILABLE} />
          ) : (
            <ResultForm
              key={`${testDefinition.code}:${formQuery.data.version}:${restoreCount}`}
              ref={formHandle}
              department={department}
              owner={me.username}
              test={testDefinition}
              form={formQuery.data}
              model={model}
              save={formSave}
              restored={restored}
              initialAccession={restored ? null : (carriedAccession ?? handedOver)}
              autoFocus={save.view.earlier.length === 0}
              testField={testField}
              origin={`${testDefinition.code}|${restoreCount}`}
              onPressAgain={pressAgain}
            />
          )
        ) : null}
      </div>
    </>
  )
}
