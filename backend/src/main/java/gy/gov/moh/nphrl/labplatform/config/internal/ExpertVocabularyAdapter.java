package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ExpertVocabulary;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link ExpertVocabulary}: the {@code expert_phenotype} and {@code expert_confidence} rows as the
 * loader's ordered path left them, which equal the current expert-vocabulary release (5e (a)). Reads the database,
 * never the in-memory catalog (5e (d)). Both lists are empty while the shipped release is (M7-Q5).
 */
@Service
class ExpertVocabularyAdapter implements ExpertVocabulary {

    private final ExpertPhenotypeRepository phenotypes;
    private final ExpertConfidenceRepository levels;

    ExpertVocabularyAdapter(ExpertPhenotypeRepository phenotypes, ExpertConfidenceRepository levels) {
        this.phenotypes = phenotypes;
        this.levels = levels;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Phenotype> phenotypes() {
        return phenotypes.findAllByOrderByCodeAsc().stream()
                .map(row -> new Phenotype(
                        row.getCode(),
                        row.getLabel(),
                        row.getAntibioticClassLabel(),
                        row.getRelatesToMarker(),
                        row.isActive()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Confidence> confidenceLevels() {
        return levels.findAllByOrderByDisplayOrderAsc().stream()
                .map(row -> new Confidence(row.getCode(), row.getLabel(), row.isActive()))
                .toList();
    }
}
