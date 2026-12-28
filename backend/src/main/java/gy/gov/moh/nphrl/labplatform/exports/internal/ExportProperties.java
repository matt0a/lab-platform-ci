package gy.gov.moh.nphrl.labplatform.exports.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the exports (plan S3.1). Both are checked at startup, so a refused value stops the application with a
 * fixed message (the value itself is never repeated).
 *
 * @param maxRows the most rows one export may have ({@code labplatform.exports.max-rows}, default
 *     {@value #DEFAULT_MAX_ROWS}); a larger export is refused with 422 "Choose a shorter time range." before any file is
 *     written. Between 1 and {@value #LARGEST_MAX_ROWS} (an Excel sheet's rows, less the header).
 * @param maxConcurrent the most exports generated at the same time ({@code labplatform.exports.max-concurrent}, default
 *     {@value #DEFAULT_MAX_CONCURRENT}; privacy and security reviews S3.1), and one per user: generating an export reads
 *     a database snapshot and builds the whole file in memory, so this bounds that work. The slot is given back once the
 *     file is complete, before it is sent. One more is refused at once with 503 and {@code Retry-After}. Between 1 and
 *     {@value #LARGEST_MAX_CONCURRENT}.
 */
@ConfigurationProperties("labplatform.exports")
record ExportProperties(
        @DefaultValue(ExportProperties.DEFAULT_MAX_ROWS) Integer maxRows,

        @DefaultValue(ExportProperties.DEFAULT_MAX_CONCURRENT)
        Integer maxConcurrent) {

    static final String DEFAULT_MAX_ROWS = "100000";

    static final int LARGEST_MAX_ROWS = 1_048_575;

    static final String DEFAULT_MAX_CONCURRENT = "2";

    static final int LARGEST_MAX_CONCURRENT = 16;

    static final String INVALID_MAX_ROWS =
            "labplatform.exports.max-rows must be a whole number between 1 and " + LARGEST_MAX_ROWS + ".";

    static final String INVALID_MAX_CONCURRENT =
            "labplatform.exports.max-concurrent must be a whole number between 1 and " + LARGEST_MAX_CONCURRENT + ".";

    ExportProperties {
        if (maxRows == null) {
            maxRows = Integer.valueOf(DEFAULT_MAX_ROWS);
        }
        if (maxRows < 1 || maxRows > LARGEST_MAX_ROWS) {
            throw new IllegalArgumentException(INVALID_MAX_ROWS);
        }
        if (maxConcurrent == null) {
            maxConcurrent = Integer.valueOf(DEFAULT_MAX_CONCURRENT);
        }
        if (maxConcurrent < 1 || maxConcurrent > LARGEST_MAX_CONCURRENT) {
            throw new IllegalArgumentException(INVALID_MAX_CONCURRENT);
        }
    }
}
