package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.AstCards;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link AstCards}: the {@code ast_card} rows and the membership rows of the <b>current cards
 * release only</b>, the highest stored one (5e (a), "The current release"; finding 5). So a later release that removes
 * an entry, a group or an exclusion removes it from every answer, and the earlier release's rows stay as they were.
 * With no stored cards release (the case throughout stage 6) it answers no card, no entry and false, and reads no card
 * table. Reads the database, never the in-memory catalog (5e (d)). Entries come in the card's printed order (by
 * position); nothing here sorts by a figure (D51).
 *
 * <p>Each call reads only what it answers (unit M6-U2b's review round 1, finding 4): the current release's id alone
 * (never a release's JSON content), then one card's groups, one card's entries or whether one exclusion exists;
 * {@code cardsFor} reads the current release's groups once.
 */
@Service
class AstCardsAdapter implements AstCards {

    private final ReferenceReleaseRepository releases;
    private final AstCardRepository cards;
    private final AstCardGroupRepository groups;
    private final AstCardEntryRepository entries;
    private final AstCardExclusionRepository exclusions;
    private final OrganismRepository organisms;

    AstCardsAdapter(
            ReferenceReleaseRepository releases,
            AstCardRepository cards,
            AstCardGroupRepository groups,
            AstCardEntryRepository entries,
            AstCardExclusionRepository exclusions,
            OrganismRepository organisms) {
        this.releases = releases;
        this.cards = cards;
        this.groups = groups;
        this.entries = entries;
        this.exclusions = exclusions;
        this.organisms = organisms;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Card> card(String code) {
        Optional<UUID> release = currentRelease();
        if (release.isEmpty() || code == null) {
            return Optional.empty();
        }
        TreeSet<String> served = new TreeSet<>();
        groups.findByReleaseIdAndCardCode(release.get(), code).forEach(row -> served.add(row.getGroupCode()));
        return cards.findById(code).map(row -> view(row, Map.of(code, served)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Entry> entries(String cardCode) {
        Optional<UUID> release = currentRelease();
        if (release.isEmpty() || cardCode == null) {
            return List.of();
        }
        return entries.findByReleaseIdAndCardCodeOrderByPositionAsc(release.get(), cardCode).stream()
                .map(row -> new Entry(
                        row.getPosition(),
                        row.getEntryKind(),
                        row.getAntibioticCode(),
                        row.getScreenTestCode(),
                        row.isUrineOnly()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Card> cardsFor(String organismCode) {
        Optional<UUID> release = currentRelease();
        if (release.isEmpty() || organismCode == null) {
            return List.of();
        }
        Optional<String> group = organisms.findById(organismCode).map(Organism::getGroupCode);
        if (group.isEmpty()) {
            return List.of();
        }
        Map<String, TreeSet<String>> served = groupsByCard(release.get());
        List<Card> answer = new ArrayList<>();
        for (AstCard row : cards.findAllByOrderByDisplayOrderAsc()) {
            if (served.getOrDefault(row.getCode(), new TreeSet<>()).contains(group.get())) {
                answer.add(view(row, served));
            }
        }
        return List.copyOf(answer);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean onCard(String cardCode, String antibioticCode) {
        return antibioticEntry(cardCode, antibioticCode).isPresent();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean urineOnly(String cardCode, String antibioticCode) {
        return antibioticEntry(cardCode, antibioticCode).map(Entry::urineOnly).orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean expectedNotClaimed(String cardCode, String organismCode, String antibioticCode) {
        Optional<UUID> release = currentRelease();
        if (release.isEmpty() || cardCode == null || organismCode == null || antibioticCode == null) {
            return false;
        }
        return exclusions.existsByReleaseIdAndCardCodeAndOrganismCodeAndAntibioticCode(
                release.get(), cardCode, organismCode, antibioticCode);
    }

    private Optional<Entry> antibioticEntry(String cardCode, String antibioticCode) {
        if (antibioticCode == null) {
            return Optional.empty();
        }
        return entries(cardCode).stream()
                .filter(entry -> antibioticCode.equals(entry.antibioticCode()))
                .findFirst();
    }

    /** The current cards release's groups, by card, each set ordered by code. */
    private Map<String, TreeSet<String>> groupsByCard(UUID release) {
        Map<String, TreeSet<String>> served = new TreeMap<>();
        groups.findByReleaseId(release)
                .forEach(row -> served.computeIfAbsent(row.getCardCode(), card -> new TreeSet<>())
                        .add(row.getGroupCode()));
        return served;
    }

    private static Card view(AstCard row, Map<String, TreeSet<String>> served) {
        return new Card(
                row.getCode(),
                row.getName(),
                row.isActive(),
                List.copyOf(served.getOrDefault(row.getCode(), new TreeSet<>())));
    }

    /**
     * The id of the highest stored cards release, read alone (never a release's JSON content; review round 1, finding
     * 4); empty when none is stored.
     */
    private Optional<UUID> currentRelease() {
        return releases.findFirstByKindOrderByReleaseDesc(ReferenceKind.CARDS)
                .map(ReferenceReleaseRepository.ReleaseId::getId);
    }
}
