-- V22: a partial index for the QC readiness counts (plan S2.5b, privacy review round 1).
--
-- Every QC read checks, in its own snapshot, that a test has no unevaluated reading: qc.precision counts the
-- unevaluated readings of its tests' whole history (S2.5b), and QcSnapshotGuard asks whether one exists (S2.6a/b).
-- Outside a data load no reading is unevaluated, so this index is normally empty and the check costs an empty index
-- probe instead of a scan of the department's readings.

CREATE INDEX qc_measurement_unevaluated_idx ON qc_measurement (department_id, test_definition_id)
    WHERE evaluated_at IS NULL;

COMMENT ON INDEX qc_measurement_unevaluated_idx IS
    'QC readings not yet evaluated, by department and test: the readiness checks of QC reads (S2.5b, S2.6a/b). '
    'Normally empty; it holds rows only while the backfill or a seed has readings pending.';
