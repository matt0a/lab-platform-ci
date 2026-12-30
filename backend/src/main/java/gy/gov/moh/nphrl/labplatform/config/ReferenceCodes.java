package gy.gov.moh.nphrl.labplatform.config;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * <b>The one public interface of the code maps</b> (main-application plan, stage 6, 5e (g); step M6.8a): how a value
 * written in an outside system's code (the Vitek's names and codes, DisaLab, WHONET) becomes a platform code, and back.
 * A later plan for outside systems (the DisaLab extraction) calls {@link #resolve} for these seven lists and never
 * writes the maps itself; stage 5's first version uses none of them.
 *
 * <ul>
 *   <li><b>The maps are data, never code</b>: the current release of the code maps (5e (a)), loaded at start-up like
 *       every reference kind, reviewed as a commit, stored and audited as a numbered release. Staff never see a mapping.
 *   <li><b>Normalisation before matching</b>: an outside value is matched by its {@link CodeNormaliser} form, the same
 *       rule the loader runs on the release's values. When that form is plain (U+0020 to U+007E and not empty,
 *       {@link CodeNormaliser#isMatchable}), two spellings that differ only by one of its four look-alike dashes, the soft
 *       hyphen or a zero-width character it lists, the length of a run of spaces, spaces at the ends, case, or a
 *       compatibility form such as a full-width letter or a superscript digit are one value. A value whose form is not
 *       plain is in no release and is never matched (Erratum 5 to 5e, E211).
 *   <li><b>Rules a release keeps</b> (checked at load): within one code kind and code system, among the maps that map
 *       inward, one normalised outside value maps to exactly one platform code (many outside values may map to one
 *       platform code); every platform code is a code of its kind's list; for {@link #external}, at most one outside
 *       code per code kind, code system and platform code (maps that map outward only may share an outside value).
 *   <li><b>A retired platform code</b> still resolves, as {@link Resolution.Inactive}: a code is never dropped (5e (a)),
 *       so an old outside record keeps its meaning, and the caller decides what an inactive code means for it.
 * </ul>
 *
 * <p><b>Privacy.</b> No value passed to {@link #resolve} or {@link #external} is logged, and nothing in this interface
 * carries a patient identifier: it maps codes of reference lists only (organisms, antibiotics, facilities, cards,
 * screening tests and the expert system's wordings). Plain reference data: nothing here ranks antibiotics, names one as a
 * choice or gives advice (D51, D71, D73, D75).
 */
public interface ReferenceCodes {

    /** A code list a map can point into; each belongs to one release kind. */
    enum CodeKind {
        ORGANISM(ReferenceKind.ORGANISMS),
        ANTIBIOTIC(ReferenceKind.ANTIBIOTICS),
        FACILITY(ReferenceKind.FACILITIES),
        AST_CARD(ReferenceKind.CARDS),
        SCREEN_TEST(ReferenceKind.SCREENING_TESTS),
        EXPERT_PHENOTYPE(ReferenceKind.EXPERT_VOCABULARY),
        EXPERT_CONFIDENCE(ReferenceKind.EXPERT_VOCABULARY);

        private final ReferenceKind releaseKind;

        CodeKind(ReferenceKind releaseKind) {
            this.releaseKind = releaseKind;
        }

        /** The release kind whose releases hold this list (both expert lists live in one release). */
        public ReferenceKind releaseKind() {
            return releaseKind;
        }
    }

    /** An outside code system (5e (b)): the platform keeps its own codes and maps these to them. */
    enum CodeSystem {
        /** The name the Vitek 2 shows, where it differs from the platform's display name. */
        VITEK_NAME,
        /** The Vitek 2's own code. */
        VITEK_CODE,
        /** DisaLab's code (its organism codes, its facility codes). */
        DISALAB,
        /** The WHONET code, for files sent out (WHONET, GLASS) and files read in. */
        WHONET
    }

    /**
     * The platform code for an outside value, by the current release of the code maps.
     *
     * <p><b>On {@code Unmapped} a caller holds or refuses the row. It never stores the result without its organism or
     * antibiotic, and never drops it silently. It reports the row's place, never the value.</b>
     *
     * @param externalValue the value as the outside system wrote it, matched by its {@link CodeNormaliser} form (so a
     *     tab, a line break or spaces around or inside it are spacing, as in the release); {@link Resolution.Unmapped}
     *     for null, for no stored code-map release, for a value whose normalised form is empty, is not plain (holds a
     *     character outside U+0020 to U+007E, {@link CodeNormaliser#isMatchable}; a control character that normalisation
     *     does not turn into spacing and an unpaired surrogate are among them), or is longer than 400 code points (no
     *     release can hold such a value: these three are answered without reading a map), and for a value no inward map
     *     of the current release holds
     */
    Resolution resolve(CodeKind kind, CodeSystem system, String externalValue);

    /**
     * The outside code of a platform code, for files sent out (WHONET, GLASS): the map's outside value as the release
     * writes it (not its normalised form), from an entry that maps outward; empty when the current release has none. The
     * answer is plain ASCII as written (U+0020 to U+007E), since a release refuses any other value that maps outward. A
     * retired platform code keeps its outside code.
     */
    Optional<String> external(CodeKind kind, CodeSystem system, String platformCode);

    /**
     * The current code map release (its id), so a staged row can record what it was mapped with; null while no code-map
     * release is stored (release 1 ships from decision D347, so on a database the application has started this is null
     * only before the first start).
     */
    UUID currentMapRelease();

    /** What {@link #resolve} found. */
    sealed interface Resolution {

        /** Mapped to an active platform code, by the code-map release {@code mapReleaseId}. */
        record Mapped(String platformCode, UUID mapReleaseId) implements Resolution {

            public Mapped {
                Objects.requireNonNull(platformCode, "platformCode");
                Objects.requireNonNull(mapReleaseId, "mapReleaseId");
            }
        }

        /** Mapped to a platform code its kind's current release has retired ({@code active: false}). */
        record Inactive(String platformCode, UUID mapReleaseId) implements Resolution {

            public Inactive {
                Objects.requireNonNull(platformCode, "platformCode");
                Objects.requireNonNull(mapReleaseId, "mapReleaseId");
            }
        }

        /** No entry of the current release maps the value inward. */
        record Unmapped() implements Resolution {}
    }
}
