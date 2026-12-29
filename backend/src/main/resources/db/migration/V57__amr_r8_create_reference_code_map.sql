-- Working name R8 (main-application plan, stage 6, step M6.8): the code maps held as reference releases. The version
-- number in this file's name is provisional (Amendment 27 (b)) and is settled when the unit merges; nothing refers to
-- it.
--
-- The code-map releases (config/reference/code-maps.json and its history copies; release 1 ships, decision D347) hold
-- the maps from outside code systems (the Vitek's names and codes, DisaLab, WHONET) to the platform's own codes of seven
-- lists: organisms, antibiotics, facilities, cards, screening tests, and the expert system's phenotypes and confidence
-- levels (5e (b), (g)). Every release is projected onto this table by the config loader's one ordered path
-- (config.internal.ReferenceReleaseLoader), one release at a time. It is a membership table only, versioned by release:
-- each stored code-map release inserts its complete set of rows under its own release_id (NOT NULL), a note-only
-- release included, and no row is ever updated or deleted. Readers (config.ReferenceCodes) select the current (highest)
-- release's rows, so a later release that leaves an entry out makes it no longer resolve, while the earlier release's
-- rows stay as they were. A code-map release may leave an entry out (unlike every other kind, a map has no code of its
-- own to keep).
--
-- Matching uses normalised_value, the config.CodeNormaliser form of external_value (in this order: soft hyphen and
-- zero-width characters removed, Unicode NFKC, look-alike dashes as "-", white space collapsed and trimmed, case
-- folded, NFKC again), computed by the loader; external_value keeps the release's own spelling, the one a file sent
-- out carries.
--
-- The rules a release keeps (5e (g); plan M6.8, "two unique keys") are two partial unique indexes, per release, code
-- kind and code system: among the rows that map inward (INBOUND or BOTH), one normalised outside value is in one row, so
-- it resolves to exactly one platform code; among the rows that map outward (OUTBOUND or BOTH), one platform code is in
-- one row, so it has at most one outside code. Rows that map outward only may share an outside value (for example two
-- platform codes sent out under one outside code). The loader's parser refuses both first, with its own messages.
-- platform_code has a format check and no foreign key: whether it is a code of its kind's list is the loader's one
-- shared reference check (5e (a), "References between code lists", rows 11 to 17), as for R4's, R6's and R7's codes;
-- the seven lists are different tables, so no single key could say it.
--
-- Reference data, not department-owned (no department_id), and no patient data: the seven lists are reference lists,
-- never a patient code or an accession number, and staff never see a mapping. No column ranks antibiotics, names one as
-- a choice or gives advice (D51, D71, D73, D75). This table is empty when this migration runs.

CREATE TABLE reference_code_map (
    id               uuid PRIMARY KEY,
    release_id       uuid NOT NULL,
    code_kind        text NOT NULL,
    code_system      text NOT NULL,
    external_value   text NOT NULL,
    normalised_value text NOT NULL,
    platform_code    text NOT NULL,
    direction        text NOT NULL,
    CONSTRAINT reference_code_map_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT,
    CONSTRAINT reference_code_map_code_kind_check CHECK (code_kind IN (
        'ORGANISM', 'ANTIBIOTIC', 'FACILITY', 'AST_CARD', 'SCREEN_TEST', 'EXPERT_PHENOTYPE', 'EXPERT_CONFIDENCE')),
    CONSTRAINT reference_code_map_code_system_check
        CHECK (code_system IN ('VITEK_NAME', 'VITEK_CODE', 'DISALAB', 'WHONET')),
    CONSTRAINT reference_code_map_external_value_check
        CHECK (btrim(external_value) <> '' AND length(external_value) <= 200),
    CONSTRAINT reference_code_map_normalised_value_check
        CHECK (normalised_value <> '' AND length(normalised_value) <= 400),
    -- The union of the lists' code formats: V29's (organisms, antibiotics and the other new lists) and the facility
    -- code's (S3b.2: it may start with a digit and hold "-").
    CONSTRAINT reference_code_map_platform_code_format_check CHECK (platform_code ~ '^[A-Z0-9][A-Z0-9_-]{0,31}$'),
    CONSTRAINT reference_code_map_direction_check CHECK (direction IN ('INBOUND', 'OUTBOUND', 'BOTH'))
);

-- The release key's index: every row, so the foreign key has a whole index (the two keys below are partial); it also
-- serves the loader's read of one release's set.
CREATE INDEX reference_code_map_release_id_idx ON reference_code_map (release_id);

-- One normalised outside value per release, code kind and system, among the rows that map inward; serves resolve()'s
-- lookup.
CREATE UNIQUE INDEX reference_code_map_value_key
    ON reference_code_map (release_id, code_kind, code_system, normalised_value)
    WHERE direction IN ('INBOUND', 'BOTH');

-- At most one outside code per platform code, per release, code kind and system, among the rows that map outward;
-- serves external()'s lookup.
CREATE UNIQUE INDEX reference_code_map_outbound_key
    ON reference_code_map (release_id, code_kind, code_system, platform_code)
    WHERE direction IN ('OUTBOUND', 'BOTH');

COMMENT ON TABLE reference_code_map IS
    'A map from an outside code system''s value to a platform code, in one code-map release (plan stage 6, M6.8). '
    'Versioned by release: each stored code-map release inserts its complete set under its own release_id, and no row '
    'is updated or deleted; config.ReferenceCodes reads the current release''s rows. Written only by the startup config '
    'loader. Reference data, not department-owned; no patient data; never shown to staff.';
COMMENT ON COLUMN reference_code_map.id IS 'UUIDv7, generated by the application.';
COMMENT ON COLUMN reference_code_map.release_id IS
    'The code-map release (reference_release.id, kind CODE_MAPS) of this row.';
COMMENT ON COLUMN reference_code_map.code_kind IS
    'The platform list the map points into: ORGANISM, ANTIBIOTIC, FACILITY, AST_CARD, SCREEN_TEST, EXPERT_PHENOTYPE or '
    'EXPERT_CONFIDENCE (config.ReferenceCodes.CodeKind).';
COMMENT ON COLUMN reference_code_map.code_system IS
    'The outside code system: VITEK_NAME, VITEK_CODE, DISALAB or WHONET (config.ReferenceCodes.CodeSystem).';
COMMENT ON COLUMN reference_code_map.external_value IS
    'The outside value as the release writes it; the outside code a file sent out carries.';
COMMENT ON COLUMN reference_code_map.normalised_value IS
    'external_value in config.CodeNormaliser form, computed by the loader; what resolve() matches.';
COMMENT ON COLUMN reference_code_map.platform_code IS
    'The platform code in the code_kind list (for a facility, facility.code; otherwise the list''s code column).';
COMMENT ON COLUMN reference_code_map.direction IS
    'INBOUND (outside value to platform code only), OUTBOUND (platform code to outside value only) or BOTH.';
