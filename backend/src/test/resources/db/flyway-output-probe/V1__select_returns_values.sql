-- Test-only migration (plan M2.6c, Amendment 13, correction 4): a SELECT that returns three made-up values, a
-- patient-code shape, an accession-number shape and a free-text marker. FlywayQueryOutputIT runs it in a schema of its
-- own, never in the application's, and checks that Flyway as the application configures it prints none of them.
CREATE TABLE output_probe (code text, accession text, note text);
COMMENT ON TABLE output_probe IS 'Test-only table of FlywayQueryOutputIT (synthetic values).';
INSERT INTO output_probe (code, accession, note) VALUES ('P-7F3K9Q', 'NPHRL-261208-0012', 'ZZ-flyway-select');
SELECT code, accession, note FROM output_probe;
