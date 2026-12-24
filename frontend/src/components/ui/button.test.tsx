import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import { Button } from './button'

describe('Button', () => {
  it('defaults to the primary variant with token classes', () => {
    render(<Button>Save result</Button>)

    const button = screen.getByRole('button', { name: 'Save result' })
    expect(button).toHaveAttribute('data-variant', 'primary')
    expect(button).toHaveClass(
      'bg-primary',
      'text-on-primary',
      'h-9',
      'rounded-md',
      'font-semibold',
    )
  })

  it.each(['secondary', 'quiet', 'destructive'] as const)('renders the %s variant', (variant) => {
    render(<Button variant={variant}>Export to Excel</Button>)

    expect(screen.getByRole('button', { name: 'Export to Excel' })).toHaveAttribute(
      'data-variant',
      variant,
    )
  })

  it('shows the focus ring classes and is reachable by keyboard', async () => {
    const user = userEvent.setup()
    const onClick = vi.fn()
    render(<Button onClick={onClick}>Save result</Button>)

    await user.tab()
    const button = screen.getByRole('button', { name: 'Save result' })
    expect(button).toHaveFocus()
    expect(button).toHaveClass('focus-visible:outline-2', 'focus-visible:outline-focus')

    await user.keyboard('{Enter}')
    expect(onClick).toHaveBeenCalledOnce()
  })

  it('has no shadcn default radius, shadow or muted-background classes', () => {
    render(<Button variant="secondary">Cancel</Button>)

    const classes = screen.getByRole('button', { name: 'Cancel' }).className
    expect(classes).not.toMatch(/rounded-(lg|xl|2xl|3xl|full)|shadow|bg-muted|ring-3/)
  })

  it('merges a caller className over the defaults', () => {
    render(<Button className="px-6">Save result</Button>)

    const button = screen.getByRole('button', { name: 'Save result' })
    expect(button).toHaveClass('px-6')
    expect(button).not.toHaveClass('px-4')
  })
})
