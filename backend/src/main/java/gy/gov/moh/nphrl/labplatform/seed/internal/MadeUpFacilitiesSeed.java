package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc.SeedTable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * The made-up facilities that carry the planted Microbiology stories (plan S3b.8, D66): {@code DEMO-A},
 * {@code DEMO-B} and {@code DEMO-C} ({@link MicroSeedGenerator#MADE_UP}), stored with {@code is_synthetic = true}
 * where the seed runs. Seeded first ({@value #ORDER}, before the clinical and Microbiology data), so they exist when
 * the Microbiology generator needs them; reset last, after every component's synthetic samples are gone (privacy
 * review, round 2), so none is left behind, whichever department's sample named one.
 *
 * <p>Refuses (nothing written or deleted) a database whose synthetic Microbiology samples exist without the made-up
 * facilities: it was seeded before they existed, so its planted stories sit at real facilities (D66).
 */
@Component
@SeedEnabled
@Order(MadeUpFacilitiesSeed.ORDER)
class MadeUpFacilitiesSeed implements SeedComponent {

    /** Before the clinical data ({@link ClinicalSeed#ORDER}); reset after it, so after every sample. */
    static final int ORDER = 50;

    static final String SEEDED_BEFORE_MADE_UP_FACILITIES =
            "This database was seeded before the made-up facilities existed; reset and seed again (dev or ci),"
                    + " or start from an empty database (demo).";

    private final SeedJdbc jdbc;

    MadeUpFacilitiesSeed(SeedJdbc jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String name() {
        return "facilities";
    }

    /**
     * @throws SeedRefusedException if synthetic Microbiology samples exist but no made-up facility does
     */
    @Override
    public Map<String, Long> counts() {
        long madeUp = jdbc.count(SeedTable.FACILITY);
        if (madeUp == 0 && jdbc.countIn(SeedTable.SAMPLE, List.of(SeededDepartments.MICRO_ID)) > 0) {
            throw new SeedRefusedException(SEEDED_BEFORE_MADE_UP_FACILITIES);
        }
        return counts(madeUp);
    }

    @Override
    public Map<String, Long> seed(SeedContext context) {
        jdbc.upsertSyntheticFacilities(MicroSeedGenerator.MADE_UP);
        return counts(MicroSeedGenerator.MADE_UP.size());
    }

    @Override
    public Map<String, Long> deleteSynthetic() {
        return counts(jdbc.deleteSynthetic(SeedTable.FACILITY));
    }

    private static Map<String, Long> counts(long facilities) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("made-up facilities", facilities);
        return counts;
    }
}
