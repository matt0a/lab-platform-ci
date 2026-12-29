package gy.gov.moh.nphrl.labplatform.imports;

/**
 * The seed's way to remove synthetic loads (main-application plan 5c (l), S5.3): the seed module's
 * {@code ImportsSeedComponent} calls {@link #deleteAll()} from the seed's reset, so that the seed never names the
 * imports module's tables itself.
 *
 * <p>Refuses (an {@link IllegalStateException}, nothing deleted) unless it runs in the seed's system scope
 * ({@value #SEED_SCOPE_REASON}) with a transaction, and under the seed's reset rule ({@value #RESET_PROFILES}): never
 * in {@code demo} or {@code prod}, never in the {@code test} profile alone.
 */
public interface SyntheticLoads {

    /** The reason of the seed's system scope ({@code SeedJdbc.SCOPE_REASON}, which {@code ImportsSeedComponentTest} pins). */
    String SEED_SCOPE_REASON = "seed";

    /** The seed's reset rule ({@code SyntheticSeedRunner.RESET_PROFILES}, which {@code ImportsSeedComponentTest} pins). */
    String RESET_PROFILES = "(dev | ci) & !demo & !prod";

    /**
     * Deletes the staged rows of every synthetic load, then the synthetic loads left with no staged row (a load that
     * gained rows between the two statements stays), in the caller's transaction. A load with
     * {@code is_synthetic = false} and its rows are never touched (the seed refuses such a database anyway).
     *
     * @return how many rows and loads were deleted
     * @throws IllegalStateException outside the seed's scope, transaction or reset rule
     */
    Deleted deleteAll();

    /**
     * What {@link #deleteAll()} removed.
     *
     * @param stagedRows {@code import_row} rows of synthetic loads
     * @param loads synthetic {@code import_batch} rows
     */
    record Deleted(long stagedRows, long loads) {}
}
