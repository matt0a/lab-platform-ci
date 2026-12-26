package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The susceptibility cards as the current cards release gives them (main-application plan, stage 6, 5e (d); step M6.7):
 * the {@code ast_card} rows and the current release's {@code ast_card_group},
 * {@code ast_card_entry} and {@code ast_card_exclusion} rows. Part of the config module's public API.
 *
 * <p><b>No card release ships in stage 6</b> (M6.10 deferred, M6-Q7): with no current {@code cards.json} the kind has no
 * release and every method answers no card, no entry and false, without error.
 *
 * <p>Plain reference data: what a card tests, in the card's own printed order, which organism groups it serves, which
 * antibiotic entries count for urine isolates only, and which antibiotics are expected to be "not claimed" for an
 * organism on it. Nothing here sorts by a figure, ranks antibiotics, names one as a choice or gives advice (D51, D71,
 * D73, D75). Answers come from the database (5e (d)), so only a committed load changes them.
 *
 * <p>A retired card is still answered, with {@code active} false; callers filter (unit M6-U2b's review round 1,
 * finding 5).
 *
 * <p>Call inside a transaction or not at all: the implementation opens its own read-only one.
 */
public interface AstCards {

    /** The card with this code in the current release; empty for an unknown code or with no card release. */
    Optional<Card> card(String code);

    /** The card's entries in the card's printed order (by position); empty for an unknown card. */
    List<Entry> entries(String cardCode);

    /**
     * The cards whose groups include the organism's group (its group as the current organisms release gives it), in the
     * cards release's order; empty for an unknown organism or with no card release.
     */
    List<Card> cardsFor(String organismCode);

    /** Whether the card carries the antibiotic as an entry. */
    boolean onCard(String cardCode, String antibioticCode);

    /** Whether the card's entry for the antibiotic counts for urine isolates only; false when it carries none. */
    boolean urineOnly(String cardCode, String antibioticCode);

    /** Whether the antibiotic is expected to be "not claimed" for the organism on the card. */
    boolean expectedNotClaimed(String cardCode, String organismCode, String antibioticCode);

    /** What an entry is: an antibiotic the card tests, or a screening test (5e (d)). */
    enum EntryKind {
        ANTIBIOTIC,
        SCREEN
    }

    /**
     * One card.
     *
     * @param groups the organism group codes it serves in the current release, ordered by code
     */
    record Card(String code, String name, boolean active, List<String> groups) {

        public Card {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            groups = List.copyOf(groups);
        }
    }

    /**
     * One entry of a card.
     *
     * @param position its place in the card's printed order, from 1
     * @param antibioticCode the antibiotic of an {@code ANTIBIOTIC} entry; null for a screen
     * @param screenTestCode the screening test of a {@code SCREEN} entry; null for an antibiotic
     * @param urineOnly true when the antibiotic entry counts for urine isolates only; false for a screen
     */
    record Entry(int position, EntryKind kind, String antibioticCode, String screenTestCode, boolean urineOnly) {

        public Entry {
            Objects.requireNonNull(kind, "kind");
        }
    }
}
