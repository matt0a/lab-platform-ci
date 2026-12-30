package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ExpertVocabularyReleaseFile.ConfidenceEntry;
import gy.gov.moh.nphrl.labplatform.config.internal.ExpertVocabularyReleaseFile.Parsed;
import gy.gov.moh.nphrl.labplatform.config.internal.ExpertVocabularyReleaseFile.PhenotypeEntry;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The expert vocabulary's projection onto {@code expert_phenotype} and {@code expert_confidence} (main-application plan,
 * stage 6, 5e (a); step M6.6), run by {@link ReferenceReleaseLoader}'s one ordered path, one
 * release at a time. The kind holds two stable lists; each follows the content rule of {@link StableRows}, with the
 * labels {@code Expert phenotype} and {@code Expert confidence} (5e (a), "The fixed messages"). A release's counts are
 * the two tables' together; the written codes are prefixed ({@code expert_phenotype/<code>},
 * {@code expert_confidence/<code>}) so a phenotype and a level never count as one row. Writes through JPA only, in the
 * loader's one transaction; logs nothing.
 */
@Component
class ExpertVocabularyProjection implements ReferenceReleaseLoader.Projection {

    static final String PHENOTYPE_LABEL = "Expert phenotype";

    static final String CONFIDENCE_LABEL = "Expert confidence";

    private final StableRows<ExpertPhenotype, PhenotypeEntry> phenotypes;
    private final StableRows<ExpertConfidence, ConfidenceEntry> levels;

    ExpertVocabularyProjection(
            ExpertPhenotypeRepository phenotypeRepository, ExpertConfidenceRepository levelRepository) {
        this.phenotypes = new StableRows<>(
                ReferenceKind.EXPERT_VOCABULARY, PHENOTYPE_LABEL, new PhenotypeMapping(phenotypeRepository));
        this.levels = new StableRows<>(
                ReferenceKind.EXPERT_VOCABULARY, CONFIDENCE_LABEL, new ConfidenceMapping(levelRepository));
    }

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        Parsed release = parse(stored);
        Set<String> restored = new LinkedHashSet<>();
        phenotypes
                .reconcile(release.phenotypes(), storedId, stored.number(), unseenAfter)
                .forEach(code -> restored.add("expert_phenotype/" + code));
        levels.reconcile(release.confidenceLevels(), storedId, stored.number(), unseenAfter)
                .forEach(code -> restored.add("expert_confidence/" + code));
        return restored;
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        // A new kind's refusal names release 1 whatever the number of files (Erratum 2 to 5e, E32, New (5)).
        Parsed release = parse(first);
        phenotypes.refuseRowsOutside(release.phenotypes());
        levels.refuseRowsOutside(release.confidenceLevels());
    }

    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        // Both stable tables, the phenotypes first (step M6.9b).
        phenotypes.refuseForeignReleaseIds(storedIds);
        levels.refuseForeignReleaseIds(storedIds);
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        Parsed parsed = parse(release);
        ReferenceReleaseLoader.Counts phenotypeCounts = phenotypes.project(parsed.phenotypes(), releaseId);
        ReferenceReleaseLoader.Counts levelCounts = levels.project(parsed.confidenceLevels(), releaseId);
        Set<String> written = new LinkedHashSet<>();
        phenotypeCounts.written().forEach(code -> written.add("expert_phenotype/" + code));
        levelCounts.written().forEach(code -> written.add("expert_confidence/" + code));
        return new ReferenceReleaseLoader.Counts(
                phenotypeCounts.added() + levelCounts.added(),
                phenotypeCounts.changed() + levelCounts.changed(),
                phenotypeCounts.retired() + levelCounts.retired(),
                written);
    }

    private static Parsed parse(ReleaseFile release) {
        return ExpertVocabularyReleaseFile.parse(release.content(), release.path());
    }

    /** {@code expert_phenotype} for {@link StableRows}. */
    private record PhenotypeMapping(ExpertPhenotypeRepository repository)
            implements StableRows.Mapping<ExpertPhenotype, PhenotypeEntry> {

        @Override
        public Map<String, ExpertPhenotype> rows() {
            Map<String, ExpertPhenotype> rows = new HashMap<>();
            repository.findAll().forEach(row -> rows.put(row.getCode(), row));
            return rows;
        }

        @Override
        public String code(PhenotypeEntry entry) {
            return entry.code();
        }

        @Override
        public boolean entryActive(PhenotypeEntry entry) {
            return entry.active();
        }

        @Override
        public boolean rowActive(ExpertPhenotype row) {
            return row.isActive();
        }

        @Override
        public boolean matches(ExpertPhenotype row, PhenotypeEntry entry) {
            return row.matches(entry);
        }

        @Override
        public void update(ExpertPhenotype row, PhenotypeEntry entry) {
            row.update(entry);
        }

        @Override
        public ExpertPhenotype create(PhenotypeEntry entry, UUID releaseId) {
            return new ExpertPhenotype(entry, releaseId);
        }

        @Override
        public UUID releaseId(ExpertPhenotype row) {
            return row.getReleaseId();
        }

        @Override
        public void setReleaseId(ExpertPhenotype row, UUID releaseId) {
            row.setReleaseId(releaseId);
        }

        @Override
        public void save(ExpertPhenotype row) {
            repository.save(row);
        }
    }

    /** {@code expert_confidence} for {@link StableRows}. */
    private record ConfidenceMapping(ExpertConfidenceRepository repository)
            implements StableRows.Mapping<ExpertConfidence, ConfidenceEntry> {

        @Override
        public Map<String, ExpertConfidence> rows() {
            Map<String, ExpertConfidence> rows = new HashMap<>();
            repository.findAll().forEach(row -> rows.put(row.getCode(), row));
            return rows;
        }

        @Override
        public String code(ConfidenceEntry entry) {
            return entry.code();
        }

        @Override
        public boolean entryActive(ConfidenceEntry entry) {
            return entry.active();
        }

        @Override
        public boolean rowActive(ExpertConfidence row) {
            return row.isActive();
        }

        @Override
        public boolean matches(ExpertConfidence row, ConfidenceEntry entry) {
            return row.matches(entry);
        }

        @Override
        public void update(ExpertConfidence row, ConfidenceEntry entry) {
            row.update(entry);
        }

        @Override
        public ExpertConfidence create(ConfidenceEntry entry, UUID releaseId) {
            return new ExpertConfidence(entry, releaseId);
        }

        @Override
        public UUID releaseId(ExpertConfidence row) {
            return row.getReleaseId();
        }

        @Override
        public void setReleaseId(ExpertConfidence row, UUID releaseId) {
            row.setReleaseId(releaseId);
        }

        @Override
        public void save(ExpertConfidence row) {
            repository.save(row);
        }
    }
}
