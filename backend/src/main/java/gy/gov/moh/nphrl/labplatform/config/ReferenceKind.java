package gy.gov.moh.nphrl.labplatform.config;

/**
 * The eight kinds of reference list held as reviewed, numbered releases (main-application plan, stage 6, 5e (a); step
 * M6.1). <b>The declaration order is the loading order</b>: a kind is complete before any kind that refers to it is
 * loaded. Each kind has one file stem: its current file is {@code config/<stem>.json} for facilities and antibiotics and
 * {@code config/reference/<stem>.json} for the six others, and every earlier release is
 * {@code config/reference/history/<stem>.r<N>.json}.
 *
 * <p>Reference data only: no kind ranks antibiotics, names one as a choice or gives advice (D51, D71, D73, D75).
 */
public enum ReferenceKind {
    FACILITIES("facilities"),
    ANTIBIOTICS("antibiotics"),
    ORGANISMS("organisms"),
    MARKERS("markers"),
    SCREENING_TESTS("screening-tests"),
    EXPERT_VOCABULARY("expert-vocabulary"),
    CARDS("cards"),
    CODE_MAPS("code-maps");

    private final String fileStem;

    ReferenceKind(String fileStem) {
        this.fileStem = fileStem;
    }

    /** The kind's file stem, as its files are named (for example {@code screening-tests}). */
    public String fileStem() {
        return fileStem;
    }
}
