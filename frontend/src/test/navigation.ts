import { screen, waitFor, within } from '@testing-library/react'
import type userEvent from '@testing-library/user-event'
import { expect } from 'vitest'

/*
 * The left navigation in page tests (S3.6a, D90). For users with several
 * departments each department is a group that opens and closes with its
 * button; only the group holding the current page opens by itself. A test that
 * follows or counts links in another department opens that group first, so a
 * closed group never makes a link look absent.
 */

type User = ReturnType<typeof userEvent.setup>

/** The main navigation landmark. */
export function navigation(): HTMLElement {
  return screen.getByRole('navigation', { name: 'Main navigation' })
}

/** The department group's button (named exactly as the department). */
export function navGroupButton(department: string): HTMLElement {
  return within(navigation()).getByRole('button', { name: department })
}

/**
 * Open the department's group with its button (a click only if it is closed)
 * and wait until it says it is open and its list is shown.
 */
export async function openNavGroup(user: User, department: string): Promise<HTMLElement> {
  const button = await within(
    await screen.findByRole('navigation', { name: 'Main navigation' }),
  ).findByRole('button', { name: department })
  if (button.getAttribute('aria-expanded') !== 'true') await user.click(button)
  await waitFor(() => expect(button).toHaveAttribute('aria-expanded', 'true'))
  return within(navigation()).getByRole('list', { name: department })
}

/** Open every closed department group in the navigation. */
export async function openAllNavGroups(user: User): Promise<void> {
  const nav = await screen.findByRole('navigation', { name: 'Main navigation' })
  for (const button of within(nav).queryAllByRole('button', { expanded: false })) {
    await user.click(button)
  }
  await waitFor(() => expect(within(nav).queryAllByRole('button', { expanded: false })).toEqual([]))
}
