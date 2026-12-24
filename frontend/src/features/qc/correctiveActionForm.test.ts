import { describe, expect, it } from 'vitest'

import { ApiError } from '@/api/problem'

import { testNameInSentence } from './qcDisplay'
import {
  characterCount,
  correctiveActionRejection,
  correctiveActionSchema,
  isReviewNotOpen,
  runNameInSentence,
} from './correctiveActionForm'

/*
 * The corrective-action form's rules and words (plan S2.9b and its UI review):
 * the running character count, the length limit, and the 409 of a review
 * that is no longer open.
 */
describe('correctiveActionForm', () => {
  it('writes test names mid-sentence: common nouns in lower case, names with capitals as configured', () => {
    expect(testNameInSentence('Glucose')).toBe('glucose')
    expect(testNameInSentence('White blood cells')).toBe('white blood cells')
    expect(testNameInSentence('Dengue NS1 antigen')).toBe('Dengue NS1 antigen')
    expect(testNameInSentence('HIV screen')).toBe('HIV screen')
    expect(testNameInSentence('Syphilis RPR')).toBe('Syphilis RPR')
    expect(testNameInSentence('WBC')).toBe('WBC')
    expect(runNameInSentence('Glucose run of 21 Nov 2026, 10:15')).toBe(
      'glucose run of 21 Nov 2026, 10:15',
    )
    expect(runNameInSentence('Dengue NS1 antigen run of 21 Nov 2026, 10:15')).toBe(
      'Dengue NS1 antigen run of 21 Nov 2026, 10:15',
    )
  })

  it('counts the characters left, and past the limit how many too many', () => {
    expect(characterCount(0)).toBe('1,000 characters left.')
    expect(characterCount(150)).toBe('850 characters left.')
    expect(characterCount(999)).toBe('1 character left.')
    expect(characterCount(1000)).toBe('0 characters left.')
    expect(characterCount(1150)).toBe('1,150 characters, 150 too many.')
  })

  it('needs some text, at most 1,000 characters', () => {
    const issues = (action: string) =>
      correctiveActionSchema.safeParse({ action }).error?.issues.map((issue) => issue.message) ?? []
    expect(issues('   ')).toEqual(['Describe what was done about the rejected run.'])
    expect(issues('x'.repeat(1000))).toEqual([])
    expect(issues('x'.repeat(1001))).toEqual([
      'Shorten the description to 1,000 characters or fewer.',
    ])
  })

  it('says what to do when the review was closed meanwhile', () => {
    const notOpen = new ApiError(
      409,
      {
        status: 409,
        title: 'Review not open',
        detail: 'Only a rejected run with an open review can be closed.',
      },
      null,
    )
    expect(isReviewNotOpen(notOpen)).toBe(true)
    expect(correctiveActionRejection(notOpen)).toEqual([
      {
        field: null,
        message:
          'This run’s review has already been closed. Close this window to see the updated list.',
      },
    ])
    const changed = new ApiError(409, { status: 409, title: 'QC data changed' }, null)
    expect(isReviewNotOpen(changed)).toBe(false)
  })
})
