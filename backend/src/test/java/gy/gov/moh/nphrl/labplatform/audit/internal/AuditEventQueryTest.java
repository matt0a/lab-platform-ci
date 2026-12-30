package gy.gov.moh.nphrl.labplatform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.OffsetPagingRejection;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/**
 * The audit page's query parameters (plan S3.5): Guyana calendar days, validation, defaults; the cursor (M1.12) and the
 * refusal of the removed page number (M1.19).
 */
class AuditEventQueryTest {

    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final Map<String, UUID> DEPARTMENTS = Map.of("serology", SEROLOGY);

    @Test
    void withoutParametersEverythingIsSelectedFromTheFirstPage() {
        AuditEventQuery query = AuditEventQuery.parse(null, null, null, null, null, null, DEPARTMENTS);

        assertThat(query).isEqualTo(new AuditEventQuery(null, null, null, null, null));
        // Blank filters are no filters. (M1.19: an empty page number, blank here before, is now refused.)
        assertThat(AuditEventQuery.parse("", " ", "", "", null, null, DEPARTMENTS))
                .isEqualTo(query);
    }

    @Test
    void daysAreWholeGuyanaCalendarDaysBothInclusive() {
        AuditEventQuery query = AuditEventQuery.parse(
                "serology", "EXPORT_CREATED", "2026-11-16", "2026-11-17", null, null, DEPARTMENTS);

        assertThat(query.departmentId()).isEqualTo(SEROLOGY);
        assertThat(query.action()).isEqualTo(AuditAction.EXPORT_CREATED);
        // Guyana is UTC-4 all year: 16 Nov 00:00 Guyana = 04:00 UTC; the day after 17 Nov starts 18 Nov 04:00 UTC.
        assertThat(query.from()).isEqualTo(Instant.parse("2026-11-16T04:00:00Z"));
        assertThat(query.to()).isEqualTo(Instant.parse("2026-11-18T04:00:00Z"));
    }

    @Test
    void oneDayAndOpenEndedRanges() {
        AuditEventQuery oneDay = AuditEventQuery.parse(null, null, "2026-11-16", "2026-11-16", null, null, DEPARTMENTS);
        assertThat(oneDay.from()).isEqualTo(Instant.parse("2026-11-16T04:00:00Z"));
        assertThat(oneDay.to()).isEqualTo(Instant.parse("2026-11-17T04:00:00Z"));

        assertThat(AuditEventQuery.parse(null, null, "2026-11-16", null, null, null, DEPARTMENTS)
                        .to())
                .isNull();
        assertThat(AuditEventQuery.parse(null, null, null, "2026-11-16", null, null, DEPARTMENTS)
                        .from())
                .isNull();
    }

    @Test
    void everyAuditActionCanBeFilteredOn() {
        for (AuditAction action : AuditAction.values()) {
            assertThat(AuditEventQuery.parse(null, action.name(), null, null, null, null, DEPARTMENTS)
                            .action())
                    .isEqualTo(action);
        }
    }

    @Test
    void everyInvalidFieldIsReportedInOneAnswerWithoutTheSubmittedValues() {
        assertThat(errors("P-7F3K9Q", "NPHRL-261116-0042", "2026-11-17", "2026-11-16", "-1"))
                .containsExactly(
                        new FieldError("action", AuditEventQuery.ACTION_MESSAGE),
                        new FieldError("department", AuditEventQuery.DEPARTMENT_MESSAGE),
                        new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED),
                        new FieldError("to", AuditEventQuery.RANGE_MESSAGE));
        assertThat(errors("P-7F3K9Q", null, null, null, null).toString()).doesNotContain("P-7F3K9Q");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "2026-11-31",
                "2026-13-01",
                "16/11/2026",
                "2026-11-16T00:00:00Z",
                "26-11-16",
                "+2026-11-16",
                "1999-12-31",
                "3000-01-01",
                "2026-1-16"
            })
    void badDatesAreRejected(String day) {
        assertThat(errors(null, null, day, null, null))
                .containsExactly(new FieldError("from", AuditEventQuery.DATE_MESSAGE));
        assertThat(errors(null, null, null, day, null))
                .containsExactly(new FieldError("to", AuditEventQuery.DATE_MESSAGE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"result_recorded", "RESULT", "SEED_LOADED", "RESULT_RECORDED "})
    void unknownActionsAreRejected(String action) {
        assertThat(errors(null, action, null, null, null))
                .containsExactly(new FieldError("action", AuditEventQuery.ACTION_MESSAGE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Serology", "micro ", "haem_chem", "unknown"})
    void unknownDepartmentCodesAreRejected(String department) {
        assertThat(errors(department, null, null, null, null))
                .containsExactly(new FieldError("department", AuditEventQuery.DEPARTMENT_MESSAGE));
    }

    /**
     * M1.19: the page number is removed. Every form is refused (the former valid pages, the former invalid ones, an
     * empty value), with one field error and the fixed message, and never repeated; with a cursor as well.
     */
    @Test
    void everyFormOfTheRemovedPageNumberIsRefused() {
        String cursor = KeysetCursor.after(Instant.parse("2031-01-01T05:00:00Z"), SEROLOGY)
                .encode();
        List<String> forms = new java.util.ArrayList<>(OffsetPagingRejection.OBSOLETE_VALUES);
        // The former audit-specific limits: the last page that was accepted, and values past it.
        forms.addAll(List.of("2000", "2001", "1.5", "99999999999", "2147483648"));
        for (String page : forms) {
            assertThat(errors(null, null, null, null, page))
                    .as("[%s]", page)
                    .containsExactly(new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED));
            assertThat(cursorErrors(null, null, null, page, cursor))
                    .as("[%s] with a cursor", page)
                    .containsExactly(new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED));
            assertThat(errors(null, null, null, null, page).toString())
                    .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE);
        }
    }

    @Test
    void theBoundaryDaysAreAccepted() {
        assertThat(AuditEventQuery.parse(null, null, "2000-01-01", "2999-12-31", null, null, DEPARTMENTS))
                .satisfies(query -> {
                    assertThat(query.from()).isEqualTo(Instant.parse("2000-01-01T04:00:00Z"));
                    assertThat(query.to()).isEqualTo(Instant.parse("3000-01-01T04:00:00Z"));
                });
    }

    // ---- keyset cursor (plan M1.12) ----

    @Test
    void aCursorIsReadAsThePosition() {
        KeysetCursor cursor = KeysetCursor.before(Instant.parse("2031-01-01T05:00:00Z"), SEROLOGY);

        AuditEventQuery query =
                AuditEventQuery.parse("serology", null, "2031-01-01", null, null, cursor.encode(), DEPARTMENTS);

        assertThat(query.cursor()).isEqualTo(cursor);
        assertThat(query.departmentId()).isEqualTo(SEROLOGY);
        assertThat(AuditEventQuery.parse(null, null, null, null, null, " ", DEPARTMENTS)
                        .cursor())
                .isNull();
    }

    @Test
    void aMalformedCursorAndAPageWithACursorAreFieldErrorsBesideTheOthers() {
        String cursor = KeysetCursor.after(Instant.parse("2031-01-01T05:00:00Z"), SEROLOGY)
                .encode();

        assertThat(cursorErrors("P-7F3K9Q", "2026-11-17", "2026-11-16", null, "P-7F3K9Q"))
                .containsExactly(
                        new FieldError("cursor", KeysetCursor.INVALID_MESSAGE),
                        new FieldError("department", AuditEventQuery.DEPARTMENT_MESSAGE),
                        new FieldError("to", AuditEventQuery.RANGE_MESSAGE));
        // M1.19: the page number is refused as removed (it was refused as "not together with cursor" before).
        assertThat(cursorErrors(null, null, null, "0", cursor))
                .containsExactly(new FieldError(OffsetPagingRejection.PARAMETER, KeysetCursor.OFFSET_PAGE_REFUSED));
        assertThat(cursorErrors(null, null, null, null, "P-7F3K9Q").toString()).doesNotContain("P-7F3K9Q");
    }

    @SuppressWarnings("unchecked")
    private static List<FieldError> cursorErrors(
            String department, String from, String to, String page, String cursor) {
        try {
            AuditEventQuery.parse(department, null, from, to, page, cursor, DEPARTMENTS);
        } catch (ErrorResponseException invalid) {
            assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            return (List<FieldError>) invalid.getBody().getProperties().get("errors");
        }
        throw new AssertionError("expected a 400");
    }

    @SuppressWarnings("unchecked")
    private static List<FieldError> errors(String department, String action, String from, String to, String page) {
        try {
            AuditEventQuery.parse(department, action, from, to, page, null, DEPARTMENTS);
        } catch (ErrorResponseException invalid) {
            assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            return (List<FieldError>) invalid.getBody().getProperties().get("errors");
        }
        throw new AssertionError("expected a 400");
    }
}
