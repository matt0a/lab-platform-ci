package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The results page is fixed once built (main-application plan, section 5d, step M4.6): its compact constructor copies
 * the list, so a page wrapped by {@code ReadAudit.list} cannot change after its row counted it, and
 * {@code auditedItems()} is that same copy.
 */
class ResultPageResponseTest {

    @Test
    void aChangeToTheSourceListAfterBuildingDoesNotReachThePage() {
        ResultResponse original = result();
        List<ResultResponse> source = new ArrayList<>(List.of(original));
        ResultPageResponse page = new ResultPageResponse(source, 50, 1, null, null);

        // A size change and a replacement: a live view of the source (Collections.unmodifiableList) would show both.
        source.add(result());
        source.set(0, result());

        assertThat(page.items()).containsExactly(original).isNotSameAs(source);
        assertThat(page.auditedItems()).isSameAs(page.items());
        assertThatThrownBy(() -> page.items().add(result())).isInstanceOf(UnsupportedOperationException.class);
    }

    private static ResultResponse result() {
        return new ResultResponse(
                UUID.randomUUID(),
                "serology",
                "NPHRL-980203-0001",
                "dengue_igm",
                "Dengue IgM",
                "qualitative",
                null,
                1,
                null,
                null,
                "POS",
                List.of(),
                null,
                "ENTERED",
                Instant.EPOCH,
                Instant.EPOCH,
                Instant.EPOCH,
                null);
    }
}
