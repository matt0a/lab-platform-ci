-- V21: the post-evaluation phase of the QC backfill, as a committed fact per test (plan S2.6b, Codex review round 3).
--
-- The backfill unit of a test (S2.3b) evaluates the test's complete history and then runs the post-evaluation hooks
-- (in dev, demo and ci: the synthetic seed's corrective actions on its planted runs) in the same transaction as the
-- test's checkpoint. post_evaluation_version records which version of that phase the unit completed. The application
-- knows the current version (0 when no hook is installed, as in production); a test whose checkpoint is missing or
-- below it is pending, so a database evaluated before a hook existed is walked again at startup, through the same
-- locked, transactional unit, without a data reset. QC reads answer only from a snapshot that shows the test's
-- checkpoint at the current version, so an evaluation made by an entry through the API, which never writes this
-- column, cannot make a snapshot look complete before the phase has committed.

ALTER TABLE qc_backfill_progress
    ADD COLUMN post_evaluation_version integer NOT NULL DEFAULT 0,
    ADD CONSTRAINT qc_backfill_progress_post_evaluation_version_check CHECK (post_evaluation_version >= 0);

COMMENT ON COLUMN qc_backfill_progress.post_evaluation_version IS
    'Version of the post-evaluation phase (the backfill hooks) completed in the same transaction as this checkpoint; '
    '0 when no hook ran. Written only by the QC backfill unit, never by entries through the API.';
