-- V37: the job kind's limit of 60 characters, and the outcome code of a finished job (main-application plan M2.5a,
-- Amendment 9, D169). V36 is not edited: an applied migration is never changed (CLAUDE.md section 7).
--
-- 1. The kind. The runner opens each job's scope with the reason "job-" + kind (M2.6), and a scope reason is a
--    kebab-case code of at most 64 characters, so a kind has at most 60. job_kind_check is dropped and added again with
--    that limit. Wherever V37 runs straight after V36 the table is empty. On a database that holds a job whose kind has
--    61 to 64 characters (none exists), adding the constraint fails and so does this migration, on purpose: such a job
--    could never run.
--
-- 2. The outcome. A handler returns a JobOutcome (M2.5a): done(), or doneWith(code) when the job is finished without
--    doing its usual work and must not be retried (for example an alert email that may no longer be sent, M2.9). The
--    fenced completion stores that code here, or null, and clears last_error, so a finished job never reads as an error.
--    A code is a constant of the server's own source (never a message, never anything read from a payload, a row or a
--    request); the CHECK keeps its form, and only DONE rows may hold one. A further CHECK holds what the completion
--    keeps: a DONE row has no last_error (Amendment 11, Change 2).
--
-- 3. The dedupe key is unique within its department, not across all of them (Amendment 11, Change 1): one department's
--    job can never swallow another department's with the same key, and the enqueue's "already there" answer never
--    speaks about another department. V36's unique index on dedupe_key alone is dropped; the enqueue's conflict target
--    becomes (department_id, dedupe_key).

ALTER TABLE job DROP CONSTRAINT job_kind_check;

ALTER TABLE job
    ADD CONSTRAINT job_kind_check
        CHECK (char_length(kind) <= 60 AND kind ~ '^[a-z][a-z0-9]*(-[a-z0-9]+)*$');

ALTER TABLE job ADD COLUMN outcome_code text;

ALTER TABLE job
    ADD CONSTRAINT job_outcome_code_check
        CHECK (outcome_code IS NULL OR outcome_code ~ '^[A-Z][A-Z0-9_]{0,63}$');

ALTER TABLE job
    ADD CONSTRAINT job_outcome_code_only_when_done_check
        CHECK (outcome_code IS NULL OR status = 'DONE');

ALTER TABLE job
    ADD CONSTRAINT job_last_error_null_when_done_check
        CHECK (status <> 'DONE' OR last_error IS NULL);

DROP INDEX job_dedupe_key_key;

CREATE UNIQUE INDEX job_department_dedupe_key_key ON job (department_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
COMMENT ON INDEX job_department_dedupe_key_key IS
    'At most one job per dedupe key within a department (keys that are set); the enqueue''s ON CONFLICT target (V37).';

COMMENT ON COLUMN job.kind IS
    'What to do, as a kebab-case code of at most 60 characters (e.g. alert-email; V37): selects the handler and its '
    'fixed permission set, and "job-" + kind is the reason of the job''s task scope.';
COMMENT ON COLUMN job.outcome_code IS
    'DONE rows only: null when the job did its work; otherwise a short upper-case code in the handler''s source saying '
    'why it finished without doing it (e.g. NOTIFICATION_NOT_IN_DEPARTMENT). Never a message or an identifier.';
COMMENT ON COLUMN job.dedupe_key IS
    'Optional; unique within the department where set (V37): enqueueing a second job with the same key in the same '
    'department adds nothing; the same key in another department is another job.';
COMMENT ON COLUMN job.last_error IS
    'Why the latest attempt failed, as a short code (e.g. NO_HANDLER, or an exception''s simple class name); never a '
    'message or an identifier. Cleared when the job completes (V37): a finished job''s outcome is in outcome_code.';
