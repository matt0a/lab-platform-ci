import type { AuditAction, AuditActorKind } from '@/api/audit'

/**
 * The user column of a row whose login is not shown (main-application plan M3.7a): chosen by the row's
 * `actorKind`, never by a missing login, so a user withheld from this reader is never read as an automatic
 * action. Neither label holds a login or an id.
 */
export const ACTOR_KIND_LABELS: Readonly<Record<Exclude<AuditActorKind, 'USER'>, string>> = {
  SYSTEM: 'System',
  WITHHELD: 'User not shown',
}

/** Each audited action in plain words (sentence case). */
export const ACTION_LABELS: Readonly<Record<AuditAction, string>> = {
  SAMPLE_REGISTERED: 'Sample registered',
  RESULT_RECORDED: 'Result entered',
  QC_MEASUREMENT_RECORDED: 'QC reading entered',
  QC_RUN_REJECT_RULES_ADDED: 'QC run rejected by a rule',
  QC_RUN_REJECTION_CLEARED: 'QC run rejection cleared',
  QC_RUN_REOPENED: 'QC run reopened',
  QC_CORRECTIVE_ACTION_RECORDED: 'Corrective action recorded',
  NOTIFICATION_ACKNOWLEDGED: 'Alert acknowledged',
  EXPORT_CREATED: 'Export created',
  SIGNED_IN: 'Signed in',
  SIGNED_OUT: 'Session ended',
  SIGN_IN_REFUSED: 'Sign-in refused',
  IMPORT_BATCH_STAGED: 'File uploaded',
  SAMPLE_VIEWED: 'Sample viewed',
  SAMPLE_LOOKED_UP: 'Sample looked up',
  RESULTS_LISTED: 'Results listed',
  RESULT_VIEWED: 'Result viewed',
  AUDIT_PURGED: 'Old audit records removed',
  RETENTION_PURGED: 'Old working records removed',
  REFERENCE_RELEASE_LOADED: 'Reference list loaded',
}

/** The kinds of record the audit log names. */
const ENTITY_LABELS: Readonly<Record<string, string>> = {
  SAMPLE: 'Sample',
  RESULT: 'Result',
  QC_MEASUREMENT: 'QC reading',
  QC_RUN: 'QC run',
  NOTIFICATION: 'Alert',
  EXPORT: 'Export',
  LOAD: 'Load',
  AUDIT_LOG: 'Audit log',
  USER_SESSION: 'Session',
  RETENTION: 'Retention',
  // The same words as its action, "Reference list loaded" (UI review of unit M3-U3, finding 2).
  REFERENCE_RELEASE: 'Reference list',
}

/** `UPPER_SNAKE_CASE` in sentence case, for a code this screen does not know yet. */
function sentenceCase(code: string): string {
  const words = code.toLowerCase().replaceAll('_', ' ')
  return words.charAt(0).toUpperCase() + words.slice(1)
}

/** An action in words; an action this screen does not know yet in sentence case. */
export function actionText(action: string): string {
  return (ACTION_LABELS as Readonly<Record<string, string>>)[action] ?? sentenceCase(action)
}

/** The kind of record in words; an unknown kind in sentence case. */
export function entityText(entityType: string): string {
  return ENTITY_LABELS[entityType] ?? sentenceCase(entityType)
}
