package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ScreeningTestReleaseFile.Entry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The screening tests' projection onto {@code screen_test} (main-application plan, stage 6, 5e (a); step M6.6),
 * run by {@link ReferenceReleaseLoader}'s one ordered path, one release at a time: the content rule of
 * {@link StableRows}, with the label {@code Screening test} (5e (a), "The fixed messages"). No membership rows. Writes
 * through JPA only, in the loader's one transaction; logs nothing.
 */
@Component
class ScreeningTestProjection implements ReferenceReleaseLoader.Projection {

    /** The table's label in the fixed messages. */
    static final String LABEL = "Screening test";

    private final StableRows<ScreenTest, Entry> tests;

    ScreeningTestProjection(ScreenTestRepository repository) {
        this.tests = new StableRows<>(ReferenceKind.SCREENING_TESTS, LABEL, new Mapping(repository));
    }

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        return tests.reconcile(parse(stored), storedId, stored.number(), unseenAfter);
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        // A new kind's refusal names release 1 whatever the number of files (Erratum 2 to 5e, E32, New (5)).
        tests.refuseRowsOutside(parse(first));
    }

    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        // Step M6.9b.
        tests.refuseForeignReleaseIds(storedIds);
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        return tests.project(parse(release), releaseId);
    }

    private static List<Entry> parse(ReleaseFile release) {
        return ScreeningTestReleaseFile.parse(release.content(), release.path());
    }

    /** {@code screen_test} for {@link StableRows}. */
    private record Mapping(ScreenTestRepository repository) implements StableRows.Mapping<ScreenTest, Entry> {

        @Override
        public Map<String, ScreenTest> rows() {
            Map<String, ScreenTest> rows = new HashMap<>();
            repository.findAll().forEach(row -> rows.put(row.getCode(), row));
            return rows;
        }

        @Override
        public String code(Entry entry) {
            return entry.code();
        }

        @Override
        public boolean entryActive(Entry entry) {
            return entry.active();
        }

        @Override
        public boolean rowActive(ScreenTest row) {
            return row.isActive();
        }

        @Override
        public boolean matches(ScreenTest row, Entry entry) {
            return row.matches(entry);
        }

        @Override
        public void update(ScreenTest row, Entry entry) {
            row.update(entry);
        }

        @Override
        public ScreenTest create(Entry entry, UUID releaseId) {
            return new ScreenTest(entry, releaseId);
        }

        @Override
        public UUID releaseId(ScreenTest row) {
            return row.getReleaseId();
        }

        @Override
        public void setReleaseId(ScreenTest row, UUID releaseId) {
            row.setReleaseId(releaseId);
        }

        @Override
        public void save(ScreenTest row) {
            repository.save(row);
        }
    }
}
