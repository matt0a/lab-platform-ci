package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gy.gov.moh.nphrl.labplatform.OffsetPagingRejection;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

/**
 * Query parameters of {@code GET /api/v1/qc/runs}: defaults, limits, field errors, the cursor (plan M1.11) and the
 * refusal of the removed page number (plan M1.19).
 */
class QcRunListQueryTest {

    private static final KeysetCursor CURSOR = KeysetCursor.after(
            Instant.parse("2026-11-30T14:05:09.123456Z"), UUID.fromString("019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b"));

    @Test
    void defaultsToTheFirstPageOfFiftyWithoutACursor() {
        QcRunListQuery query = QcRunListQuery.parse("haem-chem", null, null, null, null, null, null);

        assertThat(query).isEqualTo(new QcRunListQuery("haem-chem", null, null, null, 50, null));
    }

    @Test
    void parsesEveryParameter() {
        QcRunListQuery query = QcRunListQuery.parse("haem-chem", "glucose", "REJECTED", "OPEN", null, "200", null);

        assertThat(query)
                .isEqualTo(new QcRunListQuery(
                        "haem-chem", "glucose", QcRunStatus.REJECTED, QcReviewState.OPEN, 200, null));
    }

    @Test
    void everyInvalidParameterIsAFieldError() {
        ErrorResponseException failure = catchThrowableOfType(
                ErrorResponseException.class,
                () -> QcRunListQuery.parse(" ", null, "CLOSED", "SOMETIMES", "-1", "201", null));

        assertThat(failure.getStatusCode().value()).isEqualTo(400);
        assertThat(errors(failure).stream().map(FieldError::field))
                .containsExactly("department", OffsetPagingRejection.PARAMETER, "review", "size", "status");
        assertThat(errors(failure))
                .contains(new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED));
        assertThat(String.valueOf(failure.getBody())).doesNotContain("SOMETIMES");
    }

    // ---- cursor (M1.11) ----

    @Test
    void parsesACursorWithEveryFilter() {
        QcRunListQuery query =
                QcRunListQuery.parse("haem-chem", "glucose", "WARNING", "NONE", null, "20", CURSOR.encode());

        assertThat(query)
                .isEqualTo(new QcRunListQuery(
                        "haem-chem", "glucose", QcRunStatus.WARNING, QcReviewState.NONE, 20, CURSOR));
    }

    @Test
    void aBlankCursorIsNoCursor() {
        assertThat(QcRunListQuery.parse("serology", null, null, null, null, null, " ")
                        .cursor())
                .isNull();
        assertThat(QcRunListQuery.parse("serology", null, null, null, null, null, "")
                        .cursor())
                .isNull();
    }

    @Test
    void aMalformedCursorIsAFieldErrorBesideTheOthers() {
        ErrorResponseException failure = catchThrowableOfType(
                ErrorResponseException.class,
                () -> QcRunListQuery.parse("serology", null, null, null, null, "0", "P-7F3K9Q-not-a-cursor"));

        assertThat(errors(failure))
                .containsExactly(
                        new FieldError("cursor", KeysetCursor.INVALID_MESSAGE),
                        new FieldError("size", "must be a whole number from 1 to 200"));
        assertThat(String.valueOf(failure.getBody())).doesNotContain("P-7F3K9Q");
    }

    @Test
    void aCursorOfAnotherVersionIsOutOfDate() {
        String version2 =
                Base64.getUrlEncoder().withoutPadding().encodeToString("{\"v\":2}".getBytes(StandardCharsets.UTF_8));

        ErrorResponseException failure = catchThrowableOfType(
                ErrorResponseException.class,
                () -> QcRunListQuery.parse("serology", null, null, null, null, null, version2));

        assertThat(errors(failure)).containsExactly(new FieldError("cursor", KeysetCursor.OUT_OF_DATE_MESSAGE));
    }

    // ---- the removed page number (M1.19) ----

    /** Every form, an empty one included, with or without a cursor: one field error, never the value. */
    @Test
    void everyFormOfTheRemovedPageNumberIsRefused() {
        for (String page : OffsetPagingRejection.OBSOLETE_VALUES) {
            for (String cursor : Arrays.asList(null, CURSOR.encode())) {
                ErrorResponseException failure = catchThrowableOfType(
                        ErrorResponseException.class,
                        () -> QcRunListQuery.parse("serology", null, null, null, page, null, cursor));

                assertThat(failure).as("[%s]", page).isNotNull();
                assertThat(errors(failure))
                        .as("[%s]", page)
                        .containsExactly(
                                new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED));
                assertThat(String.valueOf(failure.getBody())).doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<FieldError> errors(ErrorResponseException failure) {
        return (List<FieldError>) failure.getBody().getProperties().get("errors");
    }
}
