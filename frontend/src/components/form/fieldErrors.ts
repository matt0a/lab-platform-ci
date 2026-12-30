/**
 * Field errors as the backend reports them in RFC 9457 Problem Details
 * (`errors: [{ field, message }]`, plan §2.4 / S1.8) and as ErrorSummary lists them.
 * `field` is null (or absent) for errors about the whole form.
 */
export interface FieldError {
  field: string | null
  message: string
}

/**
 * The DOM id for a field path, so Field, ErrorSummary links and server errors
 * agree: `attributes.glucose`, `/attributes/glucose` and `attributes[glucose]`
 * all become `field-attributes-glucose`.
 */
export function fieldIdFor(path: string): string {
  const parts = path
    .split(/[./[\]]+/)
    .map((part) => part.trim().replace(/[^A-Za-z0-9_-]/g, '-'))
    .filter(Boolean)
  return `field-${parts.join('-') || 'form'}`
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null
}

/**
 * Read `errors[]` from a Problem Details body. Anything malformed is skipped;
 * a body with a `detail` but no usable field errors gives one form-level error.
 * Duplicates (same field and message) are removed.
 */
export function problemFieldErrors(body: unknown): FieldError[] {
  if (!isRecord(body)) return []
  const found: FieldError[] = []
  const seen = new Set<string>()
  const list = Array.isArray(body.errors) ? body.errors : []
  for (const item of list) {
    if (!isRecord(item) || typeof item.message !== 'string' || item.message.trim() === '') continue
    const field = typeof item.field === 'string' && item.field.trim() !== '' ? item.field : null
    const key = `${field ?? ''}\u0000${item.message}`
    if (seen.has(key)) continue
    seen.add(key)
    found.push({ field, message: item.message })
  }
  if (found.length === 0 && typeof body.detail === 'string' && body.detail.trim() !== '') {
    found.push({ field: null, message: body.detail })
  }
  return found
}
