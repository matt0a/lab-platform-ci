package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;

/**
 * A generated export, held in memory until it is written to the response (plan S3.1: synchronous download, no stored
 * file). The bytes are written straight from the buffer they were generated into ({@link #writeTo}), never copied
 * (privacy review S3.1: one in-memory copy per export, its size bounded by {@code labplatform.exports.max-rows}, or for
 * the PDF summary by its few pages: two, or a handful with Microbiology's antibiogram).
 *
 * @param fileName {@code <department>-<first day>-<last day>.<extension>}, no identifiers
 * @param contentType the response's {@code Content-Type} (CSV, Excel, or {@code application/pdf} for the PDF summary,
 *     plan S3.10)
 * @param content the complete file
 * @param rows number of data rows; for a PDF summary, the results or cultures its figures cover
 */
record ExportFile(String fileName, String contentType, ByteArrayOutputStream content, long rows) {

    ExportFile {
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(contentType, "contentType");
        Objects.requireNonNull(content, "content");
    }

    /** The file's size in bytes. */
    int size() {
        return content.size();
    }

    /** Writes the file to {@code out} without copying it. */
    void writeTo(OutputStream out) throws IOException {
        content.writeTo(out);
    }
}
