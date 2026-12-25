import { act, cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { announceSignedIn } from '@/api/identity'
import { resetSession, signIn } from '@/test/fakeApi'
import { sessionStore } from '@/api/session'

import type { SaveKind } from './entryMemory'
import {
  CORRECTIVE_ACTION_FAILED_BODY,
  QC_RUN_FAILED_BODY,
  RESULT_FAILED_BODY,
  SAMPLE_FAILED_BODY_GENERATED,
  SAMPLE_FAILED_BODY_TYPED,
} from './checkpointText'
import { SaveCheckpoint } from './SaveCheckpoint'
import type { Checkpoint, SaveView } from './saveFlow'

/*
 * Plan M1.6d (Amendment 8, D166): the panel of the check before a save that
 * follows an earlier save that was not made. Its two phases, its texts for the
 * four kinds exactly as the plan's tables give them, the focused default, items
 * with and without details, the "more" line, the failure variants, and that it
 * shows nothing once the session has ended or another user has signed in.
 * Synthetic values only: accession numbers like NPHRL-261208-0012, patient
 * codes like P-7F3K9Q.
 */

/** A listed sample: only what the item shows, and an id. */
interface Listed {
  id: string
  accessionNo: string
  patientCode: string
  received: string
}

const OWNER = 'haemchem.entry'
const DEPARTMENT = 'Haematology/Chemistry'

/** 14:38 UTC is 10:38 in Guyana; 14:41 is 10:41; 14:44 is 10:44. */
const SINCE = '2026-12-08T14:38:00Z'
const SAVED_FIRST = '2026-12-08T14:41:00Z'
const SAVED_SECOND = '2026-12-08T14:44:00Z'
const SAVED_THIRD = '2026-12-08T14:47:00Z'

const SAME: Listed = {
  id: '0193a1b2-0000-7000-8000-000000000101',
  accessionNo: 'NPHRL-261208-0012',
  patientCode: 'P-7F3K9Q',
  received: '8 Dec 2026, 10:30',
}
const UNRELATED: Listed = {
  id: '0193a1b2-0000-7000-8000-000000000102',
  accessionNo: 'NPHRL-261208-0013',
  patientCode: 'P-4HQ2KM',
  received: '8 Dec 2026, 10:20',
}

const IDLE: SaveView<Listed> = {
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
  checkpoint: null,
}

function confirming(checkpoint: Partial<Checkpoint<Listed>> = {}): SaveView<Listed> {
  return {
    ...IDLE,
    phase: 'confirming',
    locked: true,
    subject: 'the new sample',
    checkpoint: {
      since: SINCE,
      saves: [
        { savedAt: SAVED_FIRST, record: UNRELATED },
        { savedAt: SAVED_SECOND, record: SAME },
        { savedAt: SAVED_THIRD, record: null },
      ],
      more: false,
      failure: null,
      ...checkpoint,
    },
  }
}

const CHECKING: SaveView<Listed> = {
  ...IDLE,
  phase: 'checking-since',
  locked: true,
  subject: 'the new sample',
  checkpoint: { since: SINCE, saves: [], more: false, failure: null },
}

function handlers() {
  return { onBack: vi.fn(), onSave: vi.fn(), onDiscard: vi.fn(), onRetry: vi.fn() }
}

function renderPanel(
  view: SaveView<Listed>,
  options: { kind?: SaveKind; failureBody?: string; typed?: string | null } = {},
) {
  const calls = handlers()
  const typed = options.typed === undefined ? SAME.accessionNo : options.typed
  const props = {
    kind: options.kind ?? ('sample' as SaveKind),
    department: DEPARTMENT,
    describe: (sample: Listed) =>
      `${sample.accessionNo}: patient ${sample.patientCode}, received ${sample.received}.`,
    fact: (sample: Listed) =>
      typed !== null && sample.accessionNo === typed
        ? 'Same accession number as the one in the form.'
        : null,
    failureBody: options.failureBody ?? SAMPLE_FAILED_BODY_GENERATED,
    ...calls,
  }
  const rendered = render(<SaveCheckpoint view={view} {...props} />)
  return {
    ...calls,
    rerender: (next: SaveView<Listed>) =>
      rendered.rerender(<SaveCheckpoint view={next} {...props} />),
  }
}

function buttonNames(region: HTMLElement): string[] {
  return within(region)
    .getAllByRole('button')
    .map((button) => button.textContent ?? '')
}

describe('SaveCheckpoint (M1.6d, Amendment 8)', () => {
  beforeEach(() => {
    resetSession()
    signIn()
    announceSignedIn(OWNER)
  })
  afterEach(() => {
    resetSession()
  })

  it('"checking-since" is one status line, and nothing else', () => {
    renderPanel(CHECKING)
    const line = screen.getByRole('status')
    expect(line).toHaveTextContent(
      /^Checking what you registered since the save that was not made…$/,
    )
    expect(screen.queryByRole('region')).toBeNull()
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('renders nothing in the other phases', () => {
    for (const phase of ['idle', 'saving', 'unknown', 'checking', 'saved', 'not-saved'] as const) {
      const { container } = render(
        <SaveCheckpoint
          view={{ ...IDLE, phase }}
          kind="sample"
          department={DEPARTMENT}
          describe={() => 'never shown'}
          failureBody={SAMPLE_FAILED_BODY_GENERATED}
          {...handlers()}
        />,
      )
      expect(container).toBeEmptyDOMElement()
    }
  })

  it('"confirming": a region named by its heading, the introduction, the saves oldest first, focus on "Back to the form"', () => {
    renderPanel(confirming())
    const region = screen.getByRole('region', { name: 'Was this sample already registered?' })
    expect(within(region).getByRole('heading', { level: 2 })).toHaveTextContent(
      'Was this sample already registered?',
    )
    expect(region).toHaveTextContent(
      'Your sample registration started at 10:38 was not saved. Since then you registered these samples in Haematology/Chemistry. Compare them with the one in the form.',
    )
    const items = within(region).getAllByRole('listitem')
    // An unrelated save, the one with the same accession number, and one without details.
    expect(items.map((item) => item.textContent)).toEqual([
      'NPHRL-261208-0013: patient P-4HQ2KM, received 8 Dec 2026, 10:20. Registered at 10:41.',
      'NPHRL-261208-0012: patient P-7F3K9Q, received 8 Dec 2026, 10:30. Registered at 10:44.Same accession number as the one in the form.',
      'A sample you registered at 10:47.',
    ])
    // The fact is marked on its own item only.
    expect(
      within(items[1]!).getByText('Same accession number as the one in the form.'),
    ).toBeVisible()
    expect(items[0]).not.toHaveTextContent('Same accession number')
    expect(region).not.toHaveTextContent('Only the first 5 are shown')
    expect(buttonNames(region)).toEqual([
      'Back to the form',
      'This is a different sample, register it',
      'Already registered, discard this one',
    ])
    expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus()
    for (const button of within(region).getAllByRole('button')) {
      expect(button).toHaveAttribute('type', 'button')
    }
  })

  it('never says the entry is a duplicate, and no choice is made for the person', () => {
    const calls = renderPanel(confirming())
    const region = screen.getByRole('region', { name: 'Was this sample already registered?' })
    expect(region).not.toHaveTextContent(/duplicate/i)
    expect(calls.onBack).not.toHaveBeenCalled()
    expect(calls.onSave).not.toHaveBeenCalled()
    expect(calls.onDiscard).not.toHaveBeenCalled()
  })

  it('more than five: the "more" line', () => {
    renderPanel(confirming({ more: true }))
    expect(
      screen.getByText(
        'You registered more samples since then. Only the first 5 are shown; the one you are looking for may not be among them.',
      ),
    ).toBeVisible()
  })

  it('a blank accession number states no fact', () => {
    renderPanel(confirming(), { typed: null })
    const region = screen.getByRole('region', { name: 'Was this sample already registered?' })
    expect(region).not.toHaveTextContent('Same accession number')
  })

  it('each choice calls its own handler, once, from the keyboard too', async () => {
    const user = userEvent.setup()
    const calls = renderPanel(confirming())
    await user.keyboard('{Enter}')
    expect(calls.onBack).toHaveBeenCalledTimes(1)
    await user.click(
      screen.getByRole('button', { name: 'This is a different sample, register it' }),
    )
    expect(calls.onSave).toHaveBeenCalledTimes(1)
    await user.click(screen.getByRole('button', { name: 'Already registered, discard this one' }))
    expect(calls.onDiscard).toHaveBeenCalledTimes(1)
    expect(calls.onBack).toHaveBeenCalledTimes(1)
    expect(calls.onRetry).not.toHaveBeenCalled()
  })

  it('the list could not be read: "Try again", the body for a blank accession number, "Register it anyway"', async () => {
    const user = userEvent.setup()
    const calls = renderPanel(confirming({ saves: [], failure: 'retry' }), {
      failureBody: SAMPLE_FAILED_BODY_GENERATED,
    })
    const region = screen.getByRole('region', {
      name: 'Could not check what you registered since then',
    })
    expect(region).toHaveTextContent(
      'Look in the other window first. If this sample is already registered there, registering it here makes a second copy.',
    )
    expect(within(region).queryByRole('list')).toBeNull()
    expect(buttonNames(region)).toEqual([
      'Back to the form',
      'Try again',
      'Already registered, discard this one',
      'Register it anyway',
    ])
    expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus()
    await user.click(within(region).getByRole('button', { name: 'Try again' }))
    expect(calls.onRetry).toHaveBeenCalledTimes(1)
    await user.click(within(region).getByRole('button', { name: 'Register it anyway' }))
    expect(calls.onSave).toHaveBeenCalledTimes(1)
  })

  it('the anchor is not available: no "Try again"; the body for a typed accession number', () => {
    renderPanel(confirming({ saves: [], failure: 'unavailable' }), {
      failureBody: SAMPLE_FAILED_BODY_TYPED,
    })
    const region = screen.getByRole('region', {
      name: 'Cannot show what you registered since then',
    })
    expect(region).toHaveTextContent(
      'Look in the other window first. If this sample is already registered there with this accession number, registering it here will be refused.',
    )
    expect(buttonNames(region)).toEqual([
      'Back to the form',
      'Already registered, discard this one',
      'Register it anyway',
    ])
    expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus()
  })

  it('after "Try again" the status line holds the focus, then "Back to the form" again', () => {
    const view = confirming({ saves: [], failure: 'retry' })
    const { rerender } = renderPanel(view)
    // The button pressed goes with the region; the line takes the focus.
    rerender(CHECKING)
    expect(screen.getByRole('status')).toHaveFocus()
    rerender(confirming())
    expect(screen.getByRole('button', { name: 'Back to the form' })).toHaveFocus()
  })

  it('brings the choices into view on a page, and not inside a dialog (M1.6e)', () => {
    const scroll = vi.fn()
    const original = Element.prototype.scrollIntoView
    Element.prototype.scrollIntoView = scroll
    try {
      renderPanel(confirming())
      expect(scroll).toHaveBeenCalledTimes(1)
      cleanup()
      scroll.mockClear()
      render(
        <SaveCheckpoint
          view={confirming()}
          kind="qc_corrective_action"
          department={DEPARTMENT}
          describe={() => 'For a glucose run, recorded 8 Dec 2026, 10:44.'}
          failureBody={CORRECTIVE_ACTION_FAILED_BODY}
          scrollIntoView={false}
          {...handlers()}
        />,
      )
      expect(scroll).not.toHaveBeenCalled()
      // Focus still goes to the default.
      expect(screen.getByRole('button', { name: 'Back to the action' })).toHaveFocus()
    } finally {
      Element.prototype.scrollIntoView = original
    }
  })

  it.each([
    [
      'result',
      'Was this result already entered?',
      'Your result save started at 10:38 was not saved. Since then you entered these results in Haematology/Chemistry. Compare them with the one in the form.',
      [
        'Back to the form',
        'This is a different result, save it',
        'Already entered, discard this one',
      ],
      'Entered at 10:44.',
      'A result you entered at 10:47.',
      'You entered more results since then. Only the first 5 are shown; the one you are looking for may not be among them.',
      'Checking what you entered since the save that was not made…',
    ],
    [
      'qc_run',
      'Was this run already entered?',
      'Your QC run started at 10:38 was not saved. Since then you entered these runs in Haematology/Chemistry. Compare them with the one in the form.',
      ['Back to the form', 'This is a different run, save it', 'Already entered, discard this one'],
      'Entered at 10:44.',
      'A QC run you entered at 10:47.',
      'You entered more runs since then. Only the first 5 are shown; the one you are looking for may not be among them.',
      'Checking what you entered since the save that was not made…',
    ],
    [
      'qc_corrective_action',
      'Was this corrective action already recorded?',
      'Your corrective action started at 10:38 was not saved. Since then you recorded these actions in Haematology/Chemistry. Compare them with this one.',
      [
        'Back to the action',
        'This is a different action, record it',
        'Already recorded, discard this one',
      ],
      // The item says itself when the action was recorded (plan table, M1.6e): nothing after it.
      null,
      'A corrective action you recorded at 10:47.',
      'You recorded more actions since then. Only the first 5 are shown; the one you are looking for may not be among them.',
      'Checking what you recorded since the save that was not made…',
    ],
  ] as const)(
    'the texts of the table for %s',
    (kind, heading, intro, buttons, savedAt, unread, more, checking) => {
      renderPanel(confirming({ more: true }), { kind })
      const region = screen.getByRole('region', { name: heading })
      expect(region).toHaveTextContent(intro)
      const item = within(region).getAllByRole('listitem')[1]!
      if (savedAt !== null) {
        expect(item).toHaveTextContent(savedAt)
      } else {
        expect(item.textContent).toBe(
          'NPHRL-261208-0012: patient P-7F3K9Q, received 8 Dec 2026, 10:30.Same accession number as the one in the form.',
        )
      }
      expect(within(region).getAllByRole('listitem')[2]).toHaveTextContent(unread)
      expect(region).toHaveTextContent(more)
      expect(buttonNames(region)).toEqual(buttons)
      expect(within(region).getByRole('button', { name: buttons[0] })).toHaveFocus()
      cleanupAndRender(CHECKING, kind)
      expect(screen.getByRole('status')).toHaveTextContent(checking)
    },
  )

  it.each([
    [
      'result',
      RESULT_FAILED_BODY,
      'Look in the other window first. If this result is already entered there, saving it here will be refused, and the two values need comparing.',
      'Could not check what you entered since then',
      'Save it anyway',
    ],
    [
      'qc_run',
      QC_RUN_FAILED_BODY,
      'Look in the other window first. If this run is already entered there, saving it here makes a second copy.',
      'Could not check what you entered since then',
      'Save it anyway',
    ],
    [
      'qc_corrective_action',
      CORRECTIVE_ACTION_FAILED_BODY,
      'Look in the other window first. If this action is already recorded there, recording it here is refused unless the run’s review was opened again.',
      'Could not check what you recorded since then',
      'Record it anyway',
    ],
  ] as const)('the failure texts for %s', (kind, body, text, heading, anyway) => {
    renderPanel(confirming({ saves: [], failure: 'retry' }), { kind, failureBody: body })
    const region = screen.getByRole('region', { name: heading })
    expect(body).toBe(text)
    expect(region).toHaveTextContent(text)
    expect(within(region).getByRole('button', { name: anyway })).toBeVisible()
  })

  it('the session ends while the choices are shown: nothing of them is left on screen', () => {
    renderPanel(confirming())
    expect(
      screen.getByRole('region', { name: 'Was this sample already registered?' }),
    ).toBeVisible()
    act(() => sessionStore.end('expired'))
    expect(screen.queryByRole('region')).toBeNull()
    expect(document.body).not.toHaveTextContent('NPHRL-261208-0012')
    expect(document.body).not.toHaveTextContent('P-7F3K9Q')
  })

  it('another user signs in while the choices are shown: nothing of them is left on screen', () => {
    renderPanel(confirming())
    act(() => announceSignedIn('haemchem.head'))
    expect(screen.queryByRole('region')).toBeNull()
    expect(document.body).not.toHaveTextContent('NPHRL-261208-0013')
    expect(document.body).not.toHaveTextContent('P-4HQ2KM')
    // ...and never again for this panel, even if the first user comes back.
    act(() => announceSignedIn(OWNER))
    expect(screen.queryByRole('region')).toBeNull()
  })
})

/** Render the panel alone again (for a second phase of the same kind). */
function cleanupAndRender(view: SaveView<Listed>, kind: SaveKind) {
  cleanup()
  render(
    <SaveCheckpoint
      view={view}
      kind={kind}
      department={DEPARTMENT}
      describe={() => 'never shown'}
      failureBody={SAMPLE_FAILED_BODY_GENERATED}
      {...handlers()}
    />,
  )
}
