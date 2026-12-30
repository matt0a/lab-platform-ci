/**
 * Formatted text as Testing Library reads it from the page. Dates carry
 * no-break spaces (`formatDate`), which the default text matcher turns into
 * ordinary spaces before comparing; a string matcher must do the same.
 */
export function asRead(text: string): string {
  return text.replace(/\u00a0/g, ' ')
}
