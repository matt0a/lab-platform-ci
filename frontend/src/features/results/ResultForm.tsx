import {
  useEffect,
  useImperativeHandle,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type FormEvent,
  type KeyboardEvent,
  type ReactNode,
  type Ref,
} from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { FormProvider, useForm, useWatch, type Resolver } from 'react-hook-form'

import type { DepartmentSummary } from '@/api/auth'
import {
  lookUpSample,
  type EnterResultRequest,
  type FormSchemaResponse,
  type Result,
  type Sample,
  type TestDefinition,
} from '@/api/entry'
import { describeApiError } from '@/api/problem'
import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import { fieldIdFor, type FieldError } from '@/components/form/fieldErrors'
import { SaveStatus, type SaveState } from '@/components/form/SaveStatus'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  attributeErrorPaths,
  attributeFieldId,
  attributePath,
  attributesResolver,
  hookErrorAt,
  withEntryLabel,
} from '@/features/forms/ajvResolver'
import { REMEMBERED_FIELDS, rememberedValues, rememberValues } from '@/features/forms/entryMemory'
import {
  emptyFormValues,
  emptyValueOf,
  ENTRY_KEY,
  dependentFields,
  forbiddenFields,
  inactiveFields,
  isEmptyValue,
  requiredFields,
  toDocument,
  type AttributeValues,
  type ItemValues,
  type FormModel,
} from '@/features/forms/formModel'
import { scrollPageToTop } from '@/features/forms/pageTop'
import type { AfterCheckpoint, SaveView } from '@/features/forms/saveFlow'
import {
  isRefusedByEarlierSave,
  notSavedReason,
  refusedSaveDescription,
  resultRejection,
} from '@/features/forms/saveErrors'
import { CHECKPOINT_WORDS } from '@/features/forms/checkpointText'
import { SchemaForm } from '@/features/forms/SchemaForm'
import { ACCESSION_NO } from '@/features/samples/sampleForm'

import { SampleSummary } from './SampleSummary'

export interface ResultValues {
  accessionNo: string
  attributes: AttributeValues
}

/** What is kept in memory with a save whose outcome is unknown, to show it again locked. */
export interface ResultSnapshot {
  test: string
  values: ResultValues
  sample: Sample | null
}

/** How the page hands a save's outcome to the form that made it. */
export interface ResultFormHandle {
  /** Which form instance this is (test and restore): an outcome only reaches its own form. */
  origin: string
  /** The accession number typed or found, to keep it when the test changes. */
  accession: () => string
  saved: () => void
  /**
   * `subject` names the record that was not saved ("Glucose for NPHRL-…").
   * `afterCheckpoint`: the save followed a check (Amendment 8), which words a
   * "Result already recorded".
   */
  notSaved: (
    error: unknown,
    subject: string | null,
    afterCheckpoint?: AfterCheckpoint<Result>,
  ) => void
  /**
   * "Already entered, discard this one" (Amendment 8): nothing was sent; the
   * form is emptied as after a save (method and kit lot kept), and the page's
   * notice takes the focus.
   */
  discarded: () => void
  /** "Back to the form" (Amendment 8): Save result takes the focus once the form unlocks. */
  focusSave: () => void
}

/** The page's save flow, as the form uses it. */
export interface ResultSave {
  view: SaveView<Result>
  locked: boolean
  submit: (
    body: EnterResultRequest,
    snapshot: ResultSnapshot,
    subject: string,
    origin: string,
  ) => void
  dismiss: () => void
}

type SampleLookup = { status: 'idle' } | { status: 'looking' } | { status: 'found'; sample: Sample }

/**
 * `first-field-auto`: after the automatic lookup of a handed-over accession number.
 * `save`: back from the check's choices (Amendment 8).
 */
type FocusTarget = 'accession' | 'first-field' | 'first-field-auto' | 'save' | null

/**
 * A server error as the form keeps it. One on a field of a group entry is
 * tied to the entry's stable key (`anchor`), so it follows the entry when
 * others are added or removed, goes with it when it is removed, and is
 * numbered by the entry's position when shown.
 */
type ServerError = FieldError & {
  anchor?: { group: string; key: string; field: string; base: string }
}

/**
 * `attributes.<group>.<position>.<field>`: a change to a field of a group entry (not `_key`,
 * `_kept_…`), or to one antibiotic of its susceptibility results (`….susceptibility.CIP`, S3b.13).
 */
const ENTRY_FIELD_PATH =
  /^attributes\.([a-z][a-z0-9_]*)\.(\d+)\.([a-z][a-z0-9_]*(?:\.[A-Z][A-Z0-9_]*)?)$/

/** The entry field a path inside an entry belongs to: "susceptibility.CIP" → "susceptibility". */
function entryFieldOf(path: string): string {
  return path.split('.')[0]!
}

/** The stable key of the entry at a position of a group, if there is one. */
function entryKeyAt(attributes: AttributeValues, group: string, index: number): string | null {
  const entries = attributes[group]
  const entry = Array.isArray(entries) ? entries[index] : undefined
  const key = typeof entry === 'object' && entry !== null ? entry[ENTRY_KEY] : undefined
  return typeof key === 'string' ? key : null
}

/** Whether the rules of an entry now switch off one of its fields (the phenotypes of an unticked screen). */
function entryFieldOff(
  model: FormModel,
  attributes: AttributeValues,
  group: string,
  key: string,
  field: string,
): boolean {
  const item = model.fields.find((candidate) => candidate.name === group)?.item
  const entries = attributes[group]
  const entry = Array.isArray(entries)
    ? entries.find(
        (candidate): candidate is ItemValues =>
          typeof candidate === 'object' && candidate !== null && candidate[ENTRY_KEY] === key,
      )
    : undefined
  if (!item || !entry) return false
  return forbiddenFields(item, toDocument(item, entry)).has(entryFieldOf(field))
}

/** The group an error is about as a whole (`attributes.isolates`), if any. */
function groupOfError(model: FormModel, error: FieldError): string | null {
  const name = error.field?.startsWith('attributes.') ? error.field.slice('attributes.'.length) : ''
  return model.fields.some((field) => field.widget === 'group' && field.name === name) ? name : null
}

const FIX_PROBLEMS = 'fix the problems listed at the top of the form.'

/**
 * Why the last press was not saved. `subject` names the result only when the
 * server refused that result; a problem found in the browser names nothing, so
 * it is never read as being about the result saved before it (S2.16, the
 * S2.9b approach).
 */
interface NotSaved {
  reason: string
  subject: string | null
}

const ACCESSION_FORMAT =
  'Enter the accession number as NPHRL-YYMMDD-NNNN, for example NPHRL-261118-0001.'

/** Accession numbers are upper-case: typed letters are upper-cased, keeping the caret. */
function toUpper(event: FormEvent<HTMLInputElement>) {
  const input = event.currentTarget
  const upper = input.value.toUpperCase()
  if (upper === input.value) return
  const { selectionStart, selectionEnd } = input
  input.value = upper
  input.setSelectionRange(selectionStart, selectionEnd)
}

function normaliseAccession(value: string): string {
  return value.trim().toUpperCase()
}

function accessionProblem(value: string): string | null {
  const accession = normaliseAccession(value)
  if (accession === '') return 'Enter the accession number from the sample label.'
  return ACCESSION_NO.test(accession) ? null : ACCESSION_FORMAT
}

/** Values offered again for the next sample of this test (method, kit lot). */
function rememberedFor(model: FormModel, values: Record<string, string>): AttributeValues {
  const out: AttributeValues = {}
  for (const field of model.fields) {
    const value = values[field.name]
    if (REMEMBERED_FIELDS.has(field.name) && typeof value === 'string') out[field.name] = value
  }
  return out
}

interface ResultFormProps {
  department: DepartmentSummary
  /** The signed-in role login. */
  owner: string
  test: TestDefinition
  form: FormSchemaResponse
  model: FormModel
  save: ResultSave
  /** The values of a save kept in memory, shown locked while it is retried. */
  restored?: ResultSnapshot | null
  /** An accession number handed over from sample registration: looked up at once. */
  initialAccession?: string | null
  /** The page's test list, shown beside the accession number to keep the form short. */
  testField?: ReactNode
  /** Identifies this form instance to the page (test and restore count). */
  origin: string
  /** Focus the accession number when the form opens (not when earlier outcomes are shown). */
  autoFocus?: boolean
  /**
   * Save was pressed again on the untouched form after a live save: the page
   * moves focus to the saved result and returns the line that says so, or
   * null when no saved result is shown (the press then goes ahead as usual).
   */
  onPressAgain?: () => string | null
  ref?: Ref<ResultFormHandle>
}

/**
 * The result form for one test (plan S1.13, S1.13b): find the sample by
 * accession number (in this department only), fill in the fields generated
 * from the form schema, save through the page's save flow. Sends the test
 * code, the accession number and the form version, never internal ids. After
 * "Saved", the form is emptied (method and kit lot kept for the next sample)
 * and focus goes to the accession number; pressing Save again before anything
 * is changed sends nothing and moves focus to the result just saved.
 */
export function ResultForm({
  department,
  owner,
  test,
  form: formSchema,
  model,
  save,
  restored,
  initialAccession,
  testField,
  origin,
  autoFocus = true,
  onPressAgain,
  ref,
}: ResultFormProps) {
  const queryClient = useQueryClient()
  const fromRestore = restored?.test === test.code ? restored : null
  const [sample, setSample] = useState<SampleLookup>(() =>
    fromRestore?.sample ? { status: 'found', sample: fromRestore.sample } : { status: 'idle' },
  )
  const [serverErrors, setServerErrors] = useState<ServerError[]>([])
  // A press refused because another session's save came first: the summary names this sample.
  const [refused, setRefused] = useState<{ title: string; errors: ServerError[] } | null>(null)
  const [failures, setFailures] = useState(0)
  const [notSaved, setNotSaved] = useState<NotSaved | null>(null)
  /**
   * Nothing has been changed since the last result was saved: Save does
   * nothing but move focus to that result, so a press never reads as a
   * problem with the result already saved (S2.16, the S2.9b approach).
   */
  const untouched = useRef(false)
  // Save was pressed again on the untouched form: a visible line says the result is saved.
  const [pressedAgain, setPressedAgain] = useState<string | null>(null)
  const [focusTick, setFocusTick] = useState(0)
  const focusTarget = useRef<FocusTarget>(initialAccession ? null : 'accession')
  /*
   * A save of this form was shown: the page goes back to the top (M1.6) in the same frame as the
   * saved result appears, before it is painted, not later when the form unlocks (UI review of
   * 8 Dec, note 6: one painted frame scrolled elsewhere). Focus follows on unlock.
   */
  const [savedTick, setSavedTick] = useState(0)
  useLayoutEffect(() => {
    if (savedTick > 0) scrollPageToTop()
  }, [savedTick])
  const accessionInput = useRef<HTMLInputElement | null>(null)
  const saveButton = useRef<HTMLButtonElement>(null)
  const lastSubmitted = useRef<AttributeValues | null>(null)
  // A save that is still looking up its sample: the form and the test list stay locked.
  const [submitting, setSubmitting] = useState(false)
  const mounted = useRef(false)
  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])
  const locked = save.locked || submitting

  const emptyValues = (): ResultValues => ({
    accessionNo: '',
    attributes: {
      ...emptyFormValues(model),
      ...rememberedFor(model, rememberedValues(owner, department.code, test.code)),
    },
  })

  const resolver = useMemo<Resolver<ResultValues>>(() => {
    const attributes = attributesResolver<ResultValues>(model)
    return async (values, context, options) => {
      const result = await attributes(values, context, options)
      const problem = accessionProblem(values.accessionNo)
      if (!problem) return result
      return {
        values: {},
        errors: { accessionNo: { type: 'pattern', message: problem }, ...result.errors },
      }
    }
  }, [model])

  const methods = useForm<ResultValues>({
    resolver,
    defaultValues: fromRestore?.values ?? {
      ...emptyValues(),
      accessionNo: initialAccession ?? '',
    },
    shouldFocusError: false,
  })
  const {
    register,
    handleSubmit,
    reset,
    control,
    subscribe,
    getValues,
    setValue,
    trigger,
    formState: { errors, isSubmitted },
  } = methods
  const accessionValue = useWatch({ control, name: 'accessionNo' })
  const attributeValues = useWatch({ control, name: 'attributes' })
  const currentSample =
    sample.status === 'found' && sample.sample.accessionNo === normaliseAccession(accessionValue)
      ? sample.sample
      : null
  const attributesDocument = toDocument(model, attributeValues ?? {})
  const required = requiredFields(model, attributesDocument)
  // Fields the current choices switch off (the index value for RDT, the isolates of a
  // culture with no organism isolated) are disabled. A single field is emptied; a group's
  // entries are kept, hidden and not sent, so one wrong choice never deletes them.
  const forbidden = inactiveFields(model, attributesDocument)
  const forbiddenKey = [...forbidden].sort().join(',')
  // A field just switched off loses its errors: the server's are out of date, and after a
  // refused save the browser checks it again (it is empty and not needed now).
  const wasForbidden = useRef<ReadonlySet<string>>(new Set(forbidden))
  useEffect(() => {
    const now = forbiddenKey ? forbiddenKey.split(',') : []
    const newly = now.filter((name) => !wasForbidden.current.has(name))
    wasForbidden.current = new Set(now)
    for (const name of now) {
      const path = `attributes.${name}` as const
      const field = model.fields.find((candidate) => candidate.name === name)
      if (!field || field.widget === 'group') continue
      if (!isEmptyValue(getValues(path))) setValue(path, emptyValueOf(field))
    }
    if (newly.length === 0) return
    const fields = newly
      .filter((name) => model.fields.find((field) => field.name === name)?.widget !== 'group')
      .map((name) => attributePath(name))
    if (fields.length > 0) {
      setServerErrors((current) => {
        const kept = current.filter((error) => !fields.includes(error.field ?? ''))
        return kept.length === current.length ? current : kept
      })
    }
    // A switched-off group is checked again too: it is not sent, so its entries' errors go.
    if (isSubmitted)
      void trigger(newly.map((name) => attributePath(name)) as `attributes.${string}`[])
  }, [forbiddenKey, getValues, setValue, model, isSubmitted, trigger])
  const subject = (accession: string) => `${test.name} for ${accession}`

  const requestFocus = (target: FocusTarget) => {
    focusTarget.current = target
    setFocusTick((tick) => tick + 1)
  }

  // Focus moves once the form is unlocked (a disabled field cannot take focus).
  const firstFocus = useRef(true)
  useEffect(() => {
    const target = focusTarget.current
    if (!target || save.locked) return
    focusTarget.current = null
    const initial = firstFocus.current
    firstFocus.current = false
    if (target === 'save') {
      saveButton.current?.focus()
      return
    }
    if (target === 'accession') {
      // On arrival, earlier outcomes shown above the form keep the focus.
      if (!(initial && !autoFocus)) accessionInput.current?.focus()
      return
    }
    // Nor does the automatic lookup take it from them; an explicit Find sample does.
    if (target === 'first-field-auto' && !autoFocus) return
    // The first field still empty: a remembered method or kit lot is skipped.
    const values = getValues('attributes') ?? {}
    const first =
      model.fields.find((field) => {
        const value = values[field.name]
        return (
          field.widget !== 'group' &&
          !forbidden.has(field.name) &&
          (value === '' || value === undefined || value === null)
        )
      }) ?? model.fields[0]
    if (first) document.getElementById(attributeFieldId(first.name))?.focus()
  }, [focusTick, save.locked, model, autoFocus, getValues, forbidden])

  useImperativeHandle(ref, () => ({
    origin,
    accession: () => normaliseAccession(getValues('accessionNo') ?? ''),
    saved: () => {
      setServerErrors([])
      setNotSaved(null)
      if (lastSubmitted.current) {
        const remembered: Record<string, string> = {}
        for (const [name, value] of Object.entries(lastSubmitted.current)) {
          if (REMEMBERED_FIELDS.has(name) && typeof value === 'string') remembered[name] = value
        }
        rememberValues(owner, department.code, test.code, remembered)
      }
      // Ready for the next sample.
      reset(emptyValues())
      untouched.current = true
      setPressedAgain(null)
      setSample({ status: 'idle' })
      setSavedTick((tick) => tick + 1)
      requestFocus('accession')
    },
    discarded: () => {
      // The discarded entry's values go from this form's memory too (M1-U2d privacy review, L2).
      lastSubmitted.current = null
      setServerErrors([])
      setRefused(null)
      setNotSaved(null)
      // Ready for the next sample, as after a save; nothing new is remembered (nothing was saved).
      reset(emptyValues())
      untouched.current = false
      setPressedAgain(null)
      setSample({ status: 'idle' })
    },
    focusSave: () => requestFocus('save'),
    notSaved: (error, refusedSubject, afterCheckpoint) => {
      const attributes = getValues('attributes') ?? {}
      const sent = lastSubmitted.current ? toDocument(model, lastSubmitted.current) : undefined
      // An error on a field of a group entry is tied to the entry itself, not its position.
      const found: ServerError[] = resultRejection(
        error,
        model,
        test.name,
        sent,
        afterCheckpoint,
      ).map((item) => {
        if (!item.entry) return { field: item.field, message: item.message }
        const { group, index, field, base } = item.entry
        const key = entryKeyAt(attributes, group, index)
        return key
          ? { field: item.field, message: item.message, anchor: { group, key, field, base } }
          : { field: item.field, message: item.message }
      })
      setServerErrors(found)
      setRefused(
        isRefusedByEarlierSave(error) && refusedSubject
          ? { title: `Not saved (${refusedSubject})`, errors: found }
          : null,
      )
      // The server refused the result this press sent: the line names it.
      setNotSaved({ reason: notSavedReason(found), subject: refusedSubject })
      setFailures((count) => count + 1)
    },
  }))

  // "Saved…" and "Not saved…" lines clear as soon as the next entry starts.
  const { dismiss } = save
  useEffect(
    () =>
      subscribe({
        formState: { values: true },
        callback: ({ name }) => {
          if (!name) return
          untouched.current = false
          setPressedAgain(null)
          setNotSaved(null)
          dismiss()
          // The server's error on a group entry's field goes once that field, or a field it
          // depends on (the screen, the organism), changes, or once its entry's rules switch it
          // off; a group's own error once its entries change; a group's errors once it is off.
          setServerErrors((current) => {
            const attributes = getValues('attributes') ?? {}
            const off = inactiveFields(model, toDocument(model, attributes))
            const entryField = ENTRY_FIELD_PATH.exec(name)
            const key = entryField
              ? entryKeyAt(attributes, entryField[1]!, Number(entryField[2]))
              : null
            const changedItem = entryField
              ? model.fields.find((field) => field.name === entryField[1])?.item
              : undefined
            const touched = new Set(
              entryField && changedItem
                ? [entryField[3]!, ...dependentFields(changedItem, entryField[3]!)]
                : [],
            )
            const kept = current.filter((error) => {
              if (error.anchor) {
                const { group, key: anchorKey, field } = error.anchor
                if (off.has(group)) return false
                // One antibiotic's error also goes when its whole results change (the organism).
                if (
                  key &&
                  anchorKey === key &&
                  (touched.has(field) || touched.has(entryFieldOf(field)))
                )
                  return false
                return !entryFieldOff(model, attributes, group, anchorKey, field)
              }
              const group = groupOfError(model, error)
              return !(group && (off.has(group) || name === attributePath(group)))
            })
            return kept.length === current.length ? current : kept
          })
        },
      }),
    [subscribe, dismiss, getValues, model],
  )

  const accessionError = (message: string) => {
    setServerErrors([{ field: 'accessionNo', message }])
    setFailures((count) => count + 1)
  }

  /** Find the sample in this department; null (with the reason shown) when there is none. */
  const lookUp = async (raw: string, focusNext: boolean | 'auto'): Promise<Sample | null> => {
    // Looking up a sample starts the next result.
    untouched.current = false
    setPressedAgain(null)
    const problem = accessionProblem(raw)
    if (problem) {
      setSample({ status: 'idle' })
      accessionError(problem)
      return null
    }
    const accession = normaliseAccession(raw)
    setSample({ status: 'looking' })
    try {
      const found = await lookUpSample(queryClient, department.code, accession)
      if (!found) {
        setSample({ status: 'idle' })
        accessionError(`No sample with that accession number in ${department.name}.`)
        return null
      }
      setSample({ status: 'found', sample: found })
      setServerErrors([])
      if (focusNext) requestFocus(focusNext === 'auto' ? 'first-field-auto' : 'first-field')
      return found
    } catch (error) {
      setSample({ status: 'idle' })
      accessionError(describeApiError(error).errors[0]?.message ?? '')
      return null
    }
  }

  const lookUpRef = useRef(lookUp)
  useEffect(() => {
    lookUpRef.current = lookUp
  })
  useEffect(() => {
    if (initialAccession && !fromRestore) void lookUpRef.current(initialAccession, 'auto')
  }, [initialAccession, fromRestore])

  const onAccessionKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    // Enter in the accession number finds the sample; Enter elsewhere saves.
    if (event.key !== 'Enter') return
    event.preventDefault()
    if (!save.locked) void lookUp(event.currentTarget.value, true)
  }

  const onValid = async (values: ResultValues) => {
    setNotSaved(null)
    const accession = normaliseAccession(values.accessionNo)
    let found = currentSample
    if (!found) {
      setSubmitting(true)
      try {
        found = await lookUp(accession, false)
      } finally {
        if (mounted.current) setSubmitting(false)
      }
    }
    // This form went away while the sample was looked up: nothing more happens.
    if (!mounted.current) return
    if (!found) {
      setNotSaved({ reason: FIX_PROBLEMS, subject: null })
      return
    }
    setServerErrors([])
    lastSubmitted.current = values.attributes
    const body: EnterResultRequest = {
      department: department.code,
      accessionNo: accession,
      test: test.code,
      formSchemaVersion: formSchema.version,
      attributes: toDocument(model, values.attributes),
    }
    save.submit(
      body,
      {
        test: test.code,
        values: { accessionNo: accession, attributes: values.attributes },
        sample: found,
      },
      subject(accession),
      origin,
    )
  }

  const onSubmit = (event: FormEvent<HTMLFormElement>) => {
    // Enter while the form is locked (saving, checking, unknown) must not submit again.
    if (locked || sample.status === 'looking') {
      event.preventDefault()
      return
    }
    if (untouched.current) {
      // The result on screen is saved: show it again instead of a problem.
      const line = onPressAgain?.() ?? null
      if (line !== null) {
        event.preventDefault()
        setPressedAgain(line)
        return
      }
    }
    void handleSubmit(onValid, () => {
      setServerErrors([])
      // A problem in the browser is about what is on the form now, never the result before.
      setNotSaved({ reason: FIX_PROBLEMS, subject: null })
      setFailures((count) => count + 1)
    })(event)
  }

  // Every place a result-field error can show, nested group entries included (S3b.5).
  const errorPaths = attributeErrorPaths(model, attributeValues ?? {})
  const clientErrors: FieldError[] = [
    ...(errors.accessionNo?.message
      ? [{ field: 'accessionNo', message: errors.accessionNo.message }]
      : []),
    ...errorPaths.flatMap((path) => {
      // A switched-off group's entries are hidden and not sent: nothing to fix there.
      const top = path.split('.')[0]!
      if (path !== top && forbidden.has(top)) return []
      const message = hookErrorAt(errors.attributes, path)
      // React Hook Form moves an entry's error with the entry; its number is added here.
      return message
        ? [{ field: attributePath(path), message: withEntryLabel(model, path, message) }]
        : []
    }),
    ...(errors.root?.message ? [{ field: null, message: errors.root.message }] : []),
  ]
  // Server errors where they stand now: an entry's at its current position, none for a
  // removed entry or a switched-off group.
  const shownServerErrors: FieldError[] = serverErrors.flatMap((error): FieldError[] => {
    if (!error.anchor) {
      const group = groupOfError(model, error)
      return group && forbidden.has(group) ? [] : [{ field: error.field, message: error.message }]
    }
    const { group, key, field, base } = error.anchor
    if (forbidden.has(group)) return []
    const entries = (attributeValues ?? {})[group]
    const index = Array.isArray(entries)
      ? entries.findIndex(
          (entry) => typeof entry === 'object' && entry !== null && entry[ENTRY_KEY] === key,
        )
      : -1
    if (index < 0) return []
    const path = `${group}.${index}.${field}`
    return [{ field: attributePath(path), message: withEntryLabel(model, path, base) }]
  })
  // One message per field, in page order: the latest lookup wins on the accession
  // number, the browser's own check on the result fields; then form-level messages.
  const fieldOrder = ['accessionNo', ...errorPaths.map((path) => attributePath(path))]
  const pick = (field: string) => {
    const client = clientErrors.find((error) => error.field === field)
    const server = shownServerErrors.find((error) => error.field === field)
    return field === 'accessionNo' ? (server ?? client) : (client ?? server)
  }
  const summaryErrors: FieldError[] = [
    ...fieldOrder.flatMap((field) => {
      const error = pick(field)
      return error ? [error] : []
    }),
    ...clientErrors.filter((error) => error.field === null),
    ...shownServerErrors.filter(
      (error) => error.field === null || !fieldOrder.includes(error.field),
    ),
  ]
  const errorAt = (path: string) => summaryErrors.find((error) => error.field === path)?.message

  const view = save.view
  const statusLine: SaveState =
    // The check before a save (Amendment 8), beside the button where "Saving…" shows (M1-U2d).
    view.phase === 'checking-since'
      ? { status: 'checking', text: CHECKPOINT_WORDS.result.checking }
      : view.phase === 'saving'
        ? { status: 'saving' }
        : notSaved
          ? { status: 'not-saved', reason: notSaved.reason, subject: notSaved.subject ?? undefined }
          : view.phase === 'saved'
            ? {
                status: 'saved',
                savedAt: view.savedAt ?? undefined,
                subject: view.data
                  ? `${view.data.testName} for ${view.data.accessionNo}`
                  : (view.subject ?? undefined),
              }
            : { status: 'idle' }

  const accessionRegistration = register('accessionNo')
  // The summary is still the one for the refused press (not newer errors).
  const refusedShown = refused?.errors === serverErrors && clientErrors.length === 0

  return (
    <div className="flex flex-col gap-6">
      <ErrorSummary
        errors={summaryErrors}
        focusKey={failures}
        title={refusedShown ? refused?.title : undefined}
        description={
          refusedShown
            ? refusedSaveDescription(
                view.earlier,
                'result',
                (result) => `${result.testName} for ${result.accessionNo}`,
              )
            : undefined
        }
      />
      {/* The provider lets a repeatable group (the culture's isolates) manage its entries. */}
      <FormProvider {...methods}>
        <form noValidate onSubmit={onSubmit} className="flex flex-col gap-6">
          <fieldset disabled={locked} className="m-0 flex min-w-0 flex-col gap-6 border-0 p-0">
            <legend className="sr-only">{`${test.name} result`}</legend>
            <div className="flex flex-col gap-3">
              {/* Test and accession number side by side: the value and Save stay in view at 1366×768. */}
              <div className="grid grid-cols-[14rem_minmax(0,1fr)] items-start gap-4">
                {testField}
                <Field
                  id={fieldIdFor('accessionNo')}
                  label="Accession number"
                  hint="From the sample label. Press Enter to find it."
                  error={errorAt('accessionNo')}
                  required
                >
                  {(controlProps) => (
                    <div className="flex flex-wrap items-center gap-3">
                      <Input
                        {...controlProps}
                        {...accessionRegistration}
                        ref={(element) => {
                          accessionRegistration.ref(element)
                          accessionInput.current = element
                        }}
                        onKeyDown={onAccessionKeyDown}
                        onInput={toUpper}
                        autoComplete="off"
                        spellCheck={false}
                        className="max-w-60"
                      />
                      <Button
                        type="button"
                        variant="secondary"
                        disabled={sample.status === 'looking'}
                        onClick={() => void lookUp(accessionInput.current?.value ?? '', true)}
                      >
                        Find sample
                      </Button>
                    </div>
                  )}
                </Field>
              </div>
              <p className="sr-only" role="status" aria-live="polite">
                {sample.status === 'looking'
                  ? 'Finding the sample.'
                  : currentSample
                    ? `Sample ${currentSample.accessionNo} found.`
                    : ''}
              </p>
              {currentSample ? <SampleSummary sample={currentSample} /> : null}
            </div>
            <SchemaForm
              model={model}
              register={(name) => register(`attributes.${name}`)}
              errorFor={(name) => errorAt(attributePath(name))}
              required={required}
              forbidden={forbidden}
              document={attributesDocument}
              sex={currentSample?.sex ?? null}
            />
          </fieldset>
          {/* Kept in view at the bottom of the page while long forms scroll (1366×768). */}
          <div
            data-slot="form-actions"
            className="sticky -bottom-6 z-10 -mx-1 flex flex-col gap-1 border-t border-border bg-surface px-1 pt-3 pb-6"
          >
            <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
              <Button
                ref={saveButton}
                type="submit"
                disabled={locked || sample.status === 'looking'}
              >
                Save result
              </Button>
              {/* Always in the page, so the line is announced when it appears. */}
              <p role="status" data-slot="already-saved" className="text-sm text-text">
                {pressedAgain ?? ''}
              </p>
            </div>
            <SaveStatus state={statusLine} announce={!view.refused} />
          </div>
        </form>
      </FormProvider>
    </div>
  )
}
