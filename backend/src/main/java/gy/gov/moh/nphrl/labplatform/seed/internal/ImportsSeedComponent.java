package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.imports.SyntheticLoads;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc.SeedTable;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * The synthetic loads of results from files (main-application plan 5c (l), S5.3). It seeds nothing: loads are made by
 * people through the imports module. Its reset deletes the synthetic loads and their staged rows through the imports
 * module's public {@link SyntheticLoads#deleteAll()}, so the seed never names that module's tables in SQL.
 *
 * <p>{@value #ORDER}: after {@link MicroSeed} and before {@link ClinicalSeed}, so a reset (reverse order) removes the
 * loads before the clinical samples their staged rows may name.
 */
@Component
@SeedEnabled
@Order(ImportsSeedComponent.ORDER)
class ImportsSeedComponent implements SeedComponent {

    /** Between {@link ClinicalSeed#ORDER} and {@link MicroSeed#ORDER} (plan 5c (l)). */
    static final int ORDER = 120;

    static final String LOADS = "loads";

    static final String STAGED_ROWS = "staged rows";

    private final SeedJdbc jdbc;
    private final SyntheticLoads syntheticLoads;

    ImportsSeedComponent(SeedJdbc jdbc, SyntheticLoads syntheticLoads) {
        this.jdbc = jdbc;
        this.syntheticLoads = syntheticLoads;
    }

    @Override
    public String name() {
        return "imports";
    }

    /** The synthetic loads now (people's loads in dev or ci); the seed writes none. */
    @Override
    public Map<String, Long> counts() {
        return Map.of(LOADS, jdbc.count(SeedTable.IMPORT_BATCH));
    }

    /** Writes nothing. */
    @Override
    public Map<String, Long> seed(SeedContext context) {
        return Map.of(LOADS, 0L);
    }

    @Override
    public Map<String, Long> deleteSynthetic() {
        SyntheticLoads.Deleted deleted = syntheticLoads.deleteAll();
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put(STAGED_ROWS, deleted.stagedRows());
        counts.put(LOADS, deleted.loads());
        return counts;
    }
}
