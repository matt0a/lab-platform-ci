package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.internal.TestImportProfiles;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.HostileFiles;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import gy.gov.moh.nphrl.labplatform.imports.internal.CsvRowSource.Limits;
import gy.gov.moh.nphrl.labplatform.imports.internal.CsvRowSource.Result;
import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import java.math.BigDecimal;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The CSV reader (main-application plan 5c (a), (c), S5.5, with Erratum 1's E5, E6, E7 and E19), without a database:
 * every file of S5.2's corpus, every row of (c)'s Excel table by name, the exact record lengths, the allocation guard,
 * the row limit, the deadline and the log.
 *
 * <p>Every corpus file is read against its test's profile (the shipped profile, a profile made by the loader's rule from
 * the retired {@code dengue_ns1}'s form, or the test-only {@code boolean_probe}), and its outcome is compared with the
 * corpus's own, independent checks ({@link CorpusChecks#problems}), restricted to what the reader decides: the bytes,
 * the header and the cell grammars; the problems of the row validation (S5.7: the accession number, the sample, the
 * enum values, the number bounds, the form's rules, the release time against receipt, duplicates) are not the reader's.
 * Every behaviour of (c)'s Excel table is Excel's default when a CSV file is opened directly (plan 5c (c), round 4
 * finding 6); the corpus builds the bytes such an open-and-save writes.
 */
@ExtendWith(OutputCaptureExtension.class)
class CsvRowSourceTest {

    /** The record limit of (c): 64 KiB = 65,536 characters. */
    private static final int LIMIT = 65_536;

    /** The limits with the hard row bound, so that the row limit is the reader's 20,000 (E19, F11). */
    private static final Limits HARD_ROWS = new Limits(Limits.MAX_ROWS, 1_000, LIMIT);

    private static final Map<String, ImportProfile> PROFILES = new HashMap<>();

    // ==== every corpus file, against the corpus's own checks ====

    static Stream<CorpusFile> corpus() {
        return Stream.concat(SyntheticFiles.all().stream(), HostileFiles.all().stream());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("corpus")
    void everyCorpusFileIsReadAsTheCorpussIndependentChecksSay(CorpusFile file) {
        Read read = read(file, Limits.DEFAULTS);

        Expected expected = expected(file);
        assertThat(read.result().refusal()).as("refusal of %s", file.name()).isEqualTo(expected.refusal());
        // A named override is a complete outcome (E53); a mapped refusal says nothing of rows handed out before it.
        if (expected.refusal().isEmpty() || OVERRIDES.containsKey(file.name())) {
            assertThat(read.problems()).as("problems of %s", file.name()).isEqualTo(expected.problems());
        }
        // The rows handed out (code review of S5-U2, round 1, B3): for a file the reader takes, exactly the oracle's
        // data rows, each once and in order, numbered as a spreadsheet numbers them (D292).
        if (read.result().refusal().isEmpty()) {
            List<Integer> rows = CorpusChecks.dataRowNumbers(file);
            assertThat(read.result().rows())
                    .as("rows handed out of %s", file.name())
                    .isEqualTo(rows.size());
            assertThat(read.rows())
                    .extracting(CsvRow::rowNo)
                    .as("row numbers of %s", file.name())
                    .isEqualTo(rows);
        }
    }

    /**
     * The corpus has 90 files (S5-U1's final 89 and the blank-first-record fixture of DEFERRED 88), and the comparison
     * above covers all of them.
     */
    @Test
    void theWholeCorpusIsRead() {
        assertThat(corpus().count()).isEqualTo(90);
    }

    /**
     * Any check the comparison does not name fails it, in each of the five forms (E53), and so does the oracle's
     * {@code NOT_AN_INTEGER}, which mixes the reader's {@code NOT_A_NUMBER} with the validation's whole-number rule.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "file: INVENTED",
                "header: INVENTED",
                "row 1 glucose.value: INVENTED",
                "row 1 accession_no: INVENTED",
                "row 1: INVENTED",
                "row 1 dengue_ns1.days_since_onset: NOT_AN_INTEGER",
                // A validation code in a form the oracle never gives it (code review of S5-U2, round 1, A4).
                "row 1 glucose.value: ACCESSION_FORMAT",
                "row 1: NOT_AN_ALLOWED_VALUE"
            })
    void aCheckTheComparisonDoesNotNameFailsIt(String check) {
        assertThatThrownBy(() -> mapped(List.of(check), IntUnaryOperator.identity()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(UNMAPPED);
    }

    /**
     * The two halves of the oracle's {@code NOT_AN_INTEGER}, proved apart on the retired {@code dengue_ns1} layout (E53,
     * E56): a plain decimal that is not whole is no reader problem (the form's validation refuses it, S5.7), and a cell
     * that is not a plain decimal is {@code NOT_A_NUMBER}.
     */
    @Test
    void aDecimalInAnIntegerColumnIsTheValidationsAndANonDecimalIsNotANumber() {
        ImportProfile profile = profile(SyntheticFiles.RETIRED);
        List<String> headers = profile.headers();
        int days = headers.indexOf("dengue_ns1.days_since_onset");
        StringBuilder text = new StringBuilder(String.join(",", headers)).append("\r\n");
        for (String cell : List.of("1.5", "1E3", "x")) {
            String[] cells = new String[headers.size()];
            java.util.Arrays.fill(cells, "");
            cells[0] = "NPHRL-261123-0201";
            cells[days] = cell;
            text.append(String.join(",", cells)).append("\r\n");
        }

        Read read = read(text.toString().getBytes(StandardCharsets.UTF_8), profile, Limits.DEFAULTS);

        assertThat(days).isPositive();
        assertThat(read.result()).isEqualTo(Result.read(3));
        assertThat(read.rows().getFirst().values()).containsEntry("days_since_onset", new BigDecimal("1.5"));
        assertThat(read.problems())
                .containsExactly("row 3 days_since_onset: NOT_A_NUMBER", "row 4 days_since_onset: NOT_A_NUMBER");
    }

    // ==== (c)'s Excel table, row by row ====

    @Test
    void aSemicolonSeparatedFileIsRefusedWithItsSentence() {
        Read read = read(file("excel/semicolon.csv"), Limits.DEFAULTS);

        assertThat(read.result().refusal()).contains(ReadCode.WRONG_SEPARATOR);
        assertThat(ReadCode.WRONG_SEPARATOR.sentence()).isEqualTo("Save the file as CSV (Comma delimited).");
        assertThat(read.rows()).isEmpty();
    }

    @Test
    void aCodePageFileIsReadWhenAllAsciiAndRefusedOtherwise() {
        assertThat(read(file("excel/code-page-ascii.csv"), Limits.DEFAULTS)
                        .result()
                        .refusal())
                .isEmpty();
        Read nonAscii = read(file("excel/code-page-non-ascii.csv"), Limits.DEFAULTS);
        assertThat(nonAscii.result().refusal()).contains(ReadCode.ENCODING_NOT_UTF8);
        assertThat(ReadCode.ENCODING_NOT_UTF8.sentence()).isEqualTo("Save the file as CSV UTF-8.");
        assertThat(nonAscii.rows()).isEmpty();
    }

    @Test
    void aByteOrderMarkIsDropped() {
        Read bom = read(file("encoding/bom.csv"), Limits.DEFAULTS);
        Read plain = read(file("template/glucose.csv"), Limits.DEFAULTS);

        assertThat(bom.result()).isEqualTo(Result.read(5));
        assertThat(bom.values()).isEqualTo(plain.values());
    }

    @Test
    void everyRegionalDateIsRefusedWithItsSentenceAndADateWithoutItsTimeToo() {
        for (String name : List.of(
                "excel/date-us.csv",
                "excel/date-day-first.csv",
                "excel/date-month-name.csv",
                "excel/date-without-time.csv")) {
            Read read = read(file(name), Limits.DEFAULTS);
            assertThat(read.result()).as(name).isEqualTo(Result.read(3));
            assertThat(read.problems())
                    .as(name)
                    .containsExactly(
                            "row 2 released_at: DATE_NOT_YEAR_MONTH_DAY",
                            "row 3 released_at: DATE_NOT_YEAR_MONTH_DAY",
                            "row 4 released_at: DATE_NOT_YEAR_MONTH_DAY");
            assertThat(read.rows()).allSatisfy(row -> assertThat(row.values()).doesNotContainKey("released_at"));
        }
        assertThat(ReadCode.DATE_NOT_YEAR_MONTH_DAY.sentence())
                .isEqualTo("Excel changed the date. Format the released_at column as Text, then write dates as"
                        + " 2027-01-04 10:30.");
    }

    @Test
    void scientificNotationIsRefusedInAKitLotAndInANumber() {
        assertThat(read(file("excel/scientific-kit-lot.csv"), Limits.DEFAULTS).problems())
                .containsExactly("row 2 kit_lot: pattern");
        assertThat(read(file("excel/scientific-number.csv"), Limits.DEFAULTS).problems())
                .containsExactly("row 2 value: NOT_A_NUMBER");
        assertThat(ReadCode.NOT_A_NUMBER.sentence()).isEqualTo("Write numbers as plain decimals.");
    }

    @Test
    void excelsBooleansAreReadAndYesIsRefused() {
        Read read = read(file("excel/booleans.csv"), Limits.DEFAULTS);

        assertThat(read.rows())
                .extracting(row -> row.values().get("control_passed"))
                .containsExactly(true, false, true, false, null);
        assertThat(read.problems()).containsExactly("row 6 control_passed: NOT_TRUE_OR_FALSE");
    }

    @Test
    void aCodeTurnedIntoADateAndAThousandsSeparatorAreRefused() {
        assertThat(read(file("excel/code-as-date.csv"), Limits.DEFAULTS).problems())
                .containsExactly("row 2 kit_lot: pattern");
        assertThat(read(file("excel/thousands-separator.csv"), Limits.DEFAULTS).problems())
                .containsExactly("row 2 value: NOT_A_NUMBER");
    }

    @Test
    void trailingEmptyCellsAndRowsAreIgnoredAndQuotedCommasAndCrlfAreRead() {
        Read trailing = read(file("excel/trailing-empty.csv"), Limits.DEFAULTS);
        assertThat(trailing.result().refusal()).isEmpty();
        assertThat(trailing.problems()).isEmpty();
        Read crlf = read(file("template/glucose.csv"), Limits.DEFAULTS);
        assertThat(crlf.result()).isEqualTo(Result.read(5));
        assertThat(crlf.rows().getFirst().values().get("value")).isEqualTo(new BigDecimal("5.4"));
        Read quoted = read(file("excel/quoted-comma.csv"), Limits.DEFAULTS);
        assertThat(quoted.result()).isEqualTo(Result.read(2));
        assertThat(quoted.problems()).containsExactly("row 3 kit_lot: pattern");
    }

    /**
     * The three changes the reader cannot see (plan 5c (c), Risks): leading zeros dropped, decimals rounded to those
     * shown, and a 20-digit kit lot kept by Excel to 15 significant digits. Each is accepted as written; this test says
     * so, and the template's Text-format instruction (S5.20) is what prevents the first and the third.
     */
    @Test
    void theThreeChangesTheReaderCannotSeeAreAcceptedAsWritten() {
        assertThat(read(file("excel/leading-zeros-dropped.csv"), Limits.DEFAULTS)
                        .rows()
                        .getFirst()
                        .values())
                .containsEntry("kit_lot", "123");
        assertThat(read(file("excel/rounded-decimals.csv"), Limits.DEFAULTS)
                        .rows()
                        .getFirst()
                        .values())
                .containsEntry("od_value", new BigDecimal("0.5"));
        Read twenty = read(file("excel/kit-lot-20-digits.csv"), Limits.DEFAULTS);
        assertThat(twenty.problems()).isEmpty();
        assertThat(twenty.rows())
                .allSatisfy(row -> assertThat(row.values()).containsEntry("kit_lot", "12345678901234500000"));
    }

    @Test
    void aReleaseTimeIsReadAsGuyanaTimeWithOrWithoutSeconds() {
        Read read = read(file("template/glucose.csv"), Limits.DEFAULTS);

        assertThat(read.rows().get(0).values().get("released_at")).isEqualTo(Instant.parse("2026-11-23T15:30:00Z"));
        assertThat(read.rows().get(3).values().get("released_at")).isEqualTo(Instant.parse("2026-11-24T14:50:30Z"));
    }

    // ==== the header ====

    @Test
    void aGlucoseFileReadAgainstCreatininesProfileIsRefusedAtTheHeader() {
        AtomicInteger rows = new AtomicInteger();
        Result result = new CsvRowSource(
                        file("template/glucose.csv").bytes(),
                        TestImportProfiles.shipped("haem-chem", "creatinine"),
                        Limits.DEFAULTS)
                .read(row -> rows.incrementAndGet(), () -> false);

        assertThat(result.refusal()).contains(ReadCode.HEADER_NOT_THE_TEMPLATE);
        assertThat(rows).hasValue(0);
    }

    @Test
    void aWrongProfilesHeaderIsRefusedBeforeAnyDataRow() {
        Read read = read(file("wrong-profile/hiv-rapid-layout-with-markers.csv"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.refused(ReadCode.HEADER_NOT_THE_TEMPLATE, 0));
        assertThat(read.rows()).isEmpty();
        assertThat(ReadCode.HEADER_NOT_THE_TEMPLATE.sentence())
                .isEqualTo("This file is not the template for this test. Download the template and copy your results"
                        + " into it.");
    }

    /** The header is compared in order: the same names in another order are not the template (F, by set). */
    @Test
    void aReorderedHeaderIsRefused() {
        String text = "accession_no,dengue_igm.od_value,dengue_igm.result,dengue_igm.kit_lot,dengue_igm.released_at\r\n"
                + "NPHRL-261123-0101,1.245,POSITIVE,KL-261101,2026-11-23 14:20\r\n";

        assertThat(read(text.getBytes(StandardCharsets.UTF_8), profile("dengue_igm"), Limits.DEFAULTS)
                        .result())
                .isEqualTo(Result.refused(ReadCode.HEADER_NOT_THE_TEMPLATE, 0));
    }

    /** Header cells are trimmed and empty trailing header cells ignored; a blank file has no header. */
    @Test
    void aHeaderWithSpacesAndEmptyTrailingCellsIsTheTemplateAndABlankFileIsNot() {
        String text =
                " accession_no , glucose.value,glucose.released_at ,,\r\nNPHRL-261123-0001,5.4,2026-11-23 11:30\r\n";

        assertThat(read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS)
                        .result())
                .isEqualTo(Result.read(1));
        assertThat(read(new byte[0], profile("glucose"), Limits.DEFAULTS)
                        .result()
                        .refusal())
                .contains(ReadCode.HEADER_NOT_THE_TEMPLATE);
    }

    /**
     * Header cells are trimmed of white space at their ends as {@link String#strip} trims it (tabs and other white space
     * too, Erratum 2 E52), while a data cell is used as Commons CSV gives it: a tab after a number fails its grammar.
     */
    @Test
    void headerCellsAreTrimmedOfAllWhiteSpaceAndDataCellsAreNotTrimmed() {
        String text = "\taccession_no\u2003,glucose.value\t,glucose.released_at\r\n"
                + "NPHRL-261123-0001,5.4\t,2026-11-23 11:30\r\n";

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.read(1));
        assertThat(read.problems()).containsExactly("row 2 value: NOT_A_NUMBER");
    }

    /**
     * The separator (E52 (8)): {@code WRONG_SEPARATOR} only when Commons CSV gives the header as one cell, counted
     * before any trailing empty cell is set aside, holding {@code ;} and no {@code ,}.
     */
    @Test
    void onlyASingleCellHeaderWithASemicolonAndNoCommaIsTheWrongSeparator() {
        String mixed = "accession_no;glucose.value;glucose.released_at,\r\nNPHRL-261123-0001;5.4;2026-11-23 11:30\r\n";
        String quoted = "\"accession_no;glucose.value,glucose.released_at\"\r\n";
        String single = "accession_no;glucose.value;glucose.released_at\r\n";

        assertThat(read(mixed.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS)
                        .result())
                .isEqualTo(Result.refused(ReadCode.HEADER_NOT_THE_TEMPLATE, 0));
        assertThat(read(quoted.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS)
                        .result())
                .isEqualTo(Result.refused(ReadCode.HEADER_NOT_THE_TEMPLATE, 0));
        assertThat(read(single.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS)
                        .result())
                .isEqualTo(Result.refused(ReadCode.WRONG_SEPARATOR, 0));
    }

    /**
     * E55: the decoded buffer is the only copy of the text. The object the counting reader reads is the decoder's own
     * buffer, at position 1 for a file with a byte order mark and 0 without, and it never has more characters than the
     * body has bytes.
     */
    @Test
    void theCountingReaderReadsTheDecodersOwnBufferWithNoCopy() {
        for (String name : List.of("encoding/bom.csv", "template/glucose.csv", "size/body-6mib.csv")) {
            CorpusFile corpusFile = file(name);
            CharBuffer[] decoded = new CharBuffer[1];
            CharBuffer[] source = new CharBuffer[1];
            int[] positionAtHandover = {-1};
            CsvRowSource.Probe probe = new CsvRowSource.Probe() {
                @Override
                public void onDecoded(CharBuffer buffer) {
                    decoded[0] = buffer;
                }

                @Override
                public void onSource(CharBuffer buffer) {
                    source[0] = buffer;
                    positionAtHandover[0] = buffer.position();
                }
            };

            new CsvRowSource(corpusFile.bytes(), profile(corpusFile.test()), Limits.DEFAULTS, probe)
                    .read(row -> {}, () -> false);

            assertThat((Object) source[0]).as(name).isSameAs(decoded[0]);
            assertThat(positionAtHandover[0]).as(name).isEqualTo(name.equals("encoding/bom.csv") ? 1 : 0);
            assertThat(decoded[0].capacity()).as(name).isLessThanOrEqualTo(corpusFile.bytes().length);
        }
    }

    /**
     * E60: the deadline is asked after every 1,000th record measured too, wholly empty records included, so a header
     * followed by 2,000,000 empty lines (about 4 MB) is refused within 1,001 records when the deadline has passed.
     */
    @Test
    void aFileOfEmptyLinesIsBoundedByTheDeadline() {
        String text = header() + "\r\n".repeat(2_000_000);
        long[] measured = {0};
        CsvRowSource.Probe probe = new CsvRowSource.Probe() {
            @Override
            public void onRecordLength(long index, long length) {
                measured[0]++;
            }
        };
        List<CsvRow> rows = new ArrayList<>();

        Result result = new CsvRowSource(
                        text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS, probe)
                .read(rows::add, () -> true);

        assertThat(result).isEqualTo(Result.refused(ReadCode.FILE_TOO_SLOW_TO_READ, 0));
        assertThat(rows).isEmpty();
        assertThat(measured[0]).isLessThanOrEqualTo(1_001);
        assertThat(new CsvRowSource(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS)
                        .read(row -> {}, () -> false))
                .as("without the deadline the file is read to its end")
                .isEqualTo(Result.read(0));
    }

    /**
     * The reader enforces the body's hard bound that E55's one-copy proof rests on (privacy review of S5-U2, N3): a body
     * of exactly 10 MiB is taken, one byte more is refused when the reader is made, with a fixed message.
     */
    @Test
    void aBodyOverTheHardBoundIsRefusedWhenTheReaderIsMade() {
        byte[] atTheBound = new byte[Limits.MAX_BODY_BYTES];
        byte[] overIt = new byte[Limits.MAX_BODY_BYTES + 1];
        java.util.Arrays.fill(overIt, (byte) 'X');

        assertThat(Limits.MAX_BODY_BYTES).isEqualTo(10 * 1024 * 1024);
        assertThat(new CsvRowSource(atTheBound, profile("glucose"), Limits.DEFAULTS))
                .isNotNull();
        assertThatThrownBy(() -> new CsvRowSource(overIt, profile("glucose"), Limits.DEFAULTS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the body is over the hard bound of the body limit");
    }

    // ==== code review of S5-U2, round 1 ====

    /**
     * B2: an accession-number cell and an enum cell reach {@code values} exactly as Commons CSV gives them (E52 (5)),
     * spaces and letter case included: the format check and the enum match are S5.7's.
     */
    @Test
    void anAccessionNumberAndAnEnumCellAreHandedOnExactlyAsGiven() {
        String text = "accession_no,dengue_igm.result,dengue_igm.od_value,dengue_igm.kit_lot,dengue_igm.released_at\r\n"
                + "\" NPHRL-261123-0001 \",positive ,0.5,DIGM-2611,2026-11-23 11:30\r\n";

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("dengue_igm"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.read(1));
        assertThat(read.rows().getFirst().values())
                .containsEntry("accession_no", " NPHRL-261123-0001 ")
                .containsEntry("result", "positive ");
    }

    /**
     * B4 (a): a quote inside an unquoted cell, or after leading spaces, is taken literally by Commons CSV, so the cell
     * fails its grammar; the oracle calls such a file {@code NOT_CSV}. A known difference (E53), pinned here.
     */
    @Test
    void aQuoteInsideAnUnquotedCellIsTakenLiterally() {
        String text = header() + "NPHRL-261123-0001,5\"4,2026-11-23 11:30\r\n"
                + "NPHRL-261123-0002, \"5.4\",2026-11-23 11:45\r\n";

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.read(2));
        assertThat(read.problems()).containsExactly("row 2 value: NOT_A_NUMBER", "row 3 value: NOT_A_NUMBER");
    }

    /**
     * B4 (b): white space between a closing quote and the next separator is skipped by Commons CSV 1.14.1's lexer, so
     * the cell is its quoted content without the spaces; the oracle calls such a file {@code NOT_CSV}. A known
     * difference (E53), pinned here (confirmed by running, as the reviewer asked).
     */
    @Test
    void spacesBetweenAClosingQuoteAndTheSeparatorAreSkipped() {
        String text = header() + "\"NPHRL-261123-0001\"  ,5.4,2026-11-23 11:30\r\n";

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.read(1));
        assertThat(read.rows().getFirst().values()).containsEntry("accession_no", "NPHRL-261123-0001");
    }

    /** A2, B11: the three hard bounds of {@code Limits}, each accepted at the bound and refused one past it. */
    @Test
    void theLimitsTakeEachHardBoundAndRefuseOnePastIt() {
        assertThat(new Limits(Limits.MAX_ROWS, Limits.MAX_CELL_CHARS, Limits.MAX_RECORD_CHARS))
                .isNotNull();
        assertThat(Limits.MAX_ROWS).isEqualTo(20_000);
        assertThat(Limits.MAX_CELL_CHARS).isEqualTo(32_767);
        assertThat(Limits.MAX_RECORD_CHARS).isEqualTo(1_048_576);
        assertThatThrownBy(() -> new Limits(Limits.MAX_ROWS + 1, 1_000, 65_536))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(10_000, Limits.MAX_CELL_CHARS + 1, 65_536))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(10_000, 1_000, Limits.MAX_RECORD_CHARS + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(0, 1_000, 65_536)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(10_000, 0, 65_536)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(10_000, 1_000, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    /** A2, B11: a cell at the hard cell bound is taken and one past it is too long, under limits set at that bound. */
    @Test
    void aCellAtTheHardCellBoundIsTakenAndOnePastItIsTooLong() {
        Limits atTheBound = new Limits(10_000, Limits.MAX_CELL_CHARS, 65_536);

        assertThat(read(file("cell/cell-32767.csv"), atTheBound).problems())
                .noneMatch(problem -> problem.endsWith("CELL_TOO_LONG"));
        assertThat(read(file("cell/cell-32768.csv"), atTheBound).problems())
                .anyMatch(problem -> problem.endsWith("CELL_TOO_LONG"));
    }

    /** A2, B11: a record of exactly 1 MiB is taken and one of 1 MiB + 1 is refused, under limits set at that bound. */
    @Test
    void aRecordAtTheHardRecordBoundIsTakenAndOnePastItIsRefused() {
        Limits atTheBound = new Limits(10_000, 1_000, Limits.MAX_RECORD_CHARS);
        byte[] atIt = (header() + record(Limits.MAX_RECORD_CHARS, "\r\n")).getBytes(StandardCharsets.UTF_8);
        byte[] pastIt = (header() + record(Limits.MAX_RECORD_CHARS + 1, "\r\n")).getBytes(StandardCharsets.UTF_8);

        assertThat(read(atIt, profile("glucose"), atTheBound).result().refusal())
                .isEmpty();
        assertThat(read(pastIt, profile("glucose"), atTheBound).result().refusal())
                .contains(ReadCode.RECORD_TOO_LONG);
    }

    /** B11: the date grammar takes a real {@code YYYY-MM-DD} only. */
    @Test
    void theDateGrammarTakesARealDateInOneFormOnly() {
        assertThat(CellGrammar.date("2027-02-30").ok()).isFalse();
        assertThat(CellGrammar.date("2027-1-4").ok()).isFalse();
        assertThat(CellGrammar.date("2027-01-04 10:30").ok()).isFalse();
        assertThat(CellGrammar.date("2028-02-29").value()).isEqualTo(java.time.LocalDate.of(2028, 2, 29));
    }

    /** A3: a template whose records end with a lone CR is read, each record one character shorter than with CRLF. */
    @Test
    void aTemplateWithLoneCrLineEndingsIsRead() {
        String crlf = SyntheticFiles.templateText("glucose");
        String cr = crlf.replace("\r\n", "\r");

        Lengths withCr = lengths(cr);
        Lengths withCrlf = lengths(crlf);

        assertThat(withCr.result()).isEqualTo(Result.read(5));
        assertThat(withCr.lengths()).hasSameSizeAs(withCrlf.lengths());
        for (int i = 0; i < withCr.lengths().size(); i++) {
            assertThat(withCr.lengths().get(i)).isEqualTo(withCrlf.lengths().get(i) - 1);
        }
        // D292: a lone CR ends a record, so the five data rows are spreadsheet rows 2 to 6 (code review round 2,
        // suggestion 4).
        Read read = read(cr.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);
        assertThat(read.result()).isEqualTo(Result.read(5));
        assertThat(read.rows()).extracting(CsvRow::rowNo).containsExactly(2, 3, 4, 5, 6);
    }

    /** A3: the header alone, with and without a final line ending, is a file with no row. */
    @Test
    void theHeaderAloneIsAFileWithNoRow() {
        byte[] withEnding = header().getBytes(StandardCharsets.UTF_8);
        byte[] withoutEnding = header().replace("\r\n", "").getBytes(StandardCharsets.UTF_8);

        assertThat(read(withEnding, profile("glucose"), Limits.DEFAULTS).result())
                .isEqualTo(Result.read(0));
        assertThat(read(withoutEnding, profile("glucose"), Limits.DEFAULTS).result())
                .isEqualTo(Result.read(0));
    }

    @Test
    void aDuplicateOrEmptyHeaderNameIsRefusedAndNoHeaderTextReachesTheResult(CapturedOutput output) {
        for (String name : List.of("header/duplicate-name.csv", "header/empty-name.csv")) {
            CorpusFile corpusFile = file(name);
            Read read = read(corpusFile, Limits.DEFAULTS);
            assertThat(read.result()).as(name).isEqualTo(Result.refused(ReadCode.HEADER_NOT_THE_TEMPLATE, 0));
            String header = new String(corpusFile.bytes(), StandardCharsets.UTF_8)
                    .lines()
                    .findFirst()
                    .orElseThrow();
            for (String cell : header.split(",")) {
                if (!cell.isBlank()) {
                    assertThat(read.result().toString()).doesNotContain(cell);
                    assertThat(output.getAll()).doesNotContain(cell);
                }
            }
        }
    }

    // ==== decoding (E6) ====

    @Test
    void aLateBadByteAndATruncatedEndAreRefusedBeforeAnyRowIsHandedOut() {
        for (String name : List.of("encoding/late-bad-byte.csv", "encoding/truncated-end.csv")) {
            Read read = read(file(name), HARD_ROWS);
            assertThat(read.result()).as(name).isEqualTo(Result.refused(ReadCode.ENCODING_NOT_UTF8, 0));
            assertThat(read.rows()).as("rows handed out for %s", name).isEmpty();
        }
    }

    @Test
    void latin1AndUtf16AreNotUtf8AndANulRefusesTheFile() {
        assertThat(read(file("encoding/latin-1.csv"), Limits.DEFAULTS).result().refusal())
                .contains(ReadCode.ENCODING_NOT_UTF8);
        assertThat(read(file("encoding/utf-16le.csv"), Limits.DEFAULTS).result().refusal())
                .contains(ReadCode.ENCODING_NOT_UTF8);
        assertThat(read(file("bytes/nul.csv"), Limits.DEFAULTS).result())
                .isEqualTo(Result.refused(ReadCode.NUL_BYTE, 0));
    }

    // ==== record lengths, exactly (E5, E19) ====

    @Test
    void twoConsecutiveRecordsOf40KibOrOfExactly65536CharactersEachAreAccepted() {
        assertThat(lengths(header() + record(40 * 1024, "\r\n") + record(40 * 1024, "\r\n"))
                        .result())
                .isEqualTo(Result.read(2));
        Lengths exact = lengths(header() + record(LIMIT, "\r\n") + record(LIMIT, "\r\n"));
        assertThat(exact.result()).isEqualTo(Result.read(2));
        assertThat(exact.lengths().subList(1, 3)).containsExactly((long) LIMIT, (long) LIMIT);
    }

    @Test
    void aRecordOf65536FollowedByAnotherIsAcceptedAndOneOf65537IsRefused() {
        assertThat(lengths(header() + record(LIMIT, "\r\n") + shortRow()).result())
                .isEqualTo(Result.read(2));
        assertThat(lengths(header() + record(LIMIT + 1, "\r\n") + shortRow())
                        .result()
                        .refusal())
                .contains(ReadCode.RECORD_TOO_LONG);
    }

    @Test
    void theLineEndingCountsCrlfAsTwo() {
        String content = record(LIMIT - 1, "");
        assertThat(lengths(header() + content + "\r\n" + shortRow()).result().refusal())
                .as("65,535 + CRLF = 65,537")
                .contains(ReadCode.RECORD_TOO_LONG);
        assertThat(lengths(header() + content + "\n" + shortRow()).result())
                .as("65,535 + LF = 65,536")
                .isEqualTo(Result.read(2));
    }

    /** Through the probe: {@code "a<LF>b",c<CR><LF>} is 9 characters, as (c)'s example gives. */
    @Test
    void aRecordWithAQuotedLineBreakHasTheLengthOfItsCharacters() {
        Lengths measured = lengths(header() + "\"a\nb\",c\r\n" + "x,y");

        assertThat(measured.lengths()).hasSize(3);
        assertThat(measured.lengths().get(1)).isEqualTo(9L);
        assertThat(measured.lengths().get(2))
                .as("a final x,y with no line ending")
                .isEqualTo(3L);
        assertThat(measured.lengths().get(0)).isEqualTo((long) header().length());
    }

    @Test
    void aFinalRecordWithNoLineEndingIsMeasuredToTheEndOfTheText() {
        assertThat(lengths(header() + record(LIMIT, "")).result()).isEqualTo(Result.read(1));
        assertThat(lengths(header() + record(LIMIT + 1, "")).result().refusal()).contains(ReadCode.RECORD_TOO_LONG);
    }

    /**
     * The allocation guard: a single record of 1 MiB is refused, and at the refusal the counting reader has handed out
     * at most {@code 2 × 65,536 + 65,536} characters past the previous record's start (here the header's, at 0); no
     * single read asked of it is over 64 KiB.
     */
    @Test
    void aOneMibRecordIsRefusedByTheGuardWithinItsBound() {
        Lengths measured = lengths(header() + record(1024 * 1024, "\r\n"));

        assertThat(measured.result().refusal()).contains(ReadCode.RECORD_TOO_LONG);
        assertThat(measured.servedAtRefusal()).isPositive().isLessThanOrEqualTo(2L * LIMIT + CsvRowSource.READ_AHEAD);
        assertThat(measured.largestRead()).isPositive().isLessThanOrEqualTo(CsvRowSource.READ_AHEAD);
    }

    // ==== row numbers (D292, confirmed by D305) ====

    /**
     * D292: a row number is the row a spreadsheet shows, and a blank record counts. A reader that numbered data rows
     * (data-row count + 1) would give the problem row 3.
     */
    @Test
    void aBlankRecordCountsInTheRowNumbers() {
        String text = header()
                + "NPHRL-261123-0001,5.4,2026-11-23 11:30\r\n"
                + "\r\n"
                + "NPHRL-261123-0002,x,2026-11-23 11:45\r\n";

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.read(2));
        assertThat(read.rows()).extracting(CsvRow::rowNo).containsExactly(2, 4);
        assertThat(read.problems()).containsExactly("row 4 value: NOT_A_NUMBER");
    }

    /**
     * D292: a quoted cell holding a line break is still one row. A reader that numbered physical lines would give the
     * problem row 4.
     */
    @Test
    void aQuotedLineBreakKeepsTheRecordOneRow() {
        String text = header()
                + "\"NPHRL-261123-0001\nA\",5.4,2026-11-23 11:30\r\n"
                + "NPHRL-261123-0002,x,2026-11-23 11:45\r\n";

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.read(2));
        assertThat(read.rows().getFirst().values()).containsEntry("accession_no", "NPHRL-261123-0001\nA");
        assertThat(read.rows()).extracting(CsvRow::rowNo).containsExactly(2, 3);
        assertThat(read.problems()).containsExactly("row 3 value: NOT_A_NUMBER");
    }

    /**
     * D292 with both at once, so the spreadsheet row of the problem (5) differs from every other count: the record's
     * index from 0 gives 4, the data-row count + 1 gives 4, the position in the list of rows handed out + 2 gives 4,
     * the physical line number gives 6, and the index + 2 gives 6. The same file with LF, with CRLF and with a
     * byte-order mark.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"CRLF", "LF", "CRLF with a byte-order mark"})
    void theSpreadsheetRowDiffersFromTheIndexTheDataRowsAndTheLines(String form) {
        String end = form.startsWith("CRLF") ? "\r\n" : "\n";
        String text = (form.endsWith("mark") ? "\uFEFF" : "")
                + "accession_no,glucose.value,glucose.released_at" + end // row 1, line 1
                + "\"NPHRL-261123-0001\nA\",5.4,2026-11-23 11:30" + end // row 2, lines 2 and 3
                + end // row 3, line 4: a blank record
                + "NPHRL-261123-0002,6.8,2026-11-23 11:45" + end // row 4, line 5
                + "NPHRL-261123-0003,x,2026-11-23 12:00" + end; // row 5, line 6

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);

        assertThat(read.result()).isEqualTo(Result.read(3));
        assertThat(read.rows()).extracting(CsvRow::rowNo).containsExactly(2, 4, 5);
        assertThat(read.problems()).containsExactly("row 5 value: NOT_A_NUMBER");
    }

    // ==== rows, cells, the deadline ====

    @Test
    void twentyThousandAndOneRowsAreRefusedNotCut() {
        Read read = read(file("size/rows-20001.csv"), HARD_ROWS);

        assertThat(read.result()).isEqualTo(Result.refused(ReadCode.TOO_MANY_ROWS, 20_000));
    }

    @Test
    void aCellOverTheLimitAndACellBeyondTheLastColumnAreProblemsAndAreNotKept() {
        String text = header() + "NPHRL-261123-0001," + "1".repeat(1_001) + ",2026-11-23 11:30,XNAME-0001\r\n";

        Read read = read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS);

        assertThat(read.problems()).containsExactly("row 2 value: CELL_TOO_LONG", "row 2 null: EXTRA_CELL");
        assertThat(read.rows().getFirst().values()).containsOnlyKeys("accession_no", "released_at");
        assertThat(read.rows().getFirst().toString()).doesNotContain("XNAME").doesNotContain("NPHRL-");
    }

    @Test
    void thePassedDeadlineRefusesTheFileBeforeTheNextRow() {
        AtomicInteger asked = new AtomicInteger();
        List<CsvRow> rows = new ArrayList<>();

        Result result = new CsvRowSource(file("template/glucose.csv").bytes(), profile("glucose"), Limits.DEFAULTS)
                .read(rows::add, () -> asked.incrementAndGet() > 2);

        assertThat(result).isEqualTo(Result.refused(ReadCode.FILE_TOO_SLOW_TO_READ, 2));
        assertThat(rows).hasSize(2);
    }

    @Test
    void anUnreadableCsvIsRefusedWithAFixedCode() {
        String text = header() + "NPHRL-261123-0001,\"5.4,2026-11-23 11:30\r\n";

        assertThat(read(text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS)
                        .result()
                        .refusal())
                .contains(ReadCode.NOT_READABLE_CSV);
    }

    // ==== the grammars ====

    @Test
    void theDateGrammarAcceptsOneFormOnly() {
        assertThat(CellGrammar.dateTime("2027-01-04 10:30").value()).isEqualTo(Instant.parse("2027-01-04T14:30:00Z"));
        assertThat(CellGrammar.dateTime("2027-01-04 10:30:15").value())
                .isEqualTo(Instant.parse("2027-01-04T14:30:15Z"));
        for (String refused : List.of(
                "2027-01-04T10:30",
                "2027-1-4 10:30",
                "2027-02-30 10:30",
                "2027-01-04 24:00",
                "2027-01-04 10:30:60",
                "2027-01-04",
                "04/01/2027 10:30",
                "2027-01-04 10:30Z")) {
            assertThat(CellGrammar.dateTime(refused).problem()).as(refused).isEqualTo(ReadCode.DATE_NOT_YEAR_MONTH_DAY);
        }
    }

    @Test
    void theNumberGrammarAcceptsPlainDecimalsOnly() {
        assertThat(CellGrammar.number("-0.50").value()).isEqualTo(new BigDecimal("-0.50"));
        assertThat(CellGrammar.number("12").value()).isEqualTo(new BigDecimal("12"));
        for (String refused : List.of("+1", ".5", "1.", "1E5", "1e-05", "1,234", "1 234", "0x10", "NaN", "--1", "١٢")) {
            assertThat(CellGrammar.number(refused).problem()).as(refused).isEqualTo(ReadCode.NOT_A_NUMBER);
        }
    }

    /**
     * Deferred item 51's number bounds, held by the reader on both sides of each (S5.7): the cell's length (a sign and
     * leading zeros count), the scale and the digits before the point. The precision bound cannot be reached by a plain
     * decimal within the other two, which the test also shows.
     */
    @Test
    void theNumberBoundsOfItem51HoldOnBothSidesOfEachBound() {
        int length = JsonRequestReader.MAX_NUMBER_LENGTH;
        String longest = "0".repeat(length - 3) + "1.5";
        assertThat(longest).hasSize(length);
        assertThat(CellGrammar.number(longest).value()).isEqualTo(new BigDecimal("1.5"));
        assertThat(CellGrammar.number("0" + longest).problem()).isEqualTo(ReadCode.NUMBER_OUT_OF_BOUNDS);
        String signed = "-" + "0".repeat(length - 4) + "1.5";
        assertThat(signed).hasSize(length);
        assertThat(CellGrammar.number(signed).ok()).isTrue();
        assertThat(CellGrammar.number("-0" + signed.substring(1)).problem()).isEqualTo(ReadCode.NUMBER_OUT_OF_BOUNDS);

        int scale = JsonRequestReader.MAX_NUMBER_SCALE;
        assertThat(CellGrammar.number("0." + "0".repeat(scale - 1) + "1").ok()).isTrue();
        assertThat(CellGrammar.number("0." + "0".repeat(scale) + "1").problem())
                .isEqualTo(ReadCode.NUMBER_OUT_OF_BOUNDS);

        int digits = JsonRequestReader.MAX_INTEGER_DIGITS;
        assertThat(CellGrammar.number("1" + "0".repeat(digits - 1)).ok()).isTrue();
        assertThat(CellGrammar.number("1" + "0".repeat(digits)).problem()).isEqualTo(ReadCode.NUMBER_OUT_OF_BOUNDS);

        assertThat(digits + scale)
                .as("the precision bound lies beyond the other two")
                .isLessThan(JsonRequestReader.MAX_NUMBER_PRECISION);
        String widest = "9".repeat(digits) + "." + "9".repeat(scale);
        assertThat(CellGrammar.number(widest).ok())
                .as("the widest number within the bounds")
                .isTrue();
    }

    // ==== the log ====

    /** The reader logs nothing: no cell, no header text, whatever the file. */
    @Test
    void readingTheWholeCorpusLogsNoCellOrHeaderText(CapturedOutput output) {
        corpus().forEach(file -> read(file, HARD_ROWS));

        assertThat(output.getAll())
                // Every marker family of (k), the four of the wrong-profile file included (privacy review, N5).
                .doesNotContainPattern(HostileFiles.MARKERS)
                .doesNotContain("NPHRL-")
                .doesNotContain("glucose.value")
                .doesNotContain("released_at")
                .doesNotContain("KL-2611");
    }

    // ==== helpers ====

    private record Read(Result result, List<CsvRow> rows) {

        List<String> problems() {
            List<String> problems = new ArrayList<>();
            for (CsvRow row : rows) {
                for (CsvRow.Problem problem : row.problems()) {
                    problems.add("row " + row.rowNo() + " " + problem.field() + ": "
                            + problem.code().code());
                }
            }
            return problems;
        }

        List<Map<String, Object>> values() {
            return rows.stream().map(CsvRow::values).toList();
        }
    }

    private record Lengths(Result result, List<Long> lengths, long servedAtRefusal, int largestRead) {}

    private record Expected(Optional<ReadCode> refusal, List<String> problems) {}

    private static Read read(CorpusFile file, Limits limits) {
        return read(file.bytes(), profile(file.test()), limits);
    }

    private static Read read(byte[] bytes, ImportProfile profile, Limits limits) {
        List<CsvRow> rows = new ArrayList<>();
        Result result = new CsvRowSource(bytes, profile, limits).read(rows::add, () -> false);
        return new Read(result, rows);
    }

    private static Lengths lengths(String text) {
        List<Long> lengths = new ArrayList<>();
        long[] served = {-1};
        int[] largest = {0};
        CsvRowSource.Probe probe = new CsvRowSource.Probe() {
            @Override
            public void onRecordLength(long index, long length) {
                lengths.add(length);
            }

            @Override
            public void onRead(int chars) {
                largest[0] = Math.max(largest[0], chars);
            }

            @Override
            public void onRefusal(long count) {
                served[0] = count;
            }
        };
        Result result = new CsvRowSource(
                        text.getBytes(StandardCharsets.UTF_8), profile("glucose"), Limits.DEFAULTS, probe)
                .read(row -> {}, () -> false);
        return new Lengths(result, lengths, served[0], largest[0]);
    }

    /** The glucose header line. */
    private static String header() {
        return "accession_no,glucose.value,glucose.released_at\r\n";
    }

    private static String shortRow() {
        return "NPHRL-261123-0002,6.8,2026-11-23 11:45\r\n";
    }

    /**
     * A data record of exactly {@code length} characters including {@code ending}: an accession number, then cells of
     * at most 1,000 characters, so that the cell limit never decides it (E19).
     */
    private static String record(int length, String ending) {
        StringBuilder record = new StringBuilder("NPHRL-261123-0001");
        int content = length - ending.length();
        while (record.length() < content) {
            int room = content - record.length() - 1;
            record.append(',').append("7".repeat(Math.min(1_000, Math.max(0, room))));
        }
        if (record.length() != content) {
            throw new IllegalStateException("record length");
        }
        return record + ending;
    }

    private static CorpusFile file(String name) {
        return corpus().filter(file -> file.name().equals(name)).findFirst().orElseThrow();
    }

    private static synchronized ImportProfile profile(String test) {
        return PROFILES.computeIfAbsent(test, code -> switch (code) {
            case SyntheticFiles.BOOLEAN_PROBE -> TestImportProfiles.booleanProbe();
            case SyntheticFiles.RETIRED -> TestImportProfiles.fromForm(SyntheticFiles.SEROLOGY, code);
            default -> TestImportProfiles.shipped(SyntheticFiles.department(code), code);
        });
    }

    /**
     * Row problems of the corpus's checks, in their three forms (Erratum 2, E53): {@code row <n>: <CODE>},
     * {@code row <n> accession_no: <CODE>} and {@code row <n> <test>.<field>: <CODE>}.
     */
    private static final Pattern ROW_PROBLEM =
            Pattern.compile("row (\\d+)(?: (accession_no|[a-z0-9_]+\\.[a-z0-9_]+))?: ([A-Z_]+)");

    /** The oracle's whole-file and header checks, each to the reader's refusal; the header branch maps exactly two. */
    private static final Map<String, ReadCode> FILE_CHECKS = Map.of(
            "file: NOT_UTF8", ReadCode.ENCODING_NOT_UTF8,
            "file: NUL", ReadCode.NUL_BYTE,
            "file: NOT_CSV", ReadCode.NOT_READABLE_CSV,
            "file: EMPTY", ReadCode.HEADER_NOT_THE_TEMPLATE,
            "file: RECORD_TOO_LONG", ReadCode.RECORD_TOO_LONG,
            "file: TOO_MANY_ROWS", ReadCode.TOO_MANY_ROWS,
            "header: CELL_TOO_LONG", ReadCode.HEADER_NOT_THE_TEMPLATE,
            "header: NOT_THE_TEMPLATE", ReadCode.HEADER_NOT_THE_TEMPLATE);

    /** The row codes the reader decides, as the reader writes them (E53, "compared"). */
    private static final Map<String, String> READER_CODES = Map.of(
            "NOT_A_NUMBER", "NOT_A_NUMBER",
            // Deferred item 51's number bounds are the reader's (CellGrammar.number, S5.7), not the validation's as
            // E53 lists them: the length bound needs the cell's text, which only the reader has (erratum, S5-U3).
            "NUMBER_BOUND", "NUMBER_OUT_OF_BOUNDS",
            "NOT_ISO_DATE_TIME", "DATE_NOT_YEAR_MONTH_DAY",
            "NOT_ISO_DATE", "DATE_NOT_YEAR_MONTH_DAY",
            "NOT_TRUE_OR_FALSE", "NOT_TRUE_OR_FALSE",
            "PATTERN", "pattern",
            "CELL_TOO_LONG", "CELL_TOO_LONG",
            "EXTRA_CELL", "EXTRA_CELL");

    /** The validation's codes (S5.7, E53) the oracle gives without a field: {@code row <n>: <CODE>}. */
    private static final Set<String> FIELDLESS_VALIDATION_CODES =
            Set.of("ACCESSION_FORMAT", "SAMPLE_UNKNOWN", "DUPLICATE_IDENTITY");

    /** The validation's codes (S5.7, E53) the oracle gives on a field: {@code row <n> <test>.<field>: <CODE>}. */
    private static final Set<String> VALIDATION_CODES = Set.of(
            "REQUIRED",
            "BELOW_MINIMUM",
            "ABOVE_MAXIMUM",
            "NOT_AN_ALLOWED_VALUE",
            "REQUIRED_BY_RULE",
            "FORBIDDEN_BY_RULE",
            "BEFORE_RECEIPT",
            "AFTER_LATEST");

    /** The failure of a check the comparison does not name: a new check of the corpus forces a decision (E53). */
    static final String UNMAPPED = "an unmapped check";

    /**
     * The named overrides (E53), each a complete expected outcome, for the files whose reader outcome is not the
     * mapped oracle outcome: the two bodies over the body limit (the endpoint's 413, S5.10; the reader is never given
     * the body limit) and the regional separator (the oracle does not model it).
     */
    private static final Map<String, Expected> OVERRIDES = Map.of(
            "size/body-6mib.csv",
            new Expected(Optional.of(ReadCode.TOO_MANY_ROWS), List.of()),
            "size/body-5mib-plus-one.csv",
            new Expected(
                    Optional.empty(),
                    IntStream.rangeClosed(1, 9_000)
                            .mapToObj(n -> "row " + (n + 1) + " null: EXTRA_CELL")
                            .toList()),
            "excel/semicolon.csv",
            new Expected(Optional.of(ReadCode.WRONG_SEPARATOR), List.of()));

    /** What the reader must give for {@code file}: its named override, or the oracle's checks mapped. */
    private static Expected expected(CorpusFile file) {
        Expected override = OVERRIDES.get(file.name());
        if (override != null) {
            return override;
        }
        List<String> checks = CorpusChecks.problems(file);
        if (!checks.isEmpty()
                && (checks.getFirst().startsWith("file: ") || checks.getFirst().startsWith("header: "))) {
            return mapped(checks, IntUnaryOperator.identity());
        }
        List<Integer> rows = CorpusChecks.dataRowNumbers(file);
        return mapped(checks, n -> rows.get(n - 1));
    }

    /**
     * The oracle's checks in the reader's terms (E53); fails with {@link #UNMAPPED} on any value it does not name.
     *
     * @param row the one place where the two meanings of a row number meet (D292): the oracle numbers its data rows
     *     1, 2, … and skips blank records; the reader gives the row a spreadsheet shows, taken from the oracle's own
     *     parse ({@link CorpusChecks#dataRowNumbers})
     */
    static Expected mapped(List<String> checks, IntUnaryOperator row) {
        if (!checks.isEmpty()
                && (checks.getFirst().startsWith("file: ") || checks.getFirst().startsWith("header: "))) {
            ReadCode code = FILE_CHECKS.get(checks.getFirst());
            if (code == null || checks.size() != 1) {
                throw new IllegalStateException(UNMAPPED);
            }
            return new Expected(Optional.of(code), List.of());
        }
        List<String> problems = new ArrayList<>();
        for (String check : checks) {
            Matcher matcher = ROW_PROBLEM.matcher(check);
            if (!matcher.matches()) {
                throw new IllegalStateException(UNMAPPED);
            }
            String where = matcher.group(2);
            String code = matcher.group(3);
            String field = where == null ? "null" : where.substring(where.indexOf('.') + 1);
            // The validation's codes, each pinned to the one form the oracle gives it (A4).
            if (FIELDLESS_VALIDATION_CODES.contains(code) && where == null) {
                continue;
            }
            if (VALIDATION_CODES.contains(code) && where != null && where.contains(".")) {
                continue;
            }
            if (code.equals("CELL_TOO_LONG") && where == null) {
                // A long cell beyond the last column: the reader gives EXTRA_CELL only (E52), which is still compared.
                continue;
            }
            String written = READER_CODES.get(code);
            boolean fieldless = code.equals("EXTRA_CELL");
            if (written == null || fieldless != (where == null)) {
                throw new IllegalStateException(UNMAPPED);
            }
            problems.add("row " + row.applyAsInt(Integer.parseInt(matcher.group(1))) + " " + field + ": " + written);
        }
        return new Expected(Optional.empty(), problems);
    }
}
