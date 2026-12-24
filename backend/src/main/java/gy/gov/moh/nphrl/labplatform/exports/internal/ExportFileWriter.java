package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.IOException;

/**
 * Writes one export file to an output stream: the heading, then every row in order, then the summary (plan S3.1). A
 * writer is used once; {@link #close()} releases everything it holds (temporary files included) whether or not the
 * file was finished.
 */
interface ExportFileWriter extends AutoCloseable {

    /** Starts the file: headers and anything that does not depend on the rows. */
    void begin(ExportSummary.Heading heading) throws IOException;

    /** Writes one data row. */
    void row(ExportRow row) throws IOException;

    /** Writes the summary (where the format has one) and completes the file on the output stream. */
    void finish(ExportSummary summary) throws IOException;

    @Override
    void close() throws IOException;
}
