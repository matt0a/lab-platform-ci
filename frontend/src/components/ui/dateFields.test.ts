// @vitest-environment node
// Every date field gets the calendar-button focus ring (S2.16, kept by S3.6): the ring lives in
// the shared Input (`dateFieldClasses`), so a date field drawn any other way would lose it.
// Limits: the scan reads the source text, so it sees a literal date type (`type="date"`,
// `type={'date'}`, `type={"date"}`) and the class names written in the tag; a type or a class
// name held in a variable is not seen.
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

const srcDir = fileURLToPath(new URL('../..', import.meta.url))

const sources = readdirSync(srcDir, { recursive: true, encoding: 'utf8' })
  .map((file) => file.replaceAll('\\', '/'))
  .filter((file) => /\.tsx$/.test(file) && !/\.test\.tsx$/.test(file))

const DATE_TYPE = /type=(?:"date"|\{'date'\}|\{"date"\})/g

/** Each date field's whole tag: from its `<` to the end of the tag (`/>`, or `>` when not self-closing). */
function dateFieldTags(text: string): string[] {
  const tags: string[] = []
  for (const match of text.matchAll(DATE_TYPE)) {
    const start = text.lastIndexOf('<', match.index)
    const selfClosing = text.indexOf('/>', match.index)
    const end = selfClosing === -1 ? text.indexOf('>', match.index) : selfClosing + 2
    tags.push(text.slice(start, end === -1 ? undefined : end))
  }
  return tags
}

/** A date field drawn as the shared Input that does not set its own outline. */
function problemsOf(tag: string): string[] {
  const problems: string[] = []
  if (!/^<Input\s/.test(tag)) problems.push('not the shared Input')
  if (/\boutline-/.test(tag)) problems.push('sets an outline class')
  return problems
}

describe('the date-field scan', () => {
  it('sees each way of writing the date type, and the problems it looks for', () => {
    const text = [
      '<Input {...control} type="date" className="w-full" />',
      "<input type={'date'} />",
      '<Input type={"date"} className="outline-none" />',
      '<Input type="text" className="outline-none" />',
    ].join('\n')
    expect(dateFieldTags(text).map(problemsOf)).toEqual([
      [],
      ['not the shared Input'],
      ['sets an outline class'],
    ])
  })
})

describe('date fields', () => {
  const withDates = sources.filter(
    (file) => dateFieldTags(readFileSync(join(srcDir, file), 'utf8')).length > 0,
  )

  it('finds the date fields of the app', () => {
    expect(withDates).toEqual(
      expect.arrayContaining([
        'components/charts/TimeRangePicker.tsx',
        'features/audit/AuditFilters.tsx',
        'features/forms/SchemaField.tsx',
        'features/qc/QcRunForm.tsx',
        'features/samples/SampleRegistrationForm.tsx',
      ]),
    )
  })

  it.each(withDates)(
    '%s draws every date field with the shared Input and no outline class of its own',
    (file) => {
      for (const tag of dateFieldTags(readFileSync(join(srcDir, file), 'utf8'))) {
        expect({ tag, problems: problemsOf(tag) }).toEqual({ tag, problems: [] })
      }
    },
  )
})
