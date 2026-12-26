package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceData;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.AstCardListResponse.AstCardEntryResponse;
import gy.gov.moh.nphrl.labplatform.config.internal.AstCardListResponse.AstCardResponse;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismListResponse.LabelPartResponse;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismListResponse.OrganismGroupResponse;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismListResponse.OrganismResponse;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * The two reference read endpoints' answers (main-application plan, stage 6, step M6.9): the organism list and the
 * susceptibility cards, each as its current release gives it, read from the database (5e (d), "Where the answers come
 * from"), never from the in-memory catalog. Each answer is read in <b>one {@code REPEATABLE READ} snapshot</b>, so its
 * release number, its {@code confirmed} and its rows always belong to the same committed release, even while a start
 * elsewhere stores a new one.
 *
 * <p>The release number and {@code confirmed} come from {@link ReferenceData#current}, the stored release header; the
 * header's role and date are not answered (the main session's decision for M6.9). The card list is read from the
 * internal repositories, so the public {@code AstCards} interface does not change.
 *
 * <p>Plain reference data (D51, D71, D73, D75): rows come in the release's order and a card's entries in the card's
 * printed order ({@code position}); nothing is sorted by a figure. No mapping to an outside code system is read or
 * answered. Logs nothing.
 */
@Service
class ReferenceListService {

    /** A card's own printed order: by position, never by a code or a figure (5e (d); D51). */
    private static final Comparator<AstCardEntry> PRINTED_ORDER = Comparator.comparingInt(AstCardEntry::getPosition);

    private final ReferenceData referenceData;
    private final OrganismRepository organisms;
    private final OrganismGroupRepository organismGroups;
    private final AstCardRepository cards;
    private final AstCardGroupRepository cardGroups;
    private final AstCardEntryRepository cardEntries;

    ReferenceListService(
            ReferenceData referenceData,
            OrganismRepository organisms,
            OrganismGroupRepository organismGroups,
            AstCardRepository cards,
            AstCardGroupRepository cardGroups,
            AstCardEntryRepository cardEntries) {
        this.referenceData = referenceData;
        this.organisms = organisms;
        this.organismGroups = organismGroups;
        this.cards = cards;
        this.cardGroups = cardGroups;
        this.cardEntries = cardEntries;
    }

    /** The organisms of the current organisms release in its order, with the release number and {@code confirmed}. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OrganismListResponse organisms() {
        Optional<ReferenceData.Release> release = referenceData.current(ReferenceKind.ORGANISMS);
        Map<String, OrganismGroupResponse> groups = new HashMap<>();
        for (OrganismGroup group : organismGroups.findAll()) {
            groups.put(group.getCode(), view(group));
        }
        List<OrganismResponse> answer = new ArrayList<>();
        for (Organism organism : organisms.findAllByOrderByDisplayOrderAsc()) {
            OrganismGroupResponse group = groups.get(organism.getGroupCode());
            if (group == null) {
                // The key from organism to organism_group makes this impossible; never answer a row without its group.
                throw new IllegalStateException("An organism's group is not stored.");
            }
            answer.add(new OrganismResponse(
                    organism.getCode(),
                    organism.getName(),
                    group,
                    organism.getKind().name(),
                    organism.getGram().name(),
                    organism.isActive(),
                    organism.getReplacedBy()));
        }
        return new OrganismListResponse(
                release.map(ReferenceData.Release::number).orElse(null),
                release.map(ReferenceData.Release::confirmed).orElse(null),
                answer);
    }

    /**
     * The cards of the current cards release in its order, each with its groups (ordered by code) and its entries in
     * the card's printed order; {@link AstCardListResponse#noRelease()} while no card release is stored.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AstCardListResponse cards() {
        Optional<ReferenceData.Release> current = referenceData.current(ReferenceKind.CARDS);
        if (current.isEmpty()) {
            return AstCardListResponse.noRelease();
        }
        ReferenceData.Release release = current.get();
        Map<String, TreeSet<String>> groupsByCard = new TreeMap<>();
        for (AstCardGroup group : cardGroups.findByReleaseId(release.id())) {
            groupsByCard
                    .computeIfAbsent(group.getCardCode(), card -> new TreeSet<>())
                    .add(group.getGroupCode());
        }
        Map<String, List<AstCardEntry>> entriesByCard = new TreeMap<>();
        for (AstCardEntry entry : cardEntries.findByReleaseId(release.id())) {
            entriesByCard
                    .computeIfAbsent(entry.getCardCode(), card -> new ArrayList<>())
                    .add(entry);
        }
        List<AstCardResponse> answer = new ArrayList<>();
        for (AstCard card : cards.findAllByOrderByDisplayOrderAsc()) {
            List<AstCardEntryResponse> entries = entriesByCard.getOrDefault(card.getCode(), List.of()).stream()
                    .sorted(PRINTED_ORDER)
                    .map(ReferenceListService::view)
                    .toList();
            answer.add(new AstCardResponse(
                    card.getCode(),
                    card.getName(),
                    card.isActive(),
                    List.copyOf(groupsByCard.getOrDefault(card.getCode(), new TreeSet<>())),
                    entries));
        }
        return new AstCardListResponse(release.number(), release.confirmed(), answer);
    }

    private static AstCardEntryResponse view(AstCardEntry entry) {
        return new AstCardEntryResponse(
                entry.getPosition(),
                entry.getEntryKind().name(),
                entry.getAntibioticCode(),
                entry.getScreenTestCode(),
                entry.isUrineOnly());
    }

    private static OrganismGroupResponse view(OrganismGroup group) {
        List<LabelPartResponse> parts = new ArrayList<>();
        for (JsonNode run : group.getLabel()) {
            parts.add(new LabelPartResponse(
                    run.get("text").asString(), run.get("italic").booleanValue()));
        }
        return new OrganismGroupResponse(group.getCode(), parts, group.isActive());
    }
}
