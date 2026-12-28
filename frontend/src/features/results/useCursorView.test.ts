import { renderHook } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import type { CursorPlace } from './cursorPlace'
import { kindOf, listOf, useCursorView } from './useCursorView'

/*
 * The view a cursor pager describes (M1.15, shared by the results, QC runs and
 * audit log screens; Amendment 5): the rows on screen and where they were
 * asked for, also while the next answer loads, and steps that go nowhere while
 * the rows on screen belong to another list than the address's.
 */

interface Props {
  data: { id: string } | undefined
  current: boolean
  place: CursorPlace
  list: string
}

const ALL = listOf({ department: 'haem-chem', size: 50 })
const GLUCOSE = listOf({ department: 'haem-chem', test: 'glucose', size: 50 })

/** The place and the steps (the kept answer, `last`, is read on its own below). */
function view(initial: Props) {
  return renderHook(
    (props: Props) => {
      const { shownPlace, stepsDisabled } = useCursorView(
        props.data,
        props.current,
        props.place,
        props.list,
      )
      return { shownPlace, stepsDisabled }
    },
    {
      initialProps: initial,
    },
  )
}

describe('useCursorView', () => {
  it('describes the answer for the address by the address’s place, steps allowed', () => {
    const page1 = { id: 'page-1' }
    const { result } = view({ data: page1, current: true, place: {}, list: ALL })
    expect(result.current).toEqual({
      shownPlace: { cursor: undefined, row: undefined },
      stepsDisabled: false,
    })
  })

  it('while the next page of the same list loads: the place of the rows on screen, steps kept', () => {
    const page1 = { id: 'page-1' }
    const { result, rerender } = view({
      data: page1,
      current: true,
      place: { cursor: 'A', row: 51 },
      list: ALL,
    })
    // The address moves on (another cursor); the old rows are kept as the placeholder.
    rerender({ data: page1, current: false, place: { cursor: 'B', row: 101 }, list: ALL })
    expect(result.current).toEqual({ shownPlace: { cursor: 'A', row: 51 }, stepsDisabled: false })
    // The new answer settles: its own place.
    const page3 = { id: 'page-3' }
    rerender({ data: page3, current: true, place: { cursor: 'B', row: 101 }, list: ALL })
    expect(result.current).toEqual({ shownPlace: { cursor: 'B', row: 101 }, stepsDisabled: false })
  })

  it('while another list loads (a filter, the range, the sort or the size changed): steps go nowhere', () => {
    const page2 = { id: 'page-2' }
    const { result, rerender } = view({
      data: page2,
      current: true,
      place: { cursor: 'A', row: 51 },
      list: ALL,
    })
    rerender({ data: page2, current: false, place: {}, list: GLUCOSE })
    expect(result.current).toEqual({ shownPlace: { cursor: 'A', row: 51 }, stepsDisabled: true })
    const glucose = { id: 'glucose-1' }
    rerender({ data: glucose, current: true, place: {}, list: GLUCOSE })
    expect(result.current.stepsDisabled).toBe(false)
  })

  it('rows that are not the last settled answer: their place is not known, and the steps go nowhere', () => {
    const { result } = view({
      data: { id: 'unknown' },
      current: false,
      place: { cursor: 'A', row: 51 },
      list: ALL,
    })
    expect(result.current).toEqual({ shownPlace: null, stepsDisabled: true })
  })

  it('a changed row on the same answer is followed at once (the row is display-only)', () => {
    const page2 = { id: 'page-2' }
    const { result, rerender } = view({
      data: page2,
      current: true,
      place: { cursor: 'A', row: 51 },
      list: ALL,
    })
    rerender({ data: page2, current: true, place: { cursor: 'A', row: 7 }, list: ALL })
    expect(result.current.shownPlace).toEqual({ cursor: 'A', row: 7 })
  })

  it('names a list by every parameter but the cursor', () => {
    expect(listOf({ department: 'haem-chem', cursor: 'A', size: 50 })).toBe(
      listOf({ department: 'haem-chem', cursor: 'B', size: 50 }),
    )
    expect(listOf({ department: 'haem-chem', size: 50 })).not.toBe(
      listOf({ department: 'haem-chem', size: 25 }),
    )
  })

  describe('the last settled answer, kept whole to be drawn as it was (Amendment 12, Change 2)', () => {
    interface MetaProps extends Props {
      meta: { filtered: boolean } | undefined
    }
    const kept = (initial: MetaProps) =>
      renderHook(
        (props: MetaProps) =>
          useCursorView(props.data, props.current, props.place, props.list, props.meta).last,
        { initialProps: initial },
      )

    it('is null before any answer settles', () => {
      const { result } = kept({
        data: { id: 'loading' },
        current: false,
        place: {},
        list: ALL,
        meta: undefined,
      })
      expect(result.current).toBeNull()
    })

    it('keeps the settled answer with its place, list and meta while another loads, also when the data on screen is another', () => {
      const empty = { id: 'empty-first-page' }
      const { result, rerender } = kept({
        data: empty,
        current: true,
        place: {},
        list: GLUCOSE,
        meta: { filtered: true },
      })
      const settled = {
        data: empty,
        place: { cursor: undefined, row: undefined },
        list: GLUCOSE,
        meta: { filtered: true },
      }
      expect(result.current).toEqual(settled)
      // A cursor is asked for; the placeholder is the empty first page.
      rerender({
        data: empty,
        current: false,
        place: { cursor: 'A', row: 51 },
        list: GLUCOSE,
        meta: undefined,
      })
      expect(result.current).toEqual(settled)
      // Another answer in hand that is not settled yet (a second request still running).
      rerender({ data: { id: 'other' }, current: false, place: {}, list: ALL, meta: undefined })
      expect(result.current).toEqual(settled)
      expect(result.current?.data).toBe(empty)
    })

    it('follows a meta that changes by value, not by identity', () => {
      const page = { id: 'page' }
      const { result, rerender } = kept({
        data: page,
        current: true,
        place: {},
        list: ALL,
        meta: { filtered: false },
      })
      const first = result.current
      // A new object with the same value: nothing changes.
      rerender({ data: page, current: true, place: {}, list: ALL, meta: { filtered: false } })
      expect(result.current).toBe(first)
      rerender({ data: page, current: true, place: {}, list: ALL, meta: { filtered: true } })
      expect(result.current?.meta).toEqual({ filtered: true })
    })
  })

  it('the kind of an answer: rows; no rows on the first page: empty; no rows at a cursor: no more', () => {
    expect(kindOf([1], {})).toBe('rows')
    expect(kindOf([1], { cursor: 'A' })).toBe('rows')
    expect(kindOf([], {})).toBe('empty')
    expect(kindOf([], { cursor: undefined, row: 51 })).toBe('empty')
    expect(kindOf([], { cursor: 'A', row: 51 })).toBe('no-more')
    expect(kindOf([], null)).toBe('empty')
  })
})
