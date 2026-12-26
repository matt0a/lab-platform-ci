package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gy.gov.moh.nphrl.labplatform.OffsetPagingRejection;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

/** Query parameters of {@code GET /api/v1/results}: defaults, limits and field errors. */
class ResultListQueryTest {

    private static final KeysetCursor CURSOR = KeysetCursor.after(
            Instant.parse("2026-11-30T14:05:09.123456Z"), UUID.fromString("019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b"));

    @Test
    void defaultsToTheFirstPageOfFiftyNewestFirst() {
        ResultListQuery query = ResultListQuery.parse("serology", null, null, null, null, null, null, null, null);

        assertThat(query).isEqualTo(new ResultListQuery("serology", null, null, null, null, 50, false, null));
    }

    @Test
    void parsesEveryFilter() {
        ResultListQuery query = ResultListQuery.parse(
                "haem-chem",
                "glucose",
                "2026-11-01T00:00:00-04:00",
                "2026-11-08T00:00:00Z",
                "ENTERED",
                null,
                "200",
                "receivedAt,asc",
                null);

        assertThat(query.test()).isEqualTo("glucose");
        assertThat(query.from()).isEqualTo(Instant.parse("2026-11-01T04:00:00Z"));
        assertThat(query.to()).isEqualTo(Instant.parse("2026-11-08T00:00:00Z"));
        assertThat(query.status()).isEqualTo(ResultStatus.ENTERED);
        assertThat(query.size()).isEqualTo(200);
        assertThat(query.ascending()).isTrue();
        assertThat(query.cursor()).isNull();
    }

    @Test
    void everyInvalidParameterIsAFieldError() {
        ErrorResponseException failure = catchThrowableOfType(
                ErrorResponseException.class,
                () -> ResultListQuery.parse(" ", "", "last week", "2026", "DONE", "-1", "201", "test", null));

        assertThat(failure.getStatusCode().value()).isEqualTo(400);
        assertThat(errors(failure).stream().map(FieldError::field))
                .containsExactly("department", "from", OffsetPagingRejection.PARAMETER, "size", "sort", "status", "to");
        assertThat(errors(failure))
                .contains(new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED));
        assertThat(String.valueOf(failure.getBody())).doesNotContain("last week");
    }

    /** M1.19: the removed page number is refused in every form, an empty one included, and never repeated. */
    @Test
    void everyFormOfTheRemovedPageNumberIsRefused() {
        for (String page : OffsetPagingRejection.OBSOLETE_VALUES) {
            for (String cursor : java.util.Arrays.asList(null, CURSOR.encode())) {
                ErrorResponseException failure = catchThrowableOfType(
                        ErrorResponseException.class,
                        () -> ResultListQuery.parse("serology", null, null, null, null, page, null, null, cursor));

                assertThat(failure).as("[%s]", page).isNotNull();
                assertThat(errors(failure))
                        .as("[%s]", page)
                        .containsExactly(
                                new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED));
                assertThat(String.valueOf(failure.getBody())).doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE);
            }
        }
    }

    @Test
    void theRangeMustNotBeEmpty() {
        ErrorResponseException failure = catchThrowableOfType(
                ErrorResponseException.class,
                () -> ResultListQuery.parse(
                        "serology",
                        null,
                        "2026-11-08T00:00:00Z",
                        "2026-11-08T00:00:00Z",
                        null,
                        null,
                        null,
                        null,
                        null));

        assertThat(failure.getStatusCode().value()).isEqualTo(400);
    }

    // ---- cursor (M1.10) ----

    @Test
    void parsesACursorWithEveryFilter() {
        ResultListQuery query = ResultListQuery.parse(
                "haem-chem",
                "glucose",
                "2026-11-01T00:00:00-04:00",
                null,
                "ENTERED",
                null,
                "20",
                "receivedAt,asc",
                CURSOR.encode());

        assertThat(query.cursor()).isEqualTo(CURSOR);
        assertThat(query.size()).isEqualTo(20);
        assertThat(query.ascending()).isTrue();
        assertThat(query.test()).isEqualTo("glucose");
    }

    @Test
    void aBlankCursorIsNoCursor() {
        assertThat(ResultListQuery.parse("serology", null, null, null, null, null, null, null, " ")
                        .cursor())
                .isNull();
        assertThat(ResultListQuery.parse("serology", null, null, null, null, null, null, null, "")
                        .cursor())
                .isNull();
    }

    @Test
    void aMalformedCursorIsAFieldErrorBesideTheOthers() {
        ErrorResponseException failure = catchThrowableOfType(
                ErrorResponseException.class,
                () -> ResultListQuery.parse(
                        "serology", null, null, null, null, null, "0", null, "P-7F3K9Q-not-a-cursor"));

        assertThat(errors(failure))
                .containsExactly(
                        new FieldError("cursor", KeysetCursor.INVALID_MESSAGE),
                        new FieldError("size", "must be a whole number from 1 to 200"));
        assertThat(String.valueOf(failure.getBody())).doesNotContain("P-7F3K9Q");
    }

    @Test
    void aCursorOfAnotherVersionIsOutOfDate() {
        String version2 = java.util.Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString("{\"v\":2}".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        ErrorResponseException failure = catchThrowableOfType(
                ErrorResponseException.class,
                () -> ResultListQuery.parse("serology", null, null, null, null, null, null, null, version2));

        assertThat(errors(failure)).containsExactly(new FieldError("cursor", KeysetCursor.OUT_OF_DATE_MESSAGE));
    }

    @SuppressWarnings("unchecked")
    private static List<FieldError> errors(ErrorResponseException failure) {
        return (List<FieldError>) failure.getBody().getProperties().get("errors");
    }
}
