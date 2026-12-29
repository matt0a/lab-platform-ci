-- V12: qc_run.status is always the derived evaluation (plan step S2.3a); CLOSED is no longer a status.
--
-- Closing a rejected run is a review step, recorded in qc_run.review_state (V11). No code has ever written CLOSED
-- (the QC engine never derives it and the seed writes ACCEPTED), but any such row is converted first so the new
-- CHECK cannot fail: a CLOSED run was a rejected run whose review was closed, so it becomes status REJECTED with
-- review CLOSED. Its version is incremented like any other update (optimistic locking).

UPDATE qc_run
   SET status            = 'REJECTED',
       review_state      = 'CLOSED',
       review_changed_at = now(),
       version           = version + 1
 WHERE status = 'CLOSED';

ALTER TABLE qc_run DROP CONSTRAINT qc_run_status_check;
ALTER TABLE qc_run
    ADD CONSTRAINT qc_run_status_check CHECK (status IN ('ACCEPTED', 'WARNING', 'REJECTED'));

COMMENT ON COLUMN qc_run.status IS
    'QC verdict derived by the evaluation: ACCEPTED (no rule broken), WARNING (1-2s only) or REJECTED (a reject rule '
    'or a kit control mismatch). Whether a rejected run was dealt with is review_state, not the status.';
