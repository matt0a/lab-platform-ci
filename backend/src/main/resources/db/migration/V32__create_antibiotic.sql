-- V32: the antibiotic reference list (plan step S3b.13 U1a, D99, D106). Owned by the config module. (V31 is
-- S3.13's; V33, the per-isolate susceptibility results, follows in U1d.)
--
-- Antibiotics are reference data, not department-owned (no department_id), like facility (V27): the startup config
-- loader keeps the table in step with config/antibiotics.json (illustrative until the head of Microbiology supplies
-- NPHRL's panels, D106). An antibiotic is never deleted: one no longer used by new form versions is marked inactive,
-- and the results recorded against it keep it. The table holds plain reference data only: a code, a name and the WHO
-- AWaRe group (the edition is recorded in the file). Which antibiotics each organism group is tested against lives in
-- the culture form version, never here; this table has no order and ranks nothing (D51, D71, D75).

CREATE TABLE antibiotic (
    code        text    PRIMARY KEY,
    name        text    NOT NULL,
    aware_group text    NOT NULL,
    active      boolean NOT NULL,
    version     bigint  NOT NULL DEFAULT 0,
    CONSTRAINT antibiotic_name_key UNIQUE (name),
    -- The result_isolate.organism_code format (V29): upper-case letters, digits and _.
    CONSTRAINT antibiotic_code_format_check CHECK (code ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT antibiotic_name_check CHECK (btrim(name) <> '' AND length(name) <= 200),
    CONSTRAINT antibiotic_aware_group_check CHECK (aware_group IN ('ACCESS', 'WATCH', 'RESERVE'))
);

COMMENT ON TABLE antibiotic IS
    'An antibiotic of the reference list (plan S3b.13): its code, name and WHO AWaRe group. Reference data, not '
    'department-owned: kept in step with config/antibiotics.json by the startup config loader. Never deleted; an '
    'inactive antibiotic is no longer used by new culture form versions but stays on the results that name it.';
COMMENT ON COLUMN antibiotic.code IS
    'Stable antibiotic code (the WHONET code), upper case, e.g. CIP. The culture form and the results use it.';
COMMENT ON COLUMN antibiotic.name IS 'Reference name of the antibiotic, e.g. Ciprofloxacin; unique.';
COMMENT ON COLUMN antibiotic.aware_group IS
    'WHO AWaRe group: ACCESS, WATCH or RESERVE, from the edition named in config/antibiotics.json. Shown as a plain '
    'label only.';
COMMENT ON COLUMN antibiotic.active IS
    'true: may be used by the current culture form version. false: kept for older form versions and the results '
    'recorded on them.';
COMMENT ON COLUMN antibiotic.version IS 'Optimistic-locking version (JPA @Version), incremented on every update.';
