-- Working name A3 (main-application plan, stage 7, step M7.4): the susceptibility letters written before step M7.3
-- copied into the tables of migration A2. The version number in this file's name is provisional (Amendment 27 (b)) and
-- is settled when the unit merges; nothing refers to it.
--
-- On a database with real data, see register item 187 before running.
--
-- From step M7.3 every writer writes each letter twice: to the old letters table (result_isolate_susceptibility, V33)
-- and, with the same row id, to ast_test and ast_result (design choice (d)). This migration copies the letters that
-- were written before that, so that every old letter has its equal copy in the new tables whatever the database's age.
-- That is all its final check proves, in one direction only: it does not prove the reverse, that every tested, reported
-- row under a FORM_LETTERS test has an old letter (such a row with no old letter would pass this migration, and the
-- counted view of migration A4 would count it). No writer of this platform writes the new tables alone (step M7.3's
-- writers write both at once), so no such row is expected; the reverse check is owed to migration A5's check (step
-- M7.7b) and to the next erratum to section 5f, and is deliberately not added here (it would be a refusal the plan does
-- not have). It runs on every database (each test database, the dev database, every rehearsal copy, and later real
-- ones), so:
--
--   * It only adds rows. It never changes or deletes a row of any table: the old letters, the isolates and the results
--     are read only; the new rows are inserted.
--   * It copies only what has no copy yet. An isolate gets a letters test only when it has at least one letter and no
--     FORM_LETTERS test (NOT EXISTS by isolate); a letter is copied only when ast_result has no row of its id (NOT EXISTS
--     by id) and its isolate's letters test has no row for the same antibiotic. So it is correct whatever M7.3's writers
--     already copied, and on an empty database it writes nothing.
--   * A letter in the new tables is as choice (c) gives it: per isolate one FORM_LETTERS test (no card; the setting of
--     its result's form version; recorded_at and recorded_by from the result's entered_at and entered_by, both NOT NULL;
--     is_synthetic from the isolate), and per letter one ast_result row with the letter's id, TESTED, the letter as the
--     category, method NOT_RECORDED, REPORTED and the letter's is_synthetic. "Not tested or not reported" stays an
--     absence.
--   * The setting is read from the result's stored form version (form_schema.schema), at the path where culture v3
--     holds its breakpoint statement (properties.isolates.items.properties.susceptibility.x-breakpoints, a string). A
--     statement gets its FORM_STATEMENT row, with the standard it names at its start (CLSI or EUCAST followed by a space
--     or nothing; any other statement under NOT_STATED), as results.internal.InterpretationSettingKey.formStatement
--     gives it; a version with no statement gets the NOT_STATED row with no text. Each is inserted with ON CONFLICT DO
--     NOTHING on the unique key, so migration A1's row ("CLSI M100, 36th edition") is used, not written again. A setting
--     this migration creates takes the migration's time as its created_at (when the setting was first needed and
--     written: for an earlier letter, that moment is the migration's).
--   * The tests' ids are UUIDv7s from the temporary function uuid_v7_at(timestamptz), whose time part is the result's
--     entered_at (to the millisecond) and whose other bits are random; it is created here and dropped at the end, so it
--     does not outlive the migration. A new setting's id is one of its UUIDv7s at the migration's time.
--
-- When a letter cannot be copied, the migration stops and writes nothing (plan 5f, Erratum 1, Y24; D355). Three cases
-- can stop a copy, none of which a writer of this platform produces: a row of ast_result already holds the letter's id
-- but differs from it (its test, antibiotic, category, flag, or a value other than TESTED, NOT_RECORDED, REPORTED, no
-- MIC and no zone); the isolate's letters test already holds a different row for the letter's antibiotic
-- (ast_result_test_antibiotic_key); or the isolate's letters test exists with a flag other than its isolate's. A letter
-- whose isolate got no letters test at all is counted too. After the copy, step 5 counts every old letter that has no
-- equal copy (the same id; under its isolate's FORM_LETTERS test, whose flag equals its isolate's; the same antibiotic,
-- the letter as category, the letter's flag, TESTED, NOT_RECORDED, REPORTED, no MIC, no zone). If there is one it
-- raises an error whose message gives the count only, and the whole migration rolls back (one migration, one
-- transaction): no row of it remains, the function is not left behind, the schema history records no success, and the
-- application does not start until the rows are put right. No old row and no existing new row is changed or deleted in
-- any case. "Count only" is true of this designed stop alone: any other failure inside this migration (a key or check
-- violation in its inserts) would be PostgreSQL's own error, whose detail can name row ids and the failing row's values (an antibiotic with its
-- letter), never a patient code or an accession number; it reaches only the database server's own log, which is read
-- only on the database's host (Y24). The NOT EXISTS guards make the known paths to such an error unreachable. On a
-- database without real data the rows are found with the runbook's read-only diagnostic query
-- (LetterMoveMigrationIT.DIAGNOSTIC_QUERY, quoted in step M7.4's evidence; the test runs it on a refused state). This
-- check is never removed or weakened to get a start through: a changed A3 is a reviewed amendment.
--
-- Locking: the script starts with LOCK TABLE result_isolate_susceptibility IN SHARE MODE. That lock blocks writes of
-- letters only (an insert, update or delete of the old table waits; reads, and every other table, are not blocked), and
-- it is held until the migration's transaction ends, the few statements below. Each statement under READ COMMITTED
-- takes its own snapshot, so without it a letter committed by another session between two statements (an older
-- instance, a manual session) could be left uncopied with no word from the final check; with it, a letter write already
-- in progress makes the migration wait until it ends, and is then copied. Flyway runs before the application starts
-- serving, so in normal use nothing waits on it.
--
-- The rows keep the data's own class: synthetic where the letter was synthetic. No column read or written here holds a
-- patient code, an accession number or a name; nothing ranks antibiotics or names one as a choice (D51, D71, D73, D75).

-- 0. No letter is written while the copy runs (see "Locking" above): letter writes wait until this transaction ends.
LOCK TABLE result_isolate_susceptibility IN SHARE MODE;

-- 1. A UUIDv7 whose time is the given moment: the 48-bit Unix time in milliseconds over a random version 4 UUID, then
-- the version bits set to 7 (bits 52 and 53 of the bytea: set_bit numbers bits from the low bit of each byte). The
-- variant bits of the random UUID (10) are kept.
CREATE FUNCTION uuid_v7_at(moment timestamptz) RETURNS uuid
    LANGUAGE sql VOLATILE
    AS $$
        SELECT encode(
                   set_bit(
                       set_bit(
                           overlay(uuid_send(gen_random_uuid())
                                   PLACING substring(int8send(floor(extract(epoch FROM moment) * 1000)::bigint) FROM 3)
                                   FROM 1 FOR 6),
                           52, 1),
                       53, 1),
                   'hex')::uuid
    $$;

-- 2. The settings the isolates to be copied need: one per department and stated breakpoint statement, inserted only
-- where the department has none with that key (nulls not distinct).
WITH pending AS (
    SELECT i.department_id,
           CASE WHEN jsonb_typeof(f.schema #> '{properties,isolates,items,properties,susceptibility,x-breakpoints}')
                         = 'string'
                THEN f.schema #>> '{properties,isolates,items,properties,susceptibility,x-breakpoints}'
           END AS statement
      FROM result_isolate i
      JOIN result r ON r.id = i.result_id AND r.department_id = i.department_id
      JOIN form_schema f ON f.id = r.form_schema_id
     WHERE EXISTS (SELECT 1 FROM result_isolate_susceptibility l
                    WHERE l.isolate_id = i.id AND l.department_id = i.department_id)
       AND NOT EXISTS (SELECT 1 FROM ast_test t WHERE t.isolate_id = i.id AND t.source = 'FORM_LETTERS')
), stated AS (
    SELECT DISTINCT department_id,
           statement,
           CASE WHEN statement = 'CLSI' OR statement LIKE 'CLSI %' THEN 'CLSI'
                WHEN statement = 'EUCAST' OR statement LIKE 'EUCAST %' THEN 'EUCAST'
                ELSE 'NOT_STATED'
           END AS standard
      FROM pending
)
INSERT INTO interpretation_setting (id, department_id, standard, guideline_text, parameter_set_name,
                                    parameter_set_modified_on, software_version, origin, created_at)
SELECT uuid_v7_at(now()), s.department_id, s.standard, s.statement, NULL, NULL, NULL, 'FORM_STATEMENT', now()
  FROM stated s
ON CONFLICT ON CONSTRAINT interpretation_setting_key DO NOTHING;

-- 3. One FORM_LETTERS test per isolate with at least one letter and no letters test yet, pointing at the setting of
-- step 2 for its result's form version.
WITH pending AS (
    SELECT i.id AS isolate_id,
           i.department_id,
           i.is_synthetic,
           r.entered_at,
           r.entered_by,
           CASE WHEN jsonb_typeof(f.schema #> '{properties,isolates,items,properties,susceptibility,x-breakpoints}')
                         = 'string'
                THEN f.schema #>> '{properties,isolates,items,properties,susceptibility,x-breakpoints}'
           END AS statement
      FROM result_isolate i
      JOIN result r ON r.id = i.result_id AND r.department_id = i.department_id
      JOIN form_schema f ON f.id = r.form_schema_id
     WHERE EXISTS (SELECT 1 FROM result_isolate_susceptibility l
                    WHERE l.isolate_id = i.id AND l.department_id = i.department_id)
       AND NOT EXISTS (SELECT 1 FROM ast_test t WHERE t.isolate_id = i.id AND t.source = 'FORM_LETTERS')
), stated AS (
    SELECT p.*,
           CASE WHEN p.statement = 'CLSI' OR p.statement LIKE 'CLSI %' THEN 'CLSI'
                WHEN p.statement = 'EUCAST' OR p.statement LIKE 'EUCAST %' THEN 'EUCAST'
                ELSE 'NOT_STATED'
           END AS standard
      FROM pending p
)
INSERT INTO ast_test (id, department_id, isolate_id, source, card_code, interpretation_setting_id, recorded_at,
                      recorded_by, is_synthetic)
SELECT uuid_v7_at(p.entered_at), p.department_id, p.isolate_id, 'FORM_LETTERS', NULL, s.id, p.entered_at,
       p.entered_by, p.is_synthetic
  FROM stated p
  JOIN interpretation_setting s
    ON s.department_id = p.department_id
   AND s.standard = p.standard
   AND s.guideline_text IS NOT DISTINCT FROM p.statement
   AND s.parameter_set_name IS NULL
   AND s.parameter_set_modified_on IS NULL
   AND s.software_version IS NULL
   AND s.origin = 'FORM_STATEMENT';

-- 4. One result per letter that has no copy yet, under its isolate's letters test, with the letter's own id.
INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category, mic_sign, mic_value,
                        mic_unit, zone_mm, method, reported, is_synthetic)
SELECT l.id, t.id, l.department_id, l.antibiotic_code, 'TESTED', l.interpretation, NULL, NULL, NULL, NULL,
       'NOT_RECORDED', 'REPORTED', l.is_synthetic
  FROM result_isolate_susceptibility l
  JOIN ast_test t
    ON t.isolate_id = l.isolate_id AND t.department_id = l.department_id AND t.source = 'FORM_LETTERS'
 WHERE NOT EXISTS (SELECT 1 FROM ast_result a WHERE a.id = l.id)
   AND NOT EXISTS (SELECT 1 FROM ast_result a WHERE a.ast_test_id = t.id AND a.antibiotic_code = l.antibiotic_code);

-- 5. Every old letter now has an equal copy, or nothing of this migration stays (see the header): the same id, under
-- its isolate's FORM_LETTERS test whose flag equals its isolate's, the same antibiotic, the letter as category, the
-- letter's flag, TESTED, NOT_RECORDED, REPORTED, no MIC and no zone. A letter whose isolate has no letters test has
-- no such row.
DO $$
DECLARE
    uncopied bigint;
BEGIN
    uncopied := (
        SELECT count(*)
          FROM result_isolate_susceptibility l
          JOIN result_isolate i ON i.id = l.isolate_id
         WHERE NOT EXISTS (
                   SELECT 1
                     FROM ast_result a
                     JOIN ast_test t ON t.id = a.ast_test_id AND t.department_id = a.department_id
                    WHERE a.id = l.id
                      AND t.isolate_id = l.isolate_id
                      AND t.source = 'FORM_LETTERS'
                      AND t.is_synthetic = i.is_synthetic
                      AND a.department_id = l.department_id
                      AND a.antibiotic_code = l.antibiotic_code
                      AND a.outcome = 'TESTED'
                      AND a.category = l.interpretation
                      AND a.method = 'NOT_RECORDED'
                      AND a.reported = 'REPORTED'
                      AND a.mic_sign IS NULL AND a.mic_value IS NULL AND a.mic_unit IS NULL
                      AND a.zone_mm IS NULL
                      AND a.is_synthetic = l.is_synthetic));
    IF uncopied > 0 THEN
        RAISE EXCEPTION USING MESSAGE = 'Migration amr_a3_copy_earlier_letters: ' || uncopied
            || ' susceptibility letters could not be copied (no equal row in ast_result); nothing was written';
    END IF;
END
$$;

-- 6. The function does not outlive the migration.
DROP FUNCTION uuid_v7_at(timestamptz);
