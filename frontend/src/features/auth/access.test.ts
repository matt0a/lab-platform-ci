import { describe, expect, it } from 'vitest'

import { DIRECTOR_WITH_MICRO, MICRO_HEAD } from '@/test/amrBackend'
import {
  ME_FIXTURES,
  MICRO_ENTRY,
  MIXED_GRANT,
  QUALITY_ASSURANCE_HOLDER,
  SEEDED_LOGINS,
  VIEWER_AND_ENTRY,
  VIEWER_HAEM,
  VIEWER_TWO_DEPARTMENTS,
} from '@/test/meFixtures'

import {
  canInDepartment,
  canReadAlerts,
  canReadAudit,
  canReadHub,
  findDepartment,
  homePathFor,
  navigationFor,
  roleName,
  shellUserFor,
} from './access'

describe('homePathFor (plan §2.9, stage 2)', () => {
  it.each([
    ['admin', '/hub'],
    ['director', '/hub'],
    ['haemchem.head', '/d/haem-chem'],
    ['haemchem.entry', '/d/haem-chem'],
    ['serology.head', '/d/serology'],
    ['serology.entry', '/d/serology'],
  ] as const)('%s → %s', (login, path) => {
    expect(homePathFor(ME_FIXTURES[login])).toBe(path)
  })

  it('covers every seeded login', () => {
    expect(SEEDED_LOGINS).toHaveLength(6)
  })

  it('has nowhere to go for an account without departments', () => {
    expect(
      homePathFor({ ...ME_FIXTURES['serology.entry'], role: null, departments: [] }),
    ).toBeNull()
  })

  it('sends a user without DASHBOARD_READ in their department to its results', () => {
    expect(
      homePathFor({
        ...ME_FIXTURES['serology.entry'],
        departments: [{ code: 'serology', name: 'Serology', permissions: ['RESULT_READ'] }],
      }),
    ).toBe('/d/serology/results')
  })

  it('sends a user with several departments but no HUB_READ to the index', () => {
    expect(
      homePathFor({
        ...ME_FIXTURES['serology.head'],
        departments: ME_FIXTURES.director.departments,
      }),
    ).toBe('/departments')
  })
})

describe('the quality assurance role (main-application plan M3.4b, D324)', () => {
  it('is named "Quality assurance"', () => {
    expect(roleName(QUALITY_ASSURANCE_HOLDER)).toBe('Quality assurance')
  })

  it('lands on the audit log, which also sends /departments there', () => {
    expect(homePathFor(QUALITY_ASSURANCE_HOLDER)).toBe('/admin/audit')
  })

  it('sees exactly one group, Administration, with the audit log', () => {
    expect(
      navigationFor(QUALITY_ASSURANCE_HOLDER, '/admin/audit').map((group) => [
        group.label,
        group.items.map((item) => item.label),
      ]),
    ).toEqual([['Administration', ['Audit log']]])
  })

  it('reads the audit log, and neither the hub nor alerts', () => {
    expect(canReadAudit(QUALITY_ASSURANCE_HOLDER)).toBe(true)
    expect(canReadHub(QUALITY_ASSURANCE_HOLDER)).toBe(false)
    expect(canReadAlerts(QUALITY_ASSURANCE_HOLDER)).toBe(false)
  })

  it('is shown with the audit log only in the header, not "no departments"', () => {
    expect(shellUserFor(QUALITY_ASSURANCE_HOLDER)).toEqual({
      login: 'probe.quality.assurance',
      roleName: 'Quality assurance',
      departmentLabel: 'audit log only',
    })
  })

  it('keeps "no departments" for an account with no department that cannot read the audit log', () => {
    const withoutTheAuditLog = {
      ...QUALITY_ASSURANCE_HOLDER,
      permissions: QUALITY_ASSURANCE_HOLDER.permissions.filter(
        (permission) => permission !== 'AUDIT_READ',
      ),
    }
    expect(canReadAudit(withoutTheAuditLog)).toBe(false)
    expect(shellUserFor(withoutTheAuditLog).departmentLabel).toBe('no departments')
  })
})

describe('canReadAlerts (S3.4, S3.4b, D63)', () => {
  it.each(SEEDED_LOGINS)('%s', (login) => {
    // Alert recipients only (D52): Admin holds ALERT_READ but is never sent an alert.
    expect(canReadAlerts(ME_FIXTURES[login])).toBe(
      login === 'director' || login === 'haemchem.head' || login === 'serology.head',
    )
  })

  it('needs ALERT_READ as well as a recipient role', () => {
    const head = ME_FIXTURES['haemchem.head']
    expect(
      canReadAlerts({
        ...head,
        permissions: head.permissions.filter((permission) => permission !== 'ALERT_READ'),
      }),
    ).toBe(false)
  })
})

describe('canReadAudit (S3.5, D55)', () => {
  it.each(SEEDED_LOGINS)('%s', (login) => {
    expect(canReadAudit(ME_FIXTURES[login])).toBe(login === 'admin' || login === 'director')
  })

  it('never from a department grant: AUDIT_READ listed only per department does not count', () => {
    const head = ME_FIXTURES['haemchem.head']
    expect(
      canReadAudit({
        ...head,
        departments: head.departments.map((department) => ({
          ...department,
          permissions: [...department.permissions, 'AUDIT_READ'],
        })),
      }),
    ).toBe(false)
  })
})

describe('navigationFor', () => {
  const labels = (login: keyof typeof ME_FIXTURES) =>
    navigationFor(ME_FIXTURES[login], '/').map((group) => group.label)

  it.each([
    ['admin', ['Overview', 'Haematology/Chemistry', 'Serology', 'Administration']],
    ['director', ['Overview', 'Haematology/Chemistry', 'Serology', 'Administration']],
    ['haemchem.head', ['Haematology/Chemistry']],
    ['haemchem.entry', ['Haematology/Chemistry']],
    ['serology.head', ['Serology']],
    ['serology.entry', ['Serology']],
  ] as const)('%s sees only %j', (login, expected) => {
    expect(labels(login)).toEqual(expected)
  })

  it('links each department to its dashboard, results and QC and marks the current page', () => {
    const nav = navigationFor(ME_FIXTURES.director, '/d/serology/results')
    expect(nav.flatMap((group) => group.items)).toEqual([
      { label: 'Director hub', href: '/hub', current: false },
      { label: 'Departments', href: '/departments', current: false },
      { label: 'Dashboard', href: '/d/haem-chem', current: false },
      { label: 'Results', href: '/d/haem-chem/results', current: false },
      { label: 'Quality control', href: '/d/haem-chem/qc', current: false },
      { label: 'Dashboard', href: '/d/serology', current: false },
      { label: 'Results', href: '/d/serology/results', current: true },
      { label: 'Quality control', href: '/d/serology/qc', current: false },
      { label: 'Audit log', href: '/admin/audit', current: false },
    ])
  })

  it('keeps Quality control current on a Levey-Jennings chart (S2.9a)', () => {
    const current = navigationFor(
      ME_FIXTURES['haemchem.head'],
      '/d/haem-chem/qc/0190a5b2-0000-7000-8000-000000000001',
    )
      .flatMap((group) => group.items)
      .filter((item) => item.current)
      .map((item) => item.label)
    expect(current).toEqual(['Quality control'])
  })

  it.each(['admin', 'director'] as const)(
    '%s sees the Director hub first, under Overview, current on /hub (S2.10b)',
    (login) => {
      const nav = navigationFor(ME_FIXTURES[login], '/hub')
      expect(nav[0]).toEqual({
        id: 'overview',
        label: 'Overview',
        items: [
          { label: 'Director hub', href: '/hub', current: true },
          { label: 'Departments', href: '/departments', current: false },
        ],
      })
      expect(nav.flatMap((group) => group.items).filter((item) => item.current)).toHaveLength(1)
    },
  )

  it.each(['haemchem.head', 'haemchem.entry', 'serology.head', 'serology.entry'] as const)(
    'never links %s to the hub',
    (login) => {
      const items = navigationFor(ME_FIXTURES[login], '/hub').flatMap((group) => group.items)
      expect(items.map((item) => item.href)).not.toContain('/hub')
      expect(items.filter((item) => item.current)).toEqual([])
    },
  )

  it.each(['admin', 'director'] as const)(
    '%s sees the audit log last, under Administration, current on /admin/audit (S3.5)',
    (login) => {
      const nav = navigationFor(ME_FIXTURES[login], '/admin/audit')
      expect(nav.at(-1)).toEqual({
        id: 'administration',
        label: 'Administration',
        items: [{ label: 'Audit log', href: '/admin/audit', current: true }],
      })
      expect(nav.flatMap((group) => group.items).filter((item) => item.current)).toHaveLength(1)
    },
  )

  it.each(['haemchem.head', 'haemchem.entry', 'serology.head', 'serology.entry'] as const)(
    '%s has no audit log in the navigation',
    (login) => {
      const items = navigationFor(ME_FIXTURES[login], '/').flatMap((group) => group.items)
      expect(items.map((item) => item.href)).not.toContain('/admin/audit')
    },
  )

  describe('the Viewer (main-application plan M3.4; code review of unit M3-U2, finding 2)', () => {
    const labels = (me: Parameters<typeof navigationFor>[0]) =>
      navigationFor(me, '/').map((group) => [group.label, group.items.map((item) => item.label)])

    it('lists only the dashboard in a department where the account is Viewer', () => {
      expect(labels(VIEWER_HAEM)).toEqual([['Haematology/Chemistry', ['Dashboard']]])
      expect(canInDepartment(VIEWER_HAEM, 'haem-chem', 'RESULT_READ')).toBe(false)
    })

    it('lists results only where a mixed grant reads them', () => {
      expect(labels(VIEWER_AND_ENTRY)).toEqual([
        ['Overview', ['Departments']],
        ['Haematology/Chemistry', ['Dashboard']],
        [
          'Serology',
          ['Dashboard', 'Results', 'Quality control', 'Register sample', 'Enter result'],
        ],
      ])
    })

    it('lists only the dashboards for a Viewer of two departments', () => {
      expect(labels(VIEWER_TWO_DEPARTMENTS)).toEqual([
        ['Overview', ['Departments']],
        ['Haematology/Chemistry', ['Dashboard']],
        ['Serology', ['Dashboard']],
      ])
    })

    it('still sends a Viewer home to its dashboard', () => {
      expect(homePathFor(VIEWER_HAEM)).toBe('/d/haem-chem')
    })
  })

  it('keeps the Overview group, with the index only, for several departments without HUB_READ', () => {
    expect(navigationFor(MIXED_GRANT, '/')[0]!.items.map((item) => item.label)).toEqual([
      'Departments',
    ])
    expect(canReadHub(MIXED_GRANT)).toBe(false)
    expect(canReadHub(ME_FIXTURES.director)).toBe(true)
    expect(canReadHub(ME_FIXTURES.admin)).toBe(true)
  })

  it('leaves out Enter result only for departments known to have no tests (S3b.3)', () => {
    const labels = (withoutTests?: ReadonlySet<string>) =>
      navigationFor(MIXED_GRANT, '/', withoutTests)
        .filter((group) => group.id === 'department-serology')
        .flatMap((group) => group.items.map((item) => item.label))
    expect(labels()).toContain('Enter result')
    expect(labels(new Set(['haem-chem']))).toContain('Enter result')
    expect(labels(new Set(['serology']))).toEqual([
      'Dashboard',
      'Results',
      'Quality control',
      'Register sample',
    ])
  })

  it('leaves out Quality control only for departments known to have no QC configured (S3.6a)', () => {
    const byDepartment = (withoutQc?: ReadonlySet<string>) =>
      Object.fromEntries(
        navigationFor(DIRECTOR_WITH_MICRO, '/', new Set(), withoutQc)
          .filter((group) => group.id.startsWith('department-'))
          .map((group) => [group.id, group.items.map((item) => item.label)]),
      )
    // While the departments list is not known, Quality control follows QC_READ alone.
    expect(byDepartment()).toEqual({
      'department-haem-chem': ['Dashboard', 'Results', 'Quality control'],
      'department-serology': ['Dashboard', 'Results', 'Quality control'],
      'department-micro': ['Dashboard', 'Results', 'Quality control'],
    })
    expect(byDepartment(new Set(['micro']))).toEqual({
      'department-haem-chem': ['Dashboard', 'Results', 'Quality control'],
      'department-serology': ['Dashboard', 'Results', 'Quality control'],
      'department-micro': ['Dashboard', 'Results'],
    })
  })

  it('never shows Quality control without QC_READ, whatever the departments list says (S3.6a)', () => {
    const withoutQcRead = {
      ...ME_FIXTURES['serology.entry'],
      departments: [
        { code: 'serology', name: 'Serology', permissions: ['RESULT_READ', 'DASHBOARD_READ'] },
      ],
    }
    for (const withoutQc of [new Set<string>(), new Set(['serology']), new Set(['micro'])]) {
      expect(
        navigationFor(withoutQcRead, '/', new Set(), withoutQc)[0]!.items.map((item) => item.label),
      ).toEqual(['Dashboard', 'Results'])
    }
  })

  it.each([
    ['the Director with Microbiology', DIRECTOR_WITH_MICRO, 3],
    ['the Admin', ME_FIXTURES.admin, 2],
    ['a mixed-grant user', MIXED_GRANT, 2],
  ] as const)(
    'makes the department groups collapsible for %s, never Overview or Administration (S3.6a)',
    (_who, me, departments) => {
      const nav = navigationFor(me, '/')
      const collapsible = nav.filter((group) => group.collapsible === true)
      expect(collapsible).toHaveLength(departments)
      expect(collapsible.every((group) => group.id.startsWith('department-'))).toBe(true)
      for (const group of nav.filter((candidate) => !candidate.id.startsWith('department-'))) {
        expect(group).not.toHaveProperty('collapsible')
      }
    },
  )

  it.each([
    ['haemchem.head', ME_FIXTURES['haemchem.head']],
    ['haemchem.entry', ME_FIXTURES['haemchem.entry']],
    ['serology.head', ME_FIXTURES['serology.head']],
    ['serology.entry', ME_FIXTURES['serology.entry']],
    ['micro.head', MICRO_HEAD],
    ['micro.entry', MICRO_ENTRY],
  ] as const)('gives %s, with one department, nothing to collapse (S3.6a)', (_login, me) => {
    const nav = navigationFor(me, '/')
    expect(nav).toHaveLength(1)
    expect(nav[0]).not.toHaveProperty('collapsible')
    expect(nav[0]).not.toHaveProperty('expanded')
  })

  it('marks the dashboard current only on the dashboard itself', () => {
    const current = (path: string) =>
      navigationFor(ME_FIXTURES['serology.entry'], path)
        .flatMap((group) => group.items)
        .filter((item) => item.current)
        .map((item) => item.label)
    expect(current('/d/serology')).toEqual(['Dashboard'])
    expect(current('/d/serology/results')).toEqual(['Results'])
    expect(current('/d/serology/samples/new')).toEqual(['Register sample'])
    expect(current('/d/serology-old')).toEqual([])
  })

  it('keeps an item current on its sub-pages, not on look-alike paths', () => {
    const results = (path: string) =>
      navigationFor(ME_FIXTURES['serology.entry'], path)
        .flatMap((g) => g.items)
        .find((item) => item.label === 'Results')!
    expect(results('/d/serology/results/some-result').current).toBe(true)
    expect(results('/d/serology/results-old').current).toBe(false)
  })

  it('marks only the most specific item current: Enter result, not Results', () => {
    const current = navigationFor(ME_FIXTURES['serology.entry'], '/d/serology/results/new')
      .flatMap((group) => group.items)
      .filter((item) => item.current)
    expect(current).toEqual([
      { label: 'Enter result', href: '/d/serology/results/new', current: true },
    ])
  })
})

describe('entry links by department permission (S1.13b)', () => {
  const department = (login: keyof typeof ME_FIXTURES, code: string) =>
    navigationFor(ME_FIXTURES[login], '/').find((group) => group.id === `department-${code}`)

  it.each([
    // Admin is read-only for lab data (D36).
    ['admin', 'haem-chem', ['Dashboard', 'Results', 'Quality control']],
    ['admin', 'serology', ['Dashboard', 'Results', 'Quality control']],
    ['director', 'haem-chem', ['Dashboard', 'Results', 'Quality control']],
    ['director', 'serology', ['Dashboard', 'Results', 'Quality control']],
    [
      'haemchem.head',
      'haem-chem',
      ['Dashboard', 'Results', 'Quality control', 'Register sample', 'Enter result'],
    ],
    [
      'haemchem.entry',
      'haem-chem',
      ['Dashboard', 'Results', 'Quality control', 'Register sample', 'Enter result'],
    ],
    [
      'serology.head',
      'serology',
      ['Dashboard', 'Results', 'Quality control', 'Register sample', 'Enter result'],
    ],
    [
      'serology.entry',
      'serology',
      ['Dashboard', 'Results', 'Quality control', 'Register sample', 'Enter result'],
    ],
  ] as const)('%s in %s sees %j', (login, code, labels) => {
    expect(department(login, code)!.items.map((item) => item.label)).toEqual(labels)
  })

  it('links to the department’s own entry pages', () => {
    expect(department('haemchem.entry', 'haem-chem')!.items.map((item) => item.href)).toEqual([
      '/d/haem-chem',
      '/d/haem-chem/results',
      '/d/haem-chem/qc',
      '/d/haem-chem/samples/new',
      '/d/haem-chem/results/new',
    ])
  })

  it('shows a link only for the permission held in that department', () => {
    const withPermissions = (permissions: string[]) => ({
      ...ME_FIXTURES['serology.entry'],
      departments: [{ code: 'serology', name: 'Serology', permissions }],
    })
    expect(
      navigationFor(withPermissions(['RESULT_READ', 'RESULT_ENTER']), '/')[0]!.items.map(
        (item) => item.label,
      ),
    ).toEqual(['Results', 'Enter result'])
    // Results too only with RESULT_READ there (code review of unit M3-U2, finding 2): it was
    // listed without it before, the fault the review found.
    expect(
      navigationFor(withPermissions(['SAMPLE_REGISTER']), '/')[0]!.items.map((item) => item.label),
    ).toEqual(['Register sample'])
  })

  it('uses each department’s own permissions, never the union (mixed grants)', () => {
    const nav = navigationFor(MIXED_GRANT, '/')
    expect(nav.map((group) => [group.label, group.items.map((item) => item.label)])).toEqual([
      ['Overview', ['Departments']],
      ['Haematology/Chemistry', ['Dashboard', 'Results', 'Quality control']],
      ['Serology', ['Dashboard', 'Results', 'Quality control', 'Register sample', 'Enter result']],
    ])
    expect(canInDepartment(MIXED_GRANT, 'haem-chem', 'RESULT_ENTER')).toBe(false)
    expect(canInDepartment(MIXED_GRANT, 'haem-chem', 'SAMPLE_REGISTER')).toBe(false)
    expect(canInDepartment(MIXED_GRANT, 'serology', 'RESULT_ENTER')).toBe(true)
  })

  it('shows Quality control only with QC_READ in that department (S2.9a)', () => {
    const withPermissions = (permissions: string[]) => ({
      ...ME_FIXTURES['serology.entry'],
      departments: [{ code: 'serology', name: 'Serology', permissions }],
    })
    expect(
      navigationFor(withPermissions(['RESULT_READ', 'DASHBOARD_READ']), '/')[0]!.items.map(
        (item) => item.label,
      ),
    ).toEqual(['Dashboard', 'Results'])
    expect(canInDepartment(withPermissions(['RESULT_READ']), 'serology', 'QC_READ')).toBe(false)
    expect(canInDepartment(ME_FIXTURES.director, 'serology', 'QC_READ')).toBe(true)
  })

  it('never grants entry in a department the user does not have', () => {
    expect(canInDepartment(ME_FIXTURES['serology.entry'], 'haem-chem', 'RESULT_ENTER')).toBe(false)
    expect(canInDepartment(ME_FIXTURES['serology.entry'], 'serology', 'RESULT_ENTER')).toBe(true)
    expect(canInDepartment(ME_FIXTURES.director, 'serology', 'SAMPLE_REGISTER')).toBe(false)
  })

  it('reads the import permissions per department, and they add no link yet (S5.3)', () => {
    // Lab heads load and accept, data entry only loads, the Admin and the Director neither (D36).
    expect(canInDepartment(ME_FIXTURES['haemchem.head'], 'haem-chem', 'IMPORT_LOAD')).toBe(true)
    expect(canInDepartment(ME_FIXTURES['haemchem.head'], 'haem-chem', 'IMPORT_ACCEPT')).toBe(true)
    expect(canInDepartment(ME_FIXTURES['serology.entry'], 'serology', 'IMPORT_LOAD')).toBe(true)
    expect(canInDepartment(ME_FIXTURES['serology.entry'], 'serology', 'IMPORT_ACCEPT')).toBe(false)
    expect(canInDepartment(ME_FIXTURES['serology.entry'], 'haem-chem', 'IMPORT_LOAD')).toBe(false)
    for (const login of ['admin', 'director'] as const) {
      expect(canInDepartment(ME_FIXTURES[login], 'serology', 'IMPORT_LOAD')).toBe(false)
      expect(canInDepartment(ME_FIXTURES[login], 'serology', 'IMPORT_ACCEPT')).toBe(false)
    }
    // The Imports area is built in S5.18: until then the permissions change no navigation.
    const withPermissions = (permissions: string[]) => ({
      ...ME_FIXTURES['serology.entry'],
      departments: [{ code: 'serology', name: 'Serology', permissions }],
    })
    const labels = (permissions: string[]) =>
      navigationFor(withPermissions(permissions), '/')[0]!.items.map((item) => item.label)
    expect(labels(['RESULT_READ', 'IMPORT_LOAD', 'IMPORT_ACCEPT'])).toEqual(labels(['RESULT_READ']))
  })
})

describe('shellUserFor and roleName', () => {
  it.each([
    ['admin', 'Administrator', 'all departments'],
    ['director', 'Director', 'all departments'],
    ['haemchem.head', 'Lab head', 'Haematology/Chemistry'],
    ['haemchem.entry', 'Data entry', 'Haematology/Chemistry'],
    ['serology.head', 'Lab head', 'Serology'],
    ['serology.entry', 'Data entry', 'Serology'],
  ] as const)('%s shows %s, %s', (login, role, departments) => {
    expect(shellUserFor(ME_FIXTURES[login])).toEqual({
      login,
      roleName: role,
      departmentLabel: departments,
    })
  })

  it('names the Admin\'s departments once a restricted department leaves it without "all departments"', () => {
    // S3b.1: with Microbiology restricted, /me gives the Admin allDepartments
    // false and an explicit list of every unrestricted department.
    const admin = { ...ME_FIXTURES.admin, allDepartments: false }
    expect(shellUserFor(admin)).toEqual({
      login: 'admin',
      roleName: 'Administrator',
      departmentLabel: 'Haematology/Chemistry, Serology',
    })
    expect(homePathFor(admin)).toBe('/hub')
  })

  it('falls back to the display name for an unknown role, and says when there is no department', () => {
    const me = { ...ME_FIXTURES['serology.entry'], role: 'AUDITOR', departments: [] }
    expect(roleName(me)).toBe('Serology data entry')
    expect(shellUserFor(me).departmentLabel).toBe('no departments')
  })

  it.each([
    ['SENIOR_SCIENTIST', 'Senior scientist'],
    ['VIEWER', 'Viewer'],
  ] as const)('names the role %s added by main-application plan M3.4 as %s', (role, name) => {
    // No seeded login holds these roles yet; the display name differs, so the
    // name shown can only come from the role.
    const me = { ...ME_FIXTURES['serology.entry'], role, displayName: 'Synthetic test login' }
    expect(roleName(me)).toBe(name)
    expect(shellUserFor(me).roleName).toBe(name)
  })
})

describe('findDepartment', () => {
  it('finds only departments the user has', () => {
    expect(findDepartment(ME_FIXTURES['serology.entry'], 'serology')?.name).toBe('Serology')
    expect(findDepartment(ME_FIXTURES['serology.entry'], 'haem-chem')).toBeUndefined()
    expect(findDepartment(ME_FIXTURES.director, 'haem-chem')?.name).toBe('Haematology/Chemistry')
  })
})
