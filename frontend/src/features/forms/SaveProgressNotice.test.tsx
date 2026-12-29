import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import type { SaveView } from './saveFlow'
import { SaveProgressNotice } from './SaveProgressNotice'

/*
 * The waiting line (plan M1.5d, D159): while a form waits for an earlier save
 * that its window is still sending, a status line says so with the save's
 * start time (Guyana time), and "Cancel the earlier save" offers to cancel it,
 * with what that means. The button is outside the locked form, works from the
 * keyboard, and does nothing more once pressed.
 */

const IDLE: SaveView<unknown> = {
  phase: 'idle',
  locked: false,
  subject: null,
  attempts: 0,
  nextRetryAt: null,
  data: null,
  savedAt: null,
  error: null,
  earlier: [],
  refused: false,
  waitingFor: null,
  stopping: null,
}

/** Started at 16:32 UTC: 12:32 in Guyana. */
const WAITING: SaveView<unknown> = {
  ...IDLE,
  phase: 'waiting',
  locked: true,
  waitingFor: { key: '0193b000-0000-7000-8000-000000000001', issuedAt: '2026-11-18T16:32:00Z' },
}

const LINE = 'An earlier save of yours, started at 12:32, is still being sent. Waiting for it…'
const MEANING =
  'Cancelling stops the earlier save unless it has already gone through. You will be told here what happened to it.'

function cancelButton() {
  return screen.getByRole('button', { name: 'Cancel the earlier save' })
}

describe('SaveProgressNotice: waiting for an earlier save (M1.5d)', () => {
  it('a status line with the start time in Guyana time, and the button described by what it does', () => {
    render(<SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />)
    expect(screen.getByRole('status')).toHaveTextContent(LINE)
    expect(cancelButton()).toBeEnabled()
    expect(cancelButton()).toHaveAttribute('type', 'button')
    expect(cancelButton()).toHaveAccessibleDescription(MEANING)
    expect(screen.queryByRole('region', { name: 'Save status unknown' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Check now' })).toBeNull()
  })

  it('pressing it cancels once; it is then disabled and a second press does nothing', async () => {
    const user = userEvent.setup()
    const onCancel = vi.fn()
    render(<SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={onCancel} />)
    await user.click(cancelButton())
    expect(onCancel).toHaveBeenCalledTimes(1)
    expect(cancelButton()).toBeDisabled()
    await user.click(cancelButton())
    expect(onCancel).toHaveBeenCalledTimes(1)
  })

  it('Tab reaches it and Enter presses it while the form below is locked (its fieldset disabled)', async () => {
    const user = userEvent.setup()
    const onCancel = vi.fn()
    render(
      <>
        <SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={onCancel} />
        <form>
          <fieldset disabled>
            <label>
              Glucose (mmol/L)
              <input type="text" />
            </label>
            <button type="submit">Save result</button>
          </fieldset>
        </form>
      </>,
    )
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeDisabled()
    expect(cancelButton().closest('fieldset')).toBeNull()
    await user.tab()
    expect(cancelButton()).toHaveFocus()
    await user.keyboard('{Enter}')
    expect(onCancel).toHaveBeenCalledTimes(1)
  })

  it('Space presses it too', async () => {
    const user = userEvent.setup()
    const onCancel = vi.fn()
    render(<SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={onCancel} />)
    await user.tab()
    await user.keyboard(' ')
    expect(onCancel).toHaveBeenCalledTimes(1)
  })

  it('a wait for another earlier save offers the button again', async () => {
    const user = userEvent.setup()
    const onCancel = vi.fn()
    const { rerender } = render(
      <SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={onCancel} />,
    )
    await user.click(cancelButton())
    expect(cancelButton()).toBeDisabled()
    rerender(
      <SaveProgressNotice
        view={{
          ...WAITING,
          waitingFor: {
            key: '0193b000-0000-7000-8000-000000000002',
            issuedAt: WAITING.waitingFor!.issuedAt,
          },
        }}
        onRetry={vi.fn()}
        onCancelEarlier={onCancel}
      />,
    )
    expect(cancelButton()).toBeEnabled()
  })

  it.each(['idle', 'checking', 'saving', 'unknown', 'saved', 'not-saved'] as const)(
    'no waiting line and no cancel button while %s',
    (phase) => {
      render(
        <SaveProgressNotice
          view={{ ...IDLE, phase, locked: phase !== 'idle' }}
          onRetry={vi.fn()}
          onCancelEarlier={vi.fn()}
        />,
      )
      expect(screen.queryByText(/is still being sent/)).toBeNull()
      expect(screen.queryByRole('button', { name: 'Cancel the earlier save' })).toBeNull()
    },
  )
})

/*
 * UI review of 8 Dec, notes 3, 4 and 7: the waiting block says the form is
 * locked; once the wait stops, the same line says what is happening ("Cancelling
 * the earlier save…" after the button, "Checking whether the earlier save went
 * through…" after the 45 s limit), keeps the focus and the block's space until
 * that save's outcome is shown, then goes.
 */
describe('SaveProgressNotice: after the wait stops (UI review of 8 Dec)', () => {
  const KEY = WAITING.waitingFor!.key
  const stopped = (endedBy: 'cancel' | 'cap'): SaveView<unknown> => ({
    ...IDLE,
    phase: 'checking',
    locked: true,
    stopping: { key: KEY, endedBy },
  })
  const line = () => screen.getByRole('status')

  it('the note says the form is locked; the button is still described by what it does', () => {
    render(<SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />)
    const note = screen.getByText('You can use the form once this is settled.', { exact: false })
    expect(note).toBeVisible()
    expect(note).toHaveTextContent(`${MEANING} You can use the form once this is settled.`)
    expect(cancelButton()).toHaveAccessibleDescription(MEANING)
  })

  it.each([
    ['cancel', 'Cancelling the earlier save…'],
    ['cap', 'Checking whether the earlier save went through…'],
  ] as const)('ended by %s: the line says so, with no button to press', (endedBy, text) => {
    render(
      <SaveProgressNotice view={stopped(endedBy)} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    expect(line()).toHaveTextContent(new RegExp(`^${text}$`))
    expect(screen.queryByRole('button')).toBeNull()
    expect(screen.queryByText(/is still being sent/)).toBeNull()
  })

  it('the block keeps its place: the button and the note stay, hidden, until the outcome is shown', () => {
    const { container, rerender } = render(
      <SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    const block = container.querySelector('[data-slot="save-waiting"]')
    rerender(
      <SaveProgressNotice view={stopped('cancel')} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    expect(container.querySelector('[data-slot="save-waiting"]')).toBe(block)
    const hidden = container.querySelector('button')
    expect(hidden).toHaveClass('invisible')
    expect(hidden).toHaveAttribute('aria-hidden', 'true')
    // Inactive and out of the Tab order, but not disabled: disabling it would let the browser
    // drop the focus before the line takes it (Codex M1-U2b round 3, finding 1).
    expect(hidden).toHaveAttribute('aria-disabled', 'true')
    expect(hidden).toHaveAttribute('tabindex', '-1')
    expect(hidden).not.toBeDisabled()

    // The outcome is shown: the block goes in the same render.
    rerender(
      <SaveProgressNotice
        view={{
          ...stopped('cancel'),
          earlier: [{ key: KEY, status: 'abandoned', issuedAt: WAITING.waitingFor!.issuedAt }],
        }}
        onRetry={vi.fn()}
        onCancelEarlier={vi.fn()}
      />,
    )
    expect(container.querySelector('[data-slot="save-waiting"]')).toBeNull()
  })

  it('a plain check when a form opens keeps its own line', () => {
    render(
      <SaveProgressNotice
        view={{ ...IDLE, phase: 'checking', locked: true }}
        onRetry={vi.fn()}
        onCancelEarlier={vi.fn()}
      />,
    )
    expect(line()).toHaveTextContent(/^Checking for earlier saves in this department…$/)
  })

  it('pressing the button moves the focus to the line, which keeps it after the wait stops', async () => {
    const user = userEvent.setup()
    const { rerender } = render(
      <SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    await user.click(cancelButton())
    expect(line()).toHaveFocus()
    expect(line()).toHaveAttribute('tabindex', '-1')
    rerender(
      <SaveProgressNotice view={stopped('cancel')} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    expect(line()).toHaveTextContent('Cancelling the earlier save…')
    expect(line()).toHaveFocus()
  })

  it('the cap ending the wait with the focus on the button: the line takes it', async () => {
    const user = userEvent.setup()
    const { rerender } = render(
      <SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    await user.tab()
    expect(cancelButton()).toHaveFocus()
    rerender(
      <SaveProgressNotice view={stopped('cap')} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    expect(line()).toHaveTextContent('Checking whether the earlier save went through…')
    expect(line()).toHaveFocus()
  })

  it('the cap ending the wait while the browser drops the focus from the button: the line still takes it, never the page (Codex round 3, finding 1)', async () => {
    const user = userEvent.setup()
    const { rerender } = render(
      <SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    await user.tab()
    expect(cancelButton()).toHaveFocus()
    // As a browser that blurs a control as it changes: the focus falls to the page, no next element.
    cancelButton().blur()
    expect(document.activeElement).toBe(document.body)
    rerender(
      <SaveProgressNotice view={stopped('cap')} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />,
    )
    expect(line()).toHaveFocus()
  })

  it('focus moved on to another element before the cap stays there', async () => {
    const user = userEvent.setup()
    const { rerender } = render(
      <>
        <SaveProgressNotice view={WAITING} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />
        <a href="#elsewhere">Elsewhere</a>
      </>,
    )
    await user.tab()
    expect(cancelButton()).toHaveFocus()
    await user.tab()
    const elsewhere = screen.getByRole('link', { name: 'Elsewhere' })
    expect(elsewhere).toHaveFocus()
    rerender(
      <>
        <SaveProgressNotice view={stopped('cap')} onRetry={vi.fn()} onCancelEarlier={vi.fn()} />
        <a href="#elsewhere">Elsewhere</a>
      </>,
    )
    expect(elsewhere).toHaveFocus()
    expect(line()).not.toHaveFocus()
  })
})
