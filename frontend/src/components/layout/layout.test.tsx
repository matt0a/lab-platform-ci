import { createRef, useState } from 'react'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import { Button } from '@/components/ui/button'

import { AppShell, type NavGroup, type ShellLinkProps } from './AppShell'
import { EmptyState } from './EmptyState'
import { PageHeader } from './PageHeader'

const serologyOnly: NavGroup[] = [
  {
    id: 'serology',
    label: 'Serology',
    items: [
      { label: 'Results', href: '/d/serology/results', current: true },
      { label: 'Enter result', href: '/d/serology/results/new' },
    ],
  },
]

const directorNav: NavGroup[] = [
  { id: 'overview', label: 'Overview', items: [{ label: 'Departments', href: '/departments' }] },
  {
    id: 'haem-chem',
    label: 'Haematology/Chemistry',
    items: [{ label: 'Results', href: '/d/haem-chem/results' }],
  },
  { id: 'serology', label: 'Serology', items: [{ label: 'Results', href: '/d/serology/results' }] },
]

function renderShell(navigation: NavGroup[], onSignOut = vi.fn()) {
  render(
    <AppShell
      user={{ login: 'serology.entry', roleName: 'Data entry', departmentLabel: 'Serology' }}
      navigation={navigation}
      onSignOut={onSignOut}
    >
      <PageHeader title="Results" description="Serology results entered in the last 30 days." />
    </AppShell>,
  )
  return onSignOut
}

describe('AppShell', () => {
  it('shows the banner, the platform name in text and the signed-in role login', () => {
    renderShell(serologyOnly)
    const header = screen.getByRole('banner')
    expect(within(header).getByRole('note', { name: 'Environment' })).toHaveTextContent(
      'Synthetic data, not for clinical use.',
    )
    expect(within(header).getByRole('link', { name: 'NPHRL Lab Data Platform' })).toHaveAttribute(
      'href',
      '/',
    )
    const userArea = within(header).getByRole('group', { name: 'Signed in as' })
    expect(userArea).toHaveTextContent('serology.entry')
    expect(userArea).toHaveTextContent('Data entry, Serology')
  })

  it('lists only the departments passed in, with the current page marked', () => {
    renderShell(serologyOnly)
    const nav = screen.getByRole('navigation', { name: 'Main navigation' })
    expect(
      within(nav)
        .getAllByRole('heading')
        .map((h) => h.textContent),
    ).toEqual(['Serology'])
    expect(within(nav).queryByText('Haematology/Chemistry')).not.toBeInTheDocument()

    const current = within(nav).getByRole('link', { name: 'Results' })
    expect(current).toHaveAttribute('aria-current', 'page')
    expect(current).toHaveClass('border-primary', 'text-primary')
    const other = within(nav).getByRole('link', { name: 'Enter result' })
    expect(other).not.toHaveAttribute('aria-current')
    expect(other).toHaveClass('border-transparent')
  })

  it('keeps the group order given (Director overview first)', () => {
    renderShell(directorNav)
    const nav = screen.getByRole('navigation', { name: 'Main navigation' })
    expect(
      within(nav)
        .getAllByRole('heading')
        .map((h) => h.textContent),
    ).toEqual(['Overview', 'Haematology/Chemistry', 'Serology'])
    expect(within(nav).getByRole('list', { name: 'Serology' })).toBeInTheDocument()
  })

  it('starts with a skip link to the main content, then reaches sign out by keyboard', async () => {
    const user = userEvent.setup()
    const onSignOut = renderShell(serologyOnly)
    await user.tab()
    const skip = screen.getByRole('link', { name: 'Skip to main content' })
    expect(skip).toHaveFocus()
    expect(skip).toHaveAttribute('href', '#main-content')
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main-content')
    // Contains absolutely positioned descendants (sr-only text), so they cannot
    // make the document scroll and push the header out of view.
    expect(screen.getByRole('main')).toHaveClass('relative', 'overflow-y-auto')
    // The scrollbar's room is kept even on a short page, so the page's actions
    // do not move sideways when the page grows a scrollbar (S3.6).
    expect(screen.getByRole('main')).toHaveClass('scrollbar-gutter-stable')

    await user.tab() // platform name
    await user.tab()
    const signOut = screen.getByRole('button', { name: 'Sign out' })
    expect(signOut).toHaveFocus()
    await user.keyboard('{Enter}')
    expect(onSignOut).toHaveBeenCalledOnce()
  })

  it('makes the main content a tab stop with the focus ring, so a locked form can be scrolled by keyboard (M1.1, D125, D126)', async () => {
    const user = userEvent.setup()
    renderShell(serologyOnly)
    const main = screen.getByRole('main')
    // In the tab order: while an entry form is locked (saving, or checking for earlier saves)
    // nothing inside it is focusable, and the scrolling region itself must be.
    expect(main).toHaveAttribute('tabindex', '0')
    expect(main.tabIndex).toBe(0)
    // The house ring (2px, the focus token), drawn inside the edge so the header, the navigation
    // and the window's bottom edge never hide part of it; and since the browser review of M1-U1,
    // drawn by an overlay above the scrolling content (sticky bars, table headers and charts
    // inside <main> painted over main's own outline). The overlay is main's next sibling in a
    // positioned wrapper, shown only while main has keyboard focus (`peer-focus-visible`), never
    // takes the pointer, and is hidden from assistive technology. Main draws no outline of its own.
    expect(main).toHaveClass('peer', 'isolate', 'focus-visible:outline-none')
    expect(main).not.toHaveClass('focus-visible:outline-2')
    const ring = main.nextElementSibling as HTMLElement
    expect(ring).toHaveAttribute('data-slot', 'main-focus-ring')
    expect(ring).toHaveAttribute('aria-hidden', 'true')
    expect(ring).toHaveClass(
      'pointer-events-none',
      'absolute',
      'inset-0',
      'z-10',
      'hidden',
      'border-2',
      'border-focus',
      'peer-focus-visible:block',
    )
    expect(ring).not.toHaveClass('block')
    expect(main.parentElement).toHaveClass('relative')
    expect(main.parentElement).toContainElement(ring)

    // After the header and the navigation, the next stop is the main content itself.
    for (const name of ['Skip to main content', 'NPHRL Lab Data Platform']) {
      await user.tab()
      expect(screen.getByRole('link', { name })).toHaveFocus()
    }
    await user.tab()
    expect(screen.getByRole('button', { name: 'Sign out' })).toHaveFocus()
    for (const name of ['Results', 'Enter result']) {
      await user.tab()
      expect(screen.getByRole('link', { name })).toHaveFocus()
    }
    await user.tab()
    expect(main).toHaveFocus()
  })

  it('renders links through renderLink so the router can supply its own', () => {
    const renderLink = vi.fn(({ href, children, ...props }: ShellLinkProps) => (
      <a href={`/app${href}`} data-router-link {...props}>
        {children}
      </a>
    ))
    render(
      <AppShell
        user={{ login: 'director', roleName: 'Director', departmentLabel: 'All departments' }}
        navigation={directorNav}
        onSignOut={() => {}}
        renderLink={renderLink}
      >
        <p>Content</p>
      </AppShell>,
    )
    expect(screen.getByRole('link', { name: 'Departments' })).toHaveAttribute(
      'href',
      '/app/departments',
    )
    // Home link plus one per navigation item.
    expect(renderLink).toHaveBeenCalledTimes(4)
  })
})

describe('AppShell collapsible department groups (S3.6a, D90)', () => {
  /** The Director's groups: Overview always shown, three departments that collapse. */
  function groups(
    expanded: Partial<Record<'haem-chem' | 'micro' | 'serology', boolean>>,
    current = '/d/serology/results',
  ): NavGroup[] {
    const department = (code: 'haem-chem' | 'micro' | 'serology', label: string): NavGroup => ({
      id: `department-${code}`,
      label,
      collapsible: true,
      expanded: expanded[code] ?? false,
      items: [
        { label: 'Dashboard', href: `/d/${code}`, current: current === `/d/${code}` },
        {
          label: 'Results',
          href: `/d/${code}/results`,
          current: current === `/d/${code}/results`,
        },
      ],
    })
    return [
      {
        id: 'overview',
        label: 'Overview',
        items: [
          { label: 'Departments', href: '/departments', current: current === '/departments' },
        ],
      },
      department('haem-chem', 'Haematology/Chemistry'),
      department('micro', 'Microbiology'),
      department('serology', 'Serology'),
    ]
  }

  function renderGroups(navigation: NavGroup[], onToggleGroup = vi.fn()) {
    render(
      <AppShell
        user={{ login: 'director', roleName: 'Director', departmentLabel: 'all departments' }}
        navigation={navigation}
        onSignOut={vi.fn()}
        onToggleGroup={onToggleGroup}
      >
        <p>Content</p>
      </AppShell>,
    )
    return onToggleGroup
  }

  const nav = () => screen.getByRole('navigation', { name: 'Main navigation' })
  const groupButton = (name: string) => within(nav()).getByRole('button', { name })

  it('puts a button named exactly as the department inside each department heading', () => {
    renderGroups(groups({ serology: true }))
    expect(
      within(nav())
        .getAllByRole('heading', { level: 2 })
        .map((heading) => heading.textContent),
    ).toEqual(['Overview', 'Haematology/Chemistry', 'Microbiology', 'Serology'])
    for (const name of ['Haematology/Chemistry', 'Microbiology', 'Serology']) {
      const button = groupButton(name)
      expect(button).toHaveAccessibleName(name)
      expect(button).toHaveAttribute('type', 'button')
      expect(button.closest('h2')).toHaveTextContent(name)
    }
    // Overview does not collapse: heading text, no button.
    const overview = within(nav()).getByRole('heading', { level: 2, name: 'Overview' })
    expect(within(overview).queryByRole('button')).toBeNull()
    expect(within(nav()).getAllByRole('button')).toHaveLength(3)
  })

  it('puts 8px before a collapsible row and 16px before a section heading, whatever comes first', () => {
    renderGroups([
      ...groups({}),
      {
        id: 'administration',
        label: 'Administration',
        items: [{ label: 'Audit log', href: '/admin/audit' }],
      },
    ])
    const block = (name: string) =>
      within(nav()).getByRole('heading', { level: 2, name }).parentElement!
    // The rows carry their own 8px padding, so every gap between groups reads the same.
    expect(block('Overview')).toHaveClass('mb-2')
    expect(block('Haematology/Chemistry')).toHaveClass('mb-2')
    expect(block('Microbiology')).toHaveClass('mb-2')
    expect(block('Serology')).toHaveClass('mb-4')
    expect(block('Administration')).toHaveClass('last:mb-0')
  })

  it('looks like a navigation row: the links’ 14px semibold text, a pointer, the chevron after the name', () => {
    renderGroups(groups({ serology: true }))
    for (const name of ['Haematology/Chemistry', 'Microbiology', 'Serology']) {
      const button = groupButton(name)
      expect(button).toHaveClass(
        'text-sm',
        'font-semibold',
        'text-text',
        'cursor-pointer',
        'gap-2',
        'py-2',
        'border-l-2',
        'hover:bg-border-subtle',
        'focus-visible:outline-focus',
      )
      expect(button).not.toHaveClass('text-xs')
      expect(button).not.toHaveClass('text-muted')
      const [label, chevron] = Array.from(button.children)
      expect(label!.tagName).toBe('SPAN')
      expect(label).toHaveTextContent(name)
      // Not stretched: the chevron sits right after the name.
      expect(label).not.toHaveClass('flex-1')
      // The chevron takes the button's colour (no colour of its own).
      expect(chevron!.tagName.toLowerCase()).toBe('svg')
      expect(chevron!.getAttribute('class')).not.toMatch(/\btext-/)
    }
    // Section headings keep the small muted style, lined up with the rows by a transparent 2px border.
    expect(within(nav()).getByRole('heading', { level: 2, name: 'Overview' })).toHaveClass(
      'text-xs',
      'font-semibold',
      'text-muted',
      'border-l-2',
      'border-transparent',
      'px-4',
    )
  })

  it('indents the links under a department row by 12px, and no others', () => {
    renderGroups(groups({ serology: true }))
    const serology = within(nav()).getByRole('list', { name: 'Serology' })
    for (const link of within(serology).getAllByRole('link')) {
      // pl-7 (28px) is 12px more than the 16px of every other row; the bar stays at the edge.
      expect(link).toHaveClass('pl-7', 'pr-4', 'border-l-2')
      expect(link).not.toHaveClass('pl-4')
    }
    const overview = within(nav()).getByRole('list', { name: 'Overview' })
    expect(within(overview).getByRole('link', { name: 'Departments' })).toHaveClass('pl-4', 'pr-4')
    expect(within(overview).getByRole('link', { name: 'Departments' })).not.toHaveClass('pl-7')
  })

  it('keeps the links of a group that does not collapse at the rows’ left edge', () => {
    renderShell(serologyOnly)
    for (const link of within(nav()).getAllByRole('link')) {
      expect(link).toHaveClass('pl-4', 'pr-4')
      expect(link).not.toHaveClass('pl-7')
    }
  })

  it('says whether each group is open and controls its list, which the button names', () => {
    renderGroups(groups({ serology: true }))
    const serology = groupButton('Serology')
    expect(serology).toHaveAttribute('aria-expanded', 'true')
    const list = within(nav()).getByRole('list', { name: 'Serology' })
    expect(serology).toHaveAttribute('aria-controls', list.id)
    expect(list).toHaveAttribute('aria-labelledby', serology.id)
    expect(list).not.toHaveAttribute('hidden')
    expect(within(list).getByRole('link', { name: 'Results' })).toHaveAttribute(
      'aria-current',
      'page',
    )

    const haem = groupButton('Haematology/Chemistry')
    expect(haem).toHaveAttribute('aria-expanded', 'false')
    const closed = document.getElementById(haem.getAttribute('aria-controls')!)!
    expect(closed.tagName).toBe('UL')
    expect(closed).toHaveAttribute('hidden')
    expect(within(nav()).queryByRole('list', { name: 'Haematology/Chemistry' })).toBeNull()
    // Hidden links are out of the accessibility tree: only Serology's and Overview's remain.
    expect(
      within(nav())
        .getAllByRole('link')
        .map((link) => link.getAttribute('href')),
    ).toEqual(['/departments', '/d/serology', '/d/serology/results'])
  })

  it('turns the chevron only when open, and hides it from screen readers', () => {
    renderGroups(groups({ serology: true }))
    const chevron = (name: string) => groupButton(name).querySelector('svg')!
    expect(chevron('Serology')).toHaveAttribute('aria-hidden', 'true')
    expect(chevron('Serology')).toHaveClass('rotate-90')
    expect(chevron('Microbiology')).toHaveAttribute('aria-hidden', 'true')
    expect(chevron('Microbiology')).not.toHaveClass('rotate-90')
  })

  it.each([
    [
      'a click',
      (user: ReturnType<typeof userEvent.setup>, button: HTMLElement) => user.click(button),
    ],
    [
      'Enter',
      async (user: ReturnType<typeof userEvent.setup>, button: HTMLElement) => {
        button.focus()
        await user.keyboard('{Enter}')
      },
    ],
    [
      'Space',
      async (user: ReturnType<typeof userEvent.setup>, button: HTMLElement) => {
        button.focus()
        await user.keyboard(' ')
      },
    ],
  ] as const)('asks once to toggle the group on %s', async (_how, press) => {
    const onToggleGroup = renderGroups(groups({}))
    await press(userEvent.setup(), groupButton('Microbiology'))
    expect(onToggleGroup).toHaveBeenCalledOnce()
    expect(onToggleGroup).toHaveBeenCalledWith('department-micro')
  })

  it('marks a collapsed group holding the current page with the current link’s colour and bar', () => {
    // Serology holds the current page and is collapsed; Microbiology is open.
    renderGroups(groups({ micro: true }))
    const cue = groupButton('Serology')
    expect(cue).toHaveClass('text-primary', 'border-l-2', 'border-primary')
    expect(cue).not.toHaveClass('text-text')
    expect(cue).not.toHaveClass('border-transparent')
    // The cue holds on hover: no hover class changes the text or border colour.
    expect(cue.className).not.toMatch(/hover:(text|border)-/)

    for (const name of ['Haematology/Chemistry', 'Microbiology']) {
      const plain = groupButton(name)
      expect(plain).toHaveClass('text-text', 'border-l-2', 'border-transparent')
      expect(plain).not.toHaveClass('text-primary')
      expect(plain).not.toHaveClass('border-primary')
    }
  })

  it('drops the cue once the group holding the current page is open', () => {
    renderGroups(groups({ serology: true }))
    const open = groupButton('Serology')
    expect(open).toHaveClass('text-text', 'border-transparent')
    expect(open).not.toHaveClass('text-primary')
    expect(open).not.toHaveClass('border-primary')
  })

  it('renders a group without collapsible as before: heading text, no button, list shown', () => {
    renderShell(directorNav)
    expect(within(nav()).queryAllByRole('button')).toEqual([])
    const heading = within(nav()).getByRole('heading', { level: 2, name: 'Serology' })
    expect(heading).toHaveAttribute('id', 'nav-serology')
    expect(heading).toHaveClass('text-xs', 'font-semibold', 'text-muted')
    expect(within(nav()).getByRole('list', { name: 'Serology' })).not.toHaveAttribute('hidden')
  })

  /** AppShell with its groups opened and closed by its own buttons, as the layout does. */
  function Harness() {
    const [open, setOpen] = useState<Record<string, boolean>>({ 'haem-chem': true })
    const navigation = groups(open, '/departments')
    return (
      <AppShell
        user={{ login: 'director', roleName: 'Director', departmentLabel: 'all departments' }}
        navigation={navigation}
        onSignOut={vi.fn()}
        onToggleGroup={(id) => {
          const code = id.replace(/^department-/, '')
          setOpen((current) => ({ ...current, [code]: !current[code] }))
        }}
      >
        <p>Content</p>
      </AppShell>
    )
  }

  it('reaches each button, then its links only while open, in order by keyboard', async () => {
    render(<Harness />)
    const user = userEvent.setup()
    const order: string[] = []
    for (let step = 0; step < 9; step += 1) {
      await user.tab()
      const active = document.activeElement as HTMLElement
      order.push(
        `${active.tagName === 'BUTTON' ? 'button' : 'link'} ${active.textContent ?? ''}${
          active.getAttribute('href') ? ` ${active.getAttribute('href')}` : ''
        }`,
      )
    }
    expect(order).toEqual([
      'link Skip to main content #main-content',
      'link NPHRL Lab Data Platform /',
      'button Sign out',
      'link Departments /departments',
      'button Haematology/Chemistry',
      'link Dashboard /d/haem-chem',
      'link Results /d/haem-chem/results',
      'button Microbiology',
      'button Serology',
    ])
  })

  it('keeps focus on the button after closing its group with Enter', async () => {
    render(<Harness />)
    const user = userEvent.setup()
    const button = groupButton('Haematology/Chemistry')
    button.focus()
    await user.keyboard('{Enter}')
    expect(button).toHaveAttribute('aria-expanded', 'false')
    expect(button).toHaveFocus()
    await user.tab()
    expect(groupButton('Microbiology')).toHaveFocus()
  })
})

describe('AppShell alerts link (S3.4)', () => {
  function renderWithAlerts(open: number | null, current = false, failed = false) {
    render(
      <AppShell
        user={{
          login: 'haemchem.head',
          roleName: 'Lab head',
          departmentLabel: 'Haematology/Chemistry',
        }}
        navigation={serologyOnly}
        onSignOut={vi.fn()}
        alerts={{ href: '/alerts', open, current, failed }}
      >
        <PageHeader title="Alerts" />
      </AppShell>,
    )
    return within(screen.getByRole('banner')).getByRole('link', { name: /^Alerts/ })
  }

  it.each([
    [null, false, 'Alerts', 'Alerts'],
    [0, false, 'Alerts (0)', 'Alerts, none open'],
    [2, false, 'Alerts (2)', 'Alerts, 2 open'],
    [1284, false, 'Alerts (1,284)', 'Alerts, 1,284 open'],
    // A failed read is never shown as a number, not even the last one known.
    [null, true, 'Alerts (count not loaded)', 'Alerts, open count could not be loaded'],
    [2, true, 'Alerts (count not loaded)', 'Alerts, open count could not be loaded'],
  ] as const)('open %s (failed %s) reads "%s", heard as "%s"', (open, failed, text, name) => {
    const link = renderWithAlerts(open, false, failed)
    expect(link.textContent).toBe(text)
    expect(link).toHaveAccessibleName(name)
    expect(link).toHaveAttribute('href', '/alerts')
    expect(link).not.toHaveAttribute('aria-current')
  })

  it('is marked current on the alerts page and comes before sign out in the tab order', async () => {
    const link = renderWithAlerts(3, true)
    expect(link).toHaveAttribute('aria-current', 'page')
    const user = userEvent.setup()
    await user.tab() // skip link
    await user.tab() // platform name
    await user.tab()
    expect(link).toHaveFocus()
    await user.tab()
    expect(screen.getByRole('button', { name: 'Sign out' })).toHaveFocus()
  })

  it('is absent without alerts (data entry)', () => {
    renderShell(serologyOnly)
    expect(screen.queryByRole('link', { name: /^Alerts/ })).not.toBeInTheDocument()
  })
})

describe('PageHeader', () => {
  it('renders a 24px h1, a one-line description and actions on the right', () => {
    render(
      <PageHeader
        title="Results"
        description="Haematology/Chemistry results entered in the last 30 days."
        actions={<Button>Enter result</Button>}
      />,
    )
    const heading = screen.getByRole('heading', { level: 1, name: 'Results' })
    expect(heading).toHaveClass('text-xl')
    expect(
      screen.getByText('Haematology/Chemistry results entered in the last 30 days.'),
    ).toHaveClass('text-sm', 'text-muted')
    expect(screen.getByRole('button', { name: 'Enter result' })).toBeInTheDocument()
  })

  it('omits the description and actions when not given', () => {
    const { container } = render(<PageHeader title="Departments" />)
    expect(container.querySelectorAll('p')).toHaveLength(0)
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })
})

describe('EmptyState', () => {
  it('says what is missing and what to do, with an action', () => {
    render(
      <EmptyState
        title="No QC readings for this lot in the last 30 days."
        description="Record a reading or choose a longer range."
        action={<Button variant="secondary">Choose a longer range</Button>}
      />,
    )
    expect(
      screen.getByRole('heading', {
        level: 2,
        name: 'No QC readings for this lot in the last 30 days.',
      }),
    ).toBeInTheDocument()
    expect(screen.getByText('Record a reading or choose a longer range.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Choose a longer range' })).toBeInTheDocument()
    expect(document.querySelector('img, svg')).toBeNull()
  })

  it('supports a level 3 heading inside a section', () => {
    render(<EmptyState headingLevel={3} title="No results yet." description="Enter a result." />)
    expect(screen.getByRole('heading', { level: 3, name: 'No results yet.' })).toBeInTheDocument()
  })

  it('takes focus at its heading only when the screen asks for it (M1.14)', () => {
    const titleRef = createRef<HTMLHeadingElement>()
    const { rerender } = render(<EmptyState title="No more records." description="Go back." />)
    // By default the heading is not focusable at all.
    expect(screen.getByRole('heading', { name: 'No more records.' })).not.toHaveAttribute(
      'tabindex',
    )
    rerender(<EmptyState title="No more records." description="Go back." titleRef={titleRef} />)
    const heading = screen.getByRole('heading', { name: 'No more records.' })
    expect(titleRef.current).toBe(heading)
    // From script only, with the focus ring.
    expect(heading).toHaveAttribute('tabindex', '-1')
    expect(heading).toHaveClass('focus-visible:outline-focus')
    titleRef.current?.focus()
    expect(heading).toHaveFocus()
  })
})
