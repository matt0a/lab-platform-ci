-- Working name R4 (main-application plan, stage 6, step M6.4): organisms, organism groups and resistance markers held
-- as reference releases. The version number in this file's name is provisional (Amendment 27 (b)) and is settled when
-- the unit merges; nothing refers to it.
--
-- config/reference/organisms.json (organisms and their groups) and config/reference/markers.json (the resistance
-- markers and the organism groups each applies to) are release 1 of the kinds organisms and markers; every later
-- release is projected onto these tables by the config loader's one ordered path
-- (config.internal.ReferenceReleaseLoader), one release at a time. Release 1 is the culture form's own list (the same
-- 23 organisms in versions 1 to 3, their groups, the six resistance phenotypes and their eligible groups), so nothing
-- changes in meaning; the published form versions keep their embedded lists.
--
-- Two kinds of row (5e (a)):
--   * stable rows (organism_group, organism, resistance_marker), one per code, created or updated by code and never
--     deleted; release_id is the release that last created or changed the row's content, nullable because only the
--     loader fills it (the loader runs after Flyway, on the same start);
--   * membership rows (resistance_marker_group), versioned by release: each release inserts its complete set under its
--     own release_id (NOT NULL), and no membership row is ever updated or deleted. Readers select the current (highest)
--     release's set.
--
-- Reference data, not department-owned (no department_id), and no patient data. Plain reference data only: no column
-- ranks antibiotics, names one as a choice or gives advice (D51, D71, D73, D75); display_order is the reviewed file's
-- order, never a ranking. These tables are empty when this migration runs, so no constraint here checks existing rows.
--
-- A code that names a code of another list (an organism's group_code and replaced_by, a membership's marker_code and
-- group_code) has a format check here and no foreign key: whether the code exists is checked by the loader's one
-- shared reference check, on every release file, before the release is stored (5e (a), "References between code
-- lists", step M6.4b), with a fixed message naming the release, the field and the list. Only release_id has a key, to
-- reference_release, as antibiotic.release_id has (migration R2).

CREATE TABLE organism_group (
    code          text    PRIMARY KEY,
    label         jsonb   NOT NULL,
    display_order integer NOT NULL,
    active        boolean NOT NULL,
    release_id    uuid,
    version       bigint  NOT NULL DEFAULT 0,
    -- The result_isolate.organism_code format (V29): upper-case letters, digits and _.
    CONSTRAINT organism_group_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    -- The caption as runs of text, each saying whether it is set in italics (the shape of the culture form's x-panels).
    CONSTRAINT organism_group_label_check CHECK (jsonb_typeof(label) = 'array' AND jsonb_array_length(label) >= 1),
    CONSTRAINT organism_group_display_order_check CHECK (display_order >= 0),
    CONSTRAINT organism_group_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT
);

COMMENT ON TABLE organism_group IS
    'An organism group of the organism list (plan stage 6, M6.4), e.g. ENTEROBACTERALES: the grouping the culture form '
    'uses for resistance eligibility and antibiotic panels. Reference data, not department-owned: kept in step with the '
    'releases of config/reference/organisms.json by the startup config loader. Never deleted; retired instead.';
COMMENT ON COLUMN organism_group.code IS 'Stable group code, upper case, e.g. S_AUREUS; never reused.';
COMMENT ON COLUMN organism_group.label IS
    'The group''s caption as a JSON array of runs {"text", "italic"}, so organism names keep their italics, e.g. '
    'Enterococcus faecalis and E. faecium.';
COMMENT ON COLUMN organism_group.display_order IS
    'The group''s place in the release file''s order (0 for the first). Repeats the file''s order and ranks nothing.';
COMMENT ON COLUMN organism_group.active IS 'false: retired by a later release; kept for the rows that name it.';
COMMENT ON COLUMN organism_group.release_id IS
    'The reference release (reference_release.id, kind ORGANISMS) that last created or changed this row''s content '
    '(label, display_order, active); not the current release. Null only between this table''s migration and the next '
    'successful start.';
COMMENT ON COLUMN organism_group.version IS 'Optimistic-locking version (JPA @Version), incremented on every update.';

CREATE TABLE organism (
    code          text    PRIMARY KEY,
    name          text    NOT NULL,
    group_code    text    NOT NULL,
    kind          text    NOT NULL,
    gram          text    NOT NULL,
    replaced_by   text,
    display_order integer NOT NULL,
    active        boolean NOT NULL,
    release_id    uuid,
    version       bigint  NOT NULL DEFAULT 0,
    CONSTRAINT organism_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT organism_name_check CHECK (btrim(name) <> '' AND length(name) <= 200),
    CONSTRAINT organism_group_code_format_check CHECK (group_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT organism_kind_check CHECK (kind IN ('SPECIES', 'SPECIES_GROUP', 'CATCH_ALL')),
    CONSTRAINT organism_gram_check CHECK (gram IN ('NEGATIVE', 'POSITIVE', 'YEAST', 'OTHER')),
    CONSTRAINT organism_replaced_by_format_check CHECK (replaced_by IS NULL OR replaced_by ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT organism_display_order_check CHECK (display_order >= 0),
    CONSTRAINT organism_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT
);

COMMENT ON TABLE organism IS
    'An organism of the organism list (plan stage 6, M6.4), with its organism group. Reference data, not '
    'department-owned: kept in step with the releases of config/reference/organisms.json by the startup config loader. '
    'Never deleted; retired instead. result_isolate.organism_code names a row of this table (from migration R5).';
COMMENT ON COLUMN organism.code IS
    'Stable organism code, upper case, e.g. KLEBSIELLA_PNEUMONIAE (the code result_isolate.organism_code stores); one '
    'meaning for ever, never reused. A taxonomic change gets a new code, and the old code names it in replaced_by.';
COMMENT ON COLUMN organism.name IS 'Display name, as the current release gives it, e.g. Klebsiella pneumoniae.';
COMMENT ON COLUMN organism.group_code IS 'The organism group (organism_group.code), e.g. ENTEROBACTERALES.';
COMMENT ON COLUMN organism.kind IS
    'SPECIES (one species), SPECIES_GROUP (several species reported as one, e.g. Enterobacter cloacae complex) or '
    'CATCH_ALL (an organism not on the list). Never changes for a code.';
COMMENT ON COLUMN organism.gram IS 'Gram reaction: NEGATIVE, POSITIVE, YEAST (yeasts) or OTHER (the catch-all).';
COMMENT ON COLUMN organism.replaced_by IS
    'The code that replaces this one after a taxonomic change (rename or split); null when none.';
COMMENT ON COLUMN organism.display_order IS
    'The organism''s place in the release file''s order (0 for the first). Repeats the file''s order and ranks nothing.';
COMMENT ON COLUMN organism.active IS 'false: retired by a later release; kept for the isolates that name it.';
COMMENT ON COLUMN organism.release_id IS
    'The reference release (reference_release.id, kind ORGANISMS) that last created or changed this row''s content '
    '(name, group_code, kind, gram, replaced_by, display_order, active); not the current release. Null only between '
    'this table''s migration and the next successful start.';
COMMENT ON COLUMN organism.version IS 'Optimistic-locking version (JPA @Version), incremented on every update.';

CREATE TABLE resistance_marker (
    code          text    PRIMARY KEY,
    label         text    NOT NULL,
    standard_name text    NOT NULL,
    active        boolean NOT NULL,
    release_id    uuid,
    version       bigint  NOT NULL DEFAULT 0,
    CONSTRAINT resistance_marker_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT resistance_marker_label_check CHECK (btrim(label) <> '' AND length(label) <= 200),
    CONSTRAINT resistance_marker_standard_name_check CHECK (btrim(standard_name) <> '' AND length(standard_name) <= 200),
    CONSTRAINT resistance_marker_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT
);

COMMENT ON TABLE resistance_marker IS
    'A resistance marker (plan stage 6, M6.4): a kind of resistance recorded on an isolate, e.g. ESBL, named by its '
    'code, its standard name or the culture form''s label (D51, D73, D75). Names a kind of resistance, never a choice '
    'of antibiotic. Reference data, not department-owned: kept in step with the releases of '
    'config/reference/markers.json. Never deleted; retired instead.';
COMMENT ON COLUMN resistance_marker.code IS
    'Stable marker code, upper case: ESBL, CRE, MBL, MRSA, VRE, ICR in release 1 (the codes result_isolate.phenotypes '
    'stores).';
COMMENT ON COLUMN resistance_marker.label IS
    'The culture form''s label, e.g. CRE (carbapenemase or carbapenem resistance).';
COMMENT ON COLUMN resistance_marker.standard_name IS
    'The phenotype''s standard name, e.g. Carbapenem-resistant Enterobacterales.';
COMMENT ON COLUMN resistance_marker.active IS 'false: retired by a later release; kept for the isolates that name it.';
COMMENT ON COLUMN resistance_marker.release_id IS
    'The reference release (reference_release.id, kind MARKERS) that last created or changed this row''s content '
    '(label, standard_name, active); not the current release. Null only between this table''s migration and the next '
    'successful start.';
COMMENT ON COLUMN resistance_marker.version IS
    'Optimistic-locking version (JPA @Version), incremented on every update.';

CREATE TABLE resistance_marker_group (
    id          uuid PRIMARY KEY,
    release_id  uuid NOT NULL,
    marker_code text NOT NULL,
    group_code  text NOT NULL,
    CONSTRAINT resistance_marker_group_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT,
    CONSTRAINT resistance_marker_group_marker_code_format_check CHECK (marker_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT resistance_marker_group_group_code_format_check CHECK (group_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    -- One membership per marker and group in each release.
    CONSTRAINT resistance_marker_group_release_marker_group_key UNIQUE (release_id, marker_code, group_code)
);

COMMENT ON TABLE resistance_marker_group IS
    'Which organism groups a resistance marker applies to, in one markers release (plan stage 6, M6.4): the culture '
    'form''s x-eligible-groups made a list. Versioned by release: each stored markers release inserts its complete set '
    'under its own release_id, and no row is updated or deleted; readers select the current (highest) release''s set. '
    'Written only by the startup config loader.';
COMMENT ON COLUMN resistance_marker_group.id IS 'UUIDv7, generated by the application.';
COMMENT ON COLUMN resistance_marker_group.release_id IS
    'The markers release (reference_release.id, kind MARKERS) whose set this row belongs to.';
COMMENT ON COLUMN resistance_marker_group.marker_code IS 'The resistance marker (resistance_marker.code).';
COMMENT ON COLUMN resistance_marker_group.group_code IS
    'An organism group the marker applies to (organism_group.code).';

-- The readers select one release's set: the unique key above leads with release_id, so it serves them. Stable rows
-- are never deleted, so the keys from release_id to reference_release need no index of their own.
