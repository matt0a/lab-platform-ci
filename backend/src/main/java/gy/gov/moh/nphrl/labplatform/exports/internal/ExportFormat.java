package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.util.Arrays;
import java.util.Optional;

/** The export formats of plan S3.1 ({@code {format}} in the path). */
enum ExportFormat {
    CSV("csv", "text/csv;charset=UTF-8"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    static final String CSV_MEDIA_TYPE = "text/csv";
    static final String XLSX_MEDIA_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final String code;
    private final String contentType;

    ExportFormat(String code, String contentType) {
        this.code = code;
        this.contentType = contentType;
    }

    /** Path value and file extension. */
    String code() {
        return code;
    }

    /** The response's {@code Content-Type}. */
    String contentType() {
        return contentType;
    }

    static Optional<ExportFormat> fromCode(String code) {
        return Arrays.stream(values())
                .filter(format -> format.code.equals(code))
                .findFirst();
    }
}
