package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import gy.gov.moh.nphrl.labplatform.config.AstCards;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link AstCards} with no card release (main-application plan, stage 6, M6.7, "AstCardsTest (no release): no card, and
 * no error"), the case throughout stage 6: a unit test of the adapter, its repositories mocked. With no stored cards
 * release every method answers no card, no entry and false, throws nothing, and reads no card table.
 */
class AstCardsTest {

    @Test
    void withNoCardReleaseEveryAnswerIsEmptyOrFalseAndNoCardTableIsRead() {
        ReferenceReleaseRepository releases = mock(ReferenceReleaseRepository.class);
        when(releases.findByKindOrderByReleaseAsc(ReferenceKind.CARDS)).thenReturn(List.of());
        AstCardRepository cardRows = mock(AstCardRepository.class);
        AstCardGroupRepository groups = mock(AstCardGroupRepository.class);
        AstCardEntryRepository entries = mock(AstCardEntryRepository.class);
        AstCardExclusionRepository exclusions = mock(AstCardExclusionRepository.class);
        OrganismRepository organisms = mock(OrganismRepository.class);
        AstCards cards = new AstCardsAdapter(releases, cardRows, groups, entries, exclusions, organisms);

        assertThat(cards.card(CardsFixture.GN)).isEmpty();
        assertThat(cards.entries(CardsFixture.GN)).isEmpty();
        assertThat(cards.cardsFor("ESCHERICHIA_COLI")).isEmpty();
        assertThat(cards.onCard(CardsFixture.GN, "AMP")).isFalse();
        assertThat(cards.urineOnly(CardsFixture.GN, "NIT")).isFalse();
        assertThat(cards.expectedNotClaimed(CardsFixture.GN, "KLEBSIELLA_PNEUMONIAE", "AMP"))
                .isFalse();
        verifyNoInteractions(cardRows, groups, entries, exclusions, organisms);
    }
}
