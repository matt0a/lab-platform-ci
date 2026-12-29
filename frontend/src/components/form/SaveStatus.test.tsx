import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import { SaveStatus } from './SaveStatus'

describe('SaveStatus', () => {
  it('keeps one polite live region in the DOM while the state changes', () => {
    const { rerender } = render(<SaveStatus state={{ status: 'idle' }} />)
    const region = screen.getByRole('status')
    expect(region).toHaveAttribute('aria-live', 'polite')
    expect(region).toHaveAttribute('aria-atomic', 'true')
    expect(region).toBeEmptyDOMElement()

    rerender(<SaveStatus state={{ status: 'saving' }} />)
    expect(screen.getByRole('status')).toBe(region)
    expect(region).toHaveTextContent('Saving…')

    rerender(<SaveStatus state={{ status: 'saved' }} />)
    expect(screen.getByRole('status')).toBe(region)
    expect(region).toHaveTextContent('Saved.')
  })

  it('states the save time in Guyana time', () => {
    render(<SaveStatus state={{ status: 'saved', savedAt: '2026-11-16T18:32:00Z' }} />)
    expect(screen.getByRole('status')).toHaveTextContent('Saved at 14:32.')
  })

  it('states "Not saved" with the reason', () => {
    render(
      <SaveStatus
        state={{ status: 'not-saved', reason: 'fix the problems listed at the top of the form.' }}
      />,
    )
    expect(screen.getByRole('status')).toHaveTextContent(
      'Not saved: fix the problems listed at the top of the form.',
    )
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })

  it('states "Save status unknown" with retry wording, never "Not saved"', () => {
    render(
      <SaveStatus
        state={{ status: 'unknown', attempts: 3, nextRetryAt: '2026-11-16T18:33:00Z' }}
      />,
    )
    const region = screen.getByRole('status')
    expect(region).toHaveTextContent('Save status unknown')
    expect(region).toHaveTextContent('Do not enter it again.')
    expect(region).toHaveTextContent('keep retrying automatically')
    expect(region).toHaveTextContent('Retried 3 times. Next retry at 14:33.')
    expect(region).toHaveTextContent('If this does not resolve, contact the system administrator.')
    expect(region).not.toHaveTextContent('Not saved')
  })

  it('words a single retry in the singular', () => {
    render(<SaveStatus state={{ status: 'unknown', attempts: 1 }} />)
    expect(screen.getByRole('status')).toHaveTextContent('Retried 1 time.')
  })

  it('offers "Retry now" outside the live region when unknown', async () => {
    const user = userEvent.setup()
    const onRetry = vi.fn()
    render(<SaveStatus state={{ status: 'unknown' }} onRetry={onRetry} />)
    const button = screen.getByRole('button', { name: 'Retry now' })
    expect(screen.getByRole('status')).not.toContainElement(button)
    await user.tab()
    expect(button).toHaveFocus()
    await user.keyboard('{Enter}')
    expect(onRetry).toHaveBeenCalledOnce()
  })

  it('shows no retry button for other states', () => {
    render(<SaveStatus state={{ status: 'saved' }} onRetry={() => {}} />)
    expect(screen.queryByRole('button', { name: 'Retry now' })).not.toBeInTheDocument()
  })

  it('stays visible but silent when another element already announces the outcome', () => {
    render(<SaveStatus state={{ status: 'not-saved', reason: 'try again.' }} announce={false} />)
    const line = screen.getByRole('status')
    expect(line).toHaveAttribute('aria-live', 'off')
    expect(line).toHaveTextContent('Not saved: try again.')
  })

  it('the check before a save: its text beside the button, outside the live region, which stays empty (M1-U2d browser review)', () => {
    const text = 'Checking what you registered since the save that was not made…'
    const { rerender, container } = render(<SaveStatus state={{ status: 'saving' }} />)
    const region = screen.getByRole('status')
    rerender(<SaveStatus state={{ status: 'checking', text }} />)
    // The same live region, empty: the check's own status line above the form is the one announced.
    expect(screen.getByRole('status')).toBe(region)
    expect(region).toBeEmptyDOMElement()
    const shown = container.querySelector('[data-slot="save-checking"]')
    expect(shown).toHaveTextContent(text)
    expect(shown).toHaveClass('text-sm', 'text-muted')
    expect(region.contains(shown)).toBe(false)
    expect(shown?.closest('[role="status"]')).toBeNull()
    // Gone with the phase.
    rerender(<SaveStatus state={{ status: 'saving' }} />)
    expect(container.querySelector('[data-slot="save-checking"]')).toBeNull()
    expect(region).toHaveTextContent('Saving…')
  })
})
