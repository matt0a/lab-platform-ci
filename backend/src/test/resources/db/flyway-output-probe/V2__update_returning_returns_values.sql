-- Test-only migration (plan M2.6c, Amendment 13, correction 4): an UPDATE ... RETURNING that returns three made-up
-- values. Flyway prints the rows of any statement that returns columns, not only of a SELECT.
UPDATE output_probe SET note = 'ZZ-flyway-returning' RETURNING code, accession, note;
