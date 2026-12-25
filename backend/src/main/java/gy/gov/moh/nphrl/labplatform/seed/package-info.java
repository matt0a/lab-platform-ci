/**
 * Synthetic seed (dev tooling, not a domain module; plan steps S1.9 and S1.10, synthetic-data skill): fills an
 * empty database with 180 days of deterministic, obviously synthetic demo data.
 *
 * <ul>
 *   <li>Runs only when {@code labplatform.seed.enabled=true} (no seed bean exists otherwise) and only in the
 *       {@code dev}, {@code demo} or {@code ci} profile (startup fails otherwise), once the application is ready.
 *   <li>Works in a {@code SystemScope("seed")} and writes with plain JDBC batch inserts through one allow-listed
 *       class ({@code SeedJdbc}); refuses to write or delete anything if any row has {@code is_synthetic = false}.
 *   <li>Fixed random seed and anchor date ({@code labplatform.seed.anchor}), and a cutoff captured from the clock when
 *       the run starts ({@code min(now, end of the anchor day)}, S2.14): the same seed, anchor and cutoff give the
 *       same rows, no patient, sample or result lies after the cutoff, and an anchor after today in Guyana is refused.
 *       QC rows are not cut: anchor-day QC runs start between 07:00 and 11:00 Guyana time, so seed at or after 11:30
 *       on the anchor day to avoid QC runs later than the seed.
 *   <li>Raises each seeded day's server accession counter to at least the day's highest seeded number (S2.14), so
 *       live registrations continue after the seeded numbers.
 *   <li>Idempotent: data already present is left alone (counts are logged). {@code labplatform.seed.reset=true}
 *       first deletes the synthetic rows the seed writes, then seeds again.
 *   <li>Each kind of data is one {@code SeedComponent} (coded patients, samples and results, S1.9; Microbiology
 *       registrations, cultures and isolates with their facilities and planted AMR stories, S3b.8; QC lots and
 *       readings, S1.10), so new data is added without restructuring.
 * </ul>
 *
 * <p>In Java it depends only on the public APIs of {@code identity} (access scopes), {@code config} (departments,
 * result forms and QC configuration), {@code accessioning} (the accession number format), {@code results} (the
 * flag computation of result entry), {@code qc} (S2.6b: a {@code QcPostEvaluationHook} that writes the seed's
 * corrective actions on the planted 1-3s and 2-2s runs inside the QC backfill unit of their test, through
 * {@code QcSyntheticCorrectiveActions}, never by
 * writing QC tables itself), {@code imports} (main-application plan 5c (l), S5.3: its reset deletes the synthetic loads
 * of results from files through {@code imports.SyntheticLoads}, never by writing that module's tables itself; it only
 * counts them, through {@code SeedJdbc}'s {@code import_batch} entry) and {@code shared} (the {@code BulkDataLoaded}
 * event it publishes inside its
 * transaction after writing or resetting rows, so derived data such as the daily rollups of S2.4a is rebuilt; it never
 * touches those tables itself); no module depends on it ({@code ModularityTests}). As approved dev tooling it
 * also works on other modules' tables directly over JDBC, through {@code SeedJdbc} only: it reads {@code app_user}
 * (the ids of the data-entry logins its rows are entered by, and of the lab-head logins its corrective actions are
 * recorded by) and the patient codes in use (S3b.8), and writes {@code patient}, {@code sample} (with its
 * {@code facility_id} for Microbiology), {@code result}, {@code result_isolate}, {@code qc_lot}, {@code qc_run} and
 * {@code qc_measurement}, and the synthetic rows of {@code facility} (its three made-up facilities, D66; never a real
 * facility, which only the config loader writes), and raises {@code accession_counter} (never lowers it); its reset
 * also deletes synthetic {@code qc_corrective_action} rows and its made-up facilities; the refusal check counts every
 * demo-data table except {@code facility}, whose real rows are rightly non-synthetic.
 */
@ApplicationModule(
        displayName = "Synthetic seed (dev tooling)",
        allowedDependencies = {"identity", "config", "accessioning", "results", "qc", "imports", "shared"})
package gy.gov.moh.nphrl.labplatform.seed;

import org.springframework.modulith.ApplicationModule;
