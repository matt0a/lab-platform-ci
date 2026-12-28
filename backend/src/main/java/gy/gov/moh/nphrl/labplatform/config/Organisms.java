package gy.gov.moh.nphrl.labplatform.config;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.LabelRun;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The organism list as its current release gives it (main-application plan, stage 6, 5e (c); step M6.4): the
 * {@code organism} and {@code organism_group} tables, which the startup config loader keeps in step with the releases
 * of {@code config/reference/organisms.json}. Part of the config module's public API.
 *
 * <p>Reference data, not department-owned, and no patient data: any caller may read it. Answers come from the
 * database (5e (d), "Where the answers come from"), so only a committed load changes them. Names and groups are shown
 * as of the current release, for old and new results alike (5e (a), decision B); a code keeps one meaning for ever and
 * is never removed, so a retired organism is still answered, with {@code active} false.
 *
 * <p>Release 1 is the culture form's own list. The published culture form versions keep their embedded lists
 * ({@link IsolateVocabularies}); this list does not replace them for entry or figures in this stage.
 *
 * <p>Call inside a transaction or not at all: the implementation opens its own read-only one.
 */
public interface Organisms {

    /** What an organism code stands for (5e (c)). It never changes for a code. */
    enum Kind {
        /** One species, e.g. Escherichia coli. */
        SPECIES,
        /** Several species reported as one, e.g. Enterobacter cloacae complex. */
        SPECIES_GROUP,
        /** An organism that is not on the list. */
        CATCH_ALL
    }

    /** The Gram reaction (5e (c)): yeasts and the catch-all have their own values. */
    enum Gram {
        NEGATIVE,
        POSITIVE,
        YEAST,
        OTHER
    }

    /** Every organism of the current release, active and retired, in the release's order; empty before any load. */
    List<Organism> list();

    /** The organism with this code, active or retired; empty for an unknown code. */
    Optional<Organism> find(String code);

    /** The group of the organism with this code, as the current release gives it; empty for an unknown code. */
    Optional<Group> groupOf(String code);

    /**
     * One organism.
     *
     * @param code stable code, e.g. {@code KLEBSIELLA_PNEUMONIAE} (the code {@code result_isolate.organism_code} stores)
     * @param name display name, e.g. {@code Klebsiella pneumoniae}
     * @param groupCode its organism group, e.g. {@code ENTEROBACTERALES}
     * @param replacedBy the code that replaces it after a taxonomic change; null when none
     * @param active false once a release has retired it
     */
    record Organism(
            String code, String name, String groupCode, Kind kind, Gram gram, String replacedBy, boolean active) {

        public Organism {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(groupCode, "groupCode");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(gram, "gram");
        }
    }

    /**
     * One organism group.
     *
     * @param code stable code, e.g. {@code E_FAECALIS_FAECIUM}
     * @param label the caption as runs of text, each saying whether it is set in italics (the shape of the culture
     *     form's {@code x-panels}), e.g. "Enterococcus faecalis and E. faecium"
     * @param active false once a release has retired it
     */
    record Group(String code, List<LabelRun> label, boolean active) {

        public Group {
            Objects.requireNonNull(code, "code");
            label = List.copyOf(label);
        }
    }
}
