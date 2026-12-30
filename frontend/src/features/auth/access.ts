import type { DepartmentSummary, Me } from '@/api/auth'
import type { NavGroup, NavItem, ShellUser } from '@/components/layout/AppShell'

/** Role codes from `/me` (V4 seed) and how they are shown. */
const ROLE_NAMES: Readonly<Record<string, string>> = {
  ADMIN: 'Administrator',
  DIRECTOR: 'Director',
  // Main-application plan M3.4b (D324): the audit log and account management only.
  QUALITY_ASSURANCE: 'Quality assurance',
  LAB_HEAD: 'Lab head',
  // Main-application plan M3.4 (D224): the two new roles.
  SENIOR_SCIENTIST: 'Senior scientist',
  DATA_ENTRY: 'Data entry',
  VIEWER: 'Viewer',
}

export function roleName(me: Pick<Me, 'role' | 'displayName'>): string {
  return (me.role && ROLE_NAMES[me.role]) || me.displayName
}

/**
 * The user area in the header: role login, role in words, department(s) in
 * words. The shell shows "<role>, <departments>", so the generic labels are
 * lower case ("Director, all departments"); department names keep their capitals.
 * An account with no department that may read the audit log (the quality
 * assurance role) is shown with what it can open, "audit log only": above a
 * page that lists every department's audit records, "no departments" read as
 * if the account could see nothing (main-application plan, Erratum 6 to
 * section 5a, X120; D356). An account with no department that cannot read
 * the audit log keeps "no departments".
 */
export function shellUserFor(me: Me): ShellUser {
  return {
    login: me.username,
    roleName: roleName(me),
    departmentLabel: me.allDepartments
      ? 'all departments'
      : me.departments.length > 0
        ? me.departments.map((department) => department.name).join(', ')
        : canReadAudit(me)
          ? 'audit log only'
          : 'no departments',
  }
}

/** The department with this code, if the user may see it. */
export function findDepartment(me: Me, code: string): DepartmentSummary | undefined {
  return me.departments.find((department) => department.code === code)
}

/** Users who see the departments index: everyone with more than one department. */
export function seesDepartmentsIndex(me: Me): boolean {
  return me.allDepartments || me.departments.length > 1
}

/** Users who may open the Director hub (HUB_READ: Director and Admin, plan §2.4). */
export function canReadHub(me: Me): boolean {
  return me.permissions.includes('HUB_READ')
}

export const HUB_PATH = '/hub'

/**
 * Users who see alerts: the header's "Alerts (n)" link and `/alerts` (plan
 * S3.4). Only alert recipients (D52: Lab head and Director) who hold
 * ALERT_READ; Admin holds ALERT_READ but is never sent an alert, so it gets
 * neither (D63, S3.4b), like Data entry. The API checks ALERT_READ on every
 * call and shows each user only their own notifications.
 */
export function canReadAlerts(me: Me): boolean {
  return me.permissions.includes('ALERT_READ') && receivesAlerts(me)
}

export const ALERTS_PATH = '/alerts'

/** Whether alerts are sent to this user at all (D52: every lab head of the run's department and the Director). */
export function receivesAlerts(me: Pick<Me, 'role'>): boolean {
  return me.role === 'LAB_HEAD' || me.role === 'DIRECTOR'
}

/**
 * Users who may open the audit log (plan S3.5, D55): AUDIT_READ, which only an
 * all-departments grant gives (Admin, Director and, from main-application plan
 * M3.4b, Quality assurance: D324). `/me` lists it at the top level only, never
 * per department.
 */
export function canReadAudit(me: Me): boolean {
  return me.permissions.includes('AUDIT_READ')
}

export const AUDIT_PATH = '/admin/audit'

/**
 * Where `/` sends a user (plan §2.9, stage 2): Director and Admin to the hub
 * (S2.10b); anyone else with several departments to the departments index;
 * a department user to their department's dashboard (S2.8a), or to its
 * results without DASHBOARD_READ there. An account with no department that
 * reads the audit log (the quality assurance role, main-application plan
 * M3.4b) goes to the audit log; any other account with no department gets null
 * (the "no departments" page).
 */
export function homePathFor(me: Me): string | null {
  if (canReadHub(me)) return HUB_PATH
  if (seesDepartmentsIndex(me)) return '/departments'
  const only = me.departments[0]
  if (!only) return canReadAudit(me) ? AUDIT_PATH : null
  return canInDepartment(me, only.code, 'DASHBOARD_READ')
    ? dashboardPath(only.code)
    : resultsPath(only.code)
}

export function dashboardPath(code: string): string {
  return `/d/${encodeURIComponent(code)}`
}

export function resultsPath(code: string): string {
  return `/d/${encodeURIComponent(code)}/results`
}

export function qcPath(code: string): string {
  return `/d/${encodeURIComponent(code)}/qc`
}

export function registerSamplePath(code: string): string {
  return `/d/${encodeURIComponent(code)}/samples/new`
}

export function enterResultPath(code: string): string {
  return `/d/${encodeURIComponent(code)}/results/new`
}

/** Per-department permissions the pages check (plan §2.4). */
export type DepartmentPermission =
  | 'SAMPLE_REGISTER'
  | 'RESULT_ENTER'
  | 'RESULT_READ'
  | 'DASHBOARD_READ'
  | 'QC_READ'
  | 'QC_ENTER'
  | 'QC_CORRECTIVE_ACTION'
  | 'EXPORT'
  /** Stage 5 (S5.3): load results from a file; Data entry and Lab head. No page checks it yet (S5.18). */
  | 'IMPORT_LOAD'
  /** Stage 5 (S5.3): accept or reverse a load; Lab head only. No page checks it yet (S5.18). */
  | 'IMPORT_ACCEPT'

/**
 * Whether the user may do `permission` in department `code`, from the
 * permissions `/me` lists for that department (S1.13b). The top-level union
 * is never used for this: a user can enter results in one department and
 * only read in another. The backend checks every request the same way.
 */
export function canInDepartment(me: Me, code: string, permission: DepartmentPermission): boolean {
  return findDepartment(me, code)?.permissions.includes(permission) ?? false
}

function matches(pathname: string, href: string): boolean {
  return pathname === href || pathname.startsWith(`${href}/`)
}

/**
 * The left navigation: only the user's departments, in the order `/me` gives
 * them, after an Overview group: the Director hub first for Director and
 * Admin (S2.10b), then the departments index for anyone with several. Each
 * department lists Dashboard (with DASHBOARD_READ there), Results (with
 * RESULT_READ there: not for a Viewer, main-application plan M3.4), Quality
 * control (with QC_READ there, S2.9a), then Register sample and Enter result
 * for users who may do those there. Enter result is left out for departments in
 * `withoutTests`: those known to have no tests set up yet (Microbiology until
 * its culture test, S3b.3 UI review). Quality control is left out for
 * departments in `withoutQc`: those the departments list says have no QC
 * configured (Microbiology, S3.6a); while that list is not known, QC_READ
 * alone decides. Last, for every reader of the audit log (Admin, Director and,
 * from M3.4b, Quality assurance), an Administration group with the audit log
 * (S3.5). Exactly one item is current: the longest match (on
 * /d/x/results/new that is Enter result, not Results).
 *
 * For a user with two or more departments each department group is
 * `collapsible` (S3.6a, D90): `useNavGroups` decides which are open. Overview
 * and Administration never collapse, nor does a single department.
 */
export function navigationFor(
  me: Me,
  pathname: string,
  withoutTests: ReadonlySet<string> = new Set(),
  withoutQc: ReadonlySet<string> = new Set(),
): NavGroup[] {
  const groups: NavGroup[] = []
  const collapsible = me.departments.length > 1
  const overview: NavItem[] = []
  if (canReadHub(me)) overview.push({ label: 'Director hub', href: HUB_PATH })
  if (seesDepartmentsIndex(me)) overview.push({ label: 'Departments', href: '/departments' })
  if (overview.length > 0) groups.push({ id: 'overview', label: 'Overview', items: overview })
  for (const department of me.departments) {
    const items: NavItem[] = []
    if (canInDepartment(me, department.code, 'DASHBOARD_READ')) {
      items.push({ label: 'Dashboard', href: dashboardPath(department.code) })
    }
    // Results only with RESULT_READ there: a Viewer (M3.4) reads dashboards only (code review of unit M3-U2).
    if (canInDepartment(me, department.code, 'RESULT_READ')) {
      items.push({ label: 'Results', href: resultsPath(department.code) })
    }
    if (canInDepartment(me, department.code, 'QC_READ') && !withoutQc.has(department.code)) {
      items.push({ label: 'Quality control', href: qcPath(department.code) })
    }
    if (canInDepartment(me, department.code, 'SAMPLE_REGISTER')) {
      items.push({ label: 'Register sample', href: registerSamplePath(department.code) })
    }
    if (
      canInDepartment(me, department.code, 'RESULT_ENTER') &&
      !withoutTests.has(department.code)
    ) {
      items.push({ label: 'Enter result', href: enterResultPath(department.code) })
    }
    groups.push({
      id: `department-${department.code}`,
      label: department.name,
      items,
      ...(collapsible ? { collapsible: true } : {}),
    })
  }
  if (canReadAudit(me)) {
    groups.push({
      id: 'administration',
      label: 'Administration',
      items: [{ label: 'Audit log', href: AUDIT_PATH }],
    })
  }
  const current = groups
    .flatMap((group) => group.items)
    .filter((item) => matches(pathname, item.href))
    .sort((a, b) => b.href.length - a.href.length)[0]
  return groups.map((group) => ({
    ...group,
    items: group.items.map((item) => ({ ...item, current: item === current })),
  }))
}
