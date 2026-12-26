import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'

import { Alert } from './alert'
import { Badge } from './badge'
import { Button } from './button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from './dialog'
import { Tabs, TabsContent, TabsList, TabsTrigger } from './tabs'

const noDefaults = /rounded-(lg|xl|2xl|3xl|full)|shadow-(sm|md|lg|xl)|bg-muted|ring-|dark:|animate-/

describe('Dialog', () => {
  function Example() {
    return (
      <Dialog>
        <DialogTrigger asChild>
          <Button variant="secondary">Open dialog</Button>
        </DialogTrigger>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>Record corrective action</DialogTitle>
            <DialogDescription>Glucose level 2, lot GLU-L2-2611.</DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <DialogClose asChild>
              <Button variant="secondary">Cancel</Button>
            </DialogClose>
            <Button>Record corrective action</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    )
  }

  it('opens from the keyboard, traps focus, closes on Escape and restores focus', async () => {
    const user = userEvent.setup()
    render(<Example />)
    const trigger = screen.getByRole('button', { name: 'Open dialog' })
    await user.tab()
    expect(trigger).toHaveFocus()
    await user.keyboard('{Enter}')

    const dialog = screen.getByRole('dialog', { name: 'Record corrective action' })
    expect(dialog).toHaveAccessibleDescription('Glucose level 2, lot GLU-L2-2611.')
    expect(dialog).toContainElement(document.activeElement as HTMLElement)

    // Tab cycles through the three buttons and stays inside the dialog.
    for (let i = 0; i < 4; i++) {
      await user.tab()
      expect(dialog).toContainElement(document.activeElement as HTMLElement)
    }

    await user.keyboard('{Escape}')
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(trigger).toHaveFocus()
  })

  it('has a labelled close button, primary action last and our overlay styles', async () => {
    const user = userEvent.setup()
    render(<Example />)
    await user.click(screen.getByRole('button', { name: 'Open dialog' }))
    const dialog = screen.getByRole('dialog')
    const buttons = within(dialog).getAllByRole('button')
    expect(buttons.map((b) => b.textContent)).toEqual(['Cancel', 'Record corrective action', ''])
    expect(within(dialog).getByRole('button', { name: 'Close' })).toBeInTheDocument()
    expect(dialog).toHaveClass('rounded-md', 'shadow-overlay', 'border-border', 'bg-surface')
    expect(dialog.className).not.toMatch(noDefaults)

    await user.click(within(dialog).getByRole('button', { name: 'Close' }))
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })

  it('tells assistive technology it is modal, keeping its name and description (S3.6)', async () => {
    const user = userEvent.setup()
    render(<Example />)
    await user.click(screen.getByRole('button', { name: 'Open dialog' }))
    const dialog = screen.getByRole('dialog', { name: 'Record corrective action' })
    expect(dialog).toHaveAttribute('aria-modal', 'true')
    expect(dialog).toHaveAccessibleDescription('Glucose level 2, lot GLU-L2-2611.')
  })
})

describe('Tabs', () => {
  it('switches views with arrow keys and marks the selected tab', async () => {
    const user = userEvent.setup()
    render(
      <Tabs defaultValue="l1">
        <TabsList aria-label="QC level">
          <TabsTrigger value="l1">Level 1</TabsTrigger>
          <TabsTrigger value="l2">Level 2</TabsTrigger>
        </TabsList>
        <TabsContent value="l1">Lot GLU-L1-2611</TabsContent>
        <TabsContent value="l2">Lot GLU-L2-2611</TabsContent>
      </Tabs>,
    )
    expect(screen.getByRole('tablist', { name: 'QC level' })).toBeInTheDocument()
    const level1 = screen.getByRole('tab', { name: 'Level 1' })
    expect(level1).toHaveAttribute('aria-selected', 'true')
    expect(screen.getByRole('tabpanel', { name: 'Level 1' })).toHaveTextContent('GLU-L1-2611')

    await user.tab()
    expect(level1).toHaveFocus()
    await user.keyboard('{ArrowRight}')
    const level2 = screen.getByRole('tab', { name: 'Level 2' })
    expect(level2).toHaveFocus()
    expect(level2).toHaveAttribute('aria-selected', 'true')
    expect(screen.getByRole('tabpanel', { name: 'Level 2' })).toHaveTextContent('GLU-L2-2611')
    expect(level2).toHaveClass(
      'data-[state=active]:text-primary',
      'data-[state=active]:border-primary',
    )
    expect(level2.className).not.toMatch(noDefaults)
  })
})

describe('Badge', () => {
  it.each([
    ['success', 'Pass', 'text-success'],
    ['warning', 'Warning', 'text-warning'],
    ['error', 'Reject', 'text-error'],
    ['info', 'Acknowledged', 'text-info'],
  ] as const)('shows %s status as text and colour', (variant, text, colour) => {
    render(<Badge variant={variant}>{text}</Badge>)
    const badge = screen.getByText(text)
    expect(badge).toHaveClass(colour, 'rounded-sm', 'font-semibold')
    expect(badge).toHaveAttribute('data-variant', variant)
    expect(badge.className).not.toMatch(noDefaults)
  })

  it('defaults to neutral', () => {
    render(<Badge>Open</Badge>)
    expect(screen.getByText('Open')).toHaveAttribute('data-variant', 'neutral')
  })
})

describe('Alert', () => {
  it.each(['info', 'success', 'warning', 'error'] as const)(
    'shows a %s notice with a text title and an icon hidden from assistive technology',
    (variant) => {
      const { container } = render(
        <Alert variant={variant} title="QC run rejected">
          Creatinine level 1 failed rule 1-3s.
        </Alert>,
      )
      const alert = container.querySelector('[data-slot="alert"]')!
      expect(alert).toHaveAttribute('data-variant', variant)
      expect(alert).toHaveClass(`bg-${variant}-bg`, `border-${variant}`, 'rounded-md', 'border')
      expect(alert).not.toHaveClass('border-l-4')
      expect(alert).not.toHaveAttribute('role')
      expect(within(alert as HTMLElement).getByText('QC run rejected')).toHaveClass('font-semibold')
      expect(alert.querySelector('svg')).toHaveAttribute('aria-hidden', 'true')
    },
  )

  it('can be announced when it appears in response to an action', () => {
    render(<Alert variant="error" role="alert" title="Sign-in failed" />)
    expect(screen.getByRole('alert')).toHaveTextContent('Sign-in failed')
  })
})
