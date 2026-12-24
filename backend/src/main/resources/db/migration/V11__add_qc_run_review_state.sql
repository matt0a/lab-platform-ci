-- V11: the review life cycle of a QC run (plan step S2.3a).
--
-- qc_run.status is the QC verdict derived by the evaluation (ACCEPTED, WARNING, REJECTED) and nothing else; V12
-- removes the old CLOSED status. Whether a rejected run has been dealt with is a separate review state:
--
--   NONE    no review needed (the run is not rejected, and has never been closed);
--   OPEN    the run is REJECTED and needs a corrective action;
--   CLOSED  a corrective action closed the review. It stays CLOSED if a later reading changes the pattern so that
--           the run is no longer rejected (the history is kept), and reopens (OPEN) if the evaluation finds a reject
--           rule the run did not have before.
--
-- The application moves the review state under the per-test QC lock (hashtextextended('qc:' || department_id ||
-- ':' || test_definition_id, 0)), in the same transaction as the evaluation or the corrective action.
-- Existing rows start at NONE; review_changed_at stays NULL until the review state first changes.

ALTER TABLE qc_run
    ADD COLUMN review_state      text        NOT NULL DEFAULT 'NONE',
    ADD COLUMN review_changed_at timestamptz;

ALTER TABLE qc_run
    ADD CONSTRAINT qc_run_review_state_check CHECK (review_state IN ('NONE', 'OPEN', 'CLOSED')),
    -- Review is NONE unless the run is rejected or was closed: an OPEN review always belongs to a REJECTED run.
    ADD CONSTRAINT qc_run_review_state_status_check
        CHECK (review_state = 'NONE' OR review_state = 'CLOSED' OR status = 'REJECTED'),
    -- An OPEN or CLOSED review records when it reached that state.
    ADD CONSTRAINT qc_run_review_changed_at_check CHECK (review_state = 'NONE' OR review_changed_at IS NOT NULL);

COMMENT ON COLUMN qc_run.review_state IS
    'Review life cycle of the run, separate from the derived status: NONE (no review needed), OPEN (rejected, needs '
    'a corrective action) or CLOSED (closed by a corrective action; reopened if a new reject rule is found). Changed '
    'only under the per-test QC lock.';
COMMENT ON COLUMN qc_run.review_changed_at IS
    'When review_state last changed (UTC); NULL while the review state has never changed.';

-- Runs waiting for a corrective action, per department and date (QC screens, Director hub).
CREATE INDEX qc_run_department_open_review_idx ON qc_run (department_id, run_at) WHERE review_state = 'OPEN';
