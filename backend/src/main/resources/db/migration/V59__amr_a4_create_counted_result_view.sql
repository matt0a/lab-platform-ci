-- Working name A4 (main-application plan, stage 7, step M7.5): the counted susceptibility results, the view the
-- antibiogram reads (design choice (e)). The version number in this file's name is provisional (Amendment 27 (b)) and
-- is settled when the unit merges; nothing refers to it.
--
-- ast_counted_result holds, per isolate and antibiotic, the category that counts in the figures: the results of an
-- isolate's FORM_LETTERS test (the culture form's letters) that were TESTED and REPORTED. In this version that is
-- exactly the reported letters, as the antibiogram counted them from the old letters table (V33): every letter is
-- TESTED and REPORTED, and migration A3 and the writers of step M7.3 keep the letters in both tables. With one letters
-- test per isolate (ast_test_form_letters_isolate_key), the view has at most one row per isolate and antibiotic.
--
-- It reads FORM_LETTERS only: a test of another source (VITEK_FILE, SEDRI_LIMS, DISALAB), had one been written by
-- hand, changes no figure, and a letters result marked NOT_REPORTED does not count. How other sources will count
-- (precedence, conflicts, "reported" across sources) is for the plan that first writes them (stage 8a).
--
-- outcome = 'TESTED' is kept although no test can show it is needed (plan 5f, Erratum 1, Y28): A2's
-- ast_result_reported_tested_check ((outcome = 'TESTED') = (reported IS NOT NULL)) leaves reported null on every row
-- that is not TESTED, so reported = 'REPORTED' already excludes the same rows, and no row can be written that only the
-- first predicate excludes. It stays so that the view is still right if a later migration relaxes that check.
--
-- The view checks its reader's rights, not its owner's (security_invoker): whoever reads it needs SELECT on ast_test
-- and ast_result as well, as if reading them directly. So it can never be a way around the grants on those tables
-- (step M7.7a makes them append-only by grants) or around a row policy, should one be added. It needs no grant of its
-- own: the runtime role's default privileges cover new tables and views, and give it SELECT on both tables;
-- AppRoleBeforeFlywayIT shows both, and that taking SELECT on ast_result away closes the view too.
--
-- The view is unscoped: rights say nothing about departments, and no Hibernate department filter reaches native SQL.
-- Every reader must scope it: the antibiogram's fragment in analytics.internal.AmrSql carries department_id =
-- :department and department_id = ANY(:allowed) on the view's alias, as the old join did on the letters table, and
-- AmrSqlTest pins both.
--
-- Columns: the department (the test's and the result's, one department by A2's composite keys), the isolate, the
-- antibiotic code and the category (S, I or R). It holds no patient code, accession number, patient id or sample id, no
-- recorded_by and no is_synthetic flag (it is a reading of department-owned rows, not a table of its own). The rows are
-- patient-level all the same: isolate_id leads to the result, the sample and the patient, so it is used only for joins
-- (the department scope and the first-isolate rule) and never reaches a response, a figure export, a log or an AI
-- prompt (plan 5f (g), Erratum 1, Y12; register item 66). Figures only: it ranks no antibiotic and names none as a
-- choice (D51, D71, D73, D75).

CREATE VIEW ast_counted_result WITH (security_invoker = true) AS
SELECT r.department_id,
       t.isolate_id,
       r.antibiotic_code,
       r.category
  FROM ast_test t
  JOIN ast_result r ON r.ast_test_id = t.id AND r.department_id = t.department_id
 WHERE t.source = 'FORM_LETTERS'
   AND r.outcome = 'TESTED'
   AND r.reported = 'REPORTED';

COMMENT ON VIEW ast_counted_result IS
    'The counted susceptibility results (plan stage 7, M7.5): per isolate and antibiotic, the category of its '
    'FORM_LETTERS test''s results that were TESTED and REPORTED; what the antibiogram counts. Unscoped: every reader '
    'carries department_id = :department and department_id = ANY(:allowed). Figures only; ranks nothing.';
COMMENT ON COLUMN ast_counted_result.department_id IS
    'Owning department (the test''s and the result''s); every reader scopes by it.';
COMMENT ON COLUMN ast_counted_result.isolate_id IS 'The isolate tested (result_isolate.id).';
COMMENT ON COLUMN ast_counted_result.antibiotic_code IS 'The antibiotic, a code of the reference list (antibiotic.code).';
COMMENT ON COLUMN ast_counted_result.category IS 'The category as reported: S, I or R; never reinterpreted.';
