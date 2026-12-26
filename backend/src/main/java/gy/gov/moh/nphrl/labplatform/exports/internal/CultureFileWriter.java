package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.IOException;

/**
 * Writes one Microbiology culture export file to an output stream (plan S3b.12): the heading, then every row in order,
 * then the summary (where the format has one). The S3.1 results writers ({@link ExportFileWriter}) are separate and
 * unchanged. A writer is used once; {@link #close()} releases everything it holds (temporary files included) whether or
 * not the file was finished.
 */
interface CultureFileWriter extends AutoCloseable {

    /** Starts the file: headers and anything that does not depend on the rows. */
    void begin(CultureExportSummary.Heading heading) throws IOException;

    /** Writes one data row. */
    void row(CultureExportRow row) throws IOException;

    /** Writes the summary (where the format has one) and completes the file on the output stream. */
    void finish(CultureExportSummary summary) throws IOException;

    @Override
    void close() throws IOException;
}
