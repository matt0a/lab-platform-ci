package gy.gov.moh.nphrl.labplatform.qc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The event's contract (plan S2.6a): it only ever describes a run leaving REJECTED. */
class QcRunRejectionClearedTest {

    private static final UUID ID = UUID.fromString("019a0000-0000-7000-8000-000000000001");

    @ParameterizedTest
    @CsvSource({"WARNING", "ACCEPTED"})
    void aRejectedRunClearedToWarningOrAccepted(String newStatus) {
        QcRunRejectionCleared event = new QcRunRejectionCleared(ID, ID, ID, "REJECTED", newStatus, QcEventOrigin.ENTRY);

        assertThat(event.newStatus()).isEqualTo(newStatus);
    }

    @ParameterizedTest
    @CsvSource({"WARNING,ACCEPTED", "ACCEPTED,WARNING", "REJECTED,REJECTED", "REJECTED,CLOSED", "REJECTED,"})
    void anythingElseIsRefused(String previousStatus, String newStatus) {
        assertThatThrownBy(
                        () -> new QcRunRejectionCleared(ID, ID, ID, previousStatus, newStatus, QcEventOrigin.BACKFILL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void idsAndOriginAreRequired() {
        assertThatThrownBy(() -> new QcRunRejectionCleared(null, ID, ID, "REJECTED", "WARNING", QcEventOrigin.ENTRY))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new QcRunRejectionCleared(ID, ID, ID, "REJECTED", "WARNING", null))
                .isInstanceOf(NullPointerException.class);
    }
}
