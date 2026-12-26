import type { Me } from '@/api/auth'

/**
 * `/me` answers for the six seeded role logins (DevUserSeeder, plan S1.5 and
 * §2.4). Synthetic: role logins only, no personal names. Each department
 * carries the permissions held there (S1.13b); Admin is read-only for lab
 * data (D36).
 */
const HAEM_CHEM = { code: 'haem-chem', name: 'Haematology/Chemistry' }
const SEROLOGY = { code: 'serology', name: 'Serology' }

const ADMIN = [
  'RESULT_READ',
  'DASHBOARD_READ',
  'HUB_READ',
  'QC_READ',
  'EXPORT',
  'ALERT_READ',
  'AUDIT_READ',
  'AI_ASK',
  // Main-application plan M3.4: user administration, global only.
  'USER_ADMIN',
]
// D55 and S3b.1 (V24): the Director also reads the audit log and covers
// restricted departments (RESTRICTED_DEPARTMENT_ACCESS).
const DIRECTOR = [
  'RESULT_READ',
  'DASHBOARD_READ',
  'HUB_READ',
  'QC_READ',
  'EXPORT',
  'ALERT_READ',
  'AUDIT_READ',
  'AI_ASK',
  'RESTRICTED_DEPARTMENT_ACCESS',
]
/**
 * Global-only permissions (AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS, and from
 * main-application plan M3.4 USER_ADMIN) belong to no department: `/me` lists
 * them at the top level only (S3b.1).
 */
const GLOBAL_ONLY = ['AUDIT_READ', 'RESTRICTED_DEPARTMENT_ACCESS', 'USER_ADMIN']
const inDepartment = (permissions: string[]) =>
  permissions.filter((permission) => !GLOBAL_ONLY.includes(permission))
const LAB_HEAD = [
  'SAMPLE_REGISTER',
  'RESULT_ENTER',
  'RESULT_READ',
  'DASHBOARD_READ',
  'QC_ENTER',
  'QC_READ',
  'QC_CORRECTIVE_ACTION',
  'EXPORT',
  'ALERT_READ',
  'AI_ASK',
  // Main-application plan M3.4: the lab head verifies results. Its
  // IDENTIFIED_VIEW is never effective until M3.8, so `/me` does not list it.
  'RESULT_VERIFY',
  // Stage 5, S5.3: a lab head loads files and accepts or reverses loads.
  'IMPORT_LOAD',
  'IMPORT_ACCEPT',
]
// Stage 5, S5.3: data entry loads files but does not accept them.
const DATA_ENTRY = [
  'SAMPLE_REGISTER',
  'RESULT_ENTER',
  'RESULT_READ',
  'DASHBOARD_READ',
  'QC_ENTER',
  'QC_READ',
  'IMPORT_LOAD',
]

export const ME_FIXTURES = {
  admin: {
    username: 'admin',
    displayName: 'Administrator',
    role: 'ADMIN',
    permissions: ADMIN,
    allDepartments: true,
    departments: [
      { ...HAEM_CHEM, permissions: inDepartment(ADMIN) },
      { ...SEROLOGY, permissions: inDepartment(ADMIN) },
    ],
  },
  director: {
    username: 'director',
    displayName: 'Director',
    role: 'DIRECTOR',
    permissions: DIRECTOR,
    allDepartments: true,
    departments: [
      { ...HAEM_CHEM, permissions: inDepartment(DIRECTOR) },
      { ...SEROLOGY, permissions: inDepartment(DIRECTOR) },
    ],
  },
  'haemchem.head': {
    username: 'haemchem.head',
    displayName: 'Haem/Chem lab head',
    role: 'LAB_HEAD',
    permissions: LAB_HEAD,
    allDepartments: false,
    departments: [{ ...HAEM_CHEM, permissions: LAB_HEAD }],
  },
  'haemchem.entry': {
    username: 'haemchem.entry',
    displayName: 'Haem/Chem data entry',
    role: 'DATA_ENTRY',
    permissions: DATA_ENTRY,
    allDepartments: false,
    departments: [{ ...HAEM_CHEM, permissions: DATA_ENTRY }],
  },
  'serology.head': {
    username: 'serology.head',
    displayName: 'Serology lab head',
    role: 'LAB_HEAD',
    permissions: LAB_HEAD,
    allDepartments: false,
    departments: [{ ...SEROLOGY, permissions: LAB_HEAD }],
  },
  'serology.entry': {
    username: 'serology.entry',
    displayName: 'Serology data entry',
    role: 'DATA_ENTRY',
    permissions: DATA_ENTRY,
    allDepartments: false,
    departments: [{ ...SEROLOGY, permissions: DATA_ENTRY }],
  },
} satisfies Record<string, Me>

export type SeededLogin = keyof typeof ME_FIXTURES

export const SEEDED_LOGINS = Object.keys(ME_FIXTURES) as SeededLogin[]

/**
 * A mixed-grant login (like the backend's `mixed.reader` fixture): data entry
 * in Serology, read-only in Haem/Chem. The top-level permission list is the
 * union, so it includes the entry permissions that hold only in Serology.
 */
export const MIXED_GRANT: Me = {
  username: 'mixed.reader',
  displayName: 'Mixed grants',
  role: 'DATA_ENTRY',
  permissions: DATA_ENTRY,
  allDepartments: false,
  departments: [
    { ...HAEM_CHEM, permissions: ['DASHBOARD_READ', 'QC_READ', 'RESULT_READ'] },
    { ...SEROLOGY, permissions: DATA_ENTRY },
  ],
}

/**
 * `micro.entry` (S3b.2): data entry in Microbiology, a restricted department
 * whose samples must name a facility. Kept out of ME_FIXTURES so the journeys
 * over the original six logins stay as they are.
 */
export const MICRO_ENTRY: Me = {
  username: 'micro.entry',
  displayName: 'Microbiology data entry',
  role: 'DATA_ENTRY',
  permissions: DATA_ENTRY,
  allDepartments: false,
  departments: [{ code: 'micro', name: 'Microbiology', permissions: DATA_ENTRY }],
}

/**
 * A holder of the quality assurance role (main-application plan M3.4b, D324):
 * the audit log and account management only, through an all-departments grant,
 * so `/me` lists both permissions at the top level and no department. Written
 * out here, never derived from another role's list. No seeded login holds the
 * role, so it stays out of ME_FIXTURES (the seeded logins stay six).
 */
export const QUALITY_ASSURANCE_HOLDER: Me = {
  username: 'probe.quality.assurance',
  displayName: 'Synthetic test login',
  role: 'QUALITY_ASSURANCE',
  permissions: ['AUDIT_READ', 'USER_ADMIN'],
  allDepartments: false,
  departments: [],
}

/**
 * The Viewer (main-application plan M3.4): a department's dashboards only,
 * written out here, never derived from another role's list (code review of
 * unit M3-U2, round 1, finding 2). No seeded login holds the role.
 */
const VIEWER = ['DASHBOARD_READ']

/** Viewer in Haem/Chem and nothing else. */
export const VIEWER_HAEM: Me = {
  username: 'probe.viewer',
  displayName: 'Synthetic test login',
  role: 'VIEWER',
  permissions: VIEWER,
  allDepartments: false,
  departments: [{ ...HAEM_CHEM, permissions: VIEWER }],
}

/** Viewer in Haem/Chem and Data entry in Serology: the union holds the entry permissions. */
export const VIEWER_AND_ENTRY: Me = {
  username: 'probe.viewer.entry',
  displayName: 'Synthetic test login',
  role: 'DATA_ENTRY',
  permissions: DATA_ENTRY,
  allDepartments: false,
  departments: [
    { ...HAEM_CHEM, permissions: VIEWER },
    { ...SEROLOGY, permissions: DATA_ENTRY },
  ],
}

/** Viewer in two departments. */
export const VIEWER_TWO_DEPARTMENTS: Me = {
  username: 'probe.viewer.two',
  displayName: 'Synthetic test login',
  role: 'VIEWER',
  permissions: VIEWER,
  allDepartments: false,
  departments: [
    { ...HAEM_CHEM, permissions: VIEWER },
    { ...SEROLOGY, permissions: VIEWER },
  ],
}
