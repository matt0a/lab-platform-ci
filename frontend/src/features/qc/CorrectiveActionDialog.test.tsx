import { act, render, screen, waitFor } from '@testing-library/react'
import type { ReactNode } from 'react'
import { useForm } from 'react-hook-form'
import { describe, expect, it, vi } from 'vitest'

import { glucoseRun } from '@/test/qcBackend'

import { CorrectiveActionDialog } from './CorrectiveActionDialog'
import type { CorrectiveActionValues } from './correctiveActionForm'

/*
 * Outcomes of earlier saves that arrive while the dialog is open (UI review of
 * 8 Dec, blocking 2; Codex M1-U2b round 3, suggestion 2): all stay listed, but
 * the live line holds only the newest, so a later outcome never announces an
 * earlier one again.
 */

const A = {
  key: '0193b000-0000-7000-8000-00000000000a',
  text: 'Your corrective action started at 12:32 did not go through. If another window still shows it, record it there. Otherwise record it again.',
}
const B = {
  key: '0193b000-0000-7000-8000-00000000000b',
  text: 'Your corrective action started at 12:40 was cancelled, so it was not saved. If another window still shows it, record it there. Otherwise record it again.',
}

function Dialog({
  outcomes,
  progress = null,
  open = true,
}: {
  outcomes: readonly { key: string; text: string }[]
  progress?: ReactNode
  open?: boolean
}) {
  const form = useForm<CorrectiveActionValues>({ defaultValues: { action: '' } })
  return (
    <CorrectiveActionDialog
      run={open ? glucoseRun('2026-11-10') : null}
      runName="Glucose run of 10 Nov 2026, 07:30"
      form={form}
      locked={false}
      blocked={false}
      closeLabel="Cancel"
      canSubmit
      errors={[]}
      failures={0}
      progress={progress}
      outcomes={outcomes}
      status={{ status: 'idle' }}
      announce
      onSubmit={vi.fn()}
      onClose={vi.fn()}
      onClosedFocus={() => false}
    />
  )
}

/** The live lines among the dialog's outcomes. */
function liveLines() {
  return screen
    .getAllByRole('status')
    .filter((element) => element.closest('[data-slot="dialog-outcome"]') !== null)
}

/** Let the frame that fills the live line run. */
const nextFrame = () =>
  act(() => new Promise<void>((resolve) => requestAnimationFrame(() => resolve())))

describe('CorrectiveActionDialog: outcomes that arrive while it is open', () => {
  it('two outcomes in separate frames: the live line holds the first, then only the second; both stay listed', async () => {
    const { rerender } = render(<Dialog outcomes={[A]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    await waitFor(() => expect(liveLines().map((line) => line.textContent)).toEqual([A.text]))

    rerender(<Dialog outcomes={[A, B]} />)
    // Before the frame that announces the second: the live line never holds the first again.
    expect(liveLines().map((line) => line.textContent)).toEqual([''])
    await nextFrame()
    await waitFor(() => expect(liveLines().map((line) => line.textContent)).toEqual([B.text]))
    // The first is still shown, but in no live region.
    const first = screen.getByText(A.text)
    expect(first.closest('[role="status"]')).toBeNull()
    expect(first.closest('[data-slot="dialog-outcome"]')).not.toBeNull()
    expect(
      screen.getAllByRole('status').filter((element) => element.textContent?.includes(A.text)),
    ).toEqual([])
  })
})

/*
 * Codex M1-U2b confirm round, finding 1: an announcement is one outcome, its key and its text.
 * Two saves started in the same minute have the same words; the second must be announced too.
 */
describe('CorrectiveActionDialog: one announcement per outcome (key and text)', () => {
  /** A second save cancelled in the same minute as A: another key, the very same words. */
  const A_AGAIN = { key: '0193b000-0000-7000-8000-00000000000c', text: A.text }
  const C = {
    key: '0193b000-0000-7000-8000-00000000000d',
    text: 'Your corrective action started at 12:51 did not go through. If another window still shows it, record it there. Otherwise record it again.',
  }

  /** Every text the live line has held from now on, in order (one entry per change). */
  function recordLive() {
    const seen: string[] = []
    const observer = new MutationObserver(() => {
      const text = liveLines()[0]?.textContent ?? null
      if (text !== null && text !== seen.at(-1)) seen.push(text)
    })
    observer.observe(document.body, { childList: true, subtree: true, characterData: true })
    return { seen, stop: () => observer.disconnect() }
  }

  async function filledWith(text: string) {
    await nextFrame()
    await waitFor(() => expect(liveLines().map((line) => line.textContent)).toEqual([text]))
  }

  it('two outcomes with the same words: the live line empties and fills again, and both are listed', async () => {
    const { rerender } = render(<Dialog outcomes={[A]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    await filledWith(A.text)
    const live = recordLive()

    rerender(<Dialog outcomes={[A, A_AGAIN]} />)
    // A new outcome: emptied at once, whatever its words.
    expect(liveLines().map((line) => line.textContent)).toEqual([''])
    await filledWith(A.text)
    live.stop()
    // The live line changed (emptied, then filled): the second is announced.
    expect(live.seen).toEqual(['', A.text])
    // Both saves are listed: one plain line, one live line, the same words.
    const outcomes = document.querySelector('[data-slot="dialog-outcome"]')!
    expect(Array.from(outcomes.querySelectorAll('p')).map((line) => line.textContent)).toEqual([
      A.text,
      A.text,
    ])
  })

  it('the same outcome again (same key, same words): nothing changes, nothing is announced again', async () => {
    const { rerender } = render(<Dialog outcomes={[A]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    await filledWith(A.text)
    const live = recordLive()
    rerender(<Dialog outcomes={[{ ...A }]} />)
    expect(liveLines().map((line) => line.textContent)).toEqual([A.text])
    await nextFrame()
    await nextFrame()
    live.stop()
    expect(live.seen).toEqual([])
    expect(liveLines().map((line) => line.textContent)).toEqual([A.text])
  })

  it('the same outcome with changed words (a test name read after the first render): announced once more, in the new words', async () => {
    const before = {
      key: A.key,
      text: 'Saved earlier: a corrective action you recorded. For a glucose run, recorded 18 Nov 2026, 12:00.',
    }
    const after = {
      key: A.key,
      text: 'Saved earlier: a corrective action you recorded. For a Glucose run, recorded 18 Nov 2026, 12:00.',
    }
    const { rerender } = render(<Dialog outcomes={[before]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    await filledWith(before.text)
    rerender(<Dialog outcomes={[after]} />)
    expect(liveLines().map((line) => line.textContent)).toEqual([''])
    await filledWith(after.text)
  })

  it('three outcomes: the live line holds each newest in turn; the earlier ones are plain lines', async () => {
    const { rerender } = render(<Dialog outcomes={[A]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    await filledWith(A.text)
    rerender(<Dialog outcomes={[A, B]} />)
    await filledWith(B.text)
    rerender(<Dialog outcomes={[A, B, C]} />)
    expect(liveLines().map((line) => line.textContent)).toEqual([''])
    await filledWith(C.text)
    const outcomes = document.querySelector('[data-slot="dialog-outcome"]')!
    expect(Array.from(outcomes.querySelectorAll('p')).map((line) => line.textContent)).toEqual([
      A.text,
      B.text,
      C.text,
    ])
    for (const text of [A.text, B.text]) {
      expect(
        screen.getAllByRole('status').filter((element) => element.textContent?.includes(text)),
      ).toEqual([])
    }
  })

  it('a newer outcome while the previous fill is still pending: the older text is never written', async () => {
    const { rerender } = render(<Dialog outcomes={[]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    rerender(<Dialog outcomes={[A]} />)
    const live = recordLive()
    // Before A's frame runs, B arrives.
    rerender(<Dialog outcomes={[A, B]} />)
    await filledWith(B.text)
    await nextFrame()
    live.stop()
    expect(live.seen).not.toContain(A.text)
    expect(live.seen.at(-1)).toBe(B.text)
  })

  it('the dialog closing, or going, while a fill is pending: nothing is written after, and no warning', async () => {
    const consoleError = vi.spyOn(console, 'error')
    const closing = render(<Dialog outcomes={[A]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    await filledWith(A.text)
    closing.rerender(<Dialog outcomes={[A, B]} />)
    // Closed before B's frame: no dialog, nothing to write into.
    closing.rerender(<Dialog outcomes={[A, B]} open={false} />)
    await nextFrame()
    await nextFrame()
    expect(screen.queryByRole('dialog')).toBeNull()
    closing.unmount()

    const going = render(<Dialog outcomes={[A]} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    going.rerender(<Dialog outcomes={[A, B]} />)
    // Gone (unmounted) with B's fill pending: the frame is cancelled.
    going.unmount()
    await nextFrame()
    await nextFrame()
    expect(consoleError).not.toHaveBeenCalled()
    consoleError.mockRestore()
  })

  it('the waiting line goes and focus falls; an outcome with the same words as the last one arrives: the live line takes the focus', async () => {
    const waiting = (
      <p tabIndex={-1} data-testid="waiting">
        An earlier save of yours, started at 12:31, is still being sent. Waiting for it…
      </p>
    )
    const { rerender } = render(<Dialog outcomes={[A]} progress={waiting} />)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    screen.getByTestId('waiting').focus()
    await filledWith(A.text)
    // Focus was on the waiting line, not fallen: the first outcome does not take it.
    expect(screen.getByTestId('waiting')).toHaveFocus()

    // The waiting line goes (its focus falls to the dialog or the page) and A_AGAIN arrives.
    rerender(<Dialog outcomes={[A, A_AGAIN]} progress={null} />)
    await filledWith(A.text)
    await waitFor(() => expect(liveLines()[0]).toHaveFocus())
  })
})
