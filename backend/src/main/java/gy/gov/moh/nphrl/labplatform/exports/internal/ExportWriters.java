package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.OutputStream;
import org.springframework.stereotype.Component;

/** Opens the file writer of a format (plan S3.1). */
@Component
class ExportWriters {

    /** A new writer of {@code format} that writes to {@code out}; the caller closes it. */
    ExportFileWriter open(ExportFormat format, OutputStream out) {
        return switch (format) {
            case CSV -> new CsvExportWriter(out);
            case XLSX -> new XlsxExportWriter(out);
        };
    }
}
