import { expect, type Locator, type Page } from '@playwright/test'

/*
 * The result page's Facility row (plan S3b.14): the description next to the
 * term "Facility" in the Sample section. The page puts a word joiner (U+2060)
 * after a hyphen in a facility name so "(made-up)" never breaks on screen;
 * the text is compared with it removed. Used by cre-alert.spec.ts,
 * micro-entry.spec.ts and results.spec.ts.
 */

const WORD_JOINER = String.fromCharCode(0x2060)

/** The Facility row's description; none when the Sample section has no Facility row. */
export function facilityRow(page: Page): Locator {
  return page
    .getByRole('region', { name: 'Sample', exact: true })
    .locator('dt', { hasText: /^Facility$/ })
    .locator('xpath=following-sibling::dd[1]')
}

/** The Facility row's text as read, word joiners removed. */
export async function facilityRowText(page: Page): Promise<string> {
  return ((await facilityRow(page).textContent()) ?? '').replaceAll(WORD_JOINER, '')
}

/** The page has one Facility row, and it reads `expected` once the sample's answer is in. */
export async function expectFacilityRow(page: Page, expected: string) {
  await expect(facilityRow(page)).toHaveCount(1)
  await expect.poll(() => facilityRowText(page)).toBe(expected)
}
