-- create_import_batch_and_row (main-application plan, stage 5, step S5.3; working name S5.3. The version in this
-- file's name is provisional under Amendment 27 (b): it is renamed before the merge, and nothing names it).
--
-- The imports module's two tables and its two permissions (plan section 5c, (d) and (i)).
--
-- 1. import_batch: one row per uploaded file ("a load"), department-owned. Every load has a batch_no, refused files
--    included; it holds ids, codes, counts, a file hash and times only: no cell, no header text, no file name and no
--    free text. Its status moves only by one compare-and-set UPDATE (imports.internal.ImportBatchJdbc). is_synthetic
--    has no default: the application sets it from the synthetic-profiles rule, so a load can never be marked synthetic
--    by accident (and so be deleted by the seed's reset).
-- 2. import_row: the staged rows of a load, read only by imports.internal and never by any figure. A row keeps its
--    number, its problems as {field, code} pairs, and only the cells that passed their field's validation, typed and
--    normalised. sample_id and accession_no are both null unless the cell named a sample of the load's department.
--    No flag of its own: it is deleted through its load.
-- 3. IMPORT_LOAD and IMPORT_ACCEPT (department-level), granted to Data entry (IMPORT_LOAD) and Lab head (both); the
--    Admin and the Director get neither (D36). The ids start a block of their own (...0251) so that they cannot meet
--    the ids other tracks give to their permissions.
--
-- A role's permissions change here, so the version of every user who holds LAB_HEAD or DATA_ENTRY is raised by one in
-- the same migration (plan section 5a, errata, G7: a migration that changes role_permission raises the version of
-- every holder of the role, so a grants cache checked against the account's version reloads). No other role changes,
-- and nothing else about those users changes. Each migration that changes a role raises its holders once; a user
-- raised by an earlier migration just before is raised again here. On an empty database no user exists yet and nothing
-- is raised.
--
-- Both tables are written only by the allow-listed native SQL of imports.internal, with department_id = :department
-- and department_id = ANY(:allowed) in every statement (DataAccessArchitectureTest). The runtime account's rights come
-- from stage 4's default privileges (unit M4-C1a, merged before this unit); this migration grants nothing itself.

CREATE TABLE import_batch (
    id                     uuid        PRIMARY KEY,
    department_id          uuid        NOT NULL,
    batch_no               integer     NOT NULL,
    test_code              text        NOT NULL,
    profile_version        integer     NOT NULL,
    status                 text        NOT NULL,
    outcome_code           text,
    file_sha256            text        NOT NULL,
    file_bytes             bigint      NOT NULL,
    new_rows               integer     NOT NULL,
    same_rows              integer     NOT NULL,
    different_rows         integer     NOT NULL,
    invalid_rows           integer     NOT NULL,
    period_from            date,
    period_to              date,
    classification_version integer     NOT NULL,
    operation_generation   integer     NOT NULL,
    operation_started_at   timestamptz,
    finished_at            timestamptz,
    created_by             uuid        NOT NULL,
    created_at             timestamptz NOT NULL,
    accepted_by            uuid,
    accepted_at            timestamptz,
    reversed_by            uuid,
    reversed_at            timestamptz,
    reverse_reason         text,
    version                integer     NOT NULL,
    is_synthetic           boolean     NOT NULL,
    CONSTRAINT import_batch_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT,
    CONSTRAINT import_batch_created_by_fk
        FOREIGN KEY (created_by) REFERENCES app_user (id) ON DELETE RESTRICT,
    CONSTRAINT import_batch_accepted_by_fk
        FOREIGN KEY (accepted_by) REFERENCES app_user (id) ON DELETE RESTRICT,
    CONSTRAINT import_batch_reversed_by_fk
        FOREIGN KEY (reversed_by) REFERENCES app_user (id) ON DELETE RESTRICT,
    -- "Load 42": per department, the highest plus one, taken under the department's staging lock.
    CONSTRAINT import_batch_department_batch_no_key UNIQUE (department_id, batch_no),
    -- The target of import_row's key, and of any later key to a load (it ties the row to the load's department).
    CONSTRAINT import_batch_id_department_key UNIQUE (id, department_id),
    CONSTRAINT import_batch_batch_no_check CHECK (batch_no >= 1),
    CONSTRAINT import_batch_test_code_check CHECK (test_code ~ '^[a-z][a-z0-9]*([_-][a-z0-9]+)*$'),
    CONSTRAINT import_batch_profile_version_check CHECK (profile_version >= 1),
    CONSTRAINT import_batch_status_check
        CHECK (status IN ('STAGED', 'ACCEPTING', 'ACCEPTED', 'REVERSING', 'REVERSED', 'DISCARDED', 'REFUSED',
                          'NOTHING_TO_LOAD')),
    -- A short code (e.g. HEADER_NOT_THE_TEMPLATE, SAME_FILE): no spaces, so no message text and no cell.
    CONSTRAINT import_batch_outcome_code_check CHECK (outcome_code IS NULL OR outcome_code ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT import_batch_file_sha256_check CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT import_batch_file_bytes_check CHECK (file_bytes >= 0),
    CONSTRAINT import_batch_counts_check
        CHECK (new_rows >= 0 AND same_rows >= 0 AND different_rows >= 0 AND invalid_rows >= 0),
    CONSTRAINT import_batch_period_check CHECK (period_from IS NULL OR period_to IS NULL OR period_from <= period_to),
    CONSTRAINT import_batch_classification_version_check CHECK (classification_version >= 1),
    CONSTRAINT import_batch_operation_generation_check CHECK (operation_generation >= 0),
    -- finished_at is set on entering a final state and on entering ACCEPTED, and kept while a reverse runs (plan (d)).
    CONSTRAINT import_batch_finished_when_settled_check
        CHECK ((status IN ('STAGED', 'ACCEPTING')) = (finished_at IS NULL)),
    -- operation_started_at is set exactly while an accept or reverse runs: "null otherwise" (plan (d)). A success
    -- clears it as a refusal or a recovery does (code review of S5-U2, round 1).
    CONSTRAINT import_batch_operation_started_check
        CHECK ((status IN ('ACCEPTING', 'REVERSING')) = (operation_started_at IS NOT NULL)),
    -- A refused file records why (Erratum 2, E56).
    CONSTRAINT import_batch_refused_has_code_check CHECK (status <> 'REFUSED' OR outcome_code IS NOT NULL),
    CONSTRAINT import_batch_reverse_reason_check
        CHECK (reverse_reason IS NULL OR reverse_reason ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT import_batch_version_check CHECK (version >= 0)
);

COMMENT ON TABLE import_batch IS
    'A load: one uploaded file of one test in one department (plan stage 5, S5.3). Ids, codes, counts, the file''s '
    'hash and size, and times only: no cell, header text, file name or free text. Written only by the allow-listed '
    'native SQL of imports.internal; its status moves only by one compare-and-set UPDATE.';
COMMENT ON COLUMN import_batch.id IS 'Primary key (UUIDv7, generated by the application).';
COMMENT ON COLUMN import_batch.department_id IS 'Owning department; every statement is scoped by it.';
COMMENT ON COLUMN import_batch.batch_no IS
    'The load''s number in its department ("Load 42"): the highest plus one, taken under the staging lock.';
COMMENT ON COLUMN import_batch.test_code IS 'The code of the test the file''s profile is for (e.g. glucose).';
COMMENT ON COLUMN import_batch.profile_version IS 'The version of the profile (the template) the file was read with.';
COMMENT ON COLUMN import_batch.status IS
    'STAGED, ACCEPTING, ACCEPTED, REVERSING, REVERSED, DISCARDED, REFUSED or NOTHING_TO_LOAD (plan 5c (d)).';
COMMENT ON COLUMN import_batch.outcome_code IS
    'The code of the last refusal or outcome (e.g. HEADER_NOT_THE_TEMPLATE, SAME_FILE); null if none.';
COMMENT ON COLUMN import_batch.file_sha256 IS
    'SHA-256 of the uploaded bytes, lower-case hex; finds the same file uploaded twice (SAME_FILE).';
COMMENT ON COLUMN import_batch.file_bytes IS 'Size of the uploaded file in bytes.';
COMMENT ON COLUMN import_batch.new_rows IS 'Rows classified NEW: no result with the identity yet.';
COMMENT ON COLUMN import_batch.same_rows IS 'Rows classified SAME: a result with the identity and equal values.';
COMMENT ON COLUMN import_batch.different_rows IS 'Rows classified DIFFERENT: a result with the identity, a value differs.';
COMMENT ON COLUMN import_batch.invalid_rows IS 'Rows classified INVALID (a validation problem, an unknown sample, ...).';
COMMENT ON COLUMN import_batch.period_from IS
    'The first Guyana day of receipt among the load''s rows that named a sample (a rollup key''s day); null if none.';
COMMENT ON COLUMN import_batch.period_to IS 'The last such day; null if none.';
COMMENT ON COLUMN import_batch.classification_version IS
    'Raised when the classes are recomputed; an accept request must name the version it was shown.';
COMMENT ON COLUMN import_batch.operation_generation IS
    'Raised by every request that starts an accept or reverse, and by every refusal or recovery of one: a job of an '
    'older generation does nothing.';
COMMENT ON COLUMN import_batch.operation_started_at IS
    'When the current accept or reverse was requested (UTC); null otherwise. The sweep recovers an old one.';
COMMENT ON COLUMN import_batch.finished_at IS
    'When the load reached a final state or ACCEPTED (UTC); null while STAGED or ACCEPTING. Retention counts from it.';
COMMENT ON COLUMN import_batch.created_by IS 'The user who uploaded the file.';
COMMENT ON COLUMN import_batch.created_at IS 'When the load was staged or refused (UTC).';
COMMENT ON COLUMN import_batch.accepted_by IS 'The user who requested the accept; null until then.';
COMMENT ON COLUMN import_batch.accepted_at IS 'When the load was accepted (UTC); null until then.';
COMMENT ON COLUMN import_batch.reversed_by IS 'The user who requested the reverse; null until then.';
COMMENT ON COLUMN import_batch.reversed_at IS 'When the load was reversed (UTC); null until then.';
COMMENT ON COLUMN import_batch.reverse_reason IS 'The reverse''s reason, a code from a fixed list; never free text.';
COMMENT ON COLUMN import_batch.version IS 'Optimistic version: raised by every move of the status.';
COMMENT ON COLUMN import_batch.is_synthetic IS
    'true for a load made where synthetic data may exist (the synthetic-profiles rule); set by the application, no '
    'default. Only synthetic loads are removed by the seed''s reset.';

-- The list of a department's loads, newest first.
CREATE INDEX import_batch_department_created_at_idx ON import_batch (department_id, created_at);
COMMENT ON INDEX import_batch_department_created_at_idx IS 'A department''s loads by time (the list of loads).';
-- SAME_FILE: a load of the same department and test with the same hash.
CREATE INDEX import_batch_department_test_sha256_idx ON import_batch (department_id, test_code, file_sha256);
COMMENT ON INDEX import_batch_department_test_sha256_idx IS 'Finds an earlier load of the same file (SAME_FILE).';
-- The referencing side of the three user keys.
CREATE INDEX import_batch_created_by_idx ON import_batch (created_by);
COMMENT ON INDEX import_batch_created_by_idx IS 'Supports import_batch_created_by_fk.';
CREATE INDEX import_batch_accepted_by_idx ON import_batch (accepted_by);
COMMENT ON INDEX import_batch_accepted_by_idx IS 'Supports import_batch_accepted_by_fk.';
CREATE INDEX import_batch_reversed_by_idx ON import_batch (reversed_by);
COMMENT ON INDEX import_batch_reversed_by_idx IS 'Supports import_batch_reversed_by_fk.';

CREATE TABLE import_row (
    batch_id               uuid    NOT NULL,
    department_id          uuid    NOT NULL,
    row_no                 integer NOT NULL,
    sample_id              uuid,
    accession_no           text,
    "values"               jsonb   NOT NULL,
    class                  text    NOT NULL,
    problems               jsonb   NOT NULL,
    different_fields       text[]  NOT NULL,
    matched_result_id      uuid,
    matched_result_version integer,
    applied_result_id      uuid,
    -- A row is identified by its load and its number in the file; it never exists without its load.
    CONSTRAINT import_row_pkey PRIMARY KEY (batch_id, row_no),
    CONSTRAINT import_row_batch_fk
        FOREIGN KEY (batch_id, department_id) REFERENCES import_batch (id, department_id) ON DELETE RESTRICT,
    CONSTRAINT import_row_sample_fk
        FOREIGN KEY (sample_id) REFERENCES sample (id) ON DELETE RESTRICT,
    -- The row a spreadsheet shows for the record: the header is row 1, so a data row is 2 or more (D292).
    CONSTRAINT import_row_row_no_check CHECK (row_no >= 2),
    CONSTRAINT import_row_accession_no_format_check CHECK (accession_no ~ '^NPHRL-[0-9]{6}-[0-9]{4}$'),
    -- Both are kept only for a well-formed accession number that named a sample of the department.
    CONSTRAINT import_row_sample_with_accession_no_check CHECK ((sample_id IS NULL) = (accession_no IS NULL)),
    CONSTRAINT import_row_values_object_check CHECK (jsonb_typeof("values") = 'object'),
    -- The accession number is never a value: it lives only in sample_id and accession_no, and only when it named a
    -- sample of the department (plan 5c (d), "What is never stored"). The operator is jsonb's key-exists.
    CONSTRAINT import_row_values_without_accession_no_check CHECK (NOT ("values" ? 'accession_no')),
    CONSTRAINT import_row_class_check CHECK (class IN ('NEW', 'SAME', 'DIFFERENT', 'INVALID')),
    CONSTRAINT import_row_problems_array_check CHECK (jsonb_typeof(problems) = 'array'),
    CONSTRAINT import_row_matched_result_version_check
        CHECK (matched_result_version IS NULL OR matched_result_id IS NOT NULL)
);

COMMENT ON TABLE import_row IS
    'The staged rows of a load (plan stage 5, S5.3): only the cells that passed their field''s validation, typed and '
    'normalised, with problems as {field, code} pairs. Never read by a figure; read and written only by '
    'imports.internal; deleted through its load (no flag of its own).';
COMMENT ON COLUMN import_row.batch_id IS 'The load the row belongs to.';
COMMENT ON COLUMN import_row.department_id IS 'The load''s department; the composite key keeps the two equal.';
COMMENT ON COLUMN import_row.row_no IS
    'The row a spreadsheet shows for this record (D292): the header is row 1, blank records count, and a quoted cell '
    'with a line break stays one row; so a person can go straight to the row.';
COMMENT ON COLUMN import_row.sample_id IS
    'The sample the row''s accession number named, in the load''s department; null otherwise.';
COMMENT ON COLUMN import_row.accession_no IS
    'The accession number, kept only if well formed and naming a sample of the department; null otherwise. Never '
    'logged.';
COMMENT ON COLUMN import_row."values" IS
    'The cells that passed their field''s validation, typed and normalised, by profile field name, the accession '
    'number excepted: it lives only in sample_id and accession_no. Nothing of an invalid or extra cell.';
COMMENT ON COLUMN import_row.class IS 'NEW, SAME, DIFFERENT or INVALID (plan 5c (e)).';
COMMENT ON COLUMN import_row.problems IS
    'A JSON array of {field, code}: field a profile field name or null (EXTRA_CELL), code a fixed code. Never a value.';
COMMENT ON COLUMN import_row.different_fields IS 'For DIFFERENT: the field names whose values differ; else empty.';
COMMENT ON COLUMN import_row.matched_result_id IS 'For SAME and DIFFERENT: the result with the same identity.';
COMMENT ON COLUMN import_row.matched_result_version IS 'That result''s version when the row was classified.';
COMMENT ON COLUMN import_row.applied_result_id IS 'For a NEW row of an accepted load: the result the accept inserted.';

-- The referencing side of the sample key. (The load key's referencing side is the primary key, which leads with
-- batch_id; a load's rows are read and deleted through it.)
CREATE INDEX import_row_sample_idx ON import_row (sample_id);
COMMENT ON INDEX import_row_sample_idx IS 'Supports import_row_sample_fk.';

INSERT INTO permission (id, code, description) VALUES
    ('01900000-0000-7000-8000-000000000251', 'IMPORT_LOAD',
     'Load results from a file in a department: upload, read the preview, discard one''s own load.'),
    ('01900000-0000-7000-8000-000000000252', 'IMPORT_ACCEPT',
     'Accept or reverse a load of results in a department, and discard any load there.');

-- Proposed grants (plan 5c (i), S5-Q5): Data entry loads; Lab head loads and accepts. Admin and Director: none (D36).
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM (VALUES
        ('DATA_ENTRY', 'IMPORT_LOAD'),
        ('LAB_HEAD', 'IMPORT_LOAD'),
        ('LAB_HEAD', 'IMPORT_ACCEPT')) AS g (role_code, permission_code)
  JOIN role r ON r.code = g.role_code
  JOIN permission p ON p.code = g.permission_code;

-- G7: every holder of a role whose permissions changed above, once each (several grants, one raise).
UPDATE app_user u
   SET version = u.version + 1
 WHERE EXISTS (
        SELECT 1
          FROM user_department_role g
          JOIN role r ON r.id = g.role_id
         WHERE g.user_id = u.id
           AND r.code IN ('LAB_HEAD', 'DATA_ENTRY'));
