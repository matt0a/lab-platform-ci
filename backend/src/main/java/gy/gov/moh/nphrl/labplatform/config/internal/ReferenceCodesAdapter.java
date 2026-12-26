package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.CodeNormaliser;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.Direction;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link ReferenceCodes} (main-application plan, stage 6, 5e (g); step M6.8): the rows of
 * {@code reference_code_map} of the <b>current code-map release only</b>, the highest stored one (found by its id alone),
 * matched by the {@link CodeNormaliser} form the loader stored with each row. Whether a mapped platform code is active is
 * read from its own list's table, as the current release of that list left it; a row that did not come from a release
 * (the seed's {@code DEMO-} facilities) is no target. Reads the database, never the in-memory catalog (5e (d)), so only
 * a committed load changes what it answers.
 *
 * <p><b>Logs nothing</b>: no outside value passed to it, nor any value it finds, reaches a log line, a message or an
 * exception (5e (g); {@code ReferenceCodesIT} captures the output to prove it for {@code resolve}).
 */
@Service
class ReferenceCodesAdapter implements ReferenceCodes {

    private static final Set<Direction> INWARD = EnumSet.of(Direction.INBOUND, Direction.BOTH);

    private static final Set<Direction> OUTWARD = EnumSet.of(Direction.OUTBOUND, Direction.BOTH);

    private final ReferenceReleaseRepository releases;
    private final ReferenceCodeMapRepository maps;
    private final OrganismRepository organisms;
    private final AntibioticRepository antibiotics;
    private final FacilityRepository facilities;
    private final AstCardRepository cards;
    private final ScreenTestRepository screenTests;
    private final ExpertPhenotypeRepository phenotypes;
    private final ExpertConfidenceRepository confidenceLevels;

    ReferenceCodesAdapter(
            ReferenceReleaseRepository releases,
            ReferenceCodeMapRepository maps,
            OrganismRepository organisms,
            AntibioticRepository antibiotics,
            FacilityRepository facilities,
            AstCardRepository cards,
            ScreenTestRepository screenTests,
            ExpertPhenotypeRepository phenotypes,
            ExpertConfidenceRepository confidenceLevels) {
        this.releases = releases;
        this.maps = maps;
        this.organisms = organisms;
        this.antibiotics = antibiotics;
        this.facilities = facilities;
        this.cards = cards;
        this.screenTests = screenTests;
        this.phenotypes = phenotypes;
        this.confidenceLevels = confidenceLevels;
    }

    @Override
    @Transactional(readOnly = true)
    public Resolution resolve(CodeKind kind, CodeSystem system, String externalValue) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(system, "system");
        UUID release = currentMapRelease();
        if (externalValue == null || release == null) {
            return new Resolution.Unmapped();
        }
        // Matched by the normaliser's form (5e (g)), so every check is on that form: tab, line breaks, vertical tab and
        // form feed are white space there, folded and trimmed like spaces ("\tAMP\r" is "amp"). A normalised value no
        // release can hold is unmapped at once, without a query (unit M6-U3's privacy review, note 2; its confirm
        // round,
        // code finding 1): empty; holding a control character that survives normalisation (NUL, BEL, U+001F and the
        // like: the parser refuses those, and the database driver refuses a NUL with an error the caller does not
        // expect); holding an unpaired surrogate, which has no UTF-8 form and which the parser refuses too (register
        // item 177 (c)); or longer than the column holds.
        String normalised = CodeNormaliser.normalise(externalValue);
        if (normalised.isEmpty()
                || CodeMapReleaseFile.holdsControlCharacter(normalised)
                || CodeMapReleaseFile.holdsUnpairedSurrogate(normalised)
                || CodeMapReleaseFile.codePoints(normalised) > CodeMapReleaseFile.MAX_NORMALISED_LENGTH) {
            return new Resolution.Unmapped();
        }
        List<ReferenceCodeMap> found = maps.findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
                release, kind, system, normalised, INWARD);
        if (found.isEmpty()) {
            return new Resolution.Unmapped();
        }
        // Among the rows that map inward, one normalised value is in one row of a release, kind and system (the inward
        // key, migration R8), so the first is the only.
        String platformCode = found.getFirst().getPlatformCode();
        return active(kind, platformCode)
                ? new Resolution.Mapped(platformCode, release)
                : new Resolution.Inactive(platformCode, release);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> external(CodeKind kind, CodeSystem system, String platformCode) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(system, "system");
        UUID release = currentMapRelease();
        if (platformCode == null || release == null) {
            return Optional.empty();
        }
        return maps
                .findByReleaseIdAndCodeKindAndCodeSystemAndPlatformCodeAndDirectionIn(
                        release, kind, system, platformCode, OUTWARD)
                .stream()
                .map(ReferenceCodeMap::getExternalValue)
                .findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public UUID currentMapRelease() {
        return releases.findFirstByKindOrderByReleaseDesc(ReferenceKind.CODE_MAPS)
                .map(ReferenceReleaseRepository.ReleaseId::getId)
                .orElse(null);
    }

    /**
     * Whether {@code code} is active in its list, as the list's current release left it. A code no released row of the
     * list holds cannot be mapped after a successful load (the shared reference check refuses it), so it answers false
     * (inactive) rather than claim a mapping to an active code.
     */
    private boolean active(CodeKind kind, String code) {
        return switch (kind) {
            case ORGANISM ->
                organisms
                        .findById(code)
                        .filter(row -> row.getReleaseId() != null)
                        .map(Organism::isActive)
                        .orElse(false);
            case ANTIBIOTIC ->
                antibiotics
                        .findById(code)
                        .filter(row -> row.getReleaseId() != null)
                        .map(Antibiotic::isActive)
                        .orElse(false);
            // A made-up DEMO- facility of the seed never comes from a release.
            case FACILITY ->
                facilities
                        .findByCode(code)
                        .filter(row -> row.getReleaseId() != null)
                        .map(Facility::isActive)
                        .orElse(false);
            case AST_CARD ->
                cards.findById(code)
                        .filter(row -> row.getReleaseId() != null)
                        .map(AstCard::isActive)
                        .orElse(false);
            case SCREEN_TEST ->
                screenTests
                        .findById(code)
                        .filter(row -> row.getReleaseId() != null)
                        .map(ScreenTest::isActive)
                        .orElse(false);
            case EXPERT_PHENOTYPE ->
                phenotypes
                        .findById(code)
                        .filter(row -> row.getReleaseId() != null)
                        .map(ExpertPhenotype::isActive)
                        .orElse(false);
            case EXPERT_CONFIDENCE ->
                confidenceLevels
                        .findById(code)
                        .filter(row -> row.getReleaseId() != null)
                        .map(ExpertConfidence::isActive)
                        .orElse(false);
        };
    }
}
