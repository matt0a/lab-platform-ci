-- Working name R3 (main-application plan, stage 6, step M6.3): the facility list moves onto reference releases. The
-- version number in this file's name is provisional (Amendment 27 (b)) and is settled when the unit merges; nothing
-- refers to it.
--
-- config/facilities.json is now release 1 of the kind facilities (it carries an x-release header), and every later
-- release is projected onto this table by the config loader's one ordered path (config.internal.ReferenceReleaseLoader),
-- one release at a time. The seed's made-up facilities (is_synthetic, V30) never come from a release and keep a null
-- release_id.
--
-- kind: what sort of facility a row is (5e (d)). Release 1 sets no kind, so every row, existing and new, takes the
-- default OTHER; a later facility release may set it. Not exposed by any endpoint in this stage.
-- release_id: nullable, because this migration cannot fill it (the loader runs after Flyway on the same start); the
-- first successful start after it sets it on every row that is not made up (a test asserts that no such row keeps a
-- null release_id after a successful start). Filling it is not counted as a change.

ALTER TABLE facility
    ADD COLUMN kind       text NOT NULL DEFAULT 'OTHER',
    ADD COLUMN release_id uuid,
    ADD CONSTRAINT facility_kind_check CHECK (kind IN ('HOSPITAL', 'HEALTH_CENTRE', 'LABORATORY', 'OTHER')),
    ADD CONSTRAINT facility_release_id_fkey
        FOREIGN KEY (release_id) REFERENCES reference_release (id) ON DELETE RESTRICT;

COMMENT ON COLUMN facility.kind IS
    'What sort of facility this is: HOSPITAL, HEALTH_CENTRE, LABORATORY or OTHER (the default, kept by every row until '
    'a facility release sets kinds). Reference data from the reviewed facility list; not shown by any endpoint yet.';
COMMENT ON COLUMN facility.release_id IS
    'The reference release (reference_release.id, kind FACILITIES) that last created or changed this row''s content '
    '(name, region, active); not the current release. Null for the seed''s made-up facilities (is_synthetic), which '
    'never come from a release, and otherwise only between this column''s migration and the next successful start.';
