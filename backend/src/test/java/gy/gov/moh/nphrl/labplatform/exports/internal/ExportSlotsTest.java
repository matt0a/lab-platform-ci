package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/** The export caps (privacy and security reviews S3.1): in all, and one per user; refused at once, never queued. */
class ExportSlotsTest {

    private final ExportSlots slots = new ExportSlots(new ExportProperties(null, 2));

    @Test
    void aUserHasOneExportAtATime() {
        UUID user = UUID.randomUUID();
        try (ExportSlots.Permit first = slots.acquire(user)) {
            assertBusy(() -> slots.acquire(user));
            assertThat(slots.available()).as("the refused request took no slot").isEqualTo(1);
            assertThat(slots.activeUsers()).isEqualTo(1);
        }
        assertThat(slots.available()).isEqualTo(2);
        assertThat(slots.activeUsers()).isZero();
        slots.acquire(user).close();
    }

    @Test
    void theCapCountsEveryUserAndARefusalLeavesNoTrace() {
        UUID third = UUID.randomUUID();
        try (ExportSlots.Permit a = slots.acquire(UUID.randomUUID());
                ExportSlots.Permit b = slots.acquire(UUID.randomUUID())) {
            assertBusy(() -> slots.acquire(third));
            assertThat(slots.available()).isZero();
            assertThat(slots.activeUsers())
                    .as("the refused user is not left marked")
                    .isEqualTo(2);
        }
        try (ExportSlots.Permit later = slots.acquire(third)) {
            assertThat(slots.available()).isEqualTo(1);
        }
    }

    @Test
    void closingAPermitTwiceReleasesItOnce() {
        ExportSlots.Permit permit = slots.acquire(UUID.randomUUID());
        permit.close();
        permit.close();

        assertThat(slots.available()).isEqualTo(2);
        assertThat(slots.activeUsers()).isZero();
    }

    private static void assertBusy(Runnable request) {
        assertThatThrownBy(request::run).isInstanceOfSatisfying(ErrorResponseException.class, busy -> {
            assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(busy.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
            assertThat(busy.getBody().getDetail()).isEqualTo(ExportProblems.BUSY_DETAIL);
        });
    }
}
