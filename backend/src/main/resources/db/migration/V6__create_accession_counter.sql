-- V6: per-day counter for server-generated accession numbers (plan step S1.8).
--
-- Accession numbers NPHRL-YYMMDD-NNNN are unique across the whole laboratory (sample_accession_no_key), so the
-- sequence is lab-wide, not per department: one row per Guyana calendar day. The row holds a number only, never
-- an accession number, patient or department. Generation increments the day's row with
-- INSERT ... ON CONFLICT DO UPDATE ... RETURNING (the row lock serialises concurrent registrations for that day)
-- and skips numbers already used, e.g. typed in by hand or created by the seed generator.
--
-- Deliberate exception to the "id uuid" primary key rule: the day is the natural and only key (one row per day,
-- never referenced by another table), and the upsert needs it as the conflict target. Not department-owned.

CREATE TABLE accession_counter (
    day         date    PRIMARY KEY,
    last_number integer NOT NULL,
    CONSTRAINT accession_counter_last_number_check CHECK (last_number >= 1)
);

COMMENT ON TABLE accession_counter IS
    'Last sequence number handed out per Guyana calendar day for server-generated accession numbers '
    '(NPHRL-YYMMDD-NNNN). Lab-wide (accession numbers are unique across departments); holds no patient, sample or '
    'department data.';
COMMENT ON COLUMN accession_counter.day IS
    'The Guyana (America/Guyana) calendar day the samples were received on; the YYMMDD part of the number.';
COMMENT ON COLUMN accession_counter.last_number IS
    'Last sequence number tried for the day (the NNNN part); the next generated number starts after it.';
