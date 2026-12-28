package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Column;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.AttributeError;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.internal.TestImportProfiles;
import gy.gov.moh.nphrl.labplatform.config.internal.TestResultForms;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.HostileFiles;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import gy.gov.moh.nphrl.labplatform.imports.internal.CsvRowSource.Limits;
import gy.gov.moh.nphrl.labplatform.imports.internal.RowValidator.Candidate;
import gy.gov.moh.nphrl.labplatform.imports.internal.RowValidator.Candidates;
import gy.gov.moh.nphrl.labplatform.imports.internal.RowValidator.RowProblem;
import gy.gov.moh.nphrl.labplatform.imports.internal.RowValidator.ValidatedRow;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Row validation (main-application plan S5.7): every corpus file of an offered test against the corpus's own
 * independent checks ({@link CorpusChecks#problems}); the titre's codes and labels and Excel's clock times; the release
 * time's three codes; an unknown and another department's accession number alike; a row valid in a file is valid when
 * typed and the reverse, over the shipped form fixtures of the eight offered tests; the four right-header marker places
 * of (k) leave nothing in a row that may be stored; a refused read gives nothing that may be stored (privacy review of
 * S5-U2, B7); and no {@code toString()} prints a value. No database: the samples are the corpus's, served by a stand-in
 * {@link SampleLookup} with both departments in it, and the forms are validated with the application's own dialect
 * ({@link TestResultForms}). The one-statement lookup and its department predicates are proved against PostgreSQL in
 * {@code SampleLookupBulkIT}.
 */
@ExtendWith(OutputCaptureExtension.class)
class RowValidatorTest {

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** The upload's time: the corpus's latest allowed release time, so its "after the latest" is "in the future". */
    static final Instant NOW = CorpusSamples.LATEST_RELEASE.atZone(GUYANA).toInstant();

    static final DateTimeFormatter CELL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final TestResultForms forms = new TestResultForms();
    private final CorpusLookup lookup = new CorpusLookup();
    private final RowValidator validator = new RowValidator(forms, lookup);

    // ==== every corpus file of an offered test, against the corpus's own checks ====

    /**
     * The files the reader refuses for its own limits or the regional separator, which the corpus's checks do not model
     * (the same list as {@code CsvRowSourceTest}'s; {@code size/record-64kib.csv}, exactly at the limit, is read).
     */
    static final Set<String> REFUSED_FOR_THE_READERS_LIMITS = Set.of(
            "size/record-2mib.csv",
            "size/record-64kib-plus-one.csv",
            "size/rows-20001.csv",
            "size/body-6mib.csv",
            "excel/semicolon.csv");

    static Stream<CorpusFile> offeredCorpus() {
        return Stream.concat(SyntheticFiles.all().stream(), HostileFiles.all().stream())
                .filter(file -> SyntheticFiles.OFFERED.contains(file.test()));
    }

    /** The corpus's whole-file and header checks, each of which the validation's read refuses for (E53). */
    static final Set<String> FILE_CHECKS = Set.of(
            "file: NOT_UTF8",
            "file: NUL",
            "file: NOT_CSV",
            "file: EMPTY",
            "file: RECORD_TOO_LONG",
            "file: TOO_MANY_ROWS",
            "header: CELL_TOO_LONG",
            "header: NOT_THE_TEMPLATE");

    /**
     * The corpus's {@code file: TOO_LARGE} (the endpoint's 413, S5.10; the reader is never given the body limit), for
     * the two files named here only: {@code body-6mib} is refused by the reader's row limit, and
     * {@code body-5mib-plus-one} is read and validated as {@code body-5mib}, the same rows with one character less of
     * padding (the same overrides as {@code CsvRowSourceTest}'s).
     */
    static final Map<String, String> OVER_THE_BODY_LIMIT =
            Map.of("size/body-6mib.csv", "size/body-6mib.csv", "size/body-5mib-plus-one.csv", "size/body-5mib.csv");

    /** The failure of a corpus check the comparison does not name: a new check forces a decision (E53). */
    static final String UNMAPPED = "an unmapped corpus check";

    @ParameterizedTest(name = "{0}")
    @MethodSource("offeredCorpus")
    void everyCorpusFileOfAnOfferedTestIsValidatedAsTheCorpussChecksSay(CorpusFile file) {
        // The checks of the file, or of the file it is validated as (OVER_THE_BODY_LIMIT).
        CorpusFile checked = file.name().equals("size/body-5mib-plus-one.csv") ? hostile("size/body-5mib.csv") : file;
        List<String> checks = CorpusChecks.problems(checked);
        Outcome outcome = validate(file);

        boolean refusedByTheCorpus = refusedByTheCorpus(file.name(), checks);
        boolean refusedForTheReadersLimits = REFUSED_FOR_THE_READERS_LIMITS.contains(file.name());
        assertThat(outcome.candidates().refusal().isPresent())
                .as("refusal of %s", file.name())
                .isEqualTo(refusedByTheCorpus || refusedForTheReadersLimits);
        if (outcome.candidates().refusal().isPresent()) {
            assertThat(outcome.rows()).as("a refused file gives no row").isEmpty();
            return;
        }
        // D292: the oracle numbers its data rows 1, 2, ... and skips blank records; a validated row carries the row a
        // spreadsheet shows (the header is row 1), taken from the oracle's own parse.
        List<Integer> rows = CorpusChecks.dataRowNumbers(checked);
        assertThat(problemsByRow(outcome.rows()))
                .as("problems of %s", file.name())
                .isEqualTo(expectedByRow(checks, n -> rows.get(n - 1)));
    }

    /**
     * Whether the corpus refuses the whole file: a whole-file or header check, exactly one, of {@link #FILE_CHECKS},
     * or {@code file: TOO_LARGE} of a file named in {@link #OVER_THE_BODY_LIMIT}. Any other value fails with
     * {@link #UNMAPPED}.
     */
    static boolean refusedByTheCorpus(String name, List<String> checks) {
        if (checks.isEmpty()
                || !(checks.getFirst().startsWith("file: ") || checks.getFirst().startsWith("header: "))) {
            return false;
        }
        if (checks.size() != 1) {
            throw new IllegalStateException(UNMAPPED);
        }
        if (FILE_CHECKS.contains(checks.getFirst())) {
            return true;
        }
        if (checks.getFirst().equals("file: TOO_LARGE") && name.equals("size/body-6mib.csv")) {
            return true;
        }
        throw new IllegalStateException(UNMAPPED);
    }

    /** A corpus check the comparison does not name fails it loudly, in each of the forms it could take. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "row 1 glucose.value: SOMETHING_NEW",
                "row 1 glucose value: REQUIRED",
                "row 1 accession_no: PATTERN",
                "row 1: REQUIRED",
                "row 1 glucose.value: EXTRA_CELL"
            })
    void aRowCheckTheComparisonDoesNotNameFailsIt(String check) {
        assertThatThrownBy(() -> expectedByRow(List.of(check), IntUnaryOperator.identity()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(UNMAPPED);
    }

    /** So does an unknown whole-file check, and {@code file: TOO_LARGE} of a file not named for it. */
    @Test
    void aFileCheckTheComparisonDoesNotNameFailsIt() {
        assertThatThrownBy(() -> refusedByTheCorpus("x.csv", List.of("file: SOMETHING_NEW")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(UNMAPPED);
        assertThatThrownBy(() -> refusedByTheCorpus("size/body-5mib.csv", List.of("file: TOO_LARGE")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(UNMAPPED);
        assertThatThrownBy(() -> refusedByTheCorpus("x.csv", List.of("file: NUL", "file: NOT_CSV")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(UNMAPPED);
        assertThat(refusedByTheCorpus("size/body-6mib.csv", List.of("file: TOO_LARGE")))
                .as("positive control")
                .isTrue();
        assertThat(refusedByTheCorpus("x.csv", List.of("header: NOT_THE_TEMPLATE")))
                .as("positive control")
                .isTrue();
    }

    /** The corpus covers each of the eight offered tests with at least its template, and many files more. */
    @Test
    void theComparisonCoversEveryOfferedTest() {
        assertThat(offeredCorpus().map(CorpusFile::test).distinct())
                .containsExactlyInAnyOrderElementsOf(SyntheticFiles.OFFERED);
        assertThat(offeredCorpus().count()).isGreaterThan(40);
    }

    // ==== the titre of syphilis_rpr ====

    @Test
    void theTitreTakesItsCodeOrItsLabelAndExcelsClockTimesAreNamed() {
        ImportProfile profile = profile("syphilis_rpr");
        List<ValidatedRow> rows = validate(
                        profile,
                        List.of(
                                rpr(1, "8"),
                                rpr(2, "1:8"),
                                rpr(3, "1:16"),
                                rpr(4, "1:08"),
                                rpr(5, "01:08:00"),
                                rpr(6, "0.0472")))
                .rows();

        assertThat(rows.get(0).problems()).isEmpty();
        assertThat(rows.get(0).attributes().get("titre").isIntegralNumber()).isTrue();
        assertThat(rows.get(1).problems()).isEmpty();
        assertThat(rows.get(1).attributes().get("titre").bigIntegerValue()).isEqualTo(BigInteger.valueOf(8));
        assertThat(rows.get(2).problems()).isEmpty();
        assertThat(rows.get(2).attributes().get("titre").bigIntegerValue()).isEqualTo(BigInteger.valueOf(16));
        for (int index : List.of(3, 4)) {
            assertThat(rows.get(index).problems()).containsExactly(new RowProblem("titre", RowCode.CHANGED_TO_A_TIME));
            assertThat(rows.get(index).attributes().has("titre")).isFalse();
        }
        assertThat(RowCode.CHANGED_TO_A_TIME.sentence())
                .isEqualTo("Excel changed this value into a time. Format the titre column as Text and write the number"
                        + " after 1:, for example 8.");
        assertThat(rows.get(5).problems()).containsExactly(new RowProblem("titre", RowCode.NOT_AN_ALLOWED_VALUE));
        assertThat(rows.get(5).attributes().has("titre")).isFalse();
    }

    @Test
    void anEnumIsMatchedByCodeOrLabelWithCaseAndSpacesNormalised() {
        ImportProfile profile = profile("syphilis_rpr");
        String accession = CorpusSamples.SEROLOGY.get(0).accessionNo();
        String released = released(CorpusSamples.SEROLOGY.get(0));
        List<ValidatedRow> rows = validate(
                        profile,
                        List.of(
                                List.of(accession, "  non-REACTIVE ", "", "RPR-2611", released),
                                List.of(accession, "NON  reactive", "", "RPR-2611", released),
                                List.of(accession, "Non_Reactive", "", "RPR-2611", released)))
                .rows();

        assertThat(rows.get(0).attributes().get("result").asString()).isEqualTo("NON_REACTIVE");
        assertThat(rows.get(1).problems()).containsExactly(new RowProblem("result", RowCode.NOT_AN_ALLOWED_VALUE));
        assertThat(rows.get(2).attributes().get("result").asString()).isEqualTo("NON_REACTIVE");
    }

    /**
     * Only an enum of integer codes (the titre) names Excel's clock time: in an enum of text codes, such as Serology's
     * {@code result}, a cell in clock-time form is a value not allowed, since {@link RowCode#CHANGED_TO_A_TIME}'s
     * sentence names the titre column (code review of unit S5-U3, suggestion 7a).
     */
    @Test
    void aClockTimeInAnEnumOfTextCodesIsAValueNotAllowed() {
        ImportProfile profile = profile("syphilis_rpr");
        CorpusSamples.Sample sample = CorpusSamples.SEROLOGY.get(0);
        assertThat(profile.columns())
                .filteredOn(column -> column.field().equals("result"))
                .singleElement()
                .satisfies(column -> assertThat(column.integer()).isFalse());

        List<ValidatedRow> rows = validate(
                        profile,
                        List.of(
                                List.of(sample.accessionNo(), "10:30", "", "RPR-2611", released(sample)),
                                List.of(sample.accessionNo(), "01:08:00", "", "RPR-2611", released(sample))))
                .rows();

        for (ValidatedRow row : rows) {
            assertThat(row.problems()).containsExactly(new RowProblem("result", RowCode.NOT_AN_ALLOWED_VALUE));
            assertThat(row.attributes().has("result")).isFalse();
        }
    }

    /**
     * A field that already has its problem is taken out of the attributes even if a value was left in for it (code
     * review of unit S5-U3, 7b; confirm round, suggestion 2): the reader never leaves one today, so the candidate is
     * built by hand, with the titre's clock time ({@code 1:08} as Excel stores it) still in the attributes beside
     * {@link RowCode#CHANGED_TO_A_TIME}. The form refuses that value, but the problem is not reported twice (exactly one
     * problem: the case runs through the skip of an already settled field, not the ordinary path, which would add a
     * second), and the value is in neither the attributes nor the stored values.
     */
    @Test
    void aValueLeftInForAFieldThatAlreadyHasItsProblemIsTakenOut() {
        ImportProfile profile = profile("syphilis_rpr");
        ResultForm form = forms.form("serology", "syphilis_rpr");
        CorpusSamples.Sample sample = CorpusSamples.SEROLOGY.get(0);
        ObjectNode attributes = JSON.createObjectNode()
                .put("result", "REACTIVE")
                .put("titre", new BigDecimal("0.0472"))
                .put("kit_lot", "RPR-2611");
        assertThat(forms.validate(form, attributes))
                .as("the form refuses the value left in, so only the skip can keep it out")
                .extracting(AttributeError::pointer)
                .containsOnly("/titre");
        Candidate candidate = new Candidate(
                2, sample.accessionNo(), attributes, null, List.of(new RowProblem("titre", RowCode.CHANGED_TO_A_TIME)));

        ValidatedRow row = validator.validate(profile, form, List.of(candidate)).getFirst();

        assertThat(row.problems()).containsExactly(new RowProblem("titre", RowCode.CHANGED_TO_A_TIME));
        assertThat(row.sample()).as("the sample was found").isNotNull();
        assertThat(row.attributes().has("titre")).isFalse();
        assertThat(row.storedValues().has("titre")).isFalse();
        assertThat(row.storedValues().get("result").asString())
                .as("the other fields stay")
                .isEqualTo("REACTIVE");
        assertThat(row.storedValues().get("kit_lot").asString()).isEqualTo("RPR-2611");
    }

    // ==== the release time ====

    @Test
    void aReleaseTimeMissingBeforeReceiptOrInTheFutureHasItsCodeAndIsNotKept() {
        Outcome outcome = validate(hostile("released-at/problems.csv"));

        assertThat(outcome.rows())
                .extracting(ValidatedRow::problems)
                .containsExactly(
                        List.of(new RowProblem("released_at", RowCode.REQUIRED)),
                        List.of(new RowProblem("released_at", RowCode.BEFORE_RECEIPT)),
                        List.of(new RowProblem("released_at", RowCode.IN_THE_FUTURE)));
        assertThat(outcome.rows()).allSatisfy(row -> {
            assertThat(row.releasedAt()).isNull();
            assertThat(row.storedValues().has("released_at")).isFalse();
            assertThat(row.storedValues().get("value")).isNotNull();
        });
    }

    @Test
    void aReleaseTimeEqualToTheReceiptOrToTheUploadIsAccepted() {
        ImportProfile profile = profile("glucose");
        CorpusSamples.Sample sample = CorpusSamples.HAEM_CHEM.get(0);
        LocalDateTime now = CorpusSamples.LATEST_RELEASE;
        List<ValidatedRow> rows = validate(
                        profile,
                        List.of(
                                List.of(
                                        sample.accessionNo(),
                                        "5.4",
                                        sample.receivedAt().format(CELL_TIME)),
                                List.of(sample.accessionNo(), "5.4", now.format(CELL_TIME))))
                .rows();

        assertThat(rows).allSatisfy(row -> assertThat(row.problems()).isEmpty());
        assertThat(rows.get(0).releasedAt())
                .isEqualTo(sample.receivedAt().atZone(GUYANA).toInstant());
        assertThat(rows.get(1).storedValues().get("released_at").asString()).isEqualTo(NOW.toString());
    }

    // ==== samples: unknown and another department's alike (privacy review of S5-U2, B3) ====

    @Test
    void anUnknownAndAnotherDepartmentsAccessionNumberAreBothSampleNotFoundAndNeitherIsKept() {
        ImportProfile profile = profile("glucose");
        String released = "2026-11-28 10:00";
        String otherDepartments = CorpusSamples.SEROLOGY.get(0).accessionNo();
        String unknown = "NPHRL-261128-0999";
        List<ValidatedRow> rows = validate(
                        profile, List.of(List.of(otherDepartments, "5.4", released), List.of(unknown, "5.4", released)))
                .rows();

        assertThat(lookup.knows(otherDepartments))
                .as("the stand-in database holds the other department's sample")
                .isTrue();
        for (ValidatedRow row : rows) {
            assertThat(row.problems()).containsExactly(new RowProblem("accession_no", RowCode.SAMPLE_NOT_FOUND));
            assertThat(row.sample()).isNull();
            assertThat(row.sampleId()).isNull();
            assertThat(row.accessionNo()).isNull();
            assertThat(row.storedValues().toString())
                    .doesNotContain(otherDepartments)
                    .doesNotContain(unknown);
            assertThat(row.toString()).doesNotContain(otherDepartments).doesNotContain(unknown);
        }
        // The caller cannot tell the two apart: the rows are the same but for their numbers.
        assertThat(rows.get(0).problems()).isEqualTo(rows.get(1).problems());
        assertThat(rows.get(0).storedValues()).isEqualTo(rows.get(1).storedValues());
        assertThat(rows.get(0).releasedAt()).isEqualTo(rows.get(1).releasedAt());
    }

    @Test
    void aSampleOfTheDepartmentIsKeptWithItsAccessionNumber() {
        CorpusSamples.Sample sample = CorpusSamples.HAEM_CHEM.get(3);
        List<ValidatedRow> rows = validate(
                        profile("glucose"), List.of(List.of(sample.accessionNo(), "5.4", released(sample))))
                .rows();

        assertThat(rows.getFirst().problems()).isEmpty();
        assertThat(rows.getFirst().accessionNo()).isEqualTo(sample.accessionNo());
        assertThat(rows.getFirst().sampleId()).isEqualTo(lookup.idOf(sample.accessionNo()));
        assertThat(rows.getFirst().sample().patientSex()).isEqualTo(sample.sex());
    }

    /**
     * Plan 5c (d), "What is never stored": a validated row's stored values never hold the key {@code accession_no}, for
     * a row whose sample is the department's (the number kept, but in its own place) and over every corpus file of an
     * offered test, whose accession column is filled. This is the validator's own rule, held without a database; the
     * check behind it ({@code import_row_values_without_accession_no_check}, unit S5-U2) refuses only at insert.
     *
     * <p>The corpus half holds the rule over both kinds of row. Where a leaked {@code accession_no} key would go was
     * shown by planted fault P1 (the number also put into the attributes; unit S5-U3's evidence,
     * {@code review-1-fixes.md}). For a row whose sample is the department's, the form's schema refuses the key
     * ({@code additionalProperties: false}): the row gets {@code accession_no: NOT_VALID} and the field is dropped.
     * For a row whose number names no sample of the department, that field already has its {@code SAMPLE_NOT_FOUND}
     * problem, so the schema's error on it is not reported twice, but since the code review of unit S5-U3 (suggestion
     * 7b) the field is still taken out of the attributes. So with P1 planted this test stays green (run on 25 Dec
     * 2026), and 67 of the class's 118 cases go red instead: every one that expects a row whose sample is found to
     * have no problem. Before suggestion 7b, the rows whose sample was not found kept the key, and this test was the
     * one that went red.
     */
    @Test
    void aValidatedRowsStoredValuesNeverHoldTheAccessionNumber() {
        CorpusSamples.Sample sample = CorpusSamples.HAEM_CHEM.get(3);
        ValidatedRow kept = validate(
                        profile("glucose"), List.of(List.of(sample.accessionNo(), "5.4", released(sample))))
                .rows()
                .getFirst();

        assertThat(kept.accessionNo())
                .as("positive control: the number is kept, in its own place")
                .isEqualTo(sample.accessionNo());
        assertThat(kept.storedValues().has(RowValidator.ACCESSION_NO)).isFalse();
        assertThat(CanonicalJson.write(kept.storedValues())).doesNotContain(sample.accessionNo());
        int checked = 0;
        for (CorpusFile file : offeredCorpus().toList()) {
            for (ValidatedRow row : validate(file).rows()) {
                assertThat(row.storedValues().has(RowValidator.ACCESSION_NO))
                        .as("%s row %d", file.name(), row.rowNo())
                        .isFalse();
                checked++;
            }
        }
        assertThat(checked).as("the corpus gives rows to check").isPositive();
    }

    @Test
    void aMalformedOrMissingAccessionNumberIsNotLookedUpAndNotKept() {
        List<ValidatedRow> rows = validate(
                        profile("glucose"),
                        List.of(
                                List.of("NPHRL-2611-0101", "5.4", "2026-11-28 10:00"),
                                List.of("", "5.4", "2026-11-28 10:00")))
                .rows();

        assertThat(rows.get(0).problems()).containsExactly(new RowProblem("accession_no", RowCode.PATTERN));
        assertThat(rows.get(1).problems()).containsExactly(new RowProblem("accession_no", RowCode.REQUIRED));
        assertThat(lookup.lastNumbers()).isEmpty();
        assertThat(rows).allSatisfy(row -> assertThat(row.accessionNo()).isNull());
    }

    @Test
    void theWholeFileIsLookedUpInOneCall() {
        Outcome outcome = validate(SyntheticFiles.template("glucose"));

        assertThat(lookup.calls()).isEqualTo(1);
        assertThat(lookup.lastNumbers()).hasSize(outcome.rows().size());
        assertThat(outcome.rows()).allSatisfy(row -> assertThat(row.valid()).isTrue());
    }

    // ==== the number bounds of item 51 ====

    @Test
    void theCorpussNumbersOutOfBoundsAreRefusedAndNotKept() {
        Outcome outcome = validate(hostile("numbers/out-of-bounds.csv"));

        assertThat(outcome.rows())
                .extracting(ValidatedRow::problems)
                .containsExactly(
                        List.of(new RowProblem("value", RowCode.MAXIMUM)),
                        List.of(new RowProblem("value", RowCode.MINIMUM)),
                        List.of(new RowProblem("value", ReadCode.NUMBER_OUT_OF_BOUNDS)),
                        List.of(new RowProblem("value", ReadCode.NUMBER_OUT_OF_BOUNDS)),
                        List.of(new RowProblem("value", ReadCode.NUMBER_OUT_OF_BOUNDS)));
        assertThat(outcome.rows())
                .allSatisfy(row -> assertThat(row.storedValues().has("value")).isFalse());
        assertThat(ReadCode.NUMBER_OUT_OF_BOUNDS.code()).isEqualTo("NUMBER_OUT_OF_BOUNDS");
    }

    // ==== each code on the shipped forms ====

    @Test
    void theFormsRulesGiveRequiredAndFalseAsTypedEntryDoes() {
        ImportProfile profile = profile("syphilis_rpr");
        String accession = CorpusSamples.SEROLOGY.get(0).accessionNo();
        String released = released(CorpusSamples.SEROLOGY.get(0));
        List<ValidatedRow> rows = validate(
                        profile,
                        List.of(
                                List.of(accession, "REACTIVE", "", "RPR-2611", released),
                                List.of(accession, "NON_REACTIVE", "4", "RPR-2611", released),
                                List.of(accession, "", "", "RPR-2611", released)))
                .rows();

        assertThat(rows.get(0).problems()).containsExactly(new RowProblem("titre", RowCode.REQUIRED));
        assertThat(rows.get(1).problems()).containsExactly(new RowProblem("titre", RowCode.FORBIDDEN));
        assertThat(rows.get(1).storedValues().has("titre")).isFalse();
        assertThat(rows.get(1).storedValues().get("result").asString()).isEqualTo("NON_REACTIVE");
        assertThat(rows.get(2).problems()).containsExactly(new RowProblem("result", RowCode.REQUIRED));
        assertThat(RowCode.FORBIDDEN.code()).isEqualTo("false");
    }

    @Test
    void everyRowCodeHasAFixedCodeAndSentenceAndEachKeywordItsCode() {
        Map<String, RowCode> keywords = new TreeMap<>();
        for (String keyword : List.of(
                "required",
                "enum",
                "const",
                "minimum",
                "exclusiveMinimum",
                "maximum",
                "exclusiveMaximum",
                "type",
                "false",
                "maxLength",
                "minLength",
                "multipleOf",
                "pattern",
                "uniqueItems")) {
            keywords.put(keyword, RowCode.ofKeyword(keyword));
        }
        assertThat(keywords)
                .containsEntry("required", RowCode.REQUIRED)
                .containsEntry("enum", RowCode.NOT_AN_ALLOWED_VALUE)
                .containsEntry("const", RowCode.NOT_AN_ALLOWED_VALUE)
                .containsEntry("exclusiveMinimum", RowCode.MINIMUM)
                .containsEntry("exclusiveMaximum", RowCode.MAXIMUM)
                .containsEntry("uniqueItems", RowCode.NOT_VALID);
        Pattern safe = Pattern.compile("[A-Za-z][A-Za-z_]{0,63}");
        for (RowCode code : RowCode.values()) {
            assertThat(code.code()).matches(safe);
            assertThat(code.sentence()).endsWith(".").doesNotContain("{");
        }
        assertThat(List.of(RowCode.values()).stream()
                        .map(RowCode::code)
                        .distinct()
                        .count())
                .isEqualTo(RowCode.values().length);
    }

    // ==== valid in a file if and only if valid when typed, over the eight offered tests ====

    /**
     * The form fixtures a CSV row cannot express: a member outside the projection ({@code additionalProperties}), a
     * problem of the comment (outside the projection), and a JSON string in a number field ({@code type}: a CSV cell has
     * no JSON type, and the reader reads {@code 78} as the number it is).
     */
    static final Set<String> NOT_EXPRESSIBLE_AS_A_ROW = Set.of(
            "creatinine/extra-field.json",
            "creatinine/comment-too-long.json",
            "creatinine/wrong-type.json",
            "glucose/extra-field.json",
            "glucose/comment-too-long.json",
            "glucose/wrong-type.json",
            "haemoglobin/extra-field.json",
            "haemoglobin/comment-too-long.json",
            "haemoglobin/wrong-type.json",
            "wbc/extra-field.json",
            "wbc/comment-too-long.json",
            "wbc/wrong-type.json",
            "dengue_igm/comment-too-long.json",
            "dengue_igm/extra-field.json",
            "dengue_igm/ns1-fields.json",
            "dengue_igm/od-not-a-number.json",
            "hiv_elisa/extra-field.json",
            "hiv_rapid/comment-too-long.json",
            "hiv_rapid/extra-field.json",
            "hiv_rapid/screen-fields.json",
            "syphilis_rpr/extra-field.json");

    @Test
    void aRowIsValidInAFileExactlyWhenItsValuesAreValidTypedOverTheEightOfferedTests() throws IOException {
        Set<String> skipped = new TreeSet<>();
        int compared = 0;
        int independentlyChecked = 0;
        for (String test : SyntheticFiles.OFFERED) {
            String department = SyntheticFiles.department(test);
            ImportProfile profile = profile(test);
            JsonNode index = resource("config-fixtures/" + department + "/" + test + "/fixtures.json");
            for (JsonNode fixture : index.path("fixtures")) {
                String name = test + "/" + fixture.path("file").asString();
                ObjectNode typed = (ObjectNode) resource("config-fixtures/" + department + "/" + test + "/"
                        + fixture.path("file").asString());
                typed.remove("comment");
                if (!expressible(profile, typed, fixture)) {
                    skipped.add(name);
                    continue;
                }
                CorpusSamples.Sample sample = CorpusSamples.of(department).get(0);
                List<String> cells = new ArrayList<>();
                cells.add(sample.accessionNo());
                for (Column column : projectionColumns(profile)) {
                    JsonNode value = typed.get(column.field());
                    cells.add(
                            value == null
                                    ? ""
                                    : value.isString()
                                            ? value.asString()
                                            : value.decimalValue().toPlainString());
                }
                cells.add(released(sample));
                ValidatedRow row = validate(profile, List.of(cells)).rows().getFirst();

                // Typed entry's verdict on the same values, by the test's current form; where the fixtures were
                // written for that version (all but creatinine, whose fixtures are for v1 and whose current form is
                // v2), the fixture's own verdict too, independently.
                ResultForm form = forms.form(department, test);
                List<AttributeError> typedErrors = forms.validate(form, typed);
                if (index.path("formSchema").asString().endsWith(".v" + form.version())) {
                    assertThat(typedErrors.isEmpty())
                            .as("%s: the fixture's own verdict", name)
                            .isEqualTo(fixture.path("valid").asBoolean());
                    independentlyChecked++;
                }
                boolean validTyped = typedErrors.isEmpty();
                assertThat(row.valid()).as("%s: valid in a file", name).isEqualTo(validTyped);
                if (validTyped) {
                    assertThat(CanonicalJson.write(row.attributes()))
                            .as("%s: the values a file gives are the values typed", name)
                            .isEqualTo(CanonicalJson.write(typed));
                    assertThat(forms.validate(form, row.attributes()))
                            .as("%s: the row's values are valid when typed", name)
                            .isEmpty();
                } else {
                    Map<String, Set<String>> wanted = new TreeMap<>();
                    for (AttributeError error : typedErrors) {
                        wanted.computeIfAbsent(error.pointer().substring(1).split("/")[0], key -> new TreeSet<>())
                                .add(RowCode.ofKeyword(error.keyword()).code());
                    }
                    Map<String, String> found = new TreeMap<>();
                    row.problems()
                            .forEach(problem ->
                                    found.put(problem.field(), problem.code().code()));
                    assertThat(found.keySet())
                            .as("%s: the fields with a problem", name)
                            .isEqualTo(wanted.keySet());
                    found.forEach((field, code) -> assertThat(wanted.get(field))
                            .as("%s: the code of %s", name, field)
                            .contains(code));
                    assertThat(row.storedValues().properties().stream().map(Map.Entry::getKey))
                            .as("%s: nothing of a field with a problem is kept", name)
                            .doesNotContainAnyElementsOf(wanted.keySet());
                }
                compared++;
            }
        }
        assertThat(skipped).isEqualTo(new TreeSet<>(NOT_EXPRESSIBLE_AS_A_ROW));
        assertThat(compared).isGreaterThanOrEqualTo(50);
        assertThat(independentlyChecked).isGreaterThanOrEqualTo(45);
    }

    private static boolean expressible(ImportProfile profile, ObjectNode typed, JsonNode fixture) {
        Set<String> fields = new TreeSet<>();
        projectionColumns(profile).forEach(column -> fields.add(column.field()));
        for (String name : typed.propertyNames()) {
            if (!fields.contains(name)) {
                return false;
            }
        }
        for (JsonNode error : fixture.path("errors")) {
            String keyword = error.path("keyword").asString();
            String path = error.path("path").asString();
            if (keyword.equals("additionalProperties") || keyword.equals("type") || path.equals("/comment")) {
                return false;
            }
        }
        return true;
    }

    // ==== the four right-header marker places of (k) ====

    @Test
    void theFourRightHeaderMarkerPlacesLeaveNoMarkerInARowThatMayBeStored() {
        List<String> markerFiles = List.of(
                "marker/number-and-released-at.csv",
                "marker/kit-lot-not-conforming.csv",
                "marker/accession-malformed.csv",
                "marker/cell-beyond-last-column.csv");
        for (String name : markerFiles) {
            Outcome outcome = validate(hostile(name));
            assertThat(outcome.candidates().refusal()).as(name).isEmpty();
            assertThat(outcome.rows()).as(name).isNotEmpty();
            for (ValidatedRow row : outcome.rows()) {
                assertThat(row.valid())
                        .as("%s row %d is invalid", name, row.rowNo())
                        .isFalse();
                String stored = CanonicalJson.write(row.storedValues()) + "|" + row.accessionNo() + "|" + row;
                assertThat(stored).as(name).doesNotContain("XNAME").doesNotContain("0001");
            }
        }
    }

    @Test
    void aConformingKitLotThatBeginsWithADashIsKeptAsTypedEntryWould() {
        Outcome outcome = validate(hostile("marker/kit-lot-dash.csv"));

        assertThat(outcome.rows()).isNotEmpty();
        assertThat(outcome.rows())
                .anySatisfy(row -> assertThat(row.storedValues().path("kit_lot").asString())
                        .isEqualTo("-AB1"));
    }

    // ==== a refused read gives nothing that may be stored (privacy review of S5-U2, B7) ====

    @Test
    void aFileRefusedAfterRowsWereHandedOutGivesNoRowAtAll() {
        CorpusFile tooMany = hostile("size/rows-20001.csv");
        AtomicInteger handedOut = new AtomicInteger();
        CsvRowSource.Result direct = new CsvRowSource(tooMany.bytes(), profile("glucose"), Limits.DEFAULTS)
                .read(row -> handedOut.incrementAndGet(), () -> false);
        assertThat(handedOut.get())
                .as("the reader hands rows out before it refuses")
                .isEqualTo(10_000);
        assertThat(direct.refusal()).contains(ReadCode.TOO_MANY_ROWS);

        Candidates candidates = validator.read(
                new CsvRowSource(tooMany.bytes(), profile("glucose"), Limits.DEFAULTS),
                profile("glucose"),
                NOW,
                () -> false);

        assertThat(candidates.refusal()).contains(ReadCode.TOO_MANY_ROWS);
        assertThat(candidates.rows()).isEmpty();
    }

    @Test
    void aFileRefusedAtTheDeadlineGivesNoRowAtAll() {
        AtomicInteger asked = new AtomicInteger();
        Candidates candidates = validator.read(
                new CsvRowSource(SyntheticFiles.template("glucose").bytes(), profile("glucose"), Limits.DEFAULTS),
                profile("glucose"),
                NOW,
                () -> asked.incrementAndGet() > 3);

        assertThat(candidates.refusal()).contains(ReadCode.FILE_TOO_SLOW_TO_READ);
        assertThat(candidates.rows()).isEmpty();
        assertThatThrownBy(() ->
                        new Candidates(Optional.of(ReadCode.TOO_MANY_ROWS), List.of(candidates(profile("glucose")))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private Candidate candidates(ImportProfile profile) {
        return validator.candidate(profile, new CsvRow(1, Map.of(), List.of()), NOW);
    }

    // ==== the log ====

    /**
     * The validation logs nothing of a file (privacy rules over S5.7, plan section 5c (k)): every corpus file of an
     * offered test read and validated, the hostile files' four marker families included, leaves no cell, no accession
     * number, no field name and no header text in the log. Note for a planted fault: the application's logging layer
     * prints an object argument as its type and identity only ({@code row UnmodifiableMap@…}), so logging the value map
     * as an argument leaks nothing and this test stays green; turning it into text first ({@code String.valueOf}) does
     * leak, and turns it red (step 3's faults V1 and V1b). Do not "fix" this test by logging the map.
     *
     * <p>The capture reads the console after the scrubbing encoder ({@code FirstLoggingConfigurator} installs it before
     * any Spring context), which turns an accession number or a patient code into {@link
     * IdentifierScrubber#ACCESSION_NUMBER} or {@link IdentifierScrubber#PATIENT_CODE}: a logged number never reaches
     * the capture as {@code NPHRL-…}, so the replacement texts are asserted absent too (privacy review of unit S5-U3,
     * note 1; planted fault L1, a {@code log.info} of a candidate's number, is red on the replacement text).
     */
    @Test
    void validatingTheWholeCorpusLogsNoCellOrHeaderText(CapturedOutput output) {
        offeredCorpus().forEach(this::validate);

        assertThat(output.getAll())
                .doesNotContainPattern(HostileFiles.MARKERS)
                .doesNotContain(IdentifierScrubber.ACCESSION_NUMBER)
                .doesNotContain(IdentifierScrubber.PATIENT_CODE)
                .doesNotContain("NPHRL-")
                .doesNotContain("glucose.value")
                .doesNotContain("released_at")
                .doesNotContain("KL-2611")
                .doesNotContain("RPR-2611");
    }

    // ==== no toString prints a value; the rows do not change ====

    @Test
    void noTypeOfTheValidationPrintsAValue() {
        CorpusSamples.Sample sample = CorpusSamples.SEROLOGY.get(1);
        ImportProfile profile = profile("syphilis_rpr");
        Candidates candidates = validator.read(
                new CsvRowSource(
                        csv(
                                profile,
                                List.of(List.of(
                                        sample.accessionNo(), "REACTIVE", "1:8", "QZX-7781", released(sample)))),
                        profile,
                        Limits.DEFAULTS),
                profile,
                NOW,
                () -> false);
        ValidatedRow row = validator
                .validate(profile, forms.form("serology", "syphilis_rpr"), candidates.rows())
                .getFirst();

        String printed = candidates + "|" + candidates.rows() + "|" + row + "|" + row.problems();
        assertThat(row.valid()).isTrue();
        assertThat(printed)
                .doesNotContain(sample.accessionNo())
                .doesNotContain("QZX-7781")
                .doesNotContain("REACTIVE")
                .doesNotContain("1:8")
                .doesNotContain("=8")
                .contains("titre");
        assertThat(row.sample().toString()).doesNotContain(sample.accessionNo());
    }

    @Test
    void aRowsAttributesAreACopy() {
        ValidatedRow row = validate(SyntheticFiles.template("glucose")).rows().getFirst();
        row.attributes().put("value", 99);
        row.storedValues().put("value", 99);

        assertThat(row.attributes().get("value").decimalValue()).isNotEqualByComparingTo("99");
    }

    // ==== the form must be the profile's ====

    @Test
    void aFormThatIsNotTheProfilesIsRefused() {
        ImportProfile glucose = profile("glucose");
        ResultForm creatinine = forms.form("haem-chem", "creatinine");

        assertThatThrownBy(() -> validator.validate(glucose, creatinine, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the form is not the profile's");
    }

    @Test
    void theTitreAndOnlyIntegerFieldsAreMarkedInteger() {
        assertThat(profile("syphilis_rpr").columns())
                .filteredOn(Column::integer)
                .extracting(Column::field)
                .containsExactly("titre");
        assertThat(profile("glucose").columns()).noneMatch(Column::integer);
    }

    // ==== helpers ====

    record Outcome(Candidates candidates, List<ValidatedRow> rows) {}

    private Outcome validate(CorpusFile file) {
        ImportProfile profile = profile(file.test());
        Candidates candidates =
                validator.read(new CsvRowSource(file.bytes(), profile, Limits.DEFAULTS), profile, NOW, () -> false);
        if (candidates.refusal().isPresent()) {
            return new Outcome(candidates, List.of());
        }
        ResultForm form = forms.form(SyntheticFiles.department(file.test()), file.test());
        return new Outcome(candidates, validator.validate(profile, form, candidates.rows()));
    }

    private Outcome validate(ImportProfile profile, List<List<String>> rows) {
        Candidates candidates = validator.read(
                new CsvRowSource(csv(profile, rows), profile, Limits.DEFAULTS), profile, NOW, () -> false);
        assertThat(candidates.refusal()).isEmpty();
        ResultForm form = forms.form(profile.departmentCode(), profile.testCode());
        return new Outcome(candidates, validator.validate(profile, form, candidates.rows()));
    }

    private static ImportProfile profile(String test) {
        return TestImportProfiles.shipped(SyntheticFiles.department(test), test);
    }

    private static List<Column> projectionColumns(ImportProfile profile) {
        List<Column> columns = profile.columns();
        return columns.subList(1, columns.size() - 1);
    }

    private static List<String> rpr(int sampleIndex, String titre) {
        CorpusSamples.Sample sample = CorpusSamples.SEROLOGY.get(sampleIndex);
        return List.of(sample.accessionNo(), "REACTIVE", titre, "RPR-2611", released(sample));
    }

    private static String released(CorpusSamples.Sample sample) {
        return sample.receivedAt().plusHours(2).format(CELL_TIME);
    }

    private static byte[] csv(ImportProfile profile, List<List<String>> rows) {
        StringBuilder text = new StringBuilder(String.join(",", profile.headers())).append("\r\n");
        for (List<String> row : rows) {
            text.append(String.join(",", row)).append("\r\n");
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static CorpusFile hostile(String name) {
        return HostileFiles.all().stream()
                .filter(file -> file.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no corpus file " + name));
    }

    private static JsonNode resource(String path) throws IOException {
        try (InputStream in = RowValidatorTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException("no resource " + path);
            }
            return JSON.readTree(in);
        }
    }

    /** Each row's problems as {@code field: code}, sorted (a clock time counted as a value not allowed, see below). */
    private static Map<Integer, List<String>> problemsByRow(List<ValidatedRow> rows) {
        Map<Integer, List<String>> byRow = new TreeMap<>();
        for (ValidatedRow row : rows) {
            List<String> problems = new ArrayList<>();
            for (RowProblem problem : row.problems()) {
                String code = problem.code().code();
                // The corpus's checks do not tell Excel's clock times from other values not allowed (the titre test
                // above does); an empty accession number is their ACCESSION_FORMAT (a dedicated test pins REQUIRED).
                if (code.equals(RowCode.CHANGED_TO_A_TIME.code())) {
                    code = RowCode.NOT_AN_ALLOWED_VALUE.code();
                }
                if ("accession_no".equals(problem.field()) && code.equals(RowCode.REQUIRED.code())) {
                    code = RowCode.PATTERN.code();
                }
                problems.add(problem.field() + ": " + code);
            }
            if (!problems.isEmpty()) {
                problems.sort(null);
                byRow.put(row.rowNo(), problems);
            }
        }
        return byRow;
    }

    /**
     * A row check of the corpus, in its three forms (Erratum 2, E53): {@code row <n>: <CODE>},
     * {@code row <n> accession_no: <CODE>} and {@code row <n> <test>.<field>: <CODE>}.
     */
    private static final Pattern CORPUS_ROW =
            Pattern.compile("row (\\d+)(?: (accession_no|[a-z0-9_]+\\.([a-z0-9_]+)))?: ([A-Z_]+)");

    /** The validation's codes the corpus gives without a field, on the accession number. */
    private static final Set<String> ACCESSION_CODES = Set.of("ACCESSION_FORMAT", "SAMPLE_UNKNOWN");

    /** The corpus's codes in the validation's names; a duplicate identity is the classification's (S5.8). */
    private static final Map<String, String> CODES = Map.ofEntries(
            Map.entry("REQUIRED", "REQUIRED"),
            Map.entry("REQUIRED_BY_RULE", "REQUIRED"),
            Map.entry("FORBIDDEN_BY_RULE", "false"),
            Map.entry("NOT_A_NUMBER", "NOT_A_NUMBER"),
            Map.entry("NUMBER_BOUND", "NUMBER_OUT_OF_BOUNDS"),
            Map.entry("BELOW_MINIMUM", "minimum"),
            Map.entry("ABOVE_MAXIMUM", "maximum"),
            Map.entry("NOT_AN_ALLOWED_VALUE", "NOT_AN_ALLOWED_VALUE"),
            Map.entry("PATTERN", "pattern"),
            Map.entry("NOT_ISO_DATE_TIME", "DATE_NOT_YEAR_MONTH_DAY"),
            Map.entry("NOT_ISO_DATE", "DATE_NOT_YEAR_MONTH_DAY"),
            Map.entry("NOT_TRUE_OR_FALSE", "NOT_TRUE_OR_FALSE"),
            Map.entry("BEFORE_RECEIPT", "BEFORE_RECEIPT"),
            Map.entry("AFTER_LATEST", "IN_THE_FUTURE"),
            Map.entry("ACCESSION_FORMAT", "pattern"),
            Map.entry("SAMPLE_UNKNOWN", "SAMPLE_NOT_FOUND"),
            Map.entry("CELL_TOO_LONG", "CELL_TOO_LONG"),
            Map.entry("EXTRA_CELL", "EXTRA_CELL"));

    /**
     * The corpus's row checks in the validation's terms, by row; fails with {@link #UNMAPPED} on any check, code or form
     * it does not name.
     *
     * @param row the one place where the two meanings of a row number meet (D292): the oracle's data-row number to the
     *     spreadsheet row the validation gives
     */
    static Map<Integer, List<String>> expectedByRow(List<String> checks, IntUnaryOperator row) {
        Map<Integer, List<String>> byRow = new TreeMap<>();
        for (String check : checks) {
            Matcher matcher = CORPUS_ROW.matcher(check);
            if (!matcher.matches()) {
                throw new IllegalStateException(UNMAPPED);
            }
            String where = matcher.group(2);
            String corpusCode = matcher.group(4);
            if (corpusCode.equals("DUPLICATE_IDENTITY") && where == null) {
                continue;
            }
            if (corpusCode.equals("CELL_TOO_LONG") && where == null) {
                // A long cell beyond the last column: the reader gives EXTRA_CELL only (E52), which is still compared.
                continue;
            }
            String code = CODES.get(corpusCode);
            if (code == null) {
                throw new IllegalStateException(UNMAPPED);
            }
            String field;
            if (where == null) {
                if (corpusCode.equals("EXTRA_CELL")) {
                    field = "null";
                } else if (ACCESSION_CODES.contains(corpusCode)) {
                    field = "accession_no";
                } else {
                    throw new IllegalStateException(UNMAPPED);
                }
            } else if (where.equals("accession_no")) {
                if (!corpusCode.equals("CELL_TOO_LONG")) {
                    throw new IllegalStateException(UNMAPPED);
                }
                field = "accession_no";
            } else {
                if (corpusCode.equals("EXTRA_CELL") || ACCESSION_CODES.contains(corpusCode)) {
                    throw new IllegalStateException(UNMAPPED);
                }
                field = matcher.group(3);
            }
            byRow.computeIfAbsent(row.applyAsInt(Integer.parseInt(matcher.group(1))), key -> new ArrayList<>())
                    .add(field + ": " + code);
        }
        byRow.values().forEach(list -> list.sort(null));
        return byRow;
    }

    /** The corpus's samples of both departments, as the database would hold them; counts its calls. */
    static final class CorpusLookup implements SampleLookup {

        private final Map<String, SampleRef> samples = new HashMap<>();
        private int calls;
        private List<String> lastNumbers = List.of();

        CorpusLookup() {
            for (String department : List.of(SyntheticFiles.HAEM_CHEM, SyntheticFiles.SEROLOGY)) {
                UUID departmentId = UUID.nameUUIDFromBytes(department.getBytes(StandardCharsets.UTF_8));
                for (CorpusSamples.Sample sample : CorpusSamples.of(department)) {
                    samples.put(
                            sample.accessionNo(),
                            new SampleRef(
                                    UUID.nameUUIDFromBytes(sample.accessionNo().getBytes(StandardCharsets.UTF_8)),
                                    departmentId,
                                    sample.accessionNo(),
                                    sample.receivedAt().atZone(GUYANA).toInstant(),
                                    sample.sex()));
                }
            }
        }

        boolean knows(String accessionNo) {
            return samples.containsKey(accessionNo);
        }

        UUID idOf(String accessionNo) {
            return samples.get(accessionNo).id();
        }

        int calls() {
            return calls;
        }

        List<String> lastNumbers() {
            return lastNumbers;
        }

        @Override
        public Map<String, SampleRef> findAllInDepartment(UUID departmentId, Collection<String> accessionNumbers) {
            calls++;
            lastNumbers = List.copyOf(accessionNumbers);
            Map<String, SampleRef> found = new HashMap<>();
            for (String number : accessionNumbers) {
                SampleRef sample = samples.get(number);
                if (sample != null && sample.departmentId().equals(departmentId)) {
                    found.put(number, sample);
                }
            }
            return found;
        }

        @Override
        public Optional<SampleRef> findInDepartment(UUID departmentId, String accessionNo) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<UUID, String> accessionNumbers(Collection<UUID> sampleIds) {
            throw new UnsupportedOperationException();
        }
    }
}
