-- V31: a third kind of QC control, LIMIT (plan step S3.13 U4a1, decision D107).
--
-- Serology's HIV Ag/Ab ELISA worksheet prints run-validity rules as fixed, one-sided kit limits on optical density
-- (for example "negative control mean below 0.150", "positive control above 0.9"), not target means and SDs. A LIMIT
-- control is therefore neither NUMERIC (mean, SD, z-score, Westgard rules) nor CATEGORICAL (an expected coded
-- reading): it has a level, a control name, and one limit with its side. A reading is outside its limit when it is not
-- strictly below a BELOW limit or not strictly above an ABOVE limit (a reading on the limit is outside); it then
-- carries the rule KIT_LIMIT and never a z-score.
--
-- The NUMERIC and CATEGORICAL guarantees of V5 are unchanged: a NUMERIC lot still needs its target mean and SD > 0,
-- an evaluated NUMERIC reading still needs its z-score (qc_measurement_evaluation_check is not touched). The new CHECKs
-- are written as implications, like V5's, so an unknown control_type is reported by the control-type CHECK.
--
-- Existing rows are NUMERIC or CATEGORICAL with no limit columns (the columns are new and NULL), so every recreated
-- or new CHECK holds for them.

-- ---------------------------------------------------------------------------------------------------------
-- qc_lot
-- ---------------------------------------------------------------------------------------------------------

ALTER TABLE qc_lot
    ADD COLUMN limit_side  text,
    ADD COLUMN limit_value numeric;

ALTER TABLE qc_lot DROP CONSTRAINT qc_lot_control_type_check;
ALTER TABLE qc_lot
    ADD CONSTRAINT qc_lot_control_type_check CHECK (control_type IN ('NUMERIC', 'CATEGORICAL', 'LIMIT')),
    ADD CONSTRAINT qc_lot_limit_side_check CHECK (limit_side IN ('BELOW', 'ABOVE')),
    -- LIMIT controls: a level, a control name, the side and the limit; no target mean, SD or expected reading.
    -- Every other control type has neither limit column.
    ADD CONSTRAINT qc_lot_limit_fields_check CHECK (
        (control_type <> 'LIMIT'
         OR (level IS NOT NULL AND control_name IS NOT NULL AND limit_side IS NOT NULL AND limit_value IS NOT NULL
             AND target_mean IS NULL AND target_sd IS NULL AND expected_value IS NULL))
        AND (control_type = 'LIMIT' OR (limit_side IS NULL AND limit_value IS NULL)));

COMMENT ON CONSTRAINT qc_lot_limit_fields_check ON qc_lot IS
    'A LIMIT lot has level, control_name, limit_side and limit_value and no target_mean, target_sd or expected_value; '
    'NUMERIC and CATEGORICAL lots have no limit_side or limit_value (plan S3.13 U4a1, D107).';

COMMENT ON TABLE qc_lot IS
    'A lot of control material for one test: a numeric control level with target mean and SD (Haem/Chem), a '
    'categorical kit control with an expected reading (Serology rapid tests), or a limit control with one fixed, '
    'one-sided kit limit (Serology HIV Ag/Ab ELISA, D107).';
COMMENT ON COLUMN qc_lot.control_type IS
    'NUMERIC (z-scores and Westgard rules), CATEGORICAL (kit control that must read its expected value) or LIMIT '
    '(control whose value must lie strictly below or strictly above a fixed kit limit; rule KIT_LIMIT).';
COMMENT ON COLUMN qc_lot.level IS
    'Control level (1, 2, ...) of a NUMERIC or LIMIT control; NULL for CATEGORICAL.';
COMMENT ON COLUMN qc_lot.control_name IS
    'Name of a CATEGORICAL kit control (e.g. Positive control) or of a LIMIT control (e.g. Antigen positive '
    'control); NULL for NUMERIC.';
COMMENT ON COLUMN qc_lot.limit_side IS
    'Side of the kit limit of a LIMIT control: BELOW (a reading is within it only when value < limit_value) or ABOVE '
    '(only when value > limit_value); a reading on the limit is outside it. NULL for NUMERIC and CATEGORICAL.';
COMMENT ON COLUMN qc_lot.limit_value IS
    'The kit limit of a LIMIT control in the test''s QC unit (optical density for the HIV Ag/Ab ELISA), compared '
    'exactly; NULL for NUMERIC and CATEGORICAL.';

-- ---------------------------------------------------------------------------------------------------------
-- qc_measurement
-- ---------------------------------------------------------------------------------------------------------

ALTER TABLE qc_measurement DROP CONSTRAINT qc_measurement_control_type_check;
ALTER TABLE qc_measurement DROP CONSTRAINT qc_measurement_violations_check;
ALTER TABLE qc_measurement
    ADD CONSTRAINT qc_measurement_control_type_check
        CHECK (control_type IN ('NUMERIC', 'CATEGORICAL', 'LIMIT')),
    -- A LIMIT reading is a number and never has a z-score (there is no mean or SD to score it against).
    ADD CONSTRAINT qc_measurement_limit_value_check CHECK (
        control_type <> 'LIMIT' OR (value_numeric IS NOT NULL AND value_text IS NULL AND z_score IS NULL)),
    -- Westgard rule codes for numeric readings; KIT_CONTROL_MISMATCH for categorical ones; KIT_LIMIT for limit ones.
    ADD CONSTRAINT qc_measurement_violations_check CHECK (
        array_position(violations, NULL) IS NULL
        AND (control_type <> 'NUMERIC'
             OR violations <@ ARRAY['1-2s', '1-3s', '2-2s', 'R-4s', '4-1s', '10x']::text[])
        AND (control_type <> 'CATEGORICAL' OR violations <@ ARRAY['KIT_CONTROL_MISMATCH']::text[])
        AND (control_type <> 'LIMIT' OR violations <@ ARRAY['KIT_LIMIT']::text[]));

COMMENT ON CONSTRAINT qc_measurement_limit_value_check ON qc_measurement IS
    'A LIMIT reading has value_numeric and no value_text or z_score (plan S3.13 U4a1, D107).';

COMMENT ON TABLE qc_measurement IS
    'One control reading in a QC run: a numeric value with its z-score against the lot''s target, a categorical '
    'kit-control reading, or a limit-control value judged against its lot''s fixed kit limit, plus the QC rules it '
    'broke. The raw reading never changes; the evaluation (z_score, violations, evaluated_at) is recorded when the QC '
    'engine evaluates it, possibly later (seeded readings are evaluated at startup).';
COMMENT ON COLUMN qc_measurement.control_type IS
    'Copy of the lot''s control type (NUMERIC, CATEGORICAL or LIMIT), kept equal by qc_measurement_qc_lot_fk; decides '
    'which value column is used.';
COMMENT ON COLUMN qc_measurement.value_numeric IS
    'Measured value of a NUMERIC or LIMIT control; NULL for CATEGORICAL.';
COMMENT ON COLUMN qc_measurement.value_text IS
    'Coded reading of a CATEGORICAL control, e.g. POS; NULL for NUMERIC and LIMIT.';
COMMENT ON COLUMN qc_measurement.z_score IS
    'z = (value - target_mean) / target_sd for NUMERIC readings, set by the evaluation; NULL until evaluated and '
    'always NULL for CATEGORICAL and LIMIT.';
COMMENT ON COLUMN qc_measurement.violations IS
    'QC rules broken by this reading: Westgard codes 1-2s, 1-3s, 2-2s, R-4s, 4-1s, 10x (NUMERIC), '
    'KIT_CONTROL_MISMATCH (CATEGORICAL) or KIT_LIMIT (LIMIT, outside its kit limit); empty when none.';

COMMENT ON COLUMN qc_run.status IS
    'QC verdict derived by the evaluation: ACCEPTED (no rule broken), WARNING (1-2s only) or REJECTED (a reject rule, '
    'a kit control mismatch or a reading outside its kit limit). Whether a rejected run was dealt with is '
    'review_state, not the status.';
