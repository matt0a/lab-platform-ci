-- Working name A2 (main-application plan, stage 7, step M7.2): the susceptibility tests and their results, empty. The
-- version number in this file's name is provisional (Amendment 27 (b)) and is settled when the unit merges; nothing
-- refers to it.
--
-- Microbiology's susceptibility results get tables of their own, shaped for how an instrument and the laboratory produce
-- them (design choice (c)):
--   * ast_test: one set of results for one isolate, from one source (FORM_LETTERS, the culture form's letters, is the
--     only source written in this version; VITEK_FILE, SEDRI_LIMS and DISALAB are kept for later writers), with the
--     interpretation setting it was read with (migration A1) and, for an instrument file, the card (stage 6's ast_card);
--   * ast_result: one row per antibiotic of a test: the outcome, the category as reported, the MIC with its sign and
--     unit, a zone, the method and the "reported" flag. For a letter, the row's id is the id of the old letter row
--     (the letters table of V33), so the two tables can be compared row by row while both exist.
-- "Not tested or not reported" stays an absence for letters, as in the old table. The category stays S, I or R in this
-- version; a later plan that first writes other categories widens the check with its counting rule.
--
-- Department-owned: each table has department_id with a key of its own to department, a composite key to its parent
-- (the isolate, the test, the setting) so a row can never point at another department's row, and the department filter
-- on its entity (results.internal.AstTest, AstResult). Patient-level laboratory data, synthetic only until real data is
-- approved; no column holds a patient code, an accession number, a patient id or a sample id. Plain figures only: no
-- column ranks antibiotics, names one as a choice or gives advice (D51, D71, D73, D75).
--
-- Provenance: is_synthetic has no default, so every writer states it (the test from its isolate's flag, a result from
-- the letter's flag). Every foreign key's delete and update actions are RESTRICT. Ordinary tables in this step: nothing
-- writes them yet (step M7.3 adds the writers); they become append-only by grants (class B) in step M7.7a (migration
-- A6), so their comments do not carry that marker yet.

-- The composite key the tests' setting reference needs (id alone is already unique).
ALTER TABLE interpretation_setting
    ADD CONSTRAINT interpretation_setting_id_department_key UNIQUE (id, department_id);

COMMENT ON CONSTRAINT interpretation_setting_id_department_key ON interpretation_setting IS
    'The composite key ast_test refers to, so a test never points at another department''s setting (migration A2).';

CREATE TABLE ast_test (
    id                        uuid        PRIMARY KEY,
    department_id             uuid        NOT NULL,
    isolate_id                uuid        NOT NULL,
    source                    text        NOT NULL,
    card_code                 text,
    interpretation_setting_id uuid        NOT NULL,
    recorded_at               timestamptz NOT NULL,
    recorded_by               uuid        NOT NULL,
    is_synthetic              boolean     NOT NULL,
    CONSTRAINT ast_test_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    -- The test belongs to an isolate of the same department.
    CONSTRAINT ast_test_isolate_fk
        FOREIGN KEY (isolate_id, department_id) REFERENCES result_isolate (id, department_id)
            ON DELETE RESTRICT ON UPDATE RESTRICT,
    -- The setting is one of the same department.
    CONSTRAINT ast_test_interpretation_setting_fk
        FOREIGN KEY (interpretation_setting_id, department_id) REFERENCES interpretation_setting (id, department_id)
            ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT ast_test_card_fk
        FOREIGN KEY (card_code) REFERENCES ast_card (code) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT ast_test_recorded_by_fk
        FOREIGN KEY (recorded_by) REFERENCES app_user (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    -- The composite key ast_result refers to (id alone is already unique).
    CONSTRAINT ast_test_id_department_key UNIQUE (id, department_id),
    CONSTRAINT ast_test_source_check CHECK (source IN ('FORM_LETTERS', 'VITEK_FILE', 'SEDRI_LIMS', 'DISALAB')),
    -- An instrument file's test names its card; DisaLab and SEDRI-LIMS give results without one.
    CONSTRAINT ast_test_vitek_card_check CHECK (source <> 'VITEK_FILE' OR card_code IS NOT NULL),
    -- Letters typed on the culture form have no card.
    CONSTRAINT ast_test_form_letters_card_check CHECK (source <> 'FORM_LETTERS' OR card_code IS NULL)
);

-- One letters test per isolate: nothing supersedes a test in this version, so the database can hold this.
CREATE UNIQUE INDEX ast_test_form_letters_isolate_key ON ast_test (isolate_id) WHERE source = 'FORM_LETTERS';
-- The isolate's tests of every source, and the isolate key's deletes (the reset deletes tests before isolates).
CREATE INDEX ast_test_isolate_idx ON ast_test (isolate_id);

COMMENT ON TABLE ast_test IS
    'A susceptibility test (plan stage 7, M7.2): one set of results for one isolate, from one source, with the '
    'interpretation setting it was read with. Department-owned (the isolate''s department). Written once with its '
    'results and never changed. Holds no patient identifier and ranks nothing.';
COMMENT ON COLUMN ast_test.id IS 'Primary key (UUIDv7, generated by the writer).';
COMMENT ON COLUMN ast_test.department_id IS 'Owning department (the isolate''s); every query is scoped by it.';
COMMENT ON COLUMN ast_test.isolate_id IS 'The isolate tested (result_isolate.id, same department).';
COMMENT ON COLUMN ast_test.source IS
    'Where the results came from: FORM_LETTERS (letters typed on the culture form; the only source written in this '
    'version), VITEK_FILE, SEDRI_LIMS or DISALAB (kept for later writers).';
COMMENT ON COLUMN ast_test.card_code IS
    'The susceptibility card of an instrument file''s test (ast_card.code); required for VITEK_FILE, null for '
    'FORM_LETTERS, optional for the other sources.';
COMMENT ON COLUMN ast_test.interpretation_setting_id IS
    'The interpretation setting the results were read with (interpretation_setting.id, same department).';
COMMENT ON COLUMN ast_test.recorded_at IS
    'When the results were recorded (UTC); for letters, the culture result''s entered_at.';
COMMENT ON COLUMN ast_test.recorded_by IS 'Who recorded them (app_user.id); for letters, the culture result''s entered_by.';
COMMENT ON COLUMN ast_test.is_synthetic IS
    'true for generated (demo) data; no default: the writer copies the isolate''s flag.';

CREATE TABLE ast_result (
    id              uuid    PRIMARY KEY,
    ast_test_id     uuid    NOT NULL,
    department_id   uuid    NOT NULL,
    antibiotic_code text    NOT NULL,
    outcome         text    NOT NULL,
    category        text,
    mic_sign        text,
    mic_value       numeric,
    mic_unit        text,
    zone_mm         integer,
    method          text    NOT NULL,
    reported        text,
    is_synthetic    boolean NOT NULL,
    CONSTRAINT ast_result_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    -- The result belongs to a test of the same department.
    CONSTRAINT ast_result_test_fk
        FOREIGN KEY (ast_test_id, department_id) REFERENCES ast_test (id, department_id)
            ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT ast_result_antibiotic_fk
        FOREIGN KEY (antibiotic_code) REFERENCES antibiotic (code) ON DELETE RESTRICT ON UPDATE RESTRICT,
    -- One result per antibiotic per test.
    CONSTRAINT ast_result_test_antibiotic_key UNIQUE (ast_test_id, antibiotic_code),
    CONSTRAINT ast_result_outcome_check CHECK (outcome IN ('TESTED', 'NOT_CLAIMED', 'NOT_TESTED')),
    CONSTRAINT ast_result_category_check CHECK (category IN ('S', 'I', 'R')),
    -- A category exactly when the antibiotic was tested.
    CONSTRAINT ast_result_category_tested_check CHECK ((outcome = 'TESTED') = (category IS NOT NULL)),
    CONSTRAINT ast_result_mic_sign_check CHECK (mic_sign IN ('<=', '>=', '<', '>', '=')),
    -- Greater than 0, at most 6 digits before the point and 6 after (checked, never rounded by a type).
    CONSTRAINT ast_result_mic_value_check CHECK (mic_value > 0 AND mic_value < 1000000 AND scale(mic_value) <= 6),
    CONSTRAINT ast_result_mic_unit_check CHECK (mic_unit IN ('UG_PER_ML')),
    -- A MIC value and its unit both or neither.
    CONSTRAINT ast_result_mic_value_unit_check CHECK ((mic_value IS NULL) = (mic_unit IS NULL)),
    -- A sign only with a value.
    CONSTRAINT ast_result_mic_sign_value_check CHECK (mic_sign IS NULL OR mic_value IS NOT NULL),
    CONSTRAINT ast_result_zone_mm_check CHECK (zone_mm BETWEEN 0 AND 100),
    CONSTRAINT ast_result_method_check
        CHECK (method IN ('VITEK2', 'DISK_DIFFUSION', 'GRADIENT_STRIP', 'BROTH_MICRODILUTION', 'NOT_RECORDED')),
    CONSTRAINT ast_result_reported_check CHECK (reported IN ('REPORTED', 'NOT_REPORTED', 'UNKNOWN')),
    -- The reported flag exactly when the antibiotic was tested.
    CONSTRAINT ast_result_reported_tested_check CHECK ((outcome = 'TESTED') = (reported IS NOT NULL)),
    -- No measured value unless the antibiotic was tested.
    CONSTRAINT ast_result_values_tested_check CHECK (
        outcome = 'TESTED' OR (mic_sign IS NULL AND mic_value IS NULL AND mic_unit IS NULL AND zone_mm IS NULL))
);

-- The antibiogram's reads take a department's results by antibiotic; ownership checks scan by department.
CREATE INDEX ast_result_department_antibiotic_idx ON ast_result (department_id, antibiotic_code);

COMMENT ON TABLE ast_result IS
    'One susceptibility result of a test (plan stage 7, M7.2): the outcome for one antibiotic, the category as '
    'reported, the MIC with its sign and unit, a zone, the method and the reported flag. For a letter typed on the '
    'culture form, the id is the old letter row''s id. Department-owned (the test''s department). Written once with its '
    'test and never changed. Figures only: it names no antibiotic as a choice and ranks nothing.';
COMMENT ON COLUMN ast_result.id IS
    'Primary key (UUIDv7, generated by the writer); for a letter, the id of its row in the letters table of V33.';
COMMENT ON COLUMN ast_result.ast_test_id IS 'The test this result belongs to (ast_test.id, same department).';
COMMENT ON COLUMN ast_result.department_id IS 'Owning department (the test''s); every query is scoped by it.';
COMMENT ON COLUMN ast_result.antibiotic_code IS 'The antibiotic, a code of the reference list (antibiotic.code).';
COMMENT ON COLUMN ast_result.outcome IS
    'TESTED (a category was given), NOT_CLAIMED (the card does not claim the antibiotic for the organism) or '
    'NOT_TESTED; letters are always TESTED.';
COMMENT ON COLUMN ast_result.category IS
    'The category as reported: S (susceptible), I (intermediate) or R (resistant); required exactly when TESTED; never '
    'reinterpreted.';
COMMENT ON COLUMN ast_result.mic_sign IS 'The sign of the MIC as reported (<=, >=, <, >, =); only with a value.';
COMMENT ON COLUMN ast_result.mic_value IS
    'The MIC as reported, greater than 0, at most 6 digits before the point and 6 after; null for letters.';
COMMENT ON COLUMN ast_result.mic_unit IS 'The MIC''s unit (UG_PER_ML); with a value only.';
COMMENT ON COLUMN ast_result.zone_mm IS 'A disk diffusion zone diameter in millimetres (0 to 100); null for letters.';
COMMENT ON COLUMN ast_result.method IS
    'How the result was obtained: VITEK2, DISK_DIFFUSION, GRADIENT_STRIP, BROTH_MICRODILUTION or NOT_RECORDED (letters).';
COMMENT ON COLUMN ast_result.reported IS
    'Whether the result was reported: REPORTED, NOT_REPORTED or UNKNOWN; required exactly when TESTED; letters are '
    'REPORTED.';
COMMENT ON COLUMN ast_result.is_synthetic IS
    'true for generated (demo) data; no default: the writer copies the letter''s flag.';
