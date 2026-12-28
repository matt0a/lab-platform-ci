package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Objects;

/**
 * The susceptibility instrument's expert-system vocabulary as the current release gives it (main-application plan,
 * stage 6, step M6.6): the {@code expert_phenotype} and {@code expert_confidence} rows, which the
 * startup config loader keeps in step with the releases of {@code config/reference/expert-vocabulary.json}. Part of the
 * config module's public API. Release 1 is empty (M7-Q5: no instrument wording is invented), so both lists answer
 * nothing until a release adds wordings.
 *
 * <p>A phenotype wording says what the instrument flags for review, by antibiotic class, read for reporting only; a
 * confidence level is the instrument's own grading of its finding. Neither names an antibiotic as a choice, ranks
 * antibiotics or gives advice (D51, D71, D73, D75). Answers come from the database (5e (d)).
 *
 * <p>Call inside a transaction or not at all: the implementation opens its own read-only one.
 */
public interface ExpertVocabulary {

    /** Every phenotype wording, active and retired, ordered by code; empty before any wording is released. */
    List<Phenotype> phenotypes();

    /** Every confidence level, active and retired, in the release's order; empty before any level is released. */
    List<Confidence> confidenceLevels();

    /**
     * One phenotype wording.
     *
     * @param antibioticClassLabel the antibiotic class the instrument reports it under, as a label
     * @param relatesToMarker the resistance marker code the wording relates to; null when none
     */
    record Phenotype(String code, String label, String antibioticClassLabel, String relatesToMarker, boolean active) {

        public Phenotype {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(antibioticClassLabel, "antibioticClassLabel");
        }
    }

    /** One confidence level. */
    record Confidence(String code, String label, boolean active) {

        public Confidence {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
        }
    }
}
