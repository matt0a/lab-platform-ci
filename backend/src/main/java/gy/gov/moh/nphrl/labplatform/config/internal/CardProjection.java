package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.CardReleaseFile.CardEntry;
import gy.gov.moh.nphrl.labplatform.config.internal.CardReleaseFile.EntryLine;
import gy.gov.moh.nphrl.labplatform.config.internal.CardReleaseFile.ExclusionLine;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The cards' projection onto {@code ast_card} and its three membership tables (main-application plan, stage 6, 5e (a)
 * and (d); step M6.7), run by {@link ReferenceReleaseLoader}'s one ordered path, one release at a time.
 *
 * <ul>
 *   <li><b>Stable rows</b> ({@code ast_card}: name, order, active) follow the content rule of {@link StableRows}, with
 *       the label {@code Card} (5e (a), "The fixed messages"). A release's counts are these rows' only: a card's groups,
 *       entries and exclusions are membership, not its content, so a release that changes only those counts 0, 0, 0 and
 *       moves no card's {@code release_id} (as the markers' eligibility, M6.4).
 *   <li><b>Membership rows</b> ({@code ast_card_group}, {@code ast_card_entry}, {@code ast_card_exclusion}): each
 *       release inserts its complete sets under its own id, a note-only release included, and never updates or deletes
 *       one.
 *   <li><b>The reconcile</b> with stored release S (step 3): release S's three sets are compared with its file first; a
 *       difference is not repaired but refused ({@link ReferenceReleaseLoader#membershipDiffers}), because membership
 *       rows are written only by the loader. Then the stable rows as {@link StableRows}.
 * </ul>
 *
 * Writes through JPA only, in the loader's one transaction; logs nothing. A card's order is its printed order; nothing
 * here sorts by a figure (D51).
 */
@Component
class CardProjection implements ReferenceReleaseLoader.Projection {

    /** The table's label in the fixed messages. */
    static final String LABEL = "Card";

    private final StableRows<AstCard, CardEntry> cards;
    private final AstCardGroupRepository groups;
    private final AstCardEntryRepository entries;
    private final AstCardExclusionRepository exclusions;

    CardProjection(
            AstCardRepository cardRepository,
            AstCardGroupRepository groups,
            AstCardEntryRepository entries,
            AstCardExclusionRepository exclusions) {
        this.cards = new StableRows<>(ReferenceKind.CARDS, LABEL, new Mapping(cardRepository));
        this.groups = groups;
        this.entries = entries;
        this.exclusions = exclusions;
    }

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        List<CardEntry> release = parse(stored);
        if (!storedSets(storedId).equals(fileSets(release))) {
            throw new ConfigLoadException(
                    ReferenceReleaseLoader.membershipDiffers(ReferenceKind.CARDS, stored.number()));
        }
        return cards.reconcile(release, storedId, stored.number(), unseenAfter);
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        // A new kind's refusal names release 1 whatever the number of files (Erratum 2 to 5e, E32, New (5)).
        cards.refuseRowsOutside(parse(first));
    }

    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        // The stable rows only; the three membership tables are read by their release's id (step M6.9b).
        cards.refuseForeignReleaseIds(storedIds);
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        List<CardEntry> parsed = parse(release);
        ReferenceReleaseLoader.Counts counts = cards.project(parsed, releaseId);
        for (CardEntry card : parsed) {
            for (String group : card.groups()) {
                groups.save(new AstCardGroup(releaseId, card.code(), group));
            }
            for (EntryLine entry : card.entries()) {
                entries.save(new AstCardEntry(releaseId, card.code(), entry));
            }
            for (ExclusionLine exclusion : card.exclusions()) {
                exclusions.save(new AstCardExclusion(
                        releaseId, card.code(), exclusion.antibioticCode(), exclusion.organismCode()));
            }
        }
        return counts;
    }

    /** The three stored sets of release {@code releaseId}, each row as one text, prefixed by its table. */
    private Set<String> storedSets(UUID releaseId) {
        Set<String> lines = new HashSet<>();
        groups.findByReleaseId(releaseId).forEach(row -> lines.add("group|" + row.line()));
        entries.findByReleaseId(releaseId).forEach(row -> lines.add("entry|" + row.line()));
        exclusions.findByReleaseId(releaseId).forEach(row -> lines.add("exclusion|" + row.line()));
        return lines;
    }

    /** The same three sets as the file gives them. */
    private static Set<String> fileSets(List<CardEntry> release) {
        Set<String> lines = new HashSet<>();
        for (CardEntry card : release) {
            card.groups().forEach(group -> lines.add("group|" + card.code() + "|" + group));
            card.entries()
                    .forEach(entry -> lines.add("entry|"
                            + AstCardEntry.line(
                                    card.code(),
                                    entry.position(),
                                    entry.kind(),
                                    entry.antibioticCode(),
                                    entry.screenTestCode(),
                                    entry.urineOnly())));
            card.exclusions()
                    .forEach(exclusion -> lines.add("exclusion|" + card.code() + "|" + exclusion.antibioticCode() + "|"
                            + exclusion.organismCode()));
        }
        return lines;
    }

    private static List<CardEntry> parse(ReleaseFile release) {
        return CardReleaseFile.parse(release.content(), release.path());
    }

    /** {@code ast_card} for {@link StableRows}. */
    private record Mapping(AstCardRepository repository) implements StableRows.Mapping<AstCard, CardEntry> {

        @Override
        public Map<String, AstCard> rows() {
            Map<String, AstCard> rows = new HashMap<>();
            repository.findAll().forEach(row -> rows.put(row.getCode(), row));
            return rows;
        }

        @Override
        public String code(CardEntry entry) {
            return entry.code();
        }

        @Override
        public boolean entryActive(CardEntry entry) {
            return entry.active();
        }

        @Override
        public boolean rowActive(AstCard row) {
            return row.isActive();
        }

        @Override
        public boolean matches(AstCard row, CardEntry entry) {
            return row.matches(entry);
        }

        @Override
        public void update(AstCard row, CardEntry entry) {
            row.update(entry);
        }

        @Override
        public AstCard create(CardEntry entry, UUID releaseId) {
            return new AstCard(entry, releaseId);
        }

        @Override
        public UUID releaseId(AstCard row) {
            return row.getReleaseId();
        }

        @Override
        public void setReleaseId(AstCard row, UUID releaseId) {
            row.setReleaseId(releaseId);
        }

        @Override
        public void save(AstCard row) {
            repository.save(row);
        }
    }
}
