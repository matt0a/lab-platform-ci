package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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
 *       normalised form is longer than the column, or is not plain (step M6.9h, one check: empty, or holding a
 *       character outside U+0020 to U+007E, a control character and an unpaired surrogate among them), answers
 *       {@code Unmapped} at once, without a query; a value at the limit is looked up (the control), and so are a pair
 *       that normalisation joins and a small sharp s; and a tab and a carriage return are spacing, so a value written
 *       with them resolves to its stored map.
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
     * Case (i) of step M6.9h: a value whose form is not plain, or is empty, is unmapped without reading a map, since no
     * release can hold it (Erratum 5 to 5e, E213).
     */
    @ParameterizedTest
    @ValueSource(strings = {"\u1E9E", "N\u0130T", "i\u0307", "A\u200E", "AST\u2012N401", "\u0378", " \u200B "})
    void aValueWithoutAPlainFormIsUnmappedWithoutAQuery(String value) {
        aReleaseIsStored();

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, value))
                .isEqualTo(new Resolution.Unmapped());
        verifyNoInteractions(maps);
    }

    /** Case (j), the control: "Ma" with U+00DF is not plain as written, but its form is, so it is looked up as "mass". */
    @Test
    void aValueNotPlainAsWrittenWithAPlainFormIsLookedUpByIt() {
        UUID release = aReleaseIsStored();

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "Ma\u00DF"))
                .isEqualTo(new Resolution.Unmapped());
        verify(maps, times(1))
                .findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
                        eq(release), eq(CodeKind.ANTIBIOTIC), eq(CodeSystem.WHONET), eq("mass"), any());
        verifyNoMoreInteractions(maps);
    }

    /**
     * The code reviewer's third confirm, suggestion 1: the guard reads the normalised value, and a valid pair reaches the
     * query. "TST", a high surrogate, U+200B and a low surrogate, then "AMP", is unpaired as written; normalisation removes
     * U+200B, so the halves join into one valid pair, U+1D400, whose form is "a" (step M6.9h: only a plain form is looked
     * up), and the normalised value is looked up, exactly.
     */
    @Test
    void aPairJoinedByNormalisationIsLookedUp() {
        UUID release = aReleaseIsStored();
        String value = "TST\uD835\u200B\uDC00AMP";
        String normalised = "tstaamp";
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

    /** 101 times U+2487, whose form is "(20)": 404 plain characters once normalised, over the column's 400. */
    @Test
    void aValueLongerThanTheColumnOnceNormalisedIsUnmappedWithoutAQuery() {
        aReleaseIsStored();

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "\u2487".repeat(101)))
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

        assertThat(adapter.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "\u2487".repeat(100)))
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
