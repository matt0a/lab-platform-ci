package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.OutputStream;
import org.springframework.stereotype.Component;

/** Opens the culture file writer of a format (plan S3b.12); a bean, so tests can hold or fail an export mid-way. */
@Component
class CultureWriters {

    /** A new culture writer of {@code format} that writes to {@code out}; the caller closes it. */
    CultureFileWriter open(ExportFormat format, OutputStream out) {
        return switch (format) {
            case CSV -> new CultureCsvWriter(out);
            case XLSX -> new CultureXlsxWriter(out);
        };
    }
}
