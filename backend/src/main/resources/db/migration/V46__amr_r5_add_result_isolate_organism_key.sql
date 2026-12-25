-- Main-application plan, stage 6, step M6.5 (migration R5, "the organism key on isolates"): a key from
-- result_isolate.organism_code to organism.code, so a new or changed isolate must name an organism of the organism list
-- (organism, created by R4 and filled by the configuration loader from config/reference/organisms.json).
--
-- The version number in this file's name is provisional: it is the next free number on the unit's branch and is
-- settled when the unit merges (plan Amendment 27 (b)). Nothing names this migration by its number; tests find it by
-- its description.
--
-- Why NOT VALID, and why no migration ever validates it (plan 5e, "Why R5 is NOT VALID"): on a database that already
-- holds isolates (the dev database, every rehearsal copy), organism is empty when R4 and this migration run, because
-- the loader fills it later on the same start (Flyway runs during context refresh, the loader after it). A validated
-- key would fail this migration. NOT VALID makes PostgreSQL check every new and changed row and leaves the existing
-- rows unchecked. The existing rows are covered instead by the loader's start-up check (every organism code of every
-- version of every test that is in its department's file with an isolates field, culture today, is in the current
-- organism release, and the seed and result entry write only codes of a form version); a stored test dropped from its
-- file is outside that check (register item 141). A count of isolates whose code has no organism row runs in the tests
-- only (OrganismKeyIT, OrganismKeyMigrationIT), never on a real database (register item 139).
--
-- ON DELETE RESTRICT, as every key of the schema: an organism row is never deleted (a code is retired by a release,
-- never dropped). No index is added for the key: organisms are never deleted and their code never changes, so the key's
-- check never scans result_isolate; the AMR metrics' access path (department_id, organism_code) is indexed by V29.
-- The format CHECK result_isolate_organism_code_check stays: PostgreSQL evaluates it before the key, so a malformed code
-- is still reported by that check.

ALTER TABLE result_isolate
    ADD CONSTRAINT result_isolate_organism_fk
        FOREIGN KEY (organism_code) REFERENCES organism (code) ON DELETE RESTRICT NOT VALID;

COMMENT ON CONSTRAINT result_isolate_organism_fk ON result_isolate IS
    'The isolate names an organism of the organism list (organism.code; plan stage 6, M6.5). NOT VALID on purpose: '
    'it checks every new and changed row; rows written before the organism list existed are covered by the '
    'loader''s start-up check of the culture form versions in the configuration files. Never validated by a '
    'migration.';
