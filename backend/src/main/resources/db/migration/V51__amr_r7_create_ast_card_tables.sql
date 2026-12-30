-- Working name R7 (main-application plan, stage 6, step M6.7): susceptibility cards held as reference releases. The
-- version number in this file's name is provisional (Amendment 27 (b)) and is settled when the unit merges; nothing
-- refers to it.
--
-- config/reference/cards.json (no release ships in stage 6: the known card lists ship, marked provisional, with the
-- first plan that reads cards, M6-Q7) holds the cards: which antibiotics and screening tests each card carries, in the
-- card's own printed order, which organism groups it serves, which antibiotic entries count for urine isolates only, and
-- which antibiotics are expected to be "not claimed" for which organism on that card. Every release is projected onto
-- these tables by the config loader's one ordered path (config.internal.ReferenceReleaseLoader), one release at a time:
--   * ast_card is a stable table, one row per card code, created or updated by code and never deleted; release_id is
--     the release that last created or changed the row's content, nullable (only the loader fills it), keyed to
--     reference_release (5e (a); Erratum 2 to 5e, E36);
--   * ast_card_group, ast_card_entry and ast_card_exclusion are membership tables, versioned by release: each release
--     inserts its complete set under its own release_id (NOT NULL), a note-only release included, and no row is ever
--     updated or deleted. Readers select the current (highest) release's set.
--
-- Reference data, not department-owned (no department_id), and no patient data. Plain reference data only: a card's
-- order is its printed order and never depends on any figure; no column ranks antibiotics, names one as a choice or
-- gives advice (D51, D71, D73, D75). "Not claimed" and "urine-only" are facts about what a card reports, read for
-- reporting. A code that names a code of another list (a card's groups, an entry's antibiotic or screening test, an
-- exclusion's antibiotic and organism) has a format check and no foreign key: whether it exists is the loader's one
-- shared reference check (5e (a), "References between code lists", rows 6 to 10), as for R4's and R6's codes. These
-- tables are empty when this migration runs.

CREATE TABLE ast_card (
    code          text    PRIMARY KEY,
    name          text    NOT NULL,
    display_order integer NOT NULL,
    active        boolean NOT NULL,
    release_id    uuid,
    version       bigint  NOT NULL DEFAULT 0,
    CONSTRAINT ast_card_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_name_check CHECK (btrim(name) <> '' AND length(name) <= 200),
    CONSTRAINT ast_card_display_order_check CHECK (display_order >= 0),
    CONSTRAINT ast_card_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT
);

COMMENT ON TABLE ast_card IS
    'A susceptibility card (plan stage 6, M6.7), e.g. a VITEK 2 AST card. Reference data, not department-owned: kept in '
    'step with the releases of config/reference/cards.json by the startup config loader. Never deleted; retired instead. '
    'Its groups, entries and exclusions are the current release''s rows of ast_card_group, ast_card_entry and '
    'ast_card_exclusion.';
COMMENT ON COLUMN ast_card.code IS 'Stable card code, upper case, e.g. AST_N401; one meaning for ever, never reused.';
COMMENT ON COLUMN ast_card.name IS 'Display name, as the current release gives it.';
COMMENT ON COLUMN ast_card.display_order IS
    'The card''s place in the release file''s order (0 for the first). Repeats the file''s order and ranks nothing.';
COMMENT ON COLUMN ast_card.active IS 'false: retired by a later release.';
COMMENT ON COLUMN ast_card.release_id IS
    'The reference release (reference_release.id, kind CARDS) that last created or changed this row''s content (name, '
    'display_order, active); not the current release. Null only for a row the loader has not yet written.';
COMMENT ON COLUMN ast_card.version IS 'Optimistic-locking version (JPA @Version), incremented on every update.';

CREATE TABLE ast_card_group (
    id         uuid PRIMARY KEY,
    release_id uuid NOT NULL,
    card_code  text NOT NULL,
    group_code text NOT NULL,
    CONSTRAINT ast_card_group_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT,
    CONSTRAINT ast_card_group_card_code_format_check CHECK (card_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_group_group_code_format_check CHECK (group_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_group_release_card_group_key UNIQUE (release_id, card_code, group_code)
);

COMMENT ON TABLE ast_card_group IS
    'An organism group a card serves, in one cards release (plan stage 6, M6.7). Versioned by release: each stored cards '
    'release inserts its complete set under its own release_id, and no row is updated or deleted; readers select the '
    'current release''s set. Written only by the startup config loader.';
COMMENT ON COLUMN ast_card_group.id IS 'UUIDv7, generated by the application.';
COMMENT ON COLUMN ast_card_group.release_id IS 'The cards release (reference_release.id, kind CARDS) of this row.';
COMMENT ON COLUMN ast_card_group.card_code IS 'The card (ast_card.code).';
COMMENT ON COLUMN ast_card_group.group_code IS 'An organism group the card serves (organism_group.code).';

CREATE TABLE ast_card_entry (
    id               uuid    PRIMARY KEY,
    release_id       uuid    NOT NULL,
    card_code        text    NOT NULL,
    position         integer NOT NULL,
    entry_kind       text    NOT NULL,
    antibiotic_code  text,
    screen_test_code text,
    urine_only       boolean NOT NULL DEFAULT false,
    CONSTRAINT ast_card_entry_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT,
    CONSTRAINT ast_card_entry_card_code_format_check CHECK (card_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_entry_position_check CHECK (position >= 1),
    CONSTRAINT ast_card_entry_entry_kind_check CHECK (entry_kind IN ('ANTIBIOTIC', 'SCREEN')),
    -- Exactly one of the two codes, the one that matches the entry's kind.
    CONSTRAINT ast_card_entry_code_matches_kind_check CHECK (
        (entry_kind = 'ANTIBIOTIC' AND antibiotic_code IS NOT NULL AND screen_test_code IS NULL)
        OR (entry_kind = 'SCREEN' AND screen_test_code IS NOT NULL AND antibiotic_code IS NULL)),
    CONSTRAINT ast_card_entry_antibiotic_code_format_check
        CHECK (antibiotic_code IS NULL OR antibiotic_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_entry_screen_test_code_format_check
        CHECK (screen_test_code IS NULL OR screen_test_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    -- Urine-only is a mark on an antibiotic entry only.
    CONSTRAINT ast_card_entry_urine_only_check CHECK (entry_kind = 'ANTIBIOTIC' OR NOT urine_only),
    -- Positions unique per card and release; an antibiotic at most once per card and release (screens have a null
    -- antibiotic_code, which a unique key does not compare).
    CONSTRAINT ast_card_entry_release_card_position_key UNIQUE (release_id, card_code, position),
    CONSTRAINT ast_card_entry_release_card_antibiotic_key UNIQUE (release_id, card_code, antibiotic_code)
);

COMMENT ON TABLE ast_card_entry IS
    'One entry of a card, in one cards release (plan stage 6, M6.7): an antibiotic or a screening test, at its place in '
    'the card''s own printed order. Versioned by release as ast_card_group. Written only by the startup config loader.';
COMMENT ON COLUMN ast_card_entry.id IS 'UUIDv7, generated by the application.';
COMMENT ON COLUMN ast_card_entry.release_id IS 'The cards release (reference_release.id, kind CARDS) of this row.';
COMMENT ON COLUMN ast_card_entry.card_code IS 'The card (ast_card.code).';
COMMENT ON COLUMN ast_card_entry.position IS
    'The entry''s place in the card''s own printed order, from 1. Never depends on any figure; no reader sorts entries by '
    'a result.';
COMMENT ON COLUMN ast_card_entry.entry_kind IS 'ANTIBIOTIC (an antibiotic the card tests) or SCREEN (a screening test).';
COMMENT ON COLUMN ast_card_entry.antibiotic_code IS 'The antibiotic (antibiotic.code) of an ANTIBIOTIC entry; else null.';
COMMENT ON COLUMN ast_card_entry.screen_test_code IS 'The screening test (screen_test.code) of a SCREEN entry; else null.';
COMMENT ON COLUMN ast_card_entry.urine_only IS
    'true when the antibiotic entry counts for urine isolates only on this card (a fact about what the card reports); '
    'false on every SCREEN entry.';

CREATE TABLE ast_card_exclusion (
    id              uuid PRIMARY KEY,
    release_id      uuid NOT NULL,
    card_code       text NOT NULL,
    antibiotic_code text NOT NULL,
    organism_code   text NOT NULL,
    CONSTRAINT ast_card_exclusion_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT,
    CONSTRAINT ast_card_exclusion_card_code_format_check CHECK (card_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_exclusion_antibiotic_code_format_check CHECK (antibiotic_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_exclusion_organism_code_format_check CHECK (organism_code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT ast_card_exclusion_release_card_antibiotic_organism_key
        UNIQUE (release_id, card_code, antibiotic_code, organism_code)
);

COMMENT ON TABLE ast_card_exclusion IS
    'An antibiotic of a card that is expected to be "not claimed" for an organism on that card, in one cards release '
    '(plan stage 6, M6.7): the culture form''s x-panel-exclusions made a list per card. A fact about what the card '
    'reports. Versioned by release as ast_card_group. Written only by the startup config loader.';
COMMENT ON COLUMN ast_card_exclusion.id IS 'UUIDv7, generated by the application.';
COMMENT ON COLUMN ast_card_exclusion.release_id IS 'The cards release (reference_release.id, kind CARDS) of this row.';
COMMENT ON COLUMN ast_card_exclusion.card_code IS 'The card (ast_card.code).';
COMMENT ON COLUMN ast_card_exclusion.antibiotic_code IS
    'The antibiotic (antibiotic.code); not required to be one of the card''s entries.';
COMMENT ON COLUMN ast_card_exclusion.organism_code IS 'The organism (organism.code) it is not claimed for.';
