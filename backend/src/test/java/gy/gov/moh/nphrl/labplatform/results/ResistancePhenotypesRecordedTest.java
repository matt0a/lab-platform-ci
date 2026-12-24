package gy.gov.moh.nphrl.labplatform.results;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The resistance-phenotype event (plan S3b.11): distinct sorted codes, never empty, never free text. */
class ResistancePhenotypesRecordedTest {

    @Test
    void phenotypesAreTheDistinctCodesSorted() {
        assertThat(event(List.of("ESBL", "CRE", "ESBL")).phenotypes()).containsExactly("CRE", "ESBL");
    }

    @Test
    void anEmptyListOrAnythingButACodeIsRefused() {
        assertThatThrownBy(() -> event(List.of())).isInstanceOf(IllegalArgumentException.class);
        for (String text : new String[] {"cre", "P-7F3K9Q", "CRE seen", "", "X".repeat(17)}) {
            assertThatThrownBy(() -> event(List.of(text)))
                    .as(text)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining(text.isEmpty() ? "\u0000" : text);
        }
        assertThatThrownBy(() -> event(java.util.Arrays.asList("CRE", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ResistancePhenotypesRecorded event(List<String> phenotypes) {
        return new ResistancePhenotypesRecorded(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                phenotypes,
                Instant.parse("2026-11-22T14:15:00Z"));
    }
}
