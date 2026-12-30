package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.util.Map;

/**
 * One kind of seeded data (QC lots and readings in S1.10; patients, samples and results in S1.9). Components are
 * Spring beans ordered with {@code @Order}: seeded in that order, reset in reverse (children before parents). The
 * {@link SyntheticSeeder} calls them inside the seed's system scope and single transaction, after the refusal
 * check, so they never check access themselves. All SQL goes through {@link SeedJdbc}. On a reset, the class B phase
 * ({@code SyntheticSeeder.classBReset()}, M4.2b) has already cleared the synthetic rows of the append-only history
 * tables before the first component's {@link #deleteSynthetic()}; no component deletes from a class A or class B table.
 *
 * <p>Counts are by table, in a stable order (e.g. {@code lots}, {@code runs}, {@code measurements}).
 */
interface SeedComponent {

    /** Short name for the log, e.g. {@code qc}. */
    String name();

    /** The component's synthetic rows now. The component is seeded already if any count is above 0. */
    Map<String, Long> counts();

    /** Writes the component's data for {@code context}; only called when {@link #counts()} are all 0. */
    Map<String, Long> seed(SeedContext context);

    /** Deletes the component's synthetic rows; returns how many per table. */
    Map<String, Long> deleteSynthetic();
}
