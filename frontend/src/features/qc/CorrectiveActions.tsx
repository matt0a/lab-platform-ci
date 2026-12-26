import { useEffect, useMemo, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { zodResolver } from '@hookform/resolvers/zod'
import { useQueryClient } from '@tanstack/react-query'
import { useForm } from 'react-hook-form'

import type { DepartmentSummary, Me } from '@/api/auth'
import { useDepartmentTests } from '@/api/entry'
import { qcKeys, type CorrectiveActionBody, type QcCorrectiveAction, type QcRun } from '@/api/qc'
import type { FieldError } from '@/components/form/fieldErrors'
import type { SaveState } from '@/components/form/SaveStatus'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import {
  CHECKPOINT_WORDS,
  CORRECTIVE_ACTION_FAILED_BODY,
  SAME_RUN,
} from '@/features/forms/checkpointText'
import { EarlierOutcomes } from '@/features/forms/EarlierOutcomes'
import { notSavedEarlierTitle, savedEarlierTitle } from '@/features/forms/earlierOutcomeText'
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
import { formatDateTime, formatTime } from '@/lib/format'

import { CorrectiveActionDialog } from './CorrectiveActionDialog'
import { testNameInSentence } from './qcDisplay'
import {
  correctiveActionRejection,
  correctiveActionSchema,
  correctiveActionSubject,
  isReviewNotOpen,
  runName,
  runNameInSentence,
  type CorrectiveActionSnapshot,
  type CorrectiveActionValues,
} from './correctiveActionForm'

/** What the runs list needs from the corrective actions of a lab head. */
export interface CorrectiveActionControl {
  /** Above the list: earlier outcomes, the action just recorded, a save still unresolved. */
  notices: ReactNode
  /** The "Record corrective action" button of a run whose review is open. */
  renderAction: (run: QcRun) => ReactNode
}

interface CorrectiveActionsProps {
  department: DepartmentSummary
  me: Me
  children: (control: CorrectiveActionControl) => ReactNode
}

const FIX_PROBLEMS = 'fix the problems listed at the top of the form.'

interface Target {
  run: QcRun
  name: string
}

/** The "Record corrective action" button of a run (its row's), by run id. */
const ACTION_RUN = 'data-action-run'

/**
 * Focus may be moved: it is on the page itself, in the "Save status unknown"
 * notice that goes once the save is settled (S2.16 review), or on the
 * submitted run's own "Record corrective action" button, which goes once the
 * list shows the run closed (S2.16 browser review B2). Anywhere else, the
 * person is working there and keeps their place.
 */
function focusIsFree(runId: string | null): boolean {
  const active = document.activeElement
  return (
    active === null ||
    active === document.body ||
    active.closest('[data-slot="save-unknown"]') !== null ||
    (runId !== null && active.closest(`[${ACTION_RUN}="${runId}"]`) !== null)
  )
}

/** Focus is on the page itself. */
function focusOnPage(): boolean {
  const active = document.activeElement
  return active === null || active === document.body
}

/**
 * Why the last press was not saved; `subject` names the action only when the
 * server refused it, never for a problem found in the browser (S2.9b UI review,
 * round 2).
 */
interface NotSaved {
  reason: string
  subject: string | null
}

function statusLine(view: SaveView<QcCorrectiveAction>, notSaved: NotSaved | null): SaveState {
  if (view.phase === 'saving') return { status: 'saving' }
  if (notSaved) {
    return { status: 'not-saved', reason: notSaved.reason, subject: notSaved.subject ?? undefined }
  }
  return { status: 'idle' }
}

/**
 * Corrective actions on the QC runs list (plan S2.9b), for users with
 * QC_CORRECTIVE_ACTION in the department (lab heads): a "Record corrective
 * action" button on each run whose review is open, and the dialog it opens.
 * Saves follow S1.13b: a server-issued key per save, the recovery gate
 * before the first one (earlier outcomes shown above the list), and the
 * three outcomes. Saved closes the dialog, says so above the list and
 * refreshes the list, where the run's review now reads Closed.
 */
export function CorrectiveActions({ department, me, children }: CorrectiveActionsProps) {
  const code = department.code
  const queryClient = useQueryClient()
  const tests = useDepartmentTests(code).data
  const testName = (test: string) =>
    tests?.find((candidate) => candidate.code === test)?.name ?? test
  const api = useMemo(() => saveApi.qcCorrectiveAction(code), [code])
  const [target, setTarget] = useState<Target | null>(null)
  // Whether the dialog is open when a save's outcome arrives (outside React's render).
  const dialogOpen = useRef(false)
  useEffect(() => {
    dialogOpen.current = target !== null
  }, [target])
  /** The action just recorded: its run and when (a past event; the list shows the review now). */
  const [recorded, setRecorded] = useState<{ name: string; at: string | null } | null>(null)
  const recordedRef = useRef<HTMLDivElement>(null)
  // Recorded while the dialog was open: its closing moves focus to the notice.
  const focusRecorded = useRef(false)
  // Recorded while the dialog was already closed (an unknown save resolved later): nothing
  // closes, so the notice takes focus itself (S2.16, UI review S2.9b round 3), but only when
  // focus is free: on the page itself, or in the "Save status unknown" notice that is about to
  // go. Someone working elsewhere on the page keeps their place; the notice is a status region.
  const [recordedFocus, setRecordedFocus] = useState<{ runId: string | null } | null>(null)
  /**
   * Backstop (S2.16 browser review B2): until the list shows the recorded run closed (its button
   * gone), if the element that held focus when the save settled is removed and focus falls to
   * the page, the notice takes it. Focus put on the page on purpose (a click on the background)
   * is left there (S2.16 code review round 2).
   */
  const [backstop, setBackstop] = useState<{ runId: string; holder: Element } | null>(null)
  const opener = useRef<HTMLElement | null>(null)
  /**
   * The submission whose outcome is not yet known. Until it is, its dialog is the only one that
   * opens (the other runs' buttons are disabled), and a "Not saved" puts its own text and errors
   * back in its own run's dialog, never another run's (Codex S2.9b round 1).
   */
  const [pending, setPending] = useState<CorrectiveActionSnapshot | null>(null)
  const submitted = useRef<CorrectiveActionSnapshot | null>(null)
  const track = (snapshot: CorrectiveActionSnapshot | null) => {
    submitted.current = snapshot
    setPending(snapshot)
  }
  const [serverErrors, setServerErrors] = useState<FieldError[]>([])
  const [refused, setRefused] = useState<{ title: string; errors: FieldError[] } | null>(null)
  const [failures, setFailures] = useState(0)
  const [notSaved, setNotSaved] = useState<NotSaved | null>(null)
  /** The server said the run's review is no longer open: nothing left to record here. */
  const [closedElsewhere, setClosedElsewhere] = useState(false)
  /**
   * "Already recorded, discard this one" (Amendment 8): the notice above the list that says
   * nothing was saved; the dialog's closing moves focus to it.
   */
  const [discarded, setDiscarded] = useState(0)
  const discardedRef = useRef<HTMLDivElement>(null)
  const focusDiscarded = useRef(false)

  const form = useForm<CorrectiveActionValues>({
    resolver: zodResolver(correctiveActionSchema),
    defaultValues: { action: '' },
    shouldFocusError: false,
  })

  const refreshRuns = () => void queryClient.invalidateQueries({ queryKey: qcKeys.all(code) })

  const save = useSaveFlow<CorrectiveActionBody, CorrectiveActionSnapshot, QcCorrectiveAction>({
    owner: me.username,
    kind: 'qc_corrective_action',
    department: code,
    // Amendment 8 (M1.6e): after an earlier corrective action that was not recorded, the next press
    // asks first.
    checkpoint: true,
    api,
    // A fact the client can state: a listed action is for the same run as this one.
    sameEntry: (body, action) => body.runId === action.runId,
    onDiscarded: () => {
      // Nothing was sent: the dialog closes, the text goes, and the notice above the list takes the
      // focus (Amendment 8, "Where it is shown").
      track(null)
      setRecorded(null)
      setServerErrors([])
      setRefused(null)
      setNotSaved(null)
      setClosedElsewhere(false)
      focusDiscarded.current = true
      setDiscarded((count) => count + 1)
      setTarget(null)
      form.reset({ action: '' })
    },
    onRestore: (snapshot, settled) => {
      // A save still being tried is pending again: only its dialog opens until its outcome is
      // known. One that has already ended unsaved only gives its text back: nothing is pending,
      // so its dialog can be closed and another run's opened (M1-U2b review round 1, finding 1).
      if (!settled) track(snapshot)
      setTarget({ run: snapshot.run, name: snapshot.runName })
      form.reset(snapshot.values)
    },
    onSaved: (action, earlier) => {
      refreshRuns()
      if (earlier) return
      const last = submitted.current
      track(null)
      setRecorded(last ? { name: last.runName, at: action?.recordedAt ?? null } : null)
      setServerErrors([])
      setNotSaved(null)
      if (dialogOpen.current) {
        focusRecorded.current = true
      } else {
        const runId = last?.run.id ?? null
        if (focusIsFree(runId)) setRecordedFocus({ runId })
        if (runId !== null) {
          setBackstop({ runId, holder: document.activeElement ?? document.body })
        }
      }
      setTarget(null)
      form.reset({ action: '' })
    },
    onNotSaved: (error, subject) => {
      // A run closed meanwhile (409 "Review not open") no longer offers the button.
      refreshRuns()
      const found = correctiveActionRejection(error)
      setClosedElsewhere(isReviewNotOpen(error))
      setServerErrors(found)
      setRefused(
        isRefusedByEarlierSave(error) && subject
          ? { title: `Not saved (${subject})`, errors: found }
          : null,
      )
      setNotSaved({ reason: notSavedReason(found), subject })
      setFailures((count) => count + 1)
      // Back in the submitted run's own dialog, with its own text (open again if it was closed).
      const last = submitted.current
      track(null)
      if (last) {
        setTarget({ run: last.run, name: last.runName })
        form.reset(last.values)
      }
    },
  })

  useEffect(() => {
    // By now the unknown-save notice has gone, and with it any focus it held (to the page).
    // Focus scrolls the notice into view.
    if (recordedFocus && focusIsFree(recordedFocus.runId)) recordedRef.current?.focus()
  }, [recordedFocus])

  useEffect(() => {
    if (backstop === null) return
    const { runId, holder } = backstop
    let done = false
    const stop = () => {
      if (done) return
      done = true
      observer.disconnect()
      clearTimeout(timer)
      setBackstop(null)
    }
    const observer = new MutationObserver(() => {
      if (done) return
      // Focus lost with its element (never focus put on the page on purpose) goes to the notice,
      // also when the run's button goes in the same change (the list read again may drop the
      // whole run). Once moved, the backstop's job is done: a later click on the page
      // background is left alone (S2.16 code review round 3).
      // Its element gone, the backstop's job is over whichever way focus went (confirm round).
      if (!holder.isConnected) {
        if (focusOnPage()) recordedRef.current?.focus()
        stop()
        return
      }
      // The list now shows the run closed: nothing more is about to go.
      if (!document.querySelector(`[${ACTION_RUN}="${runId}"]`)) stop()
    })
    observer.observe(document.body, { childList: true, subtree: true })
    // A run reopened meanwhile keeps its button, or the list is not read again: stop anyway.
    const timer = setTimeout(stop, 15_000)
    return () => {
      done = true
      observer.disconnect()
      clearTimeout(timer)
    }
  }, [backstop])

  // The "Not saved…" line clears as soon as the text is changed again.
  const { subscribe } = form
  const { dismiss } = save
  useEffect(
    () =>
      subscribe({
        formState: { values: true },
        callback: ({ name }) => {
          if (!name) return
          setNotSaved(null)
          dismiss()
        },
      }),
    [subscribe, dismiss],
  )

  const open = (run: QcRun, button: HTMLElement) => {
    // The dialog has no Radix trigger (one dialog for every row): focus returns here on close.
    if (pending) {
      // Only the run being saved: its dialog again, as it was (text, progress, errors).
      if (pending.run.id !== run.id) return
      opener.current = button
      setTarget({ run: pending.run, name: pending.runName })
      return
    }
    opener.current = button
    setBackstop(null)
    setTarget({ run, name: runName(testName(run.test), run) })
    setClosedElsewhere(false)
    setRecorded(null)
    setDiscarded(0)
    setServerErrors([])
    setRefused(null)
    setNotSaved(null)
    form.reset({ action: '' })
    save.dismiss()
  }

  /*
   * The recovery has waited for an earlier save (M1.5d) and has not ended since: its checking
   * line is shown above the list while the final abandon runs (Codex M1-U2b round 2), never the
   * checking of an ordinary page open. Derived from the phase as it changes.
   */
  const [afterWait, setAfterWait] = useState(false)
  const phase = save.view.phase
  const stillAfterWait =
    phase === 'waiting' || ((phase === 'checking' || phase === 'unknown') && afterWait)
  if (stillAfterWait !== afterWait) setAfterWait(stillAfterWait)

  const clientError = form.formState.errors.action?.message
  const errors: FieldError[] = clientError
    ? [{ field: 'action', message: clientError }]
    : serverErrors
  const refusedShown = refused?.errors === errors
  const earlier = save.view.earlier
  const pressRefused = save.view.refused

  /*
   * Outcomes of earlier saves that arrived while the dialog was open (UI review of 8 Dec,
   * blocking 2): a wait that ended with the dialog open, or a settled save whose text the dialog
   * gives back. The list above is behind the modal, so the dialog says them too, and on closing
   * focus goes to them above the list. Derived from the outcomes as they change.
   */
  const earlierKeys = earlier.map((outcome) => outcome.key).join(' ')
  const [knownKeys, setKnownKeys] = useState('')
  const [unseen, setUnseen] = useState<readonly string[]>([])
  if (earlierKeys !== knownKeys) {
    const known = new Set(knownKeys.split(' '))
    const current = new Set(earlier.map((outcome) => outcome.key))
    const added =
      target !== null
        ? earlier.filter((outcome) => !known.has(outcome.key)).map((outcome) => outcome.key)
        : []
    setKnownKeys(earlierKeys)
    setUnseen([...unseen.filter((key) => current.has(key)), ...added])
  }
  /** "For a glucose run, recorded 18 Nov 2026, 12:00. This closed the run’s review." */
  const savedDetail = (action: QcCorrectiveAction | null) =>
    action
      ? `For a ${testNameInSentence(testName(action.test))} run, recorded ${formatDateTime(action.recordedAt)}. This closed the run’s review.`
      : null
  // Not while a refused press is reported: its summary in the dialog describes them already.
  const dialogOutcome =
    !pressRefused && unseen.length > 0
      ? earlier
          .filter((outcome) => unseen.includes(outcome.key))
          .map((outcome) => ({
            key: outcome.key,
            text:
              outcome.status === 'saved'
                ? [`${savedEarlierTitle('qc_corrective_action', null)}.`, savedDetail(outcome.data)]
                    .filter(Boolean)
                    .join(' ')
                : notSavedEarlierTitle(outcome, 'qc_corrective_action', false),
          }))
      : []

  const onSubmit = (event: FormEvent<HTMLFormElement>) => {
    if (save.locked || !target) {
      event.preventDefault()
      return
    }
    const current = target
    void form.handleSubmit(
      (values) => {
        setServerErrors([])
        setNotSaved(null)
        setDiscarded(0)
        const snapshot: CorrectiveActionSnapshot = {
          run: current.run,
          runName: current.name,
          values: form.getValues(),
        }
        track(snapshot)
        save.submit(
          { runId: current.run.id, request: { action: values.action.trim() } },
          snapshot,
          correctiveActionSubject(current.name),
        )
      },
      () => {
        setServerErrors([])
        setNotSaved({ reason: FIX_PROBLEMS, subject: null })
        setFailures((count) => count + 1)
      },
    )(event)
  }

  const noticeRole = pressRefused ? undefined : 'status'
  const notices = (
    <>
      <EarlierOutcomes count={earlier.length} quiet={pressRefused || target !== null}>
        {earlier.map((outcome) =>
          outcome.status === 'saved' ? (
            <Alert
              key={outcome.key}
              variant="success"
              role={noticeRole}
              title={savedEarlierTitle('qc_corrective_action', null)}
            >
              {savedDetail(outcome.data)}
            </Alert>
          ) : (
            <Alert
              key={outcome.key}
              variant="info"
              role={noticeRole}
              title={notSavedEarlierTitle(outcome, 'qc_corrective_action', pressRefused)}
            />
          ),
        )}
      </EarlierOutcomes>
      {recorded !== null && target === null ? (
        <div
          ref={recordedRef}
          tabIndex={-1}
          // A ring on any focus: a flow started with the mouse moves focus here too, where
          // :focus-visible does not match (S2.16 code review round 2).
          className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
        >
          <Alert
            variant="success"
            role="status"
            title={`Corrective action recorded: ${runNameInSentence(recorded.name)}`}
            data-outcome="corrective-action"
          >
            {recorded.at
              ? `Recorded at ${formatTime(recorded.at)}. This closed the run’s review.`
              : 'Recording it closed the run’s review.'}
          </Alert>
        </div>
      ) : null}
      {discarded > 0 && target === null ? (
        <div
          ref={discardedRef}
          tabIndex={-1}
          role="status"
          data-slot="save-discarded"
          className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
        >
          <Alert variant="info" title={CHECKPOINT_WORDS.qc_corrective_action.discarded} />
        </div>
      ) : null}
      {target === null && pending && save.view.phase === 'unknown' ? (
        <>
          <SaveProgressNotice
            view={save.view}
            onRetry={save.retryNow}
            onCancelEarlier={save.cancelEarlier}
          />
          {/* Why the other runs' buttons do nothing for now (S2.9b UI review, round 2). */}
          <p className="text-sm text-muted">Other runs can be recorded once it is saved.</p>
        </>
      ) : target === null &&
        (save.view.phase === 'unknown' ||
          save.view.phase === 'waiting' ||
          (save.view.phase === 'checking' && afterWait && pending === null)) ? (
        // Waiting for an earlier save (M1.5d): shown as "Save status unknown" is. Once the wait
        // stops (the cancel button or the cap), its checking line while the final abandon runs.
        <SaveProgressNotice
          view={save.view}
          onRetry={save.retryNow}
          onCancelEarlier={save.cancelEarlier}
        />
      ) : target === null && pending ? (
        <p role="status" className="text-sm text-muted">
          Saving the corrective action for the {runNameInSentence(pending.runName)}. Other runs can
          be recorded once it is saved.
        </p>
      ) : null}
      <CorrectiveActionDialog
        run={target?.run ?? null}
        runName={target?.name ?? ''}
        form={form}
        locked={save.locked}
        blocked={pending !== null && save.view.phase !== 'unknown' && save.view.phase !== 'waiting'}
        closeLabel={pending !== null || closedElsewhere ? 'Close' : 'Cancel'}
        closeNote={
          pending !== null && save.view.phase === 'unknown'
            ? 'Closing this window does not stop the save.'
            : undefined
        }
        canSubmit={!closedElsewhere}
        errors={errors}
        failures={failures}
        summaryTitle={refusedShown ? refused?.title : undefined}
        summaryDescription={
          refusedShown
            ? refusedSaveDescription(
                earlier,
                'qc_corrective_action',
                (action) =>
                  `a ${testNameInSentence(testName(action.test))} run, recorded ${formatTime(action.recordedAt)}`,
              )
            : undefined
        }
        progress={
          <>
            <SaveProgressNotice
              view={save.view}
              onRetry={save.retryNow}
              onCancelEarlier={save.cancelEarlier}
            />
            {/* The check before a save (Amendment 8): in the dialog's progress slot. */}
            <SaveCheckpoint
              view={save.view}
              kind="qc_corrective_action"
              department={department.name}
              // Never the action's text: the test of the run and when it was recorded.
              describe={(action) =>
                `For a ${testNameInSentence(testName(action.test))} run, recorded ${formatDateTime(action.recordedAt)}.`
              }
              fact={(action) =>
                action.runId === (pending?.run.id ?? target?.run.id) ? SAME_RUN : null
              }
              failureBody={CORRECTIVE_ACTION_FAILED_BODY}
              onBack={() => {
                // Nothing is on its way: the dialog can be closed again; the anchor stays.
                save.backToForm()
                track(null)
                form.setFocus('action')
              }}
              onSave={save.confirmSave}
              onDiscard={save.discardSave}
              onRetry={save.retryCheckpoint}
              scrollIntoView={false}
            />
          </>
        }
        outcomes={dialogOutcome}
        status={statusLine(save.view, notSaved)}
        announce={!pressRefused}
        onSubmit={onSubmit}
        onClose={() => setTarget(null)}
        onClosedFocus={() => {
          // Recorded: the outcome above the list (the run's button goes once the list is read
          // again). The review was closed elsewhere (409), or the button is gone: the list's row
          // count, above the rows read again (S2.9b UI review, round 2). Otherwise back to the
          // button that opened the dialog.
          const recordedNotice = focusRecorded.current ? recordedRef.current : null
          focusRecorded.current = false
          // Discarded (Amendment 8): the notice above the list that says nothing was saved.
          const discardedNotice = focusDiscarded.current ? discardedRef.current : null
          focusDiscarded.current = false
          // Outcomes that arrived while the dialog was open: focus goes to them above the list,
          // not past them (UI review of 8 Dec, blocking 2).
          const outcomes =
            unseen.length > 0 && !pressRefused
              ? document.querySelector<HTMLElement>('[data-slot="earlier-outcomes"]')
              : null
          setUnseen([])
          const summary = document.querySelector<HTMLElement>('[data-slot="qc-summary"]')
          const button = opener.current?.isConnected && !closedElsewhere ? opener.current : null
          const next = recordedNotice ?? discardedNotice ?? outcomes ?? button ?? summary
          opener.current = null
          if (!next) return false
          next.focus()
          return true
        }}
      />
    </>
  )

  const renderAction = (run: QcRun) => {
    const name = runName(testName(run.test), run)
    return (
      <Button
        type="button"
        variant="secondary"
        // While another run's action is being saved, only that run's dialog opens.
        disabled={pending !== null && pending.run.id !== run.id}
        onClick={(event) => open(run, event.currentTarget)}
        data-action-run={run.id}
        // Starts with the visible words (WCAG 2.5.3) and says which run it is.
        aria-label={`Record corrective action: ${runNameInSentence(name)}`}
      >
        Record corrective action
      </Button>
    )
  }

  return <>{children({ notices, renderAction })}</>
}
