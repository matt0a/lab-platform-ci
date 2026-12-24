package gy.gov.moh.nphrl.labplatform.imports.corpus;

import static gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples.h;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples.s;

import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile.Source;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples.Sample;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The synthetic files of the import corpus (plan section 5c, step S5.2, "SyntheticFiles"): for each of the eight
 * offered tests a template filled with synthetic rows; one file in the retired {@code dengue_ns1} layout; the kit-lot
 * file with a 20-digit kit lot as Excel saves it; the variants (an overlapping period, a re-saved file, a duplicate
 * within a file, a {@code DIFFERENT} row); and a wrong-profile layout with marker tokens in every column.
 *
 * <p>Every row here is written out. The header of a test is {@code accession_no}, then {@code <test>.<field>} for each
 * field of the form's importable projection in the form's order, then {@code <test>.released_at} (plan section 5c,
 * (a) and (b)). {@code SyntheticFilesTest} derives the same header from the form's schema itself and compares.
 */
public final class SyntheticFiles {

    public static final String HAEM_CHEM = "haem-chem";
    public static final String SEROLOGY = "serology";

    /** The eight tests offered for import (plan section 5c, (b): importable and not retired). */
    public static final List<String> OFFERED = List.of(
            "haemoglobin", "wbc", "glucose", "creatinine", "dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr");

    /** The retired test whose layout one file uses. */
    public static final String RETIRED = "dengue_ns1";

    /**
     * A test-only profile with one boolean field (plan section 5c, (c): no shipped form has a boolean field). Its form
     * would be {@code {"control_passed": {"type": "boolean"}}}, required; S5.5 makes the profile.
     */
    public static final String BOOLEAN_PROBE = "boolean_probe";

    /** The fields of each test's projection, in the form's order (between {@code accession_no} and the release). */
    static final Map<String, List<String>> FIELDS = fields();

    private SyntheticFiles() {}

    // ==== Headers and departments ====

    /** The template's header of {@code test}. */
    public static List<String> header(String test) {
        List<String> fields = FIELDS.get(test);
        if (fields == null) {
            throw new IllegalArgumentException("no layout for this test");
        }
        List<String> header = new ArrayList<>();
        header.add("accession_no");
        fields.forEach(field -> header.add(test + "." + field));
        header.add(test + ".released_at");
        return header;
    }

    /** The department whose test {@code test} is. */
    public static String department(String test) {
        return switch (test) {
            case "haemoglobin", "wbc", "glucose", "creatinine", BOOLEAN_PROBE -> HAEM_CHEM;
            default -> SEROLOGY;
        };
    }

    // ==== The files ====

    /** Every synthetic file, in a fixed order. */
    public static List<CorpusFile> all() {
        List<CorpusFile> files = new ArrayList<>();
        for (String test : OFFERED) {
            files.add(template(test));
        }
        files.add(written("retired/dengue_ns1.csv", RETIRED, CsvText.write(withHeader(RETIRED, retiredRows()))));
        files.add(written(
                "excel/kit-lot-20-digits.csv", "hiv_rapid", CsvText.write(withHeader("hiv_rapid", twentyDigitRows()))));
        files.add(written(
                "variant/glucose-overlapping.csv", "glucose", CsvText.write(withHeader("glucose", overlappingRows()))));
        files.add(written(
                "variant/glucose-resaved.csv",
                "glucose",
                CsvText.write(withHeader("glucose", templateRows("glucose")), ',', CsvText.LF, false, false)));
        files.add(written(
                "variant/glucose-duplicate-identity.csv",
                "glucose",
                CsvText.write(withHeader("glucose", duplicateRows()))));
        files.add(written(
                "variant/glucose-different-value.csv",
                "glucose",
                CsvText.write(withHeader("glucose", differentRows()))));
        files.add(written(
                "wrong-profile/hiv-rapid-layout-with-markers.csv",
                "dengue_igm",
                CsvText.write(withHeader("hiv_rapid", markerRows()))));
        return files;
    }

    /** The filled template of an offered test: written out, CRLF after every record, ASCII. */
    public static CorpusFile template(String test) {
        return written("template/" + test + ".csv", test, templateText(test));
    }

    /** The template's text (CRLF line endings, a line ending after the last record). */
    public static String templateText(String test) {
        return CsvText.write(withHeader(test, templateRows(test)));
    }

    /** The data rows of an offered test's template (no header). */
    public static List<List<String>> templateRows(String test) {
        return switch (test) {
            case "haemoglobin" -> haemChemRows("12.8", "14.6", "9.7", "16.2", "11.4");
            case "wbc" -> haemChemRows("6.4", "9.8", "3.1", "12.7", "7.5");
            case "glucose" -> haemChemRows("5.4", "6.8", "4.2", "11.9", "3.6");
            case "creatinine" -> haemChemRows("0.84", "1.12", "0.67", "2.35", "1.48");
            case "dengue_igm" ->
                List.of(
                        row(s(1), "POSITIVE", "1.245", "KL-261101", "2026-11-23 14:20"),
                        row(s(2), "NEGATIVE", "0.182", "KL-261101", "2026-11-23 14:25"),
                        row(s(3), "Negative", "0.097", "KL-261101", "2026-11-23 15:00"),
                        row(s(4), "POSITIVE", "2.310", "KL-261102", "2026-11-24 13:40"),
                        row(s(5), "NEGATIVE", "0.154", "KL-261102", "2026-11-24 14:10"));
            case "hiv_elisa" ->
                List.of(
                        row(s(1), "NEGATIVE", "0.121", "KL-261103", "2026-11-23 14:20"),
                        row(s(2), "NEGATIVE", "0.098", "KL-261103", "2026-11-23 14:25"),
                        row(s(3), "POSITIVE", "1.874", "KL-261103", "2026-11-23 15:00"),
                        row(s(4), "NEGATIVE", "0.143", "KL-261104", "2026-11-24 13:40"),
                        row(s(5), "Positive", "2.006", "KL-261104", "2026-11-24 14:10"));
            case "hiv_rapid" ->
                List.of(
                        row(s(1), "NEGATIVE", "KL-261105", "2026-11-23 14:20"),
                        row(s(2), "NEGATIVE", "KL-261105", "2026-11-23 14:25"),
                        row(s(3), "POSITIVE", "KL-261105", "2026-11-23 15:00"),
                        row(s(4), "NEGATIVE", "KL-261105", "2026-11-24 13:40"),
                        row(s(5), "NEGATIVE", "KL-261105", "2026-11-24 14:10"));
            case "syphilis_rpr" ->
                // The titre as its code (8), as its label (1:8), and a label Excel displays unchanged (1:16).
                List.of(
                        row(s(1), "REACTIVE", "8", "KL-261106", "2026-11-23 14:20"),
                        row(s(2), "REACTIVE", "1:8", "KL-261106", "2026-11-23 14:25"),
                        row(s(3), "REACTIVE", "1:16", "KL-261106", "2026-11-23 15:00"),
                        row(s(4), "NON_REACTIVE", "", "KL-261106", "2026-11-24 13:40"),
                        row(s(5), "Non-reactive", "", "KL-261106", "2026-11-24 14:10"));
            default -> throw new IllegalArgumentException("not an offered test");
        };
    }

    // ==== Rows ====

    /** The five Haematology / Chemistry template rows with these values (samples 1 to 5); one release has seconds. */
    private static List<List<String>> haemChemRows(String... values) {
        String[] released = {
            "2026-11-23 11:30", "2026-11-23 11:45", "2026-11-23 12:10", "2026-11-24 10:50:30", "2026-11-24 13:05"
        };
        List<List<String>> rows = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            rows.add(row(h(i + 1), values[i], released[i]));
        }
        return rows;
    }

    /** {@code dengue_ns1} v2: result, method, index value, kit lot, days since onset (samples 6 to 9). */
    private static List<List<String>> retiredRows() {
        return List.of(
                row(s(6), "POS", "ELISA", "3.42", "KL-261107", "4", "2026-11-24 15:30"),
                row(s(7), "NEG", "RDT", "", "KL-261108", "2", "2026-11-25 12:00"),
                row(s(8), "EQV", "ELISA", "1.05", "KL-261107", "", "2026-11-25 13:15"),
                row(s(9), "NEG", "ELISA", "0.38", "KL-261107", "6", "2026-11-26 11:40"));
    }

    /**
     * A 20-digit kit lot as Excel saves it from a General or Number cell: {@code 12345678901234567890} kept to 15
     * significant digits (Microsoft documents that it truncates), {@code 12345678901234500000}.
     */
    static final String TWENTY_DIGIT_KIT_LOT_AS_SAVED = "12345678901234500000";

    /** The kit lot as it was typed. */
    static final String TWENTY_DIGIT_KIT_LOT_AS_TYPED = "12345678901234567890";

    private static List<List<String>> twentyDigitRows() {
        return List.of(
                row(s(6), "NEGATIVE", TWENTY_DIGIT_KIT_LOT_AS_SAVED, "2026-11-24 15:30"),
                row(s(7), "POSITIVE", TWENTY_DIGIT_KIT_LOT_AS_SAVED, "2026-11-25 12:00"));
    }

    /** Samples 4 and 5 exactly as in the glucose template, then samples 6, 7 and 8 new. */
    private static List<List<String>> overlappingRows() {
        List<List<String>> template = templateRows("glucose");
        return List.of(
                template.get(3),
                template.get(4),
                row(h(6), "7.2", "2026-11-24 14:20"),
                row(h(7), "5.9", "2026-11-25 11:10"),
                row(h(8), "8.3", "2026-11-25 12:40"));
    }

    /** The glucose template's rows, then sample 2 a second time with another value. */
    private static List<List<String>> duplicateRows() {
        List<List<String>> rows = new ArrayList<>(templateRows("glucose"));
        rows.add(row(h(2), "6.9", "2026-11-23 11:45"));
        return rows;
    }

    /** Samples 1 to 3 as in the glucose template, except sample 3's value (4.5 for 4.2). */
    private static List<List<String>> differentRows() {
        List<List<String>> template = templateRows("glucose");
        return List.of(template.get(0), template.get(1), row(h(3), "4.5", "2026-11-23 12:10"));
    }

    /**
     * A marker token of plan section 5c, (k), in every cell; most conform to the kit-lot pattern, one does not
     * ({@code XNAME 0001}). The header is {@code hiv_rapid}'s, meant to be uploaded as {@code dengue_igm}.
     */
    private static List<List<String>> markerRows() {
        return List.of(
                List.of("XNAME-0001", "XADDR-0001", "XPHONE-0001", "XNOTE-0001"),
                List.of("XDOB-0001", "XDOCTOR-0001", "XSTAFF-0001", "90000001"),
                List.of("XNAME 0001", "XADDR-0002", "XPHONE-0002", "XDOB-0002"));
    }

    // ==== Helpers shared with HostileFiles ====

    /** A data row: the sample's accession number, then the cells. */
    static List<String> row(Sample sample, String... cells) {
        List<String> row = new ArrayList<>();
        row.add(sample.accessionNo());
        row.addAll(List.of(cells));
        return row;
    }

    /** The test's header, then the rows. */
    static List<List<String>> withHeader(String test, List<List<String>> rows) {
        List<List<String>> records = new ArrayList<>();
        records.add(header(test));
        records.addAll(rows);
        return records;
    }

    /** A written-out file whose text is ASCII (or UTF-8) in this source. */
    static CorpusFile written(String name, String test, String text) {
        return new CorpusFile(name, Source.WRITTEN_OUT, department(test), test, text.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, List<String>> fields() {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("haemoglobin", List.of("value"));
        fields.put("wbc", List.of("value"));
        fields.put("glucose", List.of("value"));
        fields.put("creatinine", List.of("value"));
        fields.put("dengue_igm", List.of("result", "od_value", "kit_lot"));
        fields.put("hiv_elisa", List.of("result", "od_value", "kit_lot"));
        fields.put("hiv_rapid", List.of("result", "kit_lot"));
        fields.put("syphilis_rpr", List.of("result", "titre", "kit_lot"));
        fields.put(RETIRED, List.of("result", "method", "index_value", "kit_lot", "days_since_onset"));
        fields.put(BOOLEAN_PROBE, List.of("control_passed"));
        return Map.copyOf(fields);
    }
}
