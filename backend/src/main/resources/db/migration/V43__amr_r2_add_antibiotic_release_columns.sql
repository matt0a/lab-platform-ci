-- Working name R2 (main-application plan, stage 6, step M6.2): the antibiotic list moves onto reference releases. The
-- version number in this file's name is provisional (Amendment 27 (b)) and is settled when the unit merges; nothing
-- refers to it.
--
-- config/antibiotics.json is now release 1 of the kind antibiotics (it carries an x-release header), and every later
-- release is projected onto this table by the config loader's one ordered path (config.internal.ReferenceReleaseLoader),
-- one release at a time. Two columns, both nullable: this migration cannot fill them, because the loader runs after
-- Flyway on the same start; the first successful start after it sets both on every row (a test asserts that no row
-- keeps a null release_id after a successful start). Filling them is not counted as a change.

ALTER TABLE antibiotic
    ADD COLUMN display_order integer,
    ADD COLUMN release_id    uuid,
    ADD CONSTRAINT antibiotic_display_order_check CHECK (display_order >= 0),
    ADD CONSTRAINT antibiotic_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT;

COMMENT ON COLUMN antibiotic.display_order IS
    'The antibiotic''s place in the reviewed file''s order (0 for the first entry), a stored copy of the order the list '
    'is shown in, for SQL readers. Repeats the file''s order and ranks nothing (D51, D71, D75): no figure sets it. Null '
    'only between this column''s migration and the next successful start.';
COMMENT ON COLUMN antibiotic.release_id IS
    'The reference release (reference_release.id, kind ANTIBIOTICS) that last created or changed this row''s content '
    '(name, aware_group, active, display_order); not the current release. Null only between this column''s migration '
    'and the next successful start.';
