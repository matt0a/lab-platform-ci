/**
 * Imports module (main-application plan, stage 5, file import, first version; D100, D243): a department loads its own
 * results for samples already registered on the platform, from a file on the platform's template for one test.
 *
 * <ul>
 *   <li><b>Tables (S5.3).</b> {@code import_batch} (a load) and {@code import_row} (its staged rows), department-owned,
 *       read and written only by the allow-listed native SQL of {@code imports.internal}, with the department in every
 *       statement ({@code DataAccessArchitectureTest}). No other module's class names either table; the one exception
 *       is the seed's {@code SeedJdbc$SeedTable}, which registers {@code import_batch} for the seed's refusal check
 *       (plan 5c (l), K5). No figure reads a staged row.
 *   <li><b>States (S5.3).</b> A load moves {@code STAGED} → {@code ACCEPTING} → {@code ACCEPTED} → {@code REVERSING}
 *       → {@code REVERSED}, with the refusals and recoveries of plan 5c (d), each by one compare-and-set
 *       {@code UPDATE} that also sets the operation's generation, its start and the load's end.
 *   <li><b>Permissions (S5.3).</b> {@code IMPORT_LOAD} and {@code IMPORT_ACCEPT}, both department-level.
 *   <li><b>The seed (S5.3).</b> {@link gy.gov.moh.nphrl.labplatform.imports.SyntheticLoads} lets the seed's reset
 *       delete the synthetic loads.
 *   <li><b>Events (S5.10h).</b> {@link gy.gov.moh.nphrl.labplatform.imports.ImportBatchStaged} and its
 *       {@link gy.gov.moh.nphrl.labplatform.imports.ImportStageOutcome}: one per upload recorded as a load, which
 *       {@code audit} records in the same transaction. With {@code SyntheticLoads}, these are the module's only public
 *       types.
 *   <li><b>The upload (S5.10).</b> {@code POST /api/v1/imports}: a CSV file on a profile's template is read from one
 *       bounded buffer and staged in one transaction; of the file, only the template's valid values are kept, with the
 *       file's size and a SHA-256 fingerprint used to refuse the same file again (S5.10a).
 *   <li><b>The loads (S5.10d).</b> {@code GET /api/v1/imports}: a department's loads, newest first, to a holder of
 *       either permission there; codes, counts and times only. {@code GET /api/v1/imports/{id}} (S5.10l): one of them;
 *       every endpoint that takes a load's id asks {@code ImportLoadLookup} first, whose 404 is the same for a load
 *       that does not exist and one the caller may not see.
 *   <li><b>Privacy.</b> Nothing of a file's cells, headers or name is logged or stored, except the profile's valid
 *       values in staged rows (plan 5c (k)); the load keeps the file's size and SHA-256 fingerprint, never logged or
 *       answered.
 * </ul>
 *
 * <p>Allowed dependencies (plan S5.3): {@code identity}, {@code config}, {@code jobs}, {@code shared}, {@code results}
 * and {@code accessioning}; never {@code audit}, {@code files} or {@code analytics}: figures after a load are
 * {@code analytics}' own concern.
 */
@ApplicationModule(
        displayName = "Imports",
        allowedDependencies = {"identity", "config", "jobs", "shared", "results", "accessioning"})
package gy.gov.moh.nphrl.labplatform.imports;

import org.springframework.modulith.ApplicationModule;
