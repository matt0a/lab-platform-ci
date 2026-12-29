package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeSystem;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.Resolution;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.Direction;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.MapEntry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link ReferenceCodesAdapter}'s branches that need no stored map (main-application plan, stage 6, 5e (g)), over mocked
 * repositories, so no container is needed and each branch is reached directly:
 *
 * <ul>
 *   <li>unit M6-U3's code review round 1, finding 4: with no code-map release stored, {@code currentMapRelease} is null,
 *       {@code resolve} answers {@code Unmapped} and {@code external} empty, and no map row is read (the interface's
 *       Javadoc promises these; since release 1 ships, the shared test database always holds a release, so this is
 *       the only place they are proven);
 *   <li>unit M6-U3's privacy review, note 2, as its confirm round corrected it: with a release stored, a value whose
 *       normalised form holds a control character (one normalisation does not turn into spacing), is longer than the
 *       column, or holds an unpaired surrogate (register item 177 (c)), answers {@code Unmapped} at once, without a
 *       query; a value at the limit is looked up (the control), and so is a pair that normalisation joins; and a tab
 *       and a carriage return are spacing, so a value written with them resolves to its stored map.
 * </ul>
 *
 * Every value is an invented test spelling.
 */
class ReferenceCodesAdapterTest {

    private final ReferenceReleaseRepository releases = mock(ReferenceReleaseRepository.class);
    private final ReferenceCodeMapRepository maps = mock(ReferenceCodeMapRepository.class);
    private final AntibioticRepository antibiotics = mock(AntibioticRepository.class);

    private final ReferenceCodesAdapter adapter = new ReferenceCodesAdapter(
            releases,
            maps,
            mock(OrganismRepository.class),
            antibiotics,
            mock(FacilityRepository.class),
            mock(AstCardRepository.class),
            mock(ScreenTestRepository.class),
            mock(ExpertPhenotypeRepository.class),
            mock(ExpertConfidenceRepository.class));

    @Test
    void withNoCodeMapReleaseStoredNothingResolvesAndNoMapIsRead() {
        when(releases.findFirstByKindOrderByReleaseDesc(ReferenceKind.CODE_MAPS))
                .thenReturn(Optional.empty());

        assertThat(adapter.currentMapRelease()).isNull();
        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "AMP"))
                .isEqualTo(new Resolution.Unmapped());
        assertThat(adapter.external(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "AMP"))
                .isEmpty();
        verifyNoInteractions(maps);
    }

    /** A control character that normalisation does not turn into spacing (NUL, BEL, U+001F): unmapped, no query. */
    @ParameterizedTest
    @ValueSource(strings = {"TST\u0000AMP", "TST\u0007AMP", "TST\u001FAMP"})
    void aValueHoldingAControlCharacterIsUnmappedWithoutAQuery(String value) {
        aReleaseIsStored();

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, value))
                .isEqualTo(new Resolution.Unmapped());
        verifyNoInteractions(maps);
    }

    /**
     * Unit M6-U3's code review confirm round, finding 1: matched by the normaliser's form, a tab and a carriage return
     * are spacing, trimmed like spaces, so "\tAMP\r" (an HL7 segment ends in a carriage return) is "amp" and resolves to
     * the stored map, as before the guard.
     */
    @Test
    void aTabAndACarriageReturnAreSpacingAndTheValueResolves() {
        UUID release = aReleaseIsStored();
        MapEntry entry = new MapEntry(0, CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "AMP", "amp", "AMP", Direction.BOTH);
        when(maps.findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
                        eq(release), eq(CodeKind.ANTIBIOTIC), eq(CodeSystem.WHONET), eq("amp"), any()))
                .thenReturn(List.of(new ReferenceCodeMap(release, entry)));
        when(antibiotics.findById("AMP"))
                .thenReturn(Optional.of(new Antibiotic("AMP", "Ampicillin", "ACCESS", true, 0, UUID.randomUUID())));

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "\tAMP\r"))
                .isEqualTo(new Resolution.Mapped("AMP", release));
    }

    /**
     * Register item 177 (c): a value holding an unpaired surrogate after normalisation (a high surrogate with no partner,
     * or a low surrogate on its own) is unmapped without a query: it has no UTF-8 form, and the parser refuses it in a
     * release file.
     */
    @ParameterizedTest
    @ValueSource(strings = {"TST\uD83DAMP", "TST\uDE00AMP"})
    void aValueHoldingAnUnpairedSurrogateIsUnmappedWithoutAQuery(String value) {
        aReleaseIsStored();
        assertThat(CodeMapReleaseFile.holdsUnpairedSurrogate(
                        gy.gov.moh.nphrl.labplatform.config.CodeNormaliser.normalise(value)))
                .as("still unpaired once normalised")
                .isTrue();

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, value))
                .isEqualTo(new Resolution.Unmapped());
        verifyNoInteractions(maps);
    }

    /**
     * The code reviewer's third confirm, suggestion 1: the guard reads the normalised value, and a valid pair reaches the
     * query. "TST", a high surrogate, U+200B and a low surrogate, then "AMP", is unpaired as written; normalisation removes
     * U+200B, so the halves join into one valid pair, and the normalised value is looked up, exactly.
     */
    @Test
    void aPairJoinedByNormalisationIsLookedUp() {
        UUID release = aReleaseIsStored();
        String value = "TST\uD83D\u200B\uDE00AMP";
        String normalised = "tst\uD83D\uDE00amp";
        assertThat(CodeMapReleaseFile.holdsUnpairedSurrogate(value))
                .as("unpaired as written")
                .isTrue();
        when(maps.findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
                        eq(release), eq(CodeKind.ANTIBIOTIC), eq(CodeSystem.WHONET), eq(normalised), any()))
                .thenReturn(List.of());

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, value))
                .isEqualTo(new Resolution.Unmapped());
        verify(maps, times(1))
                .findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
                        eq(release), eq(CodeKind.ANTIBIOTIC), eq(CodeSystem.WHONET), eq(normalised), any());
    }

    /** 23 ligatures of 18 letters each: 23 code points given, 414 once normalised, over the column's 400. */
    @Test
    void aValueLongerThanTheColumnOnceNormalisedIsUnmappedWithoutAQuery() {
        aReleaseIsStored();

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "\uFDFA".repeat(23)))
                .isEqualTo(new Resolution.Unmapped());
        verifyNoInteractions(maps);
    }

    /** The control: a value of exactly 400 code points once normalised is looked up (and unmapped here: no row). */
    @Test
    void aValueAtTheLimitOnceNormalisedIsLookedUp() {
        aReleaseIsStored();
        when(maps.findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
                        any(), any(), any(), any(), any()))
                .thenReturn(List.of());

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "\uFDFA".repeat(22) + "TTTT"))
                .isEqualTo(new Resolution.Unmapped());
        verify(maps, times(1))
                .findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
                        any(), any(), any(), any(), any());
        verify(maps, never()).findByReleaseId(any());
    }

    private UUID aReleaseIsStored() {
        UUID id = UUID.randomUUID();
        ReferenceReleaseRepository.ReleaseId release = () -> id;
        when(releases.findFirstByKindOrderByReleaseDesc(ReferenceKind.CODE_MAPS))
                .thenReturn(Optional.of(release));
        return id;
    }
}
