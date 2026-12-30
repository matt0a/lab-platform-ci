package gy.gov.moh.nphrl.labplatform.imports.corpus;

import static gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples.h;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples.s;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles.row;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles.templateRows;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles.templateText;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles.withHeader;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles.written;

import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile.Source;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.regex.Pattern;

/**
 * The hostile files of the import corpus (plan section 5c, step S5.2, "HostileFiles", with Erratum 1, item E18).
 * Hostile to the platform's CSV reader only: wrong bytes, wrong encodings, over-long records, too many rows, a body
 * over the limit, numbers out of bounds, formula-looking cells, what Excel does to a CSV file (one file for every row
 * of (c)'s table), the right-header marker files of (k), release times out of order, and the additions of E18. Nothing
 * here does anything when opened: a formula-looking cell is digits and {@code +} after its first character, never a
 * function or a link; the binary file is a few bytes shaped like the start of a ZIP archive, not an archive.
 *
 * <p>Small files are written out from rows; the large ones, and those whose point is a byte at a counted place, are
 * generated ({@link Source#GENERATED}) by the methods below, with the fixed seed {@link #SEED} where values vary.
 */
public final class HostileFiles {

    /** The seed of every generated value. */
    public static final long SEED = 0x5_2_2026_1222L;

    /** 64 KiB, the default record limit, in characters (plan section 5c, (c), Limits; Erratum 1, E5). */
    public static final int RECORD_LIMIT = 64 * 1024;

    /** 2 MiB, the over-long record (above the record limit's hard bound of 1 MiB). */
    public static final int TWO_MIB = 2 * 1024 * 1024;

    /** 6 MiB, the body above the 5 MiB default (and under the 10 MiB hard bound). */
    public static final int SIX_MIB = 6 * 1024 * 1024;

    /** One row more than the hard bound of data rows (20,000). */
    public static final int ROWS_OVER_THE_HARD_BOUND = 20_001;

    /** The data row after which the late bad byte stands (Erratum 1, E18: after the 1,000th data row). */
    public static final int ROWS_BEFORE_THE_LATE_BAD_BYTE = 1_000;

    /** 1 MiB, the record limit's hard bound, in characters. */
    public static final int ONE_MIB = 1024 * 1024;

    /** 5 MiB, the default body limit, in bytes. */
    public static final int FIVE_MIB = 5 * 1024 * 1024;

    /** The default limit of data rows. */
    public static final int ROWS_DEFAULT_LIMIT = 10_000;

    /** The hard bound of data rows. */
    public static final int ROWS_HARD_BOUND = 20_000;

    /** The default cell limit, in characters. */
    public static final int CELL_LIMIT = 1_000;

    /** The cell limit's hard bound, in characters. */
    public static final int CELL_HARD_BOUND = 32_767;

    /** The data rows of the 5 MiB bodies (under the default row limit, so only the size decides). */
    static final int ROWS_OF_THE_FIVE_MIB_BODIES = 9_000;

    /** The marker tokens of plan section 5c, (k), as they appear in the right-header files. */
    public static final String MARKER = "XNAME-0001";

    public static final String MARKER_WITH_A_SPACE = "XNAME 0001";

    /**
     * Every marker token of plan section 5c, (k), in the corpus's files: the seven families with a dash or a space and
     * four digits, and the digits-only {@code 90000001}. The one pattern the corpus's own checks and every scan for
     * markers use (privacy review of S5-U2, N5).
     */
    public static final Pattern MARKERS =
            Pattern.compile("X(NAME|ADDR|PHONE|NOTE|DOB|DOCTOR|STAFF)[- ][0-9]{4}|90000001");

    private HostileFiles() {}

    /** Every hostile file, in a fixed order. */
    public static List<CorpusFile> all() {
        List<CorpusFile> files = new ArrayList<>();
        // Bytes and encodings.
        files.add(generated("binary/zip-signature.csv", "glucose", zipShapedBytes()));
        files.add(generated("encoding/utf-16le.csv", "glucose", utf16le(templateText("glucose"))));
        files.add(generated("encoding/latin-1.csv", "glucose", latin1NonBreakingSpace()));
        files.add(generated("bytes/nul.csv", "glucose", nulInRowThree()));
        files.add(generated("encoding/bom.csv", "glucose", withBom(templateText("glucose"))));
        files.add(generated("encoding/late-bad-byte.csv", "glucose", lateBadByte()));
        files.add(generated("encoding/truncated-end.csv", "glucose", truncatedEnd()));
        // Sizes.
        files.add(generated("size/record-2mib.csv", "glucose", ascii(headerLine("glucose") + longRecord(TWO_MIB))));
        files.add(generated(
                "size/record-64kib.csv",
                "glucose",
                ascii(headerLine("glucose") + longRecord(RECORD_LIMIT) + shortRecordAfterTheLongOne())));
        files.add(generated(
                "size/record-64kib-plus-one.csv",
                "glucose",
                ascii(headerLine("glucose") + longRecord(RECORD_LIMIT + 1) + shortRecordAfterTheLongOne())));
        files.add(generated(
                "size/rows-20001.csv",
                "glucose",
                ascii(CsvText.write(withHeader("glucose", manyRows(ROWS_OVER_THE_HARD_BOUND, SEED))))));
        files.add(generated("size/body-6mib.csv", "glucose", sixMiBBody()));
        // The limits table of (c), each limit exactly and one over (code review of S5-U1, round 1, finding 2).
        files.add(generated("size/body-5mib.csv", "glucose", bodyOfExactly(FIVE_MIB)));
        files.add(generated("size/body-5mib-plus-one.csv", "glucose", bodyOfExactly(FIVE_MIB + 1)));
        files.add(generated(
                "size/rows-10000.csv",
                "glucose",
                ascii(CsvText.write(withHeader("glucose", manyRows(ROWS_DEFAULT_LIMIT, SEED))))));
        files.add(generated(
                "size/rows-10001.csv",
                "glucose",
                ascii(CsvText.write(withHeader("glucose", manyRows(ROWS_DEFAULT_LIMIT + 1, SEED))))));
        files.add(generated(
                "size/rows-20000.csv",
                "glucose",
                ascii(CsvText.write(withHeader("glucose", manyRows(ROWS_HARD_BOUND, SEED))))));
        files.add(generated("size/record-1mib.csv", "glucose", ascii(headerLine("glucose") + longRecord(ONE_MIB))));
        files.add(generated(
                "size/record-1mib-plus-one.csv", "glucose", ascii(headerLine("glucose") + longRecord(ONE_MIB + 1))));
        files.add(generated(
                "size/empty-cells-to-64kib.csv", "glucose", ascii(headerLine("glucose") + emptyCellsTo(RECORD_LIMIT))));
        files.add(generated(
                "size/empty-cells-to-64kib-plus-one.csv",
                "glucose",
                ascii(headerLine("glucose") + emptyCellsTo(RECORD_LIMIT + 1))));
        files.add(generated("cell/cell-1000.csv", "glucose", ascii(cellOfLength(CELL_LIMIT))));
        files.add(generated("cell/cell-1001.csv", "glucose", ascii(cellOfLength(CELL_LIMIT + 1))));
        files.add(generated("cell/cell-32767.csv", "glucose", ascii(cellOfLength(CELL_HARD_BOUND))));
        files.add(generated("cell/cell-32768.csv", "glucose", ascii(cellOfLength(CELL_HARD_BOUND + 1))));
        // The cell limit on header cells and its siblings (code review of S5-U1, round 2).
        files.add(generated(
                "header/cell-1000.csv", "glucose", ascii(paddedHeader(CELL_LIMIT, "accession_no") + templateBody())));
        files.add(generated(
                "header/cell-1001.csv",
                "glucose",
                ascii(paddedHeader(CELL_LIMIT + 1, "accession_no") + templateBody())));
        files.add(generated(
                "header/cell-1001-wrong-name.csv",
                "glucose",
                ascii(paddedHeader(CELL_LIMIT + 1, "accession_value") + templateBody())));
        files.add(generated(
                "header/cell-1001-record-over-64kib.csv",
                "glucose",
                ascii(paddedHeaderRecord(CELL_LIMIT + 1, RECORD_LIMIT + 1) + templateBody())));
        files.add(generated(
                "header/trailing-spaces-1000.csv",
                "glucose",
                ascii(trailingSpacesHeader(CELL_LIMIT) + templateBody())));
        files.add(generated(
                "header/trailing-spaces-1001.csv",
                "glucose",
                ascii(trailingSpacesHeader(CELL_LIMIT + 1) + templateBody())));
        files.add(generated(
                "header/bom-first-cell-1000.csv",
                "glucose",
                withBom(paddedHeader(CELL_LIMIT, "accession_no") + templateBody())));
        files.add(generated("cell/beyond-1000.csv", "glucose", ascii(beyondTheLastColumn(CELL_LIMIT))));
        files.add(generated("cell/beyond-1001.csv", "glucose", ascii(beyondTheLastColumn(CELL_LIMIT + 1))));
        files.add(generated("cell/quoted-1000.csv", "glucose", ascii(quotedValue(CsvText.repeat('7', CELL_LIMIT)))));
        files.add(
                generated("cell/quoted-1001.csv", "glucose", ascii(quotedValue(CsvText.repeat('7', CELL_LIMIT + 1)))));
        files.add(generated(
                "cell/quoted-doubled-1000.csv",
                "glucose",
                ascii(quotedValue(CsvText.repeat('7', CELL_LIMIT - 1) + "\""))));
        files.add(generated("row/spaces-only.csv", "glucose", ascii(afterRowOne("  ,  ,  "))));
        files.add(generated(
                "row/spaces-only-cell-1001.csv",
                "glucose",
                ascii(afterRowOne(CsvText.repeat(' ', CELL_LIMIT + 1) + ", , "))));
        files.add(generated(
                "row/only-cell-1001.csv",
                "glucose",
                ascii(headerLine("glucose")
                        + CsvText.write(List.of(List.of("", CsvText.repeat('7', CELL_LIMIT + 1), "")))
                        + shortRecordAfterTheLongOne())));
        // The unit of a length: UTF-16 code units (decision D269; code review of S5-U1, round 3). Each file holds one
        // character outside the basic plane (2 units, 1 code point, 4 bytes in UTF-8) at the limit or one unit over.
        files.add(generated(
                "cell/supplementary-1000-units.csv",
                "glucose",
                utf8(headerLine("glucose")
                        + CsvText.write(List.of(
                                row(h(1), CsvText.repeat('7', CELL_LIMIT - 2) + SUPPLEMENTARY, "2026-11-23 11:30")))
                        + shortRecordAfterTheLongOne())));
        files.add(generated(
                "cell/supplementary-1001-units.csv",
                "glucose",
                utf8(headerLine("glucose")
                        + CsvText.write(List.of(
                                row(h(1), CsvText.repeat('7', CELL_LIMIT - 1) + SUPPLEMENTARY, "2026-11-23 11:30")))
                        + shortRecordAfterTheLongOne())));
        files.add(generated(
                "header/supplementary-1000-units.csv",
                "glucose",
                utf8(paddedHeader(CELL_LIMIT, SUPPLEMENTARY + "accession_no") + templateBody())));
        files.add(generated(
                "header/supplementary-1001-units.csv",
                "glucose",
                utf8(paddedHeader(CELL_LIMIT + 1, SUPPLEMENTARY + "accession_no") + templateBody())));
        files.add(generated(
                "size/supplementary-record-64kib.csv",
                "glucose",
                utf8(headerLine("glucose") + supplementaryRecord(RECORD_LIMIT))));
        files.add(generated(
                "size/supplementary-record-64kib-plus-one.csv",
                "glucose",
                utf8(headerLine("glucose") + supplementaryRecord(RECORD_LIMIT + 1))));
        // Headers (E18).
        files.add(written(
                "header/duplicate-name.csv",
                "glucose",
                CsvText.write(List.of(
                        List.of("accession_no", "glucose.value", "glucose.value", "glucose.released_at"),
                        row(h(1), "5.4", "5.4", "2026-11-23 11:30"),
                        row(h(2), "6.8", "6.8", "2026-11-23 11:45")))));
        files.add(written(
                "header/empty-name.csv",
                "glucose",
                CsvText.write(List.of(
                        List.of("accession_no", "", "glucose.value", "glucose.released_at"),
                        row(h(1), "", "5.4", "2026-11-23 11:30"),
                        row(h(2), "", "6.8", "2026-11-23 11:45")))));
        // A blank first record, then the glucose template (DEFERRED 88; Erratum 2, E53): approved (a), "a blank header
        // row" refuses the file, whatever follows it.
        files.add(written("header/blank-first-record.csv", "glucose", "\r\n" + SyntheticFiles.templateText("glucose")));
        // Numbers and formula-looking cells.
        files.add(written("numbers/out-of-bounds.csv", "glucose", CsvText.write(withHeader("glucose", outOfBounds()))));
        files.add(written(
                "formula/leading-signs.csv", "dengue_igm", CsvText.write(withHeader("dengue_igm", leadingSigns()))));
        // What Excel does: one file for every row of (c)'s table.
        files.addAll(excelFiles());
        // The right-header marker files of (k), and the kit lot -AB1 for S5.17a's export check.
        files.addAll(markerFiles());
        // Release times: missing, before receipt, in the future.
        files.add(written(
                "released-at/problems.csv",
                "glucose",
                CsvText.write(withHeader(
                        "glucose",
                        List.of(
                                row(h(1), "5.4", ""),
                                row(h(2), "6.8", "2026-11-23 08:00"),
                                row(h(3), "4.2", "2099-01-04 10:30"))))));
        return files;
    }

    // ==== What Excel does ====

    /** The release times the regional-date files rewrite (the plan's example first). */
    static final String[] REGIONAL_ISO = {"2027-01-04 10:30", "2027-01-04 15:45", "2027-01-05 09:05"};

    static final String[] REGIONAL_US = {"1/4/2027 10:30", "1/4/2027 15:45", "1/5/2027 9:05"};

    static final String[] REGIONAL_DAY_FIRST = {"04/01/2027 10:30", "04/01/2027 15:45", "05/01/2027 09:05"};

    static final String[] REGIONAL_MONTH_NAME = {"04-Jan-27 10:30", "04-Jan-27 15:45", "05-Jan-27 09:05"};

    private static List<CorpusFile> excelFiles() {
        List<CorpusFile> files = new ArrayList<>();
        files.add(written(
                "excel/semicolon.csv",
                "glucose",
                CsvText.write(withHeader("glucose", templateRows("glucose")), ';', CsvText.CRLF, true, false)));
        files.add(new CorpusFile(
                "excel/code-page-ascii.csv",
                Source.WRITTEN_OUT,
                SyntheticFiles.SEROLOGY,
                "hiv_elisa",
                templateText("hiv_elisa").getBytes(Charset.forName("windows-1252"))));
        files.add(generated("excel/code-page-non-ascii.csv", "dengue_igm", codePageEnDash()));
        files.add(written("excel/date-us.csv", "glucose", regionalDates(REGIONAL_US)));
        files.add(written("excel/date-day-first.csv", "glucose", regionalDates(REGIONAL_DAY_FIRST)));
        files.add(written("excel/date-month-name.csv", "glucose", regionalDates(REGIONAL_MONTH_NAME)));
        files.add(written(
                "excel/date-without-time.csv",
                "glucose",
                CsvText.write(withHeader(
                        "glucose",
                        List.of(
                                row(h(1), "5.4", "2026-11-23"),
                                row(h(2), "6.8", "2026-11-23"),
                                row(h(3), "4.2", "2026-11-23"))))));
        files.add(written(
                "excel/titre-as-time.csv",
                "syphilis_rpr",
                CsvText.write(withHeader(
                        "syphilis_rpr",
                        List.of(
                                row(s(1), "REACTIVE", "1:08", "KL-261106", "2026-11-23 14:20"),
                                row(s(2), "REACTIVE", "01:08:00", "KL-261106", "2026-11-23 14:25"))))));
        files.add(written(
                "excel/titre-as-fraction.csv",
                "syphilis_rpr",
                CsvText.write(withHeader(
                        "syphilis_rpr", List.of(row(s(1), "REACTIVE", "0.0472", "KL-261106", "2026-11-23 14:20"))))));
        files.add(written(
                "excel/scientific-kit-lot.csv",
                "dengue_igm",
                CsvText.write(withHeader(
                        "dengue_igm", List.of(row(s(1), "POSITIVE", "1.245", "1.23457E+11", "2026-11-23 14:20"))))));
        files.add(written(
                "excel/scientific-number.csv",
                "glucose",
                CsvText.write(withHeader("glucose", List.of(row(h(1), "1E-05", "2026-11-23 11:30"))))));
        files.add(written(
                "excel/booleans.csv",
                SyntheticFiles.BOOLEAN_PROBE,
                CsvText.write(withHeader(
                        SyntheticFiles.BOOLEAN_PROBE,
                        List.of(
                                row(h(1), "TRUE", "2026-11-23 11:30"),
                                row(h(2), "FALSE", "2026-11-23 11:45"),
                                row(h(3), "true", "2026-11-23 12:10"),
                                row(h(4), "false", "2026-11-24 10:50"),
                                row(h(5), "YES", "2026-11-24 13:05"))))));
        files.add(written(
                "excel/code-as-date.csv",
                "dengue_igm",
                CsvText.write(withHeader(
                        "dengue_igm", List.of(row(s(1), "POSITIVE", "1.245", "12-Mar", "2026-11-23 14:20"))))));
        files.add(written(
                "excel/thousands-separator.csv",
                "glucose",
                CsvText.write(withHeader("glucose", List.of(row(h(1), "1,234", "2026-11-23 11:30"))))));
        files.add(written("excel/trailing-empty.csv", "glucose", trailingEmpty()));
        files.add(written(
                "excel/leading-zeros-dropped.csv",
                "dengue_igm",
                CsvText.write(
                        withHeader("dengue_igm", List.of(row(s(1), "POSITIVE", "1.245", "123", "2026-11-23 14:20"))))));
        files.add(written(
                "excel/rounded-decimals.csv",
                "dengue_igm",
                CsvText.write(withHeader(
                        "dengue_igm", List.of(row(s(1), "POSITIVE", "0.5", "KL-261101", "2026-11-23 14:20"))))));
        files.add(written(
                "excel/quoted-comma.csv",
                "dengue_igm",
                CsvText.write(
                        withHeader(
                                "dengue_igm",
                                List.of(
                                        row(s(1), "POSITIVE", "1.245", "KL-261101", "2026-11-23 14:20"),
                                        row(s(2), "NEGATIVE", "0.182", "KL-2611,B", "2026-11-23 14:25"))),
                        ',',
                        CsvText.CRLF,
                        true,
                        true)));
        return files;
    }

    /** The glucose rows of samples 1 to 3 with the release times written in a regional form. */
    private static String regionalDates(String[] released) {
        return CsvText.write(withHeader(
                "glucose",
                List.of(row(h(1), "5.4", released[0]), row(h(2), "6.8", released[1]), row(h(3), "4.2", released[2]))));
    }

    /**
     * The glucose template as Excel saves cells touched beyond the table: every record five cells wide (two empty
     * trailing cells), then two wholly empty rows.
     */
    private static String trailingEmpty() {
        List<List<String>> records = new ArrayList<>();
        for (List<String> record : withHeader("glucose", templateRows("glucose"))) {
            List<String> wide = new ArrayList<>(record);
            wide.add("");
            wide.add("");
            records.add(wide);
        }
        records.add(List.of("", "", "", "", ""));
        records.add(List.of("", "", "", "", ""));
        return CsvText.write(records);
    }

    // ==== Numbers and formula-looking cells ====

    /**
     * Glucose values, each past one bound: the form's maximum (60.0) and minimum (0.5); and the request body's number
     * bounds of deferred item 51 ({@code JsonRequestReader}): 121 characters (with leading zeros, so its value, scale
     * and digits are within bounds), a scale of 51, and 31 digits before the point (also above the form's maximum).
     */
    private static List<List<String>> outOfBounds() {
        return List.of(
                row(h(1), "60.1", "2026-11-23 11:30"),
                row(h(2), "0.4", "2026-11-23 11:45"),
                row(h(3), CsvText.repeat('0', 118) + "5.4", "2026-11-23 12:10"),
                row(h(4), "5." + CsvText.repeat('0', 50) + "1", "2026-11-24 10:50"),
                row(h(5), "1" + CsvText.repeat('0', 30), "2026-11-24 13:05"));
    }

    /** Cells beginning with {@code =}, {@code +}, {@code @} and {@code -}: inert digits and {@code +} after the sign. */
    private static List<List<String>> leadingSigns() {
        return List.of(
                row(s(1), "POSITIVE", "1.245", "=1+1", "2026-11-23 14:20"),
                row(s(2), "NEGATIVE", "0.182", "+1+1", "2026-11-23 14:25"),
                row(s(3), "NEGATIVE", "0.097", "@1+1", "2026-11-23 15:00"),
                row(s(4), "POSITIVE", "2.310", "-1+1", "2026-11-24 13:40"),
                row(s(5), "NEGATIVE", "=1+1", "KL-261102", "2026-11-24 14:10"));
    }

    // ==== The right-header marker files of (k) ====

    private static List<CorpusFile> markerFiles() {
        return List.of(
                written(
                        "marker/number-and-released-at.csv",
                        "glucose",
                        CsvText.write(withHeader(
                                "glucose",
                                List.of(
                                        row(h(1), MARKER, MARKER_WITH_A_SPACE),
                                        row(h(2), MARKER_WITH_A_SPACE, MARKER))))),
                written(
                        "marker/kit-lot-not-conforming.csv",
                        "dengue_igm",
                        CsvText.write(withHeader(
                                "dengue_igm",
                                List.of(row(s(1), "POSITIVE", "1.245", MARKER_WITH_A_SPACE, "2026-11-23 14:20"))))),
                written(
                        "marker/accession-malformed.csv",
                        "glucose",
                        CsvText.write(withHeader("glucose", List.of(List.of(MARKER, "5.4", "2026-11-23 11:30"))))),
                written(
                        "marker/cell-beyond-last-column.csv",
                        "glucose",
                        CsvText.write(withHeader("glucose", List.of(row(h(1), "5.4", "2026-11-23 11:30", MARKER))))),
                written(
                        "marker/kit-lot-dash.csv",
                        "dengue_igm",
                        CsvText.write(withHeader(
                                "dengue_igm", List.of(row(s(1), "POSITIVE", "1.245", "-AB1", "2026-11-23 14:20"))))));
    }

    // ==== Generated bytes ====

    /**
     * 4,096 bytes shaped like the start of a ZIP archive (an XLSX file is one): the local-file signature
     * {@code 50 4B 03 04}, version, flags and method, then C0 controls (NUL among them) alternating with bytes from
     * {@code 0x80} to {@code 0x9F}, which are never valid UTF-8 and never a letter. Not an archive.
     */
    static byte[] zipShapedBytes() {
        byte[] head = {0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x08, 0x00};
        byte[] bytes = new byte[4096];
        System.arraycopy(head, 0, bytes, 0, head.length);
        for (int i = head.length; i < bytes.length; i++) {
            int step = (i / 2) % 0x20;
            bytes[i] = (byte) (i % 2 == 0 ? step : 0x80 + step);
        }
        return bytes;
    }

    /** The text in UTF-16LE with its byte order mark {@code FF FE}. */
    static byte[] utf16le(String text) {
        byte[] body = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[body.length + 2];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xFE;
        System.arraycopy(body, 0, bytes, 2, body.length);
        return bytes;
    }

    /** The glucose template with one Latin-1 no-break space ({@code A0}) after data row 2's value. */
    static byte[] latin1NonBreakingSpace() {
        String text = templateText("glucose");
        int at = text.indexOf(",6.8,") + ",6.8".length();
        return concat(ascii(text.substring(0, at)), new byte[] {(byte) 0xA0}, ascii(text.substring(at)));
    }

    /** The glucose template with one NUL byte inside data row 3's value ({@code 4.} NUL {@code 2}). */
    static byte[] nulInRowThree() {
        String text = templateText("glucose");
        int at = text.indexOf(",4.2,") + ",4.".length();
        return concat(ascii(text.substring(0, at)), new byte[] {0x00}, ascii(text.substring(at)));
    }

    /** The UTF-8 byte order mark, then the text in UTF-8. */
    static byte[] withBom(String text) {
        return concat(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The dengue IgM template with data row 1's kit lot written with the Windows code page's en dash ({@code 96}):
     * {@code KL} en dash {@code 261101}.
     */
    static byte[] codePageEnDash() {
        String text = templateText("dengue_igm");
        int at = text.indexOf("KL-261101");
        return concat(
                ascii(text.substring(0, at) + "KL"),
                new byte[] {(byte) 0x96},
                ascii(text.substring(at + "KL-".length())));
    }

    /**
     * The glucose header and 1,006 generated rows, with one byte {@code FF} put before data row 1,001's value: the
     * only bad byte comes after the 1,000th data row.
     */
    static byte[] lateBadByte() {
        String text = CsvText.write(withHeader("glucose", manyRows(ROWS_BEFORE_THE_LATE_BAD_BYTE + 6, SEED + 1)));
        int rowStart = 0;
        for (int record = 0; record <= ROWS_BEFORE_THE_LATE_BAD_BYTE; record++) {
            rowStart = text.indexOf(CsvText.CRLF, rowStart) + CsvText.CRLF.length();
        }
        int valueStart = text.indexOf(',', rowStart) + 1;
        return concat(
                ascii(text.substring(0, valueStart)), new byte[] {(byte) 0xFF}, ascii(text.substring(valueStart)));
    }

    /** The glucose template, then the first two bytes of a three-byte sequence ({@code E2 82}, of the euro sign). */
    static byte[] truncatedEnd() {
        return concat(ascii(templateText("glucose")), new byte[] {(byte) 0xE2, (byte) 0x82});
    }

    /**
     * Exactly {@link #SIX_MIB} bytes: the glucose header and generated rows, the last row's value padded with zeros
     * after its point so that the file ends with a full row at the exact size.
     */
    static byte[] sixMiBBody() {
        StringBuilder text = new StringBuilder(headerLine("glucose"));
        SplittableRandom random = new SplittableRandom(SEED + 2);
        int index = 0;
        while (SIX_MIB - text.length() > 200) {
            text.append(CsvText.write(List.of(generatedRow(index++, random))));
        }
        String head = "NPHRL-261101-0001,5.";
        String tail = ",2026-11-01 14:00" + CsvText.CRLF;
        int zeros = SIX_MIB - text.length() - head.length() - tail.length();
        text.append(head).append(CsvText.repeat('0', zeros)).append(tail);
        return ascii(text.toString());
    }

    /**
     * {@code count} glucose rows with unique, well-formed accession numbers of days 1 to 3 November 2026 (9,999 a
     * day), values from 3.0 to 9.9 drawn with {@code seed}, released at 14:00 on the day. The samples are not in
     * {@link CorpusSamples}: these files are refused before any row is looked up.
     */
    static List<List<String>> manyRows(int count, long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        List<List<String>> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(generatedRow(i, random));
        }
        return rows;
    }

    private static List<String> generatedRow(int index, SplittableRandom random) {
        String day = CsvText.zeroPadded(1 + (index / 9_999) % 28, 2);
        String number = CsvText.zeroPadded(1 + index % 9_999, 4);
        String value = BigDecimal.valueOf(30 + random.nextInt(70), 1).toPlainString();
        return List.of("NPHRL-2611" + day + "-" + number, value, "2026-11-" + day + " 14:00");
    }

    /**
     * One record of exactly {@code length} characters as Erratum 1, E5, counts them (its CRLF included): an accession
     * number, then cells of at most 1,000 digits {@code 7}, so that no cell is over the cell limit and only the record's
     * length decides.
     */
    static String longRecord(int length) {
        StringBuilder record = new StringBuilder("NPHRL-261123-0101");
        int remaining = length - CsvText.CRLF.length() - record.length();
        while (remaining > 1_001) {
            record.append(',').append(CsvText.repeat('7', 1_000));
            remaining -= 1_001;
        }
        if (remaining > 0) {
            record.append(',').append(CsvText.repeat('7', remaining - 1));
        }
        return record.append(CsvText.CRLF).toString();
    }

    /**
     * Exactly {@code size} bytes: the glucose header and {@link #ROWS_OF_THE_FIVE_MIB_BODIES} generated rows, each
     * widened by one extra cell of digits {@code 7} (the first rows one character wider, to take the remainder), so
     * that every record stays far under 64 KiB, every cell under 1,000 characters and the rows under the default row
     * limit: of the file-wide limits, only the size is reached.
     */
    static byte[] bodyOfExactly(int size) {
        String header = headerLine("glucose");
        List<List<String>> rows = manyRows(ROWS_OF_THE_FIVE_MIB_BODIES, SEED + 3);
        int total = size - header.length();
        int width = total / rows.size();
        int remainder = total % rows.size();
        StringBuilder text = new StringBuilder(header);
        for (int i = 0; i < rows.size(); i++) {
            String row = CsvText.write(List.of(rows.get(i)), ',', CsvText.CRLF, false, false);
            int rowWidth = width + (i < remainder ? 1 : 0);
            int padding = rowWidth - row.length() - 1 - CsvText.CRLF.length();
            text.append(row).append(',').append(CsvText.repeat('7', padding)).append(CsvText.CRLF);
        }
        return ascii(text.toString());
    }

    /**
     * The glucose template's first row followed by empty cells, so that the record is exactly {@code length}
     * characters as E5 counts them (its CRLF included).
     */
    static String emptyCellsTo(int length) {
        String row = CsvText.write(List.of(templateRows("glucose").get(0)), ',', CsvText.CRLF, false, false);
        return row + CsvText.repeat(',', length - row.length() - CsvText.CRLF.length()) + CsvText.CRLF;
    }

    /**
     * The glucose header, a row of sample 1 whose value is {@code length} digits {@code 7} (its record far under
     * 64 KiB), and the template's valid second row.
     */
    static String cellOfLength(int length) {
        return headerLine("glucose")
                + CsvText.write(List.of(row(h(1), CsvText.repeat('7', length), "2026-11-23 11:30")))
                + shortRecordAfterTheLongOne();
    }

    /** One character outside the basic plane, U+1F600, built from its code point (2 UTF-16 units, 4 UTF-8 bytes). */
    static final String SUPPLEMENTARY = new String(Character.toChars(0x1F600));

    /**
     * The glucose template's first row, empty cells, and a last cell holding {@link #SUPPLEMENTARY}: a record of exactly
     * {@code length} UTF-16 units as E5 counts them (its CRLF included), one code point fewer.
     */
    static String supplementaryRecord(int length) {
        String row = CsvText.write(List.of(templateRows("glucose").get(0)), ',', CsvText.CRLF, false, false);
        int commas = length - row.length() - SUPPLEMENTARY.length() - CsvText.CRLF.length();
        return row + CsvText.repeat(',', commas) + SUPPLEMENTARY + CsvText.CRLF;
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** The glucose template's five rows, each with its CRLF. */
    private static String templateBody() {
        return CsvText.write(templateRows("glucose"));
    }

    /** The glucose header whose first cell is {@code name} after spaces, the cell {@code width} characters in all. */
    static String paddedHeader(int width, String name) {
        return CsvText.repeat(' ', width - name.length()) + name + ",glucose.value,glucose.released_at" + CsvText.CRLF;
    }

    /**
     * The glucose header whose first cell is {@code accession_no} after spaces ({@code width} characters), widened with
     * empty cells to a record of exactly {@code length} characters (E5).
     */
    static String paddedHeaderRecord(int width, int length) {
        String header = paddedHeader(width, "accession_no");
        String withoutEnding = header.substring(0, header.length() - CsvText.CRLF.length());
        return withoutEnding + CsvText.repeat(',', length - header.length()) + CsvText.CRLF;
    }

    /** The glucose header with one more cell of {@code spaces} spaces after its last column. */
    static String trailingSpacesHeader(int spaces) {
        return "accession_no,glucose.value,glucose.released_at," + CsvText.repeat(' ', spaces) + CsvText.CRLF;
    }

    /** A valid row of sample 1 with one more cell of {@code length} digits {@code 7}, then the template's row 2. */
    static String beyondTheLastColumn(int length) {
        return headerLine("glucose")
                + CsvText.write(List.of(row(h(1), "5.4", "2026-11-23 11:30", CsvText.repeat('7', length))))
                + shortRecordAfterTheLongOne();
    }

    /**
     * Sample 1's row with its value written in quotes, the content {@code content} (a quote inside doubled), then the
     * template's row 2.
     */
    static String quotedValue(String content) {
        return headerLine("glucose")
                + h(1).accessionNo() + ",\"" + content.replace("\"", "\"\"") + "\",2026-11-23 11:30" + CsvText.CRLF
                + shortRecordAfterTheLongOne();
    }

    /** The glucose header, the template's first row, then the record {@code record} written as it stands. */
    static String afterRowOne(String record) {
        return headerLine("glucose")
                + CsvText.write(List.of(templateRows("glucose").get(0)))
                + record
                + CsvText.CRLF;
    }

    /** A valid glucose row (sample 2 of the template), after the long record. */
    private static String shortRecordAfterTheLongOne() {
        return CsvText.write(List.of(templateRows("glucose").get(1)));
    }

    // ==== Helpers ====

    /** The test's header record with its CRLF. */
    static String headerLine(String test) {
        return CsvText.write(List.of(SyntheticFiles.header(test)));
    }

    static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static CorpusFile generated(String name, String test, byte[] bytes) {
        return new CorpusFile(name, Source.GENERATED, SyntheticFiles.department(test), test, bytes);
    }
}
