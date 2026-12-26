-- V19: QC run entry through the API (plan step S2.6a). Two changes that only make sense together, so they are one
-- migration: the QC creates get their own operation kind, and a run holds at most one reading of each lot.
--
-- 1. Operation kind QC_RUN. POST /api/v1/qc/runs (a run with its control readings) and POST
--    /api/v1/qc/runs/{id}/readings (a missing level of an existing run) are idempotent creates like samples and
--    results (S1.8b, S1.13b): the client asks for a key of kind qc_run first. The key needs QC_ENTER in its department,
--    and the created record linked from the completed operation is the QC run.
--
-- 2. One reading per lot per run. A lot is one control level (NUMERIC) or one kit control (CATEGORICAL) of one test,
--    so a second reading of the same lot in the same run would count that control twice in the run's verdict. The
--    application also refuses two lots of the same level or kit control in one run, under the per-test QC lock (that
--    needs the lot's level, which qc_measurement does not hold); this constraint is the database's guarantee for the
--    same lot. Every existing run (seeded or entered) has at most one reading per lot.

ALTER TABLE operation DROP CONSTRAINT operation_kind_check;
ALTER TABLE operation
    ADD CONSTRAINT operation_kind_check CHECK (kind IN ('SAMPLE', 'RESULT', 'QC_RUN'));

COMMENT ON COLUMN operation.kind IS
    'What the key may create: SAMPLE (POST /samples, needs SAMPLE_REGISTER), RESULT (POST /results, needs '
    'RESULT_ENTER) or QC_RUN (POST /qc/runs or POST /qc/runs/{id}/readings, needs QC_ENTER).';
COMMENT ON COLUMN operation.resource_id IS
    'Id of the record the create made (a sample for SAMPLE, a result for RESULT, the QC run for QC_RUN; no foreign key '
    'because the target depends on kind); NULL unless COMPLETED. An internal id, never an accession number or patient '
    'code.';

-- Also serves "the readings of a run" (leading qc_run_id), like qc_measurement_qc_run_idx.
ALTER TABLE qc_measurement
    ADD CONSTRAINT qc_measurement_run_lot_key UNIQUE (qc_run_id, qc_lot_id);

COMMENT ON CONSTRAINT qc_measurement_run_lot_key ON qc_measurement IS
    'At most one reading of each control lot (level or kit control) per QC run (plan S2.6a).';
