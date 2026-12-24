import type { UseFormRegisterReturn } from 'react-hook-form'

import { rangeStatus, type PatientSex } from './fieldText'
import { disabledNote, requiredChoice, type FormModel } from './formModel'
import { RepeatableGroupField } from './RepeatableGroupField'
import { SchemaField } from './SchemaField'

interface SchemaFormProps {
  model: FormModel
  /**
   * React Hook Form `register` for a path below `attributes`: a field's name,
   * or a field of a group entry ("isolates.0.organism").
   */
  register: (path: string) => UseFormRegisterReturn
  /** The error message to show at a path below `attributes`. */
  errorFor: (path: string) => string | undefined
  /** Fields required right now (schema `required` plus conditional rules). */
  required: ReadonlySet<string>
  /**
   * Fields the current choices switch off (the index value for RDT; the
   * isolates until the culture result is "Organism isolated"): disabled.
   */
  forbidden?: ReadonlySet<string>
  /** The current values as the API document, for the range status while typing. */
  document?: Readonly<Record<string, unknown>>
  /** The sample's sex, once known: picks the reference range by sex. */
  sex?: PatientSex | null
  /** Heading level of the section titles (default 2). */
  headingLevel?: 2 | 3
}

/**
 * The result fields generated from the form schema and UI layout (plan
 * §2.7, S1.13): one section per layout section, fields in layout order, each
 * a Field with its label (unit in brackets), help text, plausible range and,
 * for numeric results, the reference range next to the input with the value's
 * status as it is typed ("Above reference range"). A repeatable group (the
 * culture's isolates, S3b.5) is a RepeatableGroupField, which needs the form
 * in a React Hook Form `FormProvider`. Validation is Ajv's
 * (attributesResolver); this component only renders.
 */
export function SchemaForm({
  model,
  register,
  errorFor,
  required,
  forbidden = new Set<string>(),
  document = {},
  sex,
  headingLevel = 2,
}: SchemaFormProps) {
  const Heading = headingLevel === 3 ? 'h3' : 'h2'
  return (
    <>
      {model.sections.map((section) => {
        const headingId = `section-${section.fields[0]?.name}`
        // A section holding only a radio group named like it: the group's legend is the heading.
        const only = section.fields.length === 1 ? section.fields[0] : undefined
        const labelIsHeading =
          !!only &&
          (only.widget === 'radio' || only.widget === 'checkbox') &&
          only.label === section.title
        return (
          <section
            key={section.title + section.fields[0]?.name}
            aria-labelledby={headingId}
            className="flex flex-col gap-4"
          >
            {labelIsHeading ? null : (
              <Heading id={headingId} className="text-lg text-text">
                {section.title}
              </Heading>
            )}
            {section.fields.map((field) =>
              field.widget === 'group' ? (
                <RepeatableGroupField
                  key={field.name}
                  field={field}
                  showLabel={section.title !== field.label}
                  register={register}
                  errorFor={errorFor}
                  disabled={forbidden.has(field.name)}
                  disabledNote={forbidden.has(field.name) ? disabledNote(model, field.name) : null}
                  requiredChoice={requiredChoice(model, field.name)}
                />
              ) : (
                <SchemaField
                  key={field.name}
                  field={field}
                  registration={register(field.name)}
                  error={errorFor(field.name)}
                  required={required.has(field.name)}
                  status={rangeStatus(field, document[field.name], sex)}
                  disabled={forbidden.has(field.name)}
                  disabledNote={forbidden.has(field.name) ? disabledNote(model, field.name) : null}
                  sex={sex}
                  {...(labelIsHeading
                    ? { labelHeading: headingLevel, labelHeadingId: headingId }
                    : {})}
                />
              ),
            )}
          </section>
        )
      })}
    </>
  )
}
