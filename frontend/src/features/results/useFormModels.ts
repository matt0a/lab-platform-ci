import { useMemo } from 'react'
import { useQueries, type UseQueryResult } from '@tanstack/react-query'

import {
  formSchemaQueryOptions,
  type FormSchemaResponse,
  type Result,
  type TestDefinition,
} from '@/api/entry'
import { buildFormModel, FormConfigError, type FormModel } from '@/features/forms/formModel'

export interface FormModels {
  /** Form model per test code; a test whose form did not load or could not be read is absent. */
  byTest: ReadonlyMap<string, FormModel>
  /**
   * The test definition each loaded form names, by test code: also for a
   * retired test (S2.15), which the department's test list leaves out.
   */
  definitions: ReadonlyMap<string, TestDefinition>
  /** True while any requested form is still loading for the first time. */
  pending: boolean
}

/**
 * Stable (module level), so TanStack Query reruns it only when a form query
 * changes, and the map keeps its identity between renders otherwise.
 */
function combine(queries: UseQueryResult<FormSchemaResponse>[]): FormModels {
  const byTest = new Map<string, FormModel>()
  const definitions = new Map<string, TestDefinition>()
  for (const query of queries) {
    const form = query.data
    if (!form) continue
    definitions.set(form.test.code, form.test)
    try {
      byTest.set(form.test.code, buildFormModel(form.schema, form.ui))
    } catch (error) {
      if (!(error instanceof FormConfigError)) throw error
    }
  }
  return { byTest, definitions, pending: queries.some((query) => query.isPending) }
}

/**
 * The current forms of the tests (codes), for the labels of coded values ("POS" →
 * "Positive", titre 8 → "1:8") and of the entered fields. A form that fails
 * to load is left out: the page then shows the code itself, not an error.
 */
export function useFormModels(department: string, tests: readonly string[]): FormModels {
  return useQueries({
    queries: tests.map((test) => formSchemaQueryOptions(department, test)),
    combine,
  })
}

export interface ResultForms extends FormModels {
  /** The offered tests, and those known only from their forms (retired, S2.15), by code. */
  tests: ReadonlyMap<string, TestDefinition>
}

/**
 * The forms for the results on screen: those of the department's offered
 * qualitative tests, and of any retired test (S2.15) among `results` or
 * named by `extra` (an old address), so a stored result of a test no longer
 * offered still reads in words ("POS" → "Positive").
 */
export function useResultForms(
  department: string,
  offered: readonly TestDefinition[],
  results: readonly Result[],
  extra?: TestDefinition,
): ResultForms {
  const codes = useMemo(() => {
    const found = new Set(
      offered.filter((test) => test.resultType === 'qualitative').map((test) => test.code),
    )
    if (extra?.resultType === 'qualitative') found.add(extra.code)
    for (const result of results) {
      if (result.resultType === 'qualitative') found.add(result.test)
    }
    return [...found].sort()
  }, [offered, extra, results])
  const forms = useFormModels(department, codes)
  const tests = useMemo(() => {
    const byCode = new Map(forms.definitions)
    if (extra) byCode.set(extra.code, extra)
    for (const test of offered) byCode.set(test.code, test)
    return byCode
  }, [offered, extra, forms.definitions])
  return { ...forms, tests }
}
