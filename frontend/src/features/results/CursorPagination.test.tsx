import { createRef } from 'react'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import { ApiError } from '@/api/problem'

import { CursorPagination } from './CursorPagination'
import {
  answerOf,
  cursorPosition,
  cursorShortLine,
  cursorSummary,
  isCursorRefusal,
  nextPlace,
  previousPlace,
  type CursorAnswer,
  type CursorPlace,
} from './cursorPlace'

/*
 * The cursor pager (main-application plan M1.14, Amendment 5; Amendment 10):
 * "First page", "Previous page" and "Next page" from the API's cursors, the
 * summary line and the pager's short line from the answer on screen and the
 * display-only `row`, and "No more records." for a cursor whose answer has no
 * rows. The bounds of `row` are checked here, against an answer: a position is
 * known (shown) or unknown (left out), and the answer's cursors only ever
 * withdraw it (Amendment 10, Change 1); nothing is clamped or derived.
 */

const NOUN = { one: 'result', other: 'results' } as const

/** A synthetic answer: `count` rows on screen of `total`, with the cursors given. */
function answer(count: number, total: number, cursors: Partial<CursorAnswer> = {}): CursorAnswer {
  return {
    itemCount: count,
    totalItems: total,
    size: 50,
    nextCursor: null,
    previousCursor: null,
    ...cursors,
  }
}

const NEXT = 'eyJuZXh0Ijp0cnVlfQ'
const PREVIOUS = 'eyJwcmV2aW91cyI6dHJ1ZX0'
const HERE = 'eyJoZXJlIjp0cnVlfQ'
/** Both cursors: a page in the middle of a list. */
const BOTH = { nextCursor: NEXT, previousCursor: PREVIOUS }

/**
 * The pager's links as `?cursor=…&row=…` addresses, so the targets can be read. A temporarily
 * unavailable one (Amendment 12; M1-U6 Codex round 3) has no address, the link role,
 * `aria-disabled` and a tab stop, as the screens' router links render it.
 */
const link = (target: CursorPlace, label: string, className: string, disabled: boolean) => {
  const query = new URLSearchParams()
  if (target.cursor) query.set('cursor', target.cursor)
  if (target.row !== undefined) query.set('row', String(target.row))
  return (
    <a
      href={disabled ? undefined : `?${query.toString()}`}
      role={disabled ? 'link' : undefined}
      tabIndex={disabled ? 0 : undefined}
      className={className}
      aria-disabled={disabled || undefined}
    >
      {label}
    </a>
  )
}

const hrefOf = (name: string) => screen.getByRole('link', { name }).getAttribute('href')

/**
 * An unavailable step (Amendment 10, Change 4): exposed with the link role and its disabled
 * state, not an anchor and without an address, and not reached by Tab.
 */
function expectUnavailableStep(step: HTMLElement) {
  expect(step).toHaveAttribute('role', 'link')
  expect(step).toHaveAttribute('aria-disabled', 'true')
  expect(step.tagName).not.toBe('A')
  expect(step).not.toHaveAttribute('href')
  expect(step).not.toHaveAttribute('tabindex')
  expect(step.tabIndex).toBe(-1)
}

describe('the position of the answer on screen', () => {
  it('is 1 on the first page (no cursor), whatever the row says, while its cursors agree', () => {
    expect(cursorPosition({}, answer(50, 120, { nextCursor: NEXT }))).toBe(1)
    expect(cursorPosition({ row: 77 }, answer(50, 120, { nextCursor: NEXT }))).toBe(1)
    // A first page that is also the last.
    expect(cursorPosition({}, answer(3, 3))).toBe(1)
  })

  it('is the row of a cursor page while it fits the answer and its cursors agree', () => {
    expect(cursorPosition({ cursor: HERE, row: 51 }, answer(50, 120, BOTH))).toBe(51)
    // A short last page, rows 101 to 120.
    expect(
      cursorPosition({ cursor: HERE, row: 101 }, answer(20, 120, { previousCursor: PREVIOUS })),
    ).toBe(101)
    // One row: 101 to 101 of 101.
    expect(
      cursorPosition({ cursor: HERE, row: 101 }, answer(1, 101, { previousCursor: PREVIOUS })),
    ).toBe(101)
    // A cursor page back at 1 (reached with "Previous page"), with no page before it.
    expect(cursorPosition({ cursor: HERE, row: 1 }, answer(50, 120, { nextCursor: NEXT }))).toBe(1)
  })

  it.each([
    ['missing', undefined],
    ['zero', 0],
    ['negative', -3],
    ['a fraction', 1.5],
    ['not a number', Number.NaN],
    ['above the total', 121],
    ['with the rows shown, beyond the total (71 + 50 - 1 > 120)', 72],
  ])('is unknown with the row %s', (_, row) => {
    expect(cursorPosition({ cursor: HERE, row }, answer(50, 120, BOTH))).toBeNull()
  })

  it('is unknown when the place of the rows is not known at all', () => {
    expect(cursorPosition(null, answer(50, 120, BOTH))).toBeNull()
  })

  it('follows the answer on screen: a total that shrank between answers makes a row unknown', () => {
    const last = { previousCursor: PREVIOUS }
    expect(cursorPosition({ cursor: HERE, row: 101 }, answer(20, 120, last))).toBe(101)
    expect(cursorPosition({ cursor: HERE, row: 101 }, answer(20, 110, last))).toBeNull()
  })
})

describe('the cursors only withdraw a position (Amendment 10, Change 1)', () => {
  describe('(a) at 1 there is no page before', () => {
    it('holds: the first page without a previous cursor', () => {
      expect(cursorPosition({}, answer(50, 120, { nextCursor: NEXT }))).toBe(1)
      expect(cursorPosition({ cursor: HERE, row: 1 }, answer(50, 120, { nextCursor: NEXT }))).toBe(
        1,
      )
    })
    it('fails: a position of 1 with a previous cursor (rows were added before it)', () => {
      expect(cursorPosition({}, answer(50, 121, BOTH))).toBeNull()
      expect(cursorPosition({ cursor: HERE, row: 1 }, answer(50, 121, BOTH))).toBeNull()
      expect(cursorSummary({ cursor: HERE, row: 1 }, answer(50, 121, BOTH), NOUN)).toBe(
        'Showing 50 of 121 results.',
      )
    })
  })

  describe('(b) above 1 there is a page before', () => {
    it('holds: a row above 1 with a previous cursor', () => {
      expect(cursorPosition({ cursor: HERE, row: 51 }, answer(50, 120, BOTH))).toBe(51)
    })
    it('fails: a row above 1 without one', () => {
      expect(
        cursorPosition({ cursor: HERE, row: 51 }, answer(50, 120, { nextCursor: NEXT })),
      ).toBeNull()
    })
  })

  describe('(c) with a next cursor, the last row is below the total', () => {
    it('holds: a middle page', () => {
      expect(cursorPosition({ cursor: HERE, row: 51 }, answer(50, 120, BOTH))).toBe(51)
    })
    it('fails: a page with a next cursor whose last row equals the total', () => {
      expect(cursorPosition({ cursor: HERE, row: 71 }, answer(50, 120, BOTH))).toBeNull()
      expect(cursorPosition({}, answer(50, 50, { nextCursor: NEXT }))).toBeNull()
    })
  })

  describe('(d) without a next cursor, the last row is the total', () => {
    it('holds: a last page', () => {
      expect(
        cursorPosition({ cursor: HERE, row: 101 }, answer(20, 120, { previousCursor: PREVIOUS })),
      ).toBe(101)
    })
    it('fails: a last page whose last row is one below the total', () => {
      expect(
        cursorPosition({ cursor: HERE, row: 100 }, answer(20, 120, { previousCursor: PREVIOUS })),
      ).toBeNull()
    })
    it('fails: a last page whose last row would be one above the total', () => {
      expect(
        cursorPosition({ cursor: HERE, row: 102 }, answer(20, 120, { previousCursor: PREVIOUS })),
      ).toBeNull()
    })
    it('fails: a first page with no next cursor whose rows are fewer than the total', () => {
      expect(cursorPosition({}, answer(50, 120))).toBeNull()
    })
    it('fails: a first page with no next cursor whose rows are MORE than the total (equality, M1-U6 Codex round 2)', () => {
      // A request without a cursor, 50 rows of a total of 49, both cursors null.
      const shown = answer(50, 49)
      expect(cursorPosition({}, shown)).toBeNull()
      expect(cursorSummary({}, shown, NOUN)).toBe('Showing 50 of 49 results.')
      expect(cursorShortLine({}, shown)).toBe('50 shown of 49')
      // And the exact case still holds.
      expect(cursorPosition({}, answer(49, 49))).toBe(1)
      expect(cursorShortLine({}, answer(49, 49))).toBe('1 to 49 of 49')
    })
  })

  it('regression (Codex round 1): rows 51 to 100 with no next cursor and a total of 101 give "Showing 50 of 101"', () => {
    const shown = answer(50, 101, { previousCursor: PREVIOUS })
    expect(cursorPosition({ cursor: HERE, row: 51 }, shown)).toBeNull()
    expect(cursorSummary({ cursor: HERE, row: 51 }, shown, NOUN)).toBe('Showing 50 of 101 results.')
  })

  it('regression (Codex round 1): a middle page of 25 at row 26 with a previous and no next cursor, total 55, gives "Showing 25 of 55"', () => {
    const shown = { ...answer(25, 55, { previousCursor: PREVIOUS }), size: 25 }
    expect(cursorPosition({ cursor: HERE, row: 26 }, shown)).toBeNull()
    expect(cursorSummary({ cursor: HERE, row: 26 }, shown, NOUN)).toBe('Showing 25 of 55 results.')
  })

  it('a withdrawn position: Next and Previous leave the row out', () => {
    // Row 7 on a last page of 20 of 120: (d) fails.
    const shown = answer(20, 120, { previousCursor: PREVIOUS })
    expect(cursorPosition({ cursor: HERE, row: 7 }, shown)).toBeNull()
    expect(previousPlace({ cursor: HERE, row: 7 }, shown)).toEqual({ cursor: PREVIOUS })
    const middle = answer(50, 121, BOTH)
    expect(nextPlace({ cursor: HERE, row: 1 }, middle)).toEqual({ cursor: NEXT })
    expect(previousPlace({ cursor: HERE, row: 1 }, middle)).toEqual({ cursor: PREVIOUS })
  })

  it('an answer with no rows gives no line', () => {
    expect(cursorSummary({ cursor: HERE, row: 51 }, answer(0, 120), NOUN)).toBeNull()
    expect(cursorShortLine({ cursor: HERE, row: 51 }, answer(0, 120))).toBeNull()
  })
})

describe('the summary line', () => {
  it('known, with rows: "Showing 51 to 100 of 1,234 results."', () => {
    expect(cursorSummary({ cursor: HERE, row: 51 }, answer(50, 1234, BOTH), NOUN)).toBe(
      'Showing 51 to 100 of 1,234 results.',
    )
    expect(cursorSummary({}, answer(3, 3), NOUN)).toBe('Showing 1 to 3 of 3 results.')
  })

  it('known, one row: "Showing 101 to 101 of 101 results."; one in all: "result"', () => {
    expect(
      cursorSummary({ cursor: HERE, row: 101 }, answer(1, 101, { previousCursor: PREVIOUS }), NOUN),
    ).toBe('Showing 101 to 101 of 101 results.')
    expect(cursorSummary({}, answer(1, 1), NOUN)).toBe('Showing 1 to 1 of 1 result.')
  })

  it('unknown, with rows: the rows shown and the total, "Showing 50 of 1,234 results."', () => {
    expect(cursorSummary({ cursor: HERE }, answer(50, 1234, BOTH), NOUN)).toBe(
      'Showing 50 of 1,234 results.',
    )
    expect(cursorSummary({ cursor: HERE, row: 5000 }, answer(50, 1234, BOTH), NOUN)).toBe(
      'Showing 50 of 1,234 results.',
    )
  })

  it('no rows: no line', () => {
    expect(cursorSummary({ cursor: HERE, row: 51 }, answer(0, 120), NOUN)).toBeNull()
    expect(cursorSummary({}, answer(0, 0), NOUN)).toBeNull()
  })

  it('takes the list’s own words after the noun: ", newest first" for QC runs and the audit log (M1.15)', () => {
    const runs = { one: 'run', other: 'runs', after: ', newest first' }
    expect(cursorSummary({ cursor: HERE, row: 51 }, answer(50, 180, BOTH), runs)).toBe(
      'Showing 51 to 100 of 180 runs, newest first.',
    )
    expect(cursorSummary({ cursor: HERE }, answer(50, 180, BOTH), runs)).toBe(
      'Showing 50 of 180 runs, newest first.',
    )
    expect(cursorSummary({}, answer(1, 1), runs)).toBe('Showing 1 to 1 of 1 run, newest first.')
  })

  it('reads an API page as the pager does; missing cursor fields mean no other page', () => {
    expect(
      answerOf({ items: [1, 2], totalItems: 9, size: 2, nextCursor: NEXT, previousCursor: null }),
    ).toEqual({ itemCount: 2, totalItems: 9, size: 2, nextCursor: NEXT, previousCursor: null })
    const older = { items: [1], totalItems: 1, size: 50 } as unknown as Parameters<
      typeof answerOf
    >[0]
    expect(answerOf(older)).toMatchObject({ nextCursor: null, previousCursor: null })
  })

  it('the total is always the answer’s own, also when it changed between answers', () => {
    expect(cursorSummary({ cursor: HERE, row: 51 }, answer(50, 130, BOTH), NOUN)).toBe(
      'Showing 51 to 100 of 130 results.',
    )
  })
})

describe('the pager’s short line (Amendment 10, Change 2; Amendment 12, Change 3)', () => {
  it('known: "51 to 100 of 2,047"; unknown: "50 shown of 2,047"; no rows: nothing', () => {
    expect(cursorShortLine({ cursor: HERE, row: 51 }, answer(50, 2047, BOTH))).toBe(
      '51 to 100 of 2,047',
    )
    expect(cursorShortLine({ cursor: HERE }, answer(50, 2047, BOTH))).toBe('50 shown of 2,047')
    // One row of an unknown position names what it counts, so it does not read like page 1.
    expect(cursorShortLine({ cursor: HERE }, answer(1, 121, { nextCursor: NEXT }))).toBe(
      '1 shown of 121',
    )
    expect(cursorShortLine({}, answer(0, 0))).toBeNull()
  })
})

describe('next and previous', () => {
  it('from a known position: Next adds the rows shown, Previous takes off the page size', () => {
    const shown = answer(50, 1234, BOTH)
    expect(nextPlace({ cursor: HERE, row: 51 }, shown)).toEqual({ cursor: NEXT, row: 101 })
    expect(previousPlace({ cursor: HERE, row: 51 }, shown)).toEqual({ cursor: PREVIOUS, row: 1 })
    // From the first page.
    expect(nextPlace({}, answer(50, 1234, { nextCursor: NEXT }))).toEqual({ cursor: NEXT, row: 51 })
  })

  it('leaves the row out where Previous would go below 1', () => {
    const shown = answer(50, 1234, BOTH)
    expect(previousPlace({ cursor: HERE, row: 30 }, shown)).toEqual({ cursor: PREVIOUS })
  })

  it('from an unknown position: both leave the row out', () => {
    const shown = answer(50, 1234, BOTH)
    expect(nextPlace({ cursor: HERE }, shown)).toEqual({ cursor: NEXT })
    expect(previousPlace({ cursor: HERE }, shown)).toEqual({ cursor: PREVIOUS })
    expect(nextPlace(null, shown)).toEqual({ cursor: NEXT })
  })

  it('goes nowhere at an end (the API’s cursor is null)', () => {
    expect(nextPlace({}, answer(50, 50))).toBeNull()
    expect(previousPlace({}, answer(50, 50))).toBeNull()
  })
})

describe('CursorPagination', () => {
  it('on the first page: Next page a link; First page and Previous page unavailable; the short line; the page size', () => {
    const onSizeChange = vi.fn()
    render(
      <CursorPagination
        place={{}}
        answer={answer(50, 120, { nextCursor: NEXT })}
        size={50}
        onSizeChange={onSizeChange}
        renderLink={link}
      />,
    )
    const pages = screen.getByRole('navigation', { name: 'Pages' })
    expectUnavailableStep(within(pages).getByRole('link', { name: 'First page' }))
    expectUnavailableStep(within(pages).getByRole('link', { name: 'Previous page' }))
    expect(hrefOf('Next page')).toBe(`?cursor=${NEXT}&row=51`)
    // The short line first, then the three steps, so the steps keep their places (Amendment 12).
    expect(
      within(pages)
        .getAllByRole('listitem')
        .map((item) => item.textContent),
    ).toEqual(['1 to 50 of 120', 'First page', 'Previous page', 'Next page'])
    expect(screen.getByRole('combobox', { name: 'Results per page' })).toHaveValue('50')
    // The sentence is the list's, above the rows: the pager does not repeat it.
    expect(screen.queryByText(/^Showing /)).toBeNull()
  })

  it('on a middle page: all three steps, with the rows of the pages they reach; First page has no cursor or row', () => {
    render(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        renderLink={link}
      />,
    )
    expect(hrefOf('First page')).toBe('?')
    expect(hrefOf('Previous page')).toBe(`?cursor=${PREVIOUS}&row=1`)
    expect(hrefOf('Next page')).toBe(`?cursor=${NEXT}&row=101`)
    expect(document.querySelector('[data-slot="pager-position"]')).toHaveTextContent(
      '51 to 100 of 120',
    )
    // No page-size control where the screen gives none.
    expect(screen.queryByRole('combobox')).toBeNull()
  })

  it('on the last page: Next page unavailable, First page and Previous page links', () => {
    render(
      <CursorPagination
        place={{ cursor: HERE, row: 101 }}
        answer={answer(20, 120, { previousCursor: PREVIOUS })}
        renderLink={link}
      />,
    )
    const pages = screen.getByRole('navigation', { name: 'Pages' })
    expectUnavailableStep(within(pages).getByRole('link', { name: 'Next page' }))
    expect(hrefOf('Previous page')).toBe(`?cursor=${PREVIOUS}&row=51`)
    expect(hrefOf('First page')).toBe('?')
    expect(document.querySelector('[data-slot="pager-position"]')).toHaveTextContent(
      '101 to 120 of 120',
    )
  })

  it('from an unknown position: links without a row, the short line without positions', () => {
    render(
      <CursorPagination
        place={{ cursor: HERE }}
        answer={answer(50, 120, BOTH)}
        renderLink={link}
      />,
    )
    expect(hrefOf('Previous page')).toBe(`?cursor=${PREVIOUS}`)
    expect(hrefOf('Next page')).toBe(`?cursor=${NEXT}`)
    expect(document.querySelector('[data-slot="pager-position"]')).toHaveTextContent(
      /^50 shown of 120$/,
    )
  })

  it('the short line is plain text: not a live region and never a focus target', () => {
    render(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        renderLink={link}
      />,
    )
    const line = document.querySelector('[data-slot="pager-position"]') as HTMLElement
    expect(line.closest('[role="status"], [role="alert"], [aria-live]')).toBeNull()
    expect(line).not.toHaveAttribute('tabindex')
    expect(line.tabIndex).toBe(-1)
  })

  it('while the rows on screen are kept: the short line describes them, followed by "Updating…"', () => {
    render(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        renderLink={link}
        updating
      />,
    )
    expect(document.querySelector('[data-slot="pager-position"]')).toHaveTextContent(
      '51 to 100 of 120 Updating…',
    )
  })

  it('on a single page: no steps and no empty navigation, the page size stays (S3.6)', () => {
    render(
      <CursorPagination
        place={{}}
        answer={answer(3, 3)}
        size={50}
        onSizeChange={vi.fn()}
        renderLink={link}
      />,
    )
    expect(screen.queryByRole('navigation')).toBeNull()
    expect(screen.queryByRole('link')).toBeNull()
    expect(document.querySelectorAll('[aria-disabled="true"]')).toHaveLength(0)
    expect(screen.getByRole('combobox', { name: 'Results per page' })).toBeVisible()
  })

  it('a cursor whose answer has no rows: "No more records." and the way to the first page, no summary', () => {
    render(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(0, 120)}
        size={50}
        onSizeChange={vi.fn()}
        renderLink={link}
      />,
    )
    expect(screen.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
    // The first page: no cursor, no row.
    expect(hrefOf('Go to the first page')).toBe('?')
    expect(screen.queryByText(/^Showing /)).toBeNull()
    expect(screen.queryByRole('link', { name: /^(First|Previous|Next) page$/ })).toBeNull()
    expect(screen.getByText('The list may have changed since this link was made.')).toBeVisible()
    expect(screen.queryByRole('navigation')).toBeNull()
    expect(document.querySelector('[data-slot="pager-position"]')).toBeNull()
  })

  it('gives the "No more records." heading to the screen, to move focus to it', () => {
    const emptyTitleRef = createRef<HTMLHeadingElement>()
    render(
      <CursorPagination
        place={{ cursor: HERE }}
        answer={answer(0, 120)}
        renderLink={link}
        emptyTitleRef={emptyTitleRef}
      />,
    )
    expect(emptyTitleRef.current).toBe(screen.getByRole('heading', { name: 'No more records.' }))
    expect(emptyTitleRef.current).toHaveAttribute('tabindex', '-1')
  })

  it('the order of the parts: the short line, then First page, Previous page and Next page, also while updating (Amendment 12, Change 1)', () => {
    const { rerender } = render(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        size={50}
        onSizeChange={vi.fn()}
        renderLink={link}
      />,
    )
    const parts = () =>
      Array.from(
        screen.getByRole('navigation', { name: 'Pages' }).querySelectorAll(':scope li'),
      ).map((item) => (item.hasAttribute('data-slot') ? 'line' : item.textContent))
    expect(parts()).toEqual(['line', 'First page', 'Previous page', 'Next page'])
    rerender(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        size={50}
        onSizeChange={vi.fn()}
        renderLink={link}
        updating
      />,
    )
    expect(parts()).toEqual(['line', 'First page', 'Previous page', 'Next page'])
    // The steps do not wrap under the line: one row of parts.
    expect(screen.getByRole('navigation', { name: 'Pages' }).querySelector('ul')).not.toHaveClass(
      'flex-wrap',
    )
    // Right-aligned also beside the page-size select, so on a line of its own when the pager
    // wraps the steps stay the right-hand end (Amendment 12, Change 1).
    expect(screen.getByRole('navigation', { name: 'Pages' })).toHaveClass('ml-auto')
  })

  it('a step is as wide available or not: the same classes for its size', () => {
    render(
      <CursorPagination
        place={{}}
        answer={answer(50, 120, { nextCursor: NEXT })}
        renderLink={link}
      />,
    )
    const sizing = (element: HTMLElement) =>
      element.className
        .split(/\s+/)
        .filter(
          (name) =>
            /^(h-|px-|py-|min-w|w-|text-|border)/.test(name) && !name.startsWith('text-text'),
        )
        .sort()
    expect(sizing(screen.getByRole('link', { name: 'First page' }))).toEqual(
      sizing(screen.getByRole('link', { name: 'Next page' })),
    )
  })

  it('while a request is pending: every step that leads somewhere stays a link, temporarily unavailable and still tabbable; an end of the list stays a span (Amendment 12, Change 2)', async () => {
    const { rerender } = render(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        size={50}
        onSizeChange={vi.fn()}
        renderLink={link}
      />,
    )
    const pages = screen.getByRole('navigation', { name: 'Pages' })
    const before = within(pages).getAllByRole('link')
    rerender(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        size={50}
        onSizeChange={vi.fn()}
        renderLink={link}
        updating
      />,
    )
    const during = within(pages).getAllByRole('link')
    expect(during.map((step) => step.textContent)).toEqual([
      'First page',
      'Previous page',
      'Next page',
    ])
    for (const [index, step] of during.entries()) {
      // The same anchor, kept: one that had focus keeps it.
      expect(step).toBe(before[index])
      expect(step.tagName).toBe('A')
      expect(step).toHaveAttribute('aria-disabled', 'true')
      // No address at all while pending: no step carries the kept answer's cursors.
      expect(step).not.toHaveAttribute('href')
      expect(step).toHaveAttribute('role', 'link')
    }
    expect(document.body.innerHTML).not.toContain(NEXT)
    expect(document.body.innerHTML).not.toContain(PREVIOUS)
    // Still in the tab order while pending.
    const select = screen.getByRole('combobox', { name: 'Results per page' })
    select.focus()
    const user = userEvent.setup()
    await user.tab()
    expect(document.activeElement).toBe(during[0])

    // At the end of the list: Next page is a span, pending or not.
    rerender(
      <CursorPagination
        place={{ cursor: HERE, row: 101 }}
        answer={answer(20, 120, { previousCursor: PREVIOUS })}
        renderLink={link}
        updating
      />,
    )
    expectUnavailableStep(within(pages).getByRole('link', { name: 'Next page' }))
  })

  it('"No more records." kept while a request is pending: marked as updating, its link the same anchor, temporarily unavailable (Amendment 12, Change 2)', () => {
    const { rerender } = render(
      <CursorPagination place={{ cursor: HERE }} answer={answer(0, 120)} renderLink={link} />,
    )
    const before = screen.getByRole('link', { name: 'Go to the first page' })
    expect(before).not.toHaveAttribute('aria-disabled')
    expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull()
    rerender(
      <CursorPagination
        place={{ cursor: HERE }}
        answer={answer(0, 120)}
        renderLink={link}
        updating
      />,
    )
    const during = screen.getByRole('link', { name: 'Go to the first page' })
    expect(during).toBe(before)
    expect(during).toHaveAttribute('aria-disabled', 'true')
    expect(screen.getByRole('heading', { name: 'No more records.' })).toBeVisible()
    expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
      'Updating…',
    )
    expect(document.querySelector('[data-slot="empty-state"]')).toHaveAttribute('aria-busy', 'true')
    // Plain text: nothing is announced.
    expect(
      document
        .querySelector('[data-slot="empty-state-updating"]')!
        .closest('[role="status"], [role="alert"], [aria-live]'),
    ).toBeNull()
  })

  it('Tab reaches the available steps only', async () => {
    render(
      <CursorPagination
        place={{}}
        answer={answer(50, 120, { nextCursor: NEXT })}
        renderLink={link}
      />,
    )
    const user = userEvent.setup()
    await user.tab()
    expect(document.activeElement).toBe(screen.getByRole('link', { name: 'Next page' }))
    await user.tab()
    expect(document.activeElement).toBe(document.body)
  })

  it('looks like its sibling: secondary buttons for the steps, the page-size label', () => {
    render(
      <CursorPagination
        place={{ cursor: HERE, row: 51 }}
        answer={answer(50, 120, BOTH)}
        size={25}
        onSizeChange={vi.fn()}
        sizeLabel="Runs per page"
        renderLink={link}
      />,
    )
    expect(screen.getByRole('link', { name: 'Next page' })).toHaveClass('border-border-strong')
    expect(screen.getByRole('link', { name: 'First page' })).toHaveClass('border-border-strong')
    expect(screen.getByRole('combobox', { name: 'Runs per page' })).toHaveValue('25')
  })
})

describe('isCursorRefusal', () => {
  it('is a 400 with a field error on cursor, and nothing else', () => {
    const refusal = (field: string, status = 400) =>
      new ApiError(status, { status, errors: [{ field, message: 'is not valid' }] }, null)
    expect(isCursorRefusal(refusal('cursor'))).toBe(true)
    expect(isCursorRefusal(refusal('page'))).toBe(false)
    expect(isCursorRefusal(refusal('cursor', 500))).toBe(false)
    expect(isCursorRefusal(new Error('cursor'))).toBe(false)
    expect(isCursorRefusal(null)).toBe(false)
  })
})
