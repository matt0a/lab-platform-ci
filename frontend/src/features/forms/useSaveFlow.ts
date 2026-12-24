import { useCallback, useEffect, useRef, useState } from 'react'

import type { OperationResource } from '@/api/entry'

import type { SaveKind } from './entryMemory'
import {
  SaveFlow,
  type AfterCheckpoint,
  type CheckedSaveFlowApi,
  type SaveFlowApi,
  type SaveFlowCheckpointOptions,
  type SaveView,
} from './saveFlow'

/**
 * The hook's options. `checkpoint` and `api` go together as in `SaveFlowOptions`
 * (Amendment 8): with the check switched on, the API must have its three calls.
 */
type UseSaveFlowOptions<B, S, T> = UseSaveFlowBaseOptions<B, S, T> & SaveFlowCheckpointOptions<B, T>

interface UseSaveFlowBaseOptions<B, S, T> {
  owner: string
  kind: SaveKind
  department: string
  /** `settled`: the save has ended unsaved; nothing about it is pending (see SaveFlowOptions). */
  onRestore?: (snapshot: S, settled: boolean) => void
  onSaved?: (data: T | null, earlier: boolean, refused?: boolean) => void
  /** `afterCheckpoint`: the save followed a check (Amendment 8) and was refused. */
  onNotSaved?: (
    error: unknown,
    subject: string | null,
    afterCheckpoint?: AfterCheckpoint<T>,
  ) => void
  /** Whether a listed record is the same entry as the one being saved (Amendment 8). */
  sameEntry?: (body: B, record: T) => boolean
  /** "Already entered, discard this one": empty the form and show the notice (Amendment 8). */
  onDiscarded?: () => void
}

const INITIAL_VIEW = {
  phase: 'checking',
  locked: true,
  subject: null,
  attempts: 0,
  nextRetryAt: null,
  data: null,
  savedAt: null,
  error: null,
  earlier: [],
  refused: false,
  waitingFor: null,
  stopping: null,
  checkpoint: null,
} as const

/** A call the surface's API was built with; it keeps it for the life of the form. */
function required<F>(call: F | undefined): F {
  if (call === undefined) throw new Error('This save form has no such call.')
  return call
}

/**
 * React binding of `SaveFlow` (plan S1.13b). The flow starts with the
 * recovery gate, so a form is locked until the user's unresolved saves in
 * this department are settled. Disposed on unmount (timers cleared); the
 * pending saves themselves live in `entryMemory`, so a remounted form
 * attaches to them.
 */
export function useSaveFlow<B, S, T>({
  owner,
  kind,
  department,
  api,
  onRestore,
  onSaved,
  onNotSaved,
  checkpoint,
  sameEntry,
  onDiscarded,
}: UseSaveFlowOptions<B, S, T>) {
  const [view, setView] = useState<SaveView<T>>(INITIAL_VIEW)
  // Acknowledgements wait for the render that shows the outcome (see SaveFlow afterShown).
  const [renders, setRenders] = useState(0)
  const shownWaiters = useRef<(() => void)[]>([])
  useEffect(() => {
    const waiting = shownWaiters.current.splice(0)
    for (const resolve of waiting) resolve()
  }, [renders, view])
  const flow = useRef<SaveFlow<B, S, T> | null>(null)
  const latest = useRef({ api, onRestore, onSaved, onNotSaved, sameEntry, onDiscarded })

  useEffect(() => {
    latest.current = { api, onRestore, onSaved, onNotSaved, sameEntry, onDiscarded }
  })

  useEffect(() => {
    // Which of the check's calls the surface's API has is fixed per surface, as `checkpoint` is.
    const surface: SaveFlowApi<B, T> = latest.current.api
    const current = (): SaveFlowApi<B, T> => latest.current.api
    const delegate: SaveFlowApi<B, T> = {
      issue: () => current().issue(),
      create: (body, key) => current().create(body, key),
      list: () => current().list(),
      get: (key) => current().get(key),
      abandon: (key, options) => current().abandon(key, options),
      ack: (key) => current().ack(key),
      heartbeat: (key) => current().heartbeat(key),
      fetchResource: (operation) => current().fetchResource(operation),
      // Amendment 8: each of the check's calls only if the surface's API has it. With the check on
      // and one missing, SaveFlow's constructor refuses the flow (M1-U2c review round 1).
      ...(surface.laterSaves
        ? { laterSaves: (key: string) => required(current().laterSaves)(key) }
        : {}),
      ...(surface.recentlyAbandoned
        ? { recentlyAbandoned: () => required(current().recentlyAbandoned)() }
        : {}),
      ...(surface.fetchRecord
        ? {
            fetchRecord: (resource: OperationResource) => required(current().fetchRecord)(resource),
          }
        : {}),
    }
    const instance = new SaveFlow<B, S, T>({
      owner,
      kind,
      department,
      // The cast is checked at run time: SaveFlow refuses `checkpoint: true` without the three calls.
      ...(checkpoint === true
        ? { checkpoint: true, api: delegate as CheckedSaveFlowApi<B, T> }
        : { api: delegate }),
      onChange: setView,
      onRestore: (snapshot, settled) => latest.current.onRestore?.(snapshot, settled),
      onSaved: (data, earlier, refused) => latest.current.onSaved?.(data, earlier, refused),
      onNotSaved: (error, subject, afterCheckpoint) =>
        afterCheckpoint
          ? latest.current.onNotSaved?.(error, subject, afterCheckpoint)
          : latest.current.onNotSaved?.(error, subject),
      sameEntry: (body, record) => latest.current.sameEntry?.(body, record) ?? false,
      onDiscarded: () => latest.current.onDiscarded?.(),
      afterShown: () =>
        new Promise<void>((resolve) => {
          shownWaiters.current.push(resolve)
          // A render after everything reported so far; its effect resolves this.
          setRenders((count) => count + 1)
        }),
    })
    flow.current = instance
    instance.start()
    return () => {
      instance.dispose()
      if (flow.current === instance) flow.current = null
    }
  }, [owner, kind, department, checkpoint])

  const submit = useCallback(
    (body: B, snapshot: S, subject: string) => flow.current?.submit(body, snapshot, subject),
    [],
  )
  const retryNow = useCallback(() => flow.current?.retryNow(), [])
  const dismiss = useCallback(() => flow.current?.dismiss(), [])
  /** "Cancel the earlier save" while the form waits for one (M1.5d, D159). */
  const cancelEarlier = useCallback(() => flow.current?.cancelEarlier(), [])
  /** The check's choices (Amendment 8). */
  const backToForm = useCallback(() => flow.current?.backToForm(), [])
  const confirmSave = useCallback(() => flow.current?.confirmSave(), [])
  const discardSave = useCallback(() => flow.current?.discardSave(), [])
  const retryCheckpoint = useCallback(() => flow.current?.retryCheckpoint(), [])

  return {
    view,
    locked: view.locked,
    submit,
    retryNow,
    dismiss,
    cancelEarlier,
    backToForm,
    confirmSave,
    discardSave,
    retryCheckpoint,
  }
}
