package gy.gov.moh.nphrl.labplatform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;

/**
 * Planted violations of {@code CsvReaderRulesTest} (main-application plan S5.5, E19), outside the scanned
 * {@code imports} packages so that the real scan stays clean. Never called.
 */
public final class CsvReaderRuleFixtures {

    private CsvReaderRuleFixtures() {}

    /** Wrong: Commons CSV's header settings, its row limit and its header accessor. */
    public static final class HeaderSetter {
        List<String> read(Reader reader) throws IOException {
            CSVFormat format = CSVFormat.RFC4180
                    .builder()
                    .setHeader()
                    .setSkipHeaderRecord(true)
                    .setMaxRows(20_000)
                    .get();
            try (CSVParser parser = format.parse(reader)) {
                return parser.getHeaderNames();
            }
        }
    }

    /** Wrong (Erratum 2, E55): two whole copies of the decoded text, as the first reader made them. */
    public static final class TextCopier {
        String copy(java.nio.CharBuffer decoded) {
            return decoded.toString().substring(1);
        }
    }

    /** Wrong: a streaming decode through an {@code InputStreamReader}, which can fail after rows were handed out. */
    public static final class StreamingDecoder {
        Reader open(byte[] bytes) {
            return new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder());
        }
    }
}
