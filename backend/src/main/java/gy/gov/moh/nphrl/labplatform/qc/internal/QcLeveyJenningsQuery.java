package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.web.ErrorResponseException;

/**
 * The validated query parameters of {@code GET /api/v1/qc/levey-jennings} (plan S2.6b). Parameters arrive as text and
 * are checked here, so every problem is a 400 field error with a fixed message (never the submitted value).
 *
 * @param lot the numeric control lot to chart
 * @param from measured at or after (inclusive); null for no lower bound
 * @param to measured before (exclusive); null for no upper bound
 */
record QcLeveyJenningsQuery(UUID lot, Instant from, Instant to) {

    /** Stand-ins for a missing bound, inside PostgreSQL's {@code timestamptz} range. */
    static final Instant EARLIEST = Instant.parse("1900-01-01T00:00:00Z");

    static final Instant LATEST = Instant.parse("9999-01-01T00:00:00Z");

    /**
     * @throws ErrorResponseException 400 with {@code errors: [{field, message}]}
     */
    static QcLeveyJenningsQuery parse(String lot, String from, String to) {
        List<FieldError> errors = new ArrayList<>();
        UUID lotId = null;
        if (lot == null || lot.isBlank()) {
            errors.add(new FieldError("lot", "is required"));
        } else {
            lotId = QcEntryService.parseId(lot).orElse(null);
            if (lotId == null) {
                errors.add(new FieldError("lot", "must be a QC lot id (a UUID)"));
            }
        }
        Instant fromInstant = instant("from", from, errors);
        Instant toInstant = instant("to", to, errors);
        if (fromInstant != null && toInstant != null && !fromInstant.isBefore(toInstant)) {
            errors.add(new FieldError("to", "must be after from"));
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        return new QcLeveyJenningsQuery(lotId, fromInstant, toInstant);
    }

    Instant fromOrEarliest() {
        return from == null ? EARLIEST : from;
    }

    Instant toOrLatest() {
        return to == null ? LATEST : to;
    }

    private static Instant instant(String field, String value, List<FieldError> errors) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Instant parsed = OffsetDateTime.parse(value).toInstant();
            if (parsed.isBefore(EARLIEST) || !parsed.isBefore(LATEST)) {
                errors.add(new FieldError(field, "must be between the years 1900 and 9998"));
                return null;
            }
            return parsed;
        } catch (DateTimeParseException notADateTime) {
            errors.add(new FieldError(field, "must be a date and time with an offset, e.g. 2026-11-17T00:00:00-04:00"));
            return null;
        }
    }
}
