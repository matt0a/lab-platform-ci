-- Working name R6 (main-application plan, stage 6, step M6.6): screening tests and the expert system's vocabulary held
-- as reference releases. The version number in this file's name is provisional (Amendment 27 (b)) and is settled when
-- the unit merges; nothing refers to it.
--
-- config/reference/screening-tests.json (the screening tests a susceptibility card can carry, each with a
-- positive-or-negative result) and config/reference/expert-vocabulary.json (the expert system's phenotype wordings and
-- confidence levels, empty in release 1, M7-Q5) are the kinds screening tests and expert vocabulary; every release is
-- projected onto these tables by the config loader's one ordered path (config.internal.ReferenceReleaseLoader), one
-- release at a time. Three stable tables, one row per code, created or updated by code and never deleted (a code is
-- retired with active = false); release_id is the release that last created or changed the row's content, nullable
-- because only the loader fills it (the loader runs after Flyway, on the same start), with a key to reference_release
-- as every stable table's (5e (a); draft Erratum 2 to 5e, E36). screening-tests.json does not ship with this migration
-- (open question M6-Q3), so screen_test stays empty until it does.
--
-- Reference data, not department-owned (no department_id), and no patient data. Plain reference data only: a screening
-- test is a test a card carries, and an expert phenotype is a wording of what the instrument flags for review, read for
-- reporting; no column ranks antibiotics, names one as a choice or gives advice (D51, D71, D73, D75). display_order is
-- the reviewed file's order, from 0, never a ranking. relates_to_marker is a fact about the test or the wording ("relates
-- to"); no figure or alert uses it in this stage. It names a resistance marker's code with a format check and no foreign
-- key: whether the code exists is the loader's one shared reference check (5e (a), "References between code lists", rows
-- 4 and 5), as for R4's codes. These tables are empty when this migration runs.

CREATE TABLE screen_test (
    code              text    PRIMARY KEY,
    name              text    NOT NULL,
    result_kind       text    NOT NULL,
    relates_to_marker text,
    display_order     integer NOT NULL,
    active            boolean NOT NULL,
    release_id        uuid,
    version           bigint  NOT NULL DEFAULT 0,
    CONSTRAINT screen_test_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT screen_test_name_check CHECK (btrim(name) <> '' AND length(name) <= 200),
    CONSTRAINT screen_test_result_kind_check CHECK (result_kind IN ('POS_NEG')),
    CONSTRAINT screen_test_relates_to_marker_format_check
        CHECK (relates_to_marker IS NULL OR relates_to_marker ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT screen_test_display_order_check CHECK (display_order >= 0),
    CONSTRAINT screen_test_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT
);

COMMENT ON TABLE screen_test IS
    'A screening test a susceptibility card can carry (plan stage 6, M6.6), recorded as a test of its own with a positive '
    'or negative result, not as an antibiotic''s S, I or R. Reference data, not department-owned: kept in step with the '
    'releases of config/reference/screening-tests.json by the startup config loader. Never deleted; retired instead.';
COMMENT ON COLUMN screen_test.code IS 'Stable screening-test code, upper case; one meaning for ever, never reused.';
COMMENT ON COLUMN screen_test.name IS 'Display name, as the current release gives it.';
COMMENT ON COLUMN screen_test.result_kind IS 'How a result is read: POS_NEG (positive or negative), the only kind.';
COMMENT ON COLUMN screen_test.relates_to_marker IS
    'The resistance marker (resistance_marker.code) the test relates to, as a fact about the test; null when none. No '
    'figure or alert uses it in this stage.';
COMMENT ON COLUMN screen_test.display_order IS
    'The test''s place in the release file''s order (0 for the first). Repeats the file''s order and ranks nothing.';
COMMENT ON COLUMN screen_test.active IS 'false: retired by a later release; kept for the results that name it.';
COMMENT ON COLUMN screen_test.release_id IS
    'The reference release (reference_release.id, kind SCREENING_TESTS) that last created or changed this row''s '
    'content (name, result_kind, relates_to_marker, display_order, active); not the current release. Null only for a '
    'row the loader has not yet written.';
COMMENT ON COLUMN screen_test.version IS 'Optimistic-locking version (JPA @Version), incremented on every update.';

CREATE TABLE expert_phenotype (
    code                   text    PRIMARY KEY,
    label                  text    NOT NULL,
    antibiotic_class_label text    NOT NULL,
    relates_to_marker      text,
    active                 boolean NOT NULL,
    release_id             uuid,
    version                bigint  NOT NULL DEFAULT 0,
    CONSTRAINT expert_phenotype_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT expert_phenotype_label_check CHECK (btrim(label) <> '' AND length(label) <= 200),
    CONSTRAINT expert_phenotype_antibiotic_class_label_check
        CHECK (btrim(antibiotic_class_label) <> '' AND length(antibiotic_class_label) <= 200),
    CONSTRAINT expert_phenotype_relates_to_marker_format_check
        CHECK (relates_to_marker IS NULL OR relates_to_marker ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT expert_phenotype_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT
);

COMMENT ON TABLE expert_phenotype IS
    'A phenotype wording of the susceptibility instrument''s expert system (plan stage 6, M6.6): what the instrument '
    'flags for review, by antibiotic class, read for reporting only. Empty in release 1 (M7-Q5: no wording is invented). '
    'Reference data, not department-owned: kept in step with the releases of config/reference/expert-vocabulary.json.';
COMMENT ON COLUMN expert_phenotype.code IS 'Stable phenotype code, upper case; one meaning for ever, never reused.';
COMMENT ON COLUMN expert_phenotype.label IS 'The wording, as the current release gives it.';
COMMENT ON COLUMN expert_phenotype.antibiotic_class_label IS
    'The antibiotic class the instrument reports the phenotype under, as a label; names a class, never a choice.';
COMMENT ON COLUMN expert_phenotype.relates_to_marker IS
    'The resistance marker (resistance_marker.code) the wording relates to, as a fact; null when none.';
COMMENT ON COLUMN expert_phenotype.active IS 'false: retired by a later release.';
COMMENT ON COLUMN expert_phenotype.release_id IS
    'The reference release (reference_release.id, kind EXPERT_VOCABULARY) that last created or changed this row''s '
    'content (label, antibiotic_class_label, relates_to_marker, active). Null only for a row the loader has not yet '
    'written.';
COMMENT ON COLUMN expert_phenotype.version IS
    'Optimistic-locking version (JPA @Version), incremented on every update.';

CREATE TABLE expert_confidence (
    code          text    PRIMARY KEY,
    label         text    NOT NULL,
    display_order integer NOT NULL,
    active        boolean NOT NULL,
    release_id    uuid,
    version       bigint  NOT NULL DEFAULT 0,
    CONSTRAINT expert_confidence_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT expert_confidence_label_check CHECK (btrim(label) <> '' AND length(label) <= 200),
    CONSTRAINT expert_confidence_display_order_check CHECK (display_order >= 0),
    CONSTRAINT expert_confidence_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT
);

COMMENT ON TABLE expert_confidence IS
    'A confidence level the susceptibility instrument''s expert system reports with its findings (plan stage 6, M6.6), '
    'read for reporting only. Empty in release 1 (M7-Q5). Reference data, not department-owned: kept in step with the '
    'releases of config/reference/expert-vocabulary.json.';
COMMENT ON COLUMN expert_confidence.code IS 'Stable confidence-level code, upper case; never reused.';
COMMENT ON COLUMN expert_confidence.label IS 'The wording, as the current release gives it.';
COMMENT ON COLUMN expert_confidence.display_order IS
    'The level''s place in the release file''s order (0 for the first). Repeats the file''s order and ranks nothing.';
COMMENT ON COLUMN expert_confidence.active IS 'false: retired by a later release.';
COMMENT ON COLUMN expert_confidence.release_id IS
    'The reference release (reference_release.id, kind EXPERT_VOCABULARY) that last created or changed this row''s '
    'content (label, display_order, active). Null only for a row the loader has not yet written.';
COMMENT ON COLUMN expert_confidence.version IS
    'Optimistic-locking version (JPA @Version), incremented on every update.';
