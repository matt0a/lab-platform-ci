import type { AuditAction } from '@/api/audit'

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
  RETENTION: 'Retention',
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
