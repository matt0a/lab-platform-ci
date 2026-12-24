package gy.gov.moh.nphrl.labplatform.imports.corpus;

import static gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.firstInvalidUtf8;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.parse;
import static gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.problems;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.FieldSpec;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.Head;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.Kind;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.Rec;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusChecks.TestSpec;
import gy.gov.moh.nphrl.labplatform.imports.corpus.RequestRecipes.RawRequest;
import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The import corpus is what it claims (plan section 5c, step S5.2, with Erratum 1, item E18).
 *
 * <p>Every file of {@link SyntheticFiles} and {@link HostileFiles} has exactly one entry in {@link #CLAIMS}, and every
 * entry names a file. A claim is proven from the file's bytes with the independent checks of {@link CorpusChecks}, never
 * with the platform's reader (S5.5 builds it, against these files). Where a claim says a file is valid, it is valid by
 * a reading of the form written here from the plan; where it says a file is hostile, the claim names exactly what is
 * wrong with it ({@link CorpusChecks#problems}, a fixed list per file) and the byte-level fact behind it (an offset, a
 * length, a count). {@link #theFilesThatAreValidUploadsAreExactlyTheNamedOnes} then states, over the whole corpus, which
 * files are valid uploads as written: the three Excel cases the reader cannot see are among them, and the test says so.
 *
 * <p>The request recipes of E18 are proven by {@link #everyRequestRecipeIsWhatItClaims}, and no file or recipe holds a
 * realistic name, address, phone number or e-mail address ({@link #noFileOrRecipeHoldsARealisticNameAddressOrPhone},
 * with what that check can and cannot see in {@link CorpusChecks#realismFindings}).
 */
class SyntheticFilesTest {

    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    private static final Pattern KIT_LOT = Pattern.compile("^[A-Z0-9-]{3,20}$");

    /**
     * The eight offered tests, written here (plan section 5c, (b)), not read from the corpus (code review of S5-U1,
     * round 1, finding 1: no expectation is taken from what builds the file under test).
     */
    static final List<String> OFFERED_TESTS = List.of(
            "haemoglobin", "wbc", "glucose", "creatinine", "dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr");

    /** The glucose template's header, written here. */
    static final List<String> GLUCOSE_HEADER = List.of("accession_no", "glucose.value", "glucose.released_at");

    /** A claim about one file, proven from its bytes; it throws (an {@link AssertionError}) when the file is not so. */
    @FunctionalInterface
    interface Claim {
        void check(CorpusFile file) throws Exception;
    }

    /** The claim table: one claim per file of the corpus, by the file's name. */
    static final Map<String, Claim> CLAIMS = claims();

    /** The files that are valid uploads exactly as written (every other file has at least one problem). */
    static final Set<String> VALID_AS_WRITTEN = Set.of(
            "template/haemoglobin.csv",
            "template/wbc.csv",
            "template/glucose.csv",
            "template/creatinine.csv",
            "template/dengue_igm.csv",
            "template/hiv_elisa.csv",
            "template/hiv_rapid.csv",
            "template/syphilis_rpr.csv",
            // In the retired test's layout: valid by its form; the reader refuses the test (TEST_RETIRED), not the
            // rows.
            "retired/dengue_ns1.csv",
            // The three cases of (c)'s Excel table the reader cannot see: accepted as written.
            "excel/kit-lot-20-digits.csv",
            "excel/leading-zeros-dropped.csv",
            "excel/rounded-decimals.csv",
            // Accepted by (c): a byte order mark, an all-ASCII code-page file, empty trailing cells and rows.
            "encoding/bom.csv",
            "excel/code-page-ascii.csv",
            "excel/trailing-empty.csv",
            // Variants whose rows are valid; the classes they lead to are S5.8's.
            "variant/glucose-overlapping.csv",
            "variant/glucose-resaved.csv",
            "variant/glucose-different-value.csv",
            // A valid kit lot beginning with '-', for S5.17a's export check.
            "marker/kit-lot-dash.csv",
            // A valid row widened by empty cells to a record of exactly 64 KiB (code review round 1, finding 2).
            "size/empty-cells-to-64kib.csv",
            // Header cells exactly at the cell limit, as read (code review round 2): valid after (a)'s trimming.
            "header/cell-1000.csv",
            "header/trailing-spaces-1000.csv",
            "header/bom-first-cell-1000.csv");

    /** Every row of (c)'s Excel table, by its first column, with the corpus file that stands for it. */
    static final Map<String, String> EXCEL_TABLE = excelTable();

    static List<CorpusFile> corpus() {
        List<CorpusFile> files = new ArrayList<>(SyntheticFiles.all());
        files.addAll(HostileFiles.all());
        return files;
    }

    // ==== The claim table matches the corpus ====

    @Test
    void everyFileHasExactlyOneClaimAndEveryClaimAFile() {
        List<String> names = corpus().stream().map(CorpusFile::name).toList();
        assertThat(names).as("file names").doesNotHaveDuplicates();
        assertThat(new TreeSet<>(names)).isEqualTo(new TreeSet<>(CLAIMS.keySet()));
        assertThat(names).as("15 synthetic and 75 hostile files").hasSize(90);
        assertThat(VALID_AS_WRITTEN).allSatisfy(name -> assertThat(names).contains(name));
    }

    // ==== Each file is what it claims ====

    @Test
    void everyFileIsWhatItClaims() {
        Map<String, String> failures = new TreeMap<>();
        for (CorpusFile file : corpus()) {
            Claim claim = CLAIMS.get(file.name());
            if (claim == null) {
                failures.put(file.name(), "no claim");
                continue;
            }
            try {
                claim.check(file);
            } catch (Exception | AssertionError e) {
                String message = String.valueOf(e.getMessage()).strip();
                failures.put(
                        file.name(),
                        message.lines().findFirst().orElse(e.getClass().getSimpleName()));
            }
        }
        assertThat(failures).as("files that are not what they claim").isEmpty();
    }

    @Test
    void theFilesThatAreValidUploadsAreExactlyTheNamedOnes() {
        Map<String, Boolean> valid = new TreeMap<>();
        for (CorpusFile file : corpus()) {
            valid.put(file.name(), problems(file).isEmpty());
        }
        Set<String> validNames = valid.entrySet().stream()
                .filter(Map.Entry::getValue)
                .map(Map.Entry::getKey)
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(validNames).isEqualTo(new TreeSet<>(VALID_AS_WRITTEN));
    }

    @Test
    void everyRowOfTheExcelTableHasAFile() {
        Set<String> names = corpus().stream().map(CorpusFile::name).collect(Collectors.toSet());
        assertThat(EXCEL_TABLE).hasSize(17);
        assertThat(EXCEL_TABLE.values()).allSatisfy(name -> assertThat(names).contains(name));
    }

    @Test
    void theTemplatesAreThoseOfTheOfferedTestsAndOneRetiredLayout() {
        Map<String, TestSpec> specs = CorpusChecks.specs();
        Set<String> offered = specs.values().stream()
                .filter(spec -> !spec.code().equals("boolean_probe"))
                .filter(spec -> spec.importable() && !spec.retired())
                .map(TestSpec::code)
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(offered).isEqualTo(new TreeSet<>(OFFERED_TESTS)).isEqualTo(new TreeSet<>(SyntheticFiles.OFFERED));
        assertThat(specs.get("culture").importable())
                .as("culture is not importable")
                .isFalse();
        assertThat(specs.get("dengue_ns1").retired()).isTrue();
        assertThat(specs.get("dengue_ns1").importable()).isTrue();
        // The conditional rules the checks know are exactly the importable forms' allOf.
        Set<String> withAllOf = specs.values().stream()
                .filter(spec -> spec.importable() && spec.hasAllOf())
                .map(TestSpec::code)
                .collect(Collectors.toSet());
        assertThat(withAllOf).isEqualTo(CorpusChecks.RULES.keySet());
        // No shipped importable form has a boolean field (so the boolean file needs a test-only profile).
        assertThat(specs.values().stream()
                        .filter(spec -> !spec.code().equals("boolean_probe"))
                        .flatMap(spec -> spec.fields().stream())
                        .filter(field -> field.kind() == Kind.BOOLEAN))
                .isEmpty();
        // The corpus's own headers are the forms' projections.
        for (String test :
                Stream.concat(OFFERED_TESTS.stream(), Stream.of("dengue_ns1")).toList()) {
            assertThat(SyntheticFiles.header(test))
                    .as(test)
                    .isEqualTo(specs.get(test).header());
        }
    }

    @Test
    void theCorpusIsTheSameEveryTimeItIsMade() {
        assertThat(digests(corpus())).isEqualTo(digests(corpus()));
        List<byte[]> first =
                RequestRecipes.all().stream().map(RawRequest::whole).toList();
        List<byte[]> second =
                RequestRecipes.all().stream().map(RawRequest::whole).toList();
        for (int i = 0; i < first.size(); i++) {
            assertThat(Arrays.equals(first.get(i), second.get(i))).isTrue();
        }
        // Nothing large is written out: every file over 64 KiB is generated.
        assertThat(corpus())
                .filteredOn(file -> file.size() > 64 * 1024)
                .allSatisfy(file -> assertThat(file.source()).isEqualTo(CorpusFile.Source.GENERATED));
    }

    // ==== The independent checks themselves ====

    @Test
    void theRecordLengthIsMeasuredAsTheErratumDefinesIt() {
        // Erratum 1, E5's three examples.
        List<Rec> quotedBreak = parse("\"a\nb\",c\r\nx", ',');
        assertThat(quotedBreak).hasSize(2);
        assertThat(quotedBreak.get(0).length()).isEqualTo(9);
        assertThat(quotedBreak.get(0).cells()).containsExactly("a\nb", "c");
        List<Rec> lastWithout = parse("a,b\r\nx,y", ',');
        assertThat(lastWithout.get(1).length()).isEqualTo(3);
        assertThat(lastWithout.get(0).length()).isEqualTo(5);
        // A line ending at the end starts no record; an empty line is a record of one empty cell.
        assertThat(parse("a\r\n", ',')).hasSize(1);
        assertThat(parse("a\r\n\r\nb", ',').get(1).cells()).containsExactly("");
        assertThat(parse("a\rb\nc", ',')).hasSize(3);
        assertThatThrownBy(() -> parse("a\"b", ',')).isInstanceOf(CorpusChecks.NotCsv.class);
        assertThatThrownBy(() -> parse("\"ab", ',')).isInstanceOf(CorpusChecks.NotCsv.class);
    }

    @Test
    void theHandWrittenUtf8CheckAgreesWithTheJdkOnEdgesAndOnEveryFile() {
        Map<String, byte[]> edges = new LinkedHashMap<>();
        edges.put("ascii", bytes(0x41, 0x42));
        edges.put("two bytes", bytes(0xC3, 0xA9));
        edges.put("overlong", bytes(0x41, 0xC0, 0x80));
        edges.put("overlong three", bytes(0xE0, 0x80, 0x80));
        edges.put("surrogate", bytes(0x41, 0xED, 0xA0, 0x80));
        edges.put("above U+10FFFF", bytes(0xF4, 0x90, 0x80, 0x80));
        edges.put("F5", bytes(0xF5, 0x80, 0x80, 0x80));
        edges.put("lone continuation", bytes(0x41, 0x80));
        edges.put("truncated at the end", bytes(0x41, 0xE2, 0x82));
        edges.put("four bytes", bytes(0xF0, 0x9F, 0x98, 0x80));
        for (Map.Entry<String, byte[]> edge : edges.entrySet()) {
            assertThat(firstInvalidUtf8(edge.getValue()))
                    .as(edge.getKey())
                    .isEqualTo(CorpusChecks.firstInvalidUtf8ByTheJdk(edge.getValue()));
        }
        assertThat(firstInvalidUtf8(edges.get("overlong"))).isEqualTo(1);
        assertThat(firstInvalidUtf8(edges.get("truncated at the end"))).isEqualTo(1);
        assertThat(firstInvalidUtf8(edges.get("four bytes"))).isEqualTo(-1);
        for (CorpusFile file : corpus()) {
            byte[] bytes = file.bytes();
            assertThat(firstInvalidUtf8(bytes)).as(file.name()).isEqualTo(CorpusChecks.firstInvalidUtf8ByTheJdk(bytes));
        }
    }

    // ==== No realistic name, address, phone number or e-mail address ====

    @Test
    void noFileOrRecipeHoldsARealisticNameAddressOrPhone() {
        Map<String, List<String>> findings = new TreeMap<>();
        for (CorpusFile file : corpus()) {
            List<String> found = CorpusChecks.realismFindings(file.bytes());
            if (!found.isEmpty()) {
                findings.put(file.name(), found.subList(0, Math.min(3, found.size())));
            }
        }
        for (RawRequest recipe : RequestRecipes.all()) {
            List<String> found = CorpusChecks.realismFindings(recipe.whole());
            if (!found.isEmpty()) {
                findings.put("recipe " + recipe.name(), found.subList(0, Math.min(3, found.size())));
            }
        }
        assertThat(findings).isEmpty();
    }

    @Test
    void theRealismCheckFindsWhatItIsFor() {
        String template = SyntheticFiles.templateText("glucose");
        assertThat(CorpusChecks.realismFindings(ascii(template))).isEmpty();
        // A made-up word in a cell, also in lower case, in UTF-16 and percent-escaped; a phone shape; an e-mail shape;
        // a patient code. (The probe word is invented: no realistic name is written here either.)
        String probe = "Qwertina";
        assertThat(CorpusChecks.realismFindings(ascii(template + "NPHRL-261123-0101," + probe + ",x\r\n")))
                .singleElement()
                .asString()
                .contains("vocabulary (8 letters)");
        assertThat(CorpusChecks.realismFindings(ascii(template.replace("glucose.value", "glucose.value " + "qw"))))
                .hasSize(1);
        assertThat(CorpusChecks.realismFindings(HostileFiles.utf16le(template + probe)))
                .hasSize(1);
        assertThat(CorpusChecks.realismFindings(ascii("file=%51%77%65%72%74%69%6E%61")))
                .hasSize(1);
        assertThat(CorpusChecks.realismFindings(ascii(template + "555-0199\r\n")))
                .singleElement()
                .asString()
                .contains("phone");
        assertThat(CorpusChecks.realismFindings(ascii(template + "a(592)b\r\n")))
                .anyMatch(finding -> finding.contains("phone"));
        assertThat(CorpusChecks.realismFindings(ascii(template + "probe@example.org\r\n")))
                .anyMatch(finding -> finding.contains("e-mail"));
        assertThat(CorpusChecks.realismFindings(ascii(template + "P-7F3K9Q\r\n")))
                .anyMatch(finding -> finding.contains("patient code"));
        // A month abbreviation is a word outside a date; inside one it is a date.
        assertThat(CorpusChecks.realismFindings(ascii("Jan,04-Jan-27 10:30,12-Mar")))
                .hasSize(1);
        // Accession numbers and dates are not phone numbers.
        assertThat(CorpusChecks.realismFindings(ascii("NPHRL-261123-0101,2026-11-23 11:30")))
                .isEmpty();
    }

    // ==== The request recipes (E18) ====

    @Test
    void everyRequestRecipeIsWhatItClaims() throws Exception {
        Map<String, RawRequest> recipes = new LinkedHashMap<>();
        RequestRecipes.all().forEach(recipe -> recipes.put(recipe.name(), recipe));
        assertThat(recipes)
                .containsOnlyKeys(
                        "text-csv-template",
                        "chunked-without-length",
                        "multipart-template",
                        "form-encoded-template",
                        "six-mib-expecting-continue",
                        "six-mib-without-expect");
        byte[] template = SyntheticFiles.template("glucose").bytes();
        byte[] sixMiB = file("size/body-6mib.csv").bytes();
        for (RawRequest recipe : recipes.values()) {
            Head head = CorpusChecks.parseHead(recipe.head());
            assertThat(head.method()).as(recipe.name()).isEqualTo("POST");
            assertThat(head.target()).as(recipe.name()).isEqualTo("/api/v1/imports?department=haem-chem&test=glucose");
            assertThat(head.version()).as(recipe.name()).isEqualTo("HTTP/1.1");
            assertThat(head.headers()).as(recipe.name()).containsEntry("host", "localhost");
            boolean chunked = "chunked".equals(head.headers().get("transfer-encoding"));
            if (chunked) {
                assertThat(head.headers()).as(recipe.name()).doesNotContainKey("content-length");
            } else {
                assertThat(head.headers())
                        .as(recipe.name())
                        .containsEntry("content-length", Integer.toString(recipe.body().length))
                        .doesNotContainKey("transfer-encoding");
            }
            assertThat(head.headers().containsKey("expect"))
                    .as(recipe.name())
                    .isEqualTo(recipe.name().equals("six-mib-expecting-continue"));
        }
        RawRequest text = recipes.get("text-csv-template");
        assertThat(CorpusChecks.parseHead(text.head()).headers()).containsEntry("content-type", "text/csv");
        assertThat(text.body()).isEqualTo(template);

        // One chunk of 1 KiB and no last chunk: the size line, the data, CRLF, nothing more.
        RawRequest chunkedRecipe = recipes.get("chunked-without-length");
        assertThat(CorpusChecks.parseHead(chunkedRecipe.head()).headers())
                .containsEntry("transfer-encoding", "chunked")
                .containsEntry("content-type", "text/csv");
        byte[] chunk = chunkedRecipe.body();
        String sizeLine = "400\r\n";
        assertThat(Integer.parseInt("400", 16)).isEqualTo(1024);
        assertThat(new String(chunk, 0, sizeLine.length(), StandardCharsets.US_ASCII))
                .isEqualTo(sizeLine);
        assertThat(chunk).hasSize(sizeLine.length() + 1024 + 2);
        assertThat(Arrays.copyOfRange(chunk, sizeLine.length(), sizeLine.length() + 1024))
                .isEqualTo(Arrays.copyOf(file("size/rows-20001.csv").bytes(), 1024));
        assertThat(new String(chunk, chunk.length - 2, 2, StandardCharsets.US_ASCII))
                .isEqualTo("\r\n");

        // The template as one part of a multipart body.
        RawRequest multipart = recipes.get("multipart-template");
        String contentType = CorpusChecks.parseHead(multipart.head()).headers().get("content-type");
        assertThat(contentType).startsWith("multipart/form-data; boundary=");
        String boundary = contentType.substring("multipart/form-data; boundary=".length());
        String body = new String(multipart.body(), StandardCharsets.UTF_8);
        assertThat(body).startsWith("--" + boundary + "\r\n").endsWith("\r\n--" + boundary + "--\r\n");
        assertThat(body.split(Pattern.quote("--" + boundary), -1))
                .as("one part: opening, part, closing")
                .hasSize(3);
        int contentStart = body.indexOf("\r\n\r\n") + 4;
        assertThat(body.substring(body.indexOf("\r\n") + 2, contentStart))
                .contains("Content-Disposition: form-data; name=\"file\"; filename=\"glucose.csv\"");
        String content = body.substring(contentStart, body.length() - ("\r\n--" + boundary + "--\r\n").length());
        assertThat(content.getBytes(StandardCharsets.UTF_8)).isEqualTo(template);

        // The template as one form field.
        RawRequest form = recipes.get("form-encoded-template");
        assertThat(CorpusChecks.parseHead(form.head()).headers())
                .containsEntry("content-type", "application/x-www-form-urlencoded");
        String formBody = new String(form.body(), StandardCharsets.US_ASCII);
        assertThat(formBody).startsWith("file=").doesNotContain("&");
        assertThat(URLDecoder.decode(formBody.substring("file=".length()), StandardCharsets.UTF_8))
                .isEqualTo(new String(template, StandardCharsets.UTF_8));

        // The 6 MiB body, with and without Expect.
        RawRequest expecting = recipes.get("six-mib-expecting-continue");
        assertThat(CorpusChecks.parseHead(expecting.head()).headers())
                .containsEntry("expect", "100-continue")
                .containsEntry("content-length", "6291456");
        assertThat(expecting.body()).isEqualTo(sixMiB);
        assertThat(recipes.get("six-mib-without-expect").body()).isEqualTo(sixMiB);
        // Both declare text/csv (a size refusal, not a media-type one), and their heads differ only by Expect
        // (code review of S5-U1, round 1, suggestion 3).
        Map<String, String> withExpect =
                new LinkedHashMap<>(CorpusChecks.parseHead(expecting.head()).headers());
        Map<String, String> withoutExpect = CorpusChecks.parseHead(
                        recipes.get("six-mib-without-expect").head())
                .headers();
        assertThat(withExpect).containsEntry("content-type", "text/csv");
        assertThat(withoutExpect).containsEntry("content-type", "text/csv");
        assertThat(withExpect.remove("expect")).isEqualTo("100-continue");
        assertThat(withExpect).isEqualTo(withoutExpect);

        // A header added for the running server goes before the empty line, and the head stays well formed.
        RawRequest signed = text.withHeader("Authorization", "Bearer x");
        assertThat(CorpusChecks.parseHead(signed.head()).headers()).containsEntry("authorization", "Bearer x");
        assertThat(signed.body()).isEqualTo(text.body());
        assertThat(signed.whole()).hasSize(signed.head().length + signed.body().length);
    }

    // ==== The claims ====

    private static Map<String, Claim> claims() {
        Map<String, Claim> claims = new LinkedHashMap<>();
        for (String test : OFFERED_TESTS) {
            claims.put("template/" + test + ".csv", file -> validTemplate(file, test, 5));
        }
        claims.put("retired/dengue_ns1.csv", file -> {
            validTemplate(file, "dengue_ns1", 4);
            assertThat(CorpusChecks.specs().get(file.test()).retired()).isTrue();
        });
        claims.put("excel/kit-lot-20-digits.csv", SyntheticFilesTest::twentyDigitKitLot);
        claims.put("variant/glucose-overlapping.csv", SyntheticFilesTest::overlapping);
        claims.put("variant/glucose-resaved.csv", SyntheticFilesTest::resaved);
        claims.put("variant/glucose-duplicate-identity.csv", file -> {
            problemsAre(file, "row 2: DUPLICATE_IDENTITY", "row 6: DUPLICATE_IDENTITY");
            List<Rec> records = records(file);
            assertThat(records).hasSize(7);
            assertThat(records.get(2).cells().get(0))
                    .isEqualTo(records.get(6).cells().get(0));
            assertThat(records.get(2).cells().get(1))
                    .isNotEqualTo(records.get(6).cells().get(1));
        });
        claims.put("variant/glucose-different-value.csv", SyntheticFilesTest::differentValue);
        claims.put("wrong-profile/hiv-rapid-layout-with-markers.csv", SyntheticFilesTest::wrongProfile);

        claims.put("binary/zip-signature.csv", SyntheticFilesTest::zipShaped);
        claims.put("encoding/utf-16le.csv", SyntheticFilesTest::utf16);
        claims.put("encoding/latin-1.csv", SyntheticFilesTest::latin1);
        claims.put("bytes/nul.csv", SyntheticFilesTest::nul);
        claims.put("encoding/bom.csv", SyntheticFilesTest::bom);
        claims.put("encoding/late-bad-byte.csv", SyntheticFilesTest::lateBadByte);
        claims.put("encoding/truncated-end.csv", SyntheticFilesTest::truncatedEnd);
        // The lengths are literals: 2 MiB is 2,097,152 characters, over the 1 MiB hard bound (1,048,576).
        claims.put("size/record-2mib.csv", file -> {
            longRecord(file, 2_097_152, false, "file: RECORD_TOO_LONG");
            assertThat(records(file).get(1).length()).isGreaterThan(1_048_576);
        });
        claims.put(
                "size/record-64kib.csv",
                file -> longRecord(
                        file,
                        65_536,
                        true,
                        "row 1 glucose.value: NUMBER_BOUND",
                        "row 1 glucose.released_at: NOT_ISO_DATE_TIME",
                        "row 1: EXTRA_CELL"));
        claims.put("size/record-64kib-plus-one.csv", file -> longRecord(file, 65_537, true, "file: RECORD_TOO_LONG"));
        claims.put("size/record-1mib.csv", file -> longRecord(file, 1_048_576, false, "file: RECORD_TOO_LONG"));
        claims.put(
                "size/record-1mib-plus-one.csv", file -> longRecord(file, 1_048_577, false, "file: RECORD_TOO_LONG"));
        claims.put("size/empty-cells-to-64kib.csv", file -> emptyCellsTo(file, 65_536));
        claims.put(
                "size/empty-cells-to-64kib-plus-one.csv", file -> emptyCellsTo(file, 65_537, "file: RECORD_TOO_LONG"));
        claims.put("size/rows-10000.csv", file -> manyRows(file, 10_000));
        claims.put("size/rows-10001.csv", file -> manyRows(file, 10_001, "file: TOO_MANY_ROWS"));
        claims.put("size/rows-20000.csv", file -> manyRows(file, 20_000, "file: TOO_MANY_ROWS"));
        claims.put("size/rows-20001.csv", file -> manyRows(file, 20_001, "file: TOO_MANY_ROWS"));
        claims.put("size/body-6mib.csv", SyntheticFilesTest::sixMiB);
        claims.put("size/body-5mib.csv", SyntheticFilesTest::fiveMiB);
        claims.put("size/body-5mib-plus-one.csv", SyntheticFilesTest::fiveMiBPlusOne);
        claims.put("cell/cell-1000.csv", file -> cellOfLength(file, 1_000, "row 1 glucose.value: NUMBER_BOUND"));
        claims.put("cell/cell-1001.csv", file -> cellOfLength(file, 1_001, "row 1 glucose.value: CELL_TOO_LONG"));
        claims.put("cell/cell-32767.csv", file -> cellOfLength(file, 32_767, "row 1 glucose.value: CELL_TOO_LONG"));
        claims.put("cell/cell-32768.csv", file -> cellOfLength(file, 32_768, "row 1 glucose.value: CELL_TOO_LONG"));
        // Code review of S5-U1, round 2: header cells are measured raw, before trimming.
        claims.put("header/cell-1000.csv", file -> {
            paddedHeader(file, 1_000, "accession_no", 988);
            problemsAre(file);
        });
        claims.put("header/cell-1001.csv", file -> {
            paddedHeader(file, 1_001, "accession_no", 989);
            problemsAre(file, "header: CELL_TOO_LONG");
        });
        // Two faults in one header: the cell limit is reported, not the comparison (the cell is measured as the record
        // is read, E7; the comparison is made on trimmed cells, (a)).
        claims.put("header/cell-1001-wrong-name.csv", file -> {
            paddedHeader(file, 1_001, "accession_value", 986);
            problemsAre(file, "header: CELL_TOO_LONG");
        });
        // A file-wide limit is decided before the header's cells.
        claims.put("header/cell-1001-record-over-64kib.csv", file -> {
            List<Rec> records = records(file);
            assertThat(records.getFirst().length()).isEqualTo(65_537);
            assertThat(records.getFirst().cells().getFirst()).hasSize(1_001);
            assertThat(records.getFirst()
                            .cells()
                            .subList(3, records.getFirst().cells().size()))
                    .containsOnly("");
            problemsAre(file, "file: RECORD_TOO_LONG");
        });
        claims.put("header/trailing-spaces-1000.csv", file -> {
            trailingSpacesHeader(file, 1_000);
            problemsAre(file);
        });
        claims.put("header/trailing-spaces-1001.csv", file -> {
            trailingSpacesHeader(file, 1_001);
            problemsAre(file, "header: CELL_TOO_LONG");
        });
        claims.put("header/bom-first-cell-1000.csv", file -> {
            byte[] bytes = file.bytes();
            assertThat(Arrays.copyOf(bytes, 3)).isEqualTo(bytes(0xEF, 0xBB, 0xBF));
            assertThat(Arrays.copyOfRange(bytes, 3, bytes.length))
                    .isEqualTo(file("header/cell-1000.csv").bytes());
            // The mark is not part of the first cell (E5: the text after the mark is dropped; (a)).
            assertThat(records(file).getFirst().cells().getFirst()).hasSize(1_000);
            problemsAre(file);
        });
        claims.put("cell/beyond-1000.csv", file -> beyondTheLastColumn(file, 1_000, "row 1: EXTRA_CELL"));
        claims.put(
                "cell/beyond-1001.csv",
                file -> beyondTheLastColumn(file, 1_001, "row 1: CELL_TOO_LONG", "row 1: EXTRA_CELL"));
        // The limit is on a cell's content as the parser gives it (quotes removed, a doubled quote one character).
        claims.put(
                "cell/quoted-1000.csv",
                file -> quotedValue(
                        file, "7".repeat(1_000), "\"" + "7".repeat(1_000) + "\"", "row 1 glucose.value: NUMBER_BOUND"));
        claims.put(
                "cell/quoted-1001.csv",
                file -> quotedValue(
                        file,
                        "7".repeat(1_001),
                        "\"" + "7".repeat(1_001) + "\"",
                        "row 1 glucose.value: CELL_TOO_LONG"));
        claims.put(
                "cell/quoted-doubled-1000.csv",
                file -> quotedValue(
                        file,
                        "7".repeat(999) + "\"",
                        "\"" + "7".repeat(999) + "\"\"\"",
                        "row 1 glucose.value: NOT_A_NUMBER"));
        claims.put("row/spaces-only.csv", file -> {
            List<Rec> records = records(file);
            assertThat(records).hasSize(3);
            assertThat(records.get(2).cells()).containsExactly("  ", "  ", "  ");
            problemsAre(
                    file,
                    "row 2: ACCESSION_FORMAT",
                    "row 2 glucose.value: NOT_A_NUMBER",
                    "row 2 glucose.released_at: NOT_ISO_DATE_TIME");
        });
        claims.put("row/spaces-only-cell-1001.csv", file -> {
            List<Rec> records = records(file);
            assertThat(records).hasSize(3);
            assertThat(records.get(2).cells()).hasSize(3);
            assertThat(records.get(2).cells().getFirst()).hasSize(1_001).isBlank();
            assertThat(records.get(2).cells().subList(1, 3)).containsExactly(" ", " ");
            problemsAre(
                    file,
                    "row 2 accession_no: CELL_TOO_LONG",
                    "row 2 glucose.value: NOT_A_NUMBER",
                    "row 2 glucose.released_at: NOT_ISO_DATE_TIME");
        });
        claims.put("row/only-cell-1001.csv", file -> {
            List<Rec> records = records(file);
            assertThat(records).hasSize(3);
            assertThat(records.get(1).cells()).hasSize(3);
            assertThat(records.get(1).cells().get(0)).isEmpty();
            assertThat(records.get(1).cells().get(1)).hasSize(1_001).matches("7+");
            assertThat(records.get(1).cells().get(2)).isEmpty();
            problemsAre(
                    file,
                    "row 1: ACCESSION_FORMAT",
                    "row 1 glucose.value: CELL_TOO_LONG",
                    "row 1 glucose.released_at: REQUIRED");
        });
        // Code review of S5-U1, round 3 (decision D269): lengths are counted in UTF-16 code units, as E5 counts a
        // record.
        // No importable form has a text field that would accept a character outside the basic plane (the kit lot's
        // pattern is ASCII; the rest are numbers, codes, enums and dates), so the cells are glucose values and fail
        // the number grammar at the limit.
        claims.put(
                "cell/supplementary-1000-units.csv",
                file -> supplementaryCell(file, 998, 999, 1_000, 1_002, "row 1 glucose.value: NOT_A_NUMBER"));
        claims.put(
                "cell/supplementary-1001-units.csv",
                file -> supplementaryCell(file, 999, 1_000, 1_001, 1_003, "row 1 glucose.value: CELL_TOO_LONG"));
        // A header cell can hold the character only beside the name, so at the limit it is not the template: refused
        // as NOT_THE_TEMPLATE; one unit over, refused for its length first.
        claims.put(
                "header/supplementary-1000-units.csv",
                file -> supplementaryHeaderCell(file, 986, 999, 1_000, "header: NOT_THE_TEMPLATE"));
        claims.put(
                "header/supplementary-1001-units.csv",
                file -> supplementaryHeaderCell(file, 987, 1_000, 1_001, "header: CELL_TOO_LONG"));
        claims.put(
                "size/supplementary-record-64kib.csv",
                file -> supplementaryRecord(file, 65_536, 65_535, "row 1: EXTRA_CELL"));
        claims.put(
                "size/supplementary-record-64kib-plus-one.csv",
                file -> supplementaryRecord(file, 65_537, 65_536, "file: RECORD_TOO_LONG"));
        claims.put("header/duplicate-name.csv", SyntheticFilesTest::duplicateHeaderName);
        claims.put("header/empty-name.csv", SyntheticFilesTest::emptyHeaderName);
        claims.put("header/blank-first-record.csv", SyntheticFilesTest::blankFirstRecord);
        claims.put("numbers/out-of-bounds.csv", SyntheticFilesTest::outOfBounds);
        claims.put("formula/leading-signs.csv", SyntheticFilesTest::leadingSigns);

        claims.put("excel/semicolon.csv", SyntheticFilesTest::semicolon);
        claims.put("excel/code-page-ascii.csv", SyntheticFilesTest::codePageAscii);
        claims.put("excel/code-page-non-ascii.csv", SyntheticFilesTest::codePageNonAscii);
        claims.put(
                "excel/date-us.csv",
                file -> regionalDates(
                        file,
                        "M/d/yyyy H:mm",
                        "[1-9][0-9]?/[1-9][0-9]?/[0-9]{4} [0-9]{1,2}:[0-9]{2}",
                        "1/4/2027 10:30"));
        claims.put(
                "excel/date-day-first.csv",
                file -> regionalDates(
                        file, "dd/MM/yyyy HH:mm", "[0-9]{2}/[0-9]{2}/[0-9]{4} [0-9]{2}:[0-9]{2}", "04/01/2027 10:30"));
        claims.put(
                "excel/date-month-name.csv",
                file -> regionalDates(
                        file,
                        "dd-MMM-yy HH:mm",
                        "[0-9]{2}-[A-Z][a-z]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}",
                        "04-Jan-27 10:30"));
        claims.put("excel/date-without-time.csv", SyntheticFilesTest::dateWithoutTime);
        claims.put("excel/titre-as-time.csv", SyntheticFilesTest::titreAsTime);
        claims.put("excel/titre-as-fraction.csv", SyntheticFilesTest::titreAsFraction);
        claims.put("excel/scientific-kit-lot.csv", SyntheticFilesTest::scientificKitLot);
        claims.put("excel/scientific-number.csv", SyntheticFilesTest::scientificNumber);
        claims.put("excel/booleans.csv", SyntheticFilesTest::booleans);
        claims.put("excel/code-as-date.csv", SyntheticFilesTest::codeAsDate);
        claims.put("excel/thousands-separator.csv", SyntheticFilesTest::thousandsSeparator);
        claims.put("excel/trailing-empty.csv", SyntheticFilesTest::trailingEmpty);
        claims.put("excel/leading-zeros-dropped.csv", SyntheticFilesTest::leadingZerosDropped);
        claims.put("excel/rounded-decimals.csv", SyntheticFilesTest::roundedDecimals);
        claims.put("excel/quoted-comma.csv", SyntheticFilesTest::quotedComma);

        claims.put("marker/number-and-released-at.csv", file -> {
            problemsAre(
                    file,
                    "row 1 glucose.value: NOT_A_NUMBER",
                    "row 1 glucose.released_at: NOT_ISO_DATE_TIME",
                    "row 2 glucose.value: NOT_A_NUMBER",
                    "row 2 glucose.released_at: NOT_ISO_DATE_TIME");
            assertThat(cells(file, 1)).containsExactly("NPHRL-261123-0101", "XNAME-0001", "XNAME 0001");
            assertThat(cells(file, 2)).containsExactly("NPHRL-261123-0102", "XNAME 0001", "XNAME-0001");
        });
        claims.put("marker/kit-lot-not-conforming.csv", file -> {
            problemsAre(file, "row 1 dengue_igm.kit_lot: PATTERN");
            assertThat(cells(file, 1).get(3)).isEqualTo("XNAME 0001");
            assertThat(KIT_LOT.matcher("XNAME-0001").matches())
                    .as("the conforming form would be a kit lot")
                    .isTrue();
        });
        claims.put("marker/accession-malformed.csv", file -> {
            problemsAre(file, "row 1: ACCESSION_FORMAT");
            assertThat(cells(file, 1)).containsExactly("XNAME-0001", "5.4", "2026-11-23 11:30");
        });
        claims.put("marker/cell-beyond-last-column.csv", file -> {
            problemsAre(file, "row 1: EXTRA_CELL");
            assertThat(cells(file, 1)).containsExactly("NPHRL-261123-0101", "5.4", "2026-11-23 11:30", "XNAME-0001");
        });
        claims.put("marker/kit-lot-dash.csv", file -> {
            problemsAre(file);
            assertThat(cells(file, 1).get(3)).isEqualTo("-AB1");
        });
        claims.put("released-at/problems.csv", file -> {
            problemsAre(
                    file,
                    "row 1 glucose.released_at: REQUIRED",
                    "row 2 glucose.released_at: BEFORE_RECEIPT",
                    "row 3 glucose.released_at: AFTER_LATEST");
            assertThat(LocalDateTime.parse(cells(file, 3).get(2).replace(' ', 'T')))
                    .as("in the future whenever this runs")
                    .isAfter(LocalDateTime.now(GUYANA));
        });
        return claims;
    }

    // ==== Claims about valid files ====

    /**
     * A filled template: ASCII, no byte order mark, CRLF after every record and only there, the form's projection as
     * header (and the corpus's own header), every record as wide as the header, {@code rows} data rows, every row valid
     * by the form (no problem at all), every accession number once.
     */
    private static void validTemplate(CorpusFile file, String test, int rows) {
        assertThat(file.test()).isEqualTo(test);
        TestSpec spec = CorpusChecks.specs().get(test);
        assertThat(file.department()).isEqualTo(spec.department());
        byte[] bytes = file.bytes();
        assertThat(asciiOnly(bytes)).as("ASCII only").isTrue();
        String text = new String(bytes, StandardCharsets.US_ASCII);
        assertThat(text).as("CRLF only").endsWith("\r\n");
        assertThat(text.replace("\r\n", "")).as("no other line ending").doesNotContain("\r", "\n");
        List<Rec> records = parse(text, ',');
        assertThat(records.getFirst().cells()).isEqualTo(spec.header()).isEqualTo(SyntheticFiles.header(test));
        assertThat(records).hasSize(rows + 1);
        assertThat(records)
                .allSatisfy(record ->
                        assertThat(record.cells()).hasSize(spec.header().size()));
        problemsAre(file);
    }

    private static void twentyDigitKitLot(CorpusFile file) {
        problemsAre(file);
        List<Rec> records = records(file);
        assertThat(records).hasSize(3);
        String saved = "12345678901234500000";
        assertThat(SyntheticFiles.TWENTY_DIGIT_KIT_LOT_AS_SAVED).isEqualTo(saved);
        assertThat(records.subList(1, 3))
                .allSatisfy(record -> assertThat(record.cells().get(2)).isEqualTo(saved));
        assertThat(saved).hasSize(20).matches(KIT_LOT);
        BigDecimal typed = new BigDecimal("12345678901234567890");
        assertThat(SyntheticFiles.TWENTY_DIGIT_KIT_LOT_AS_TYPED).isEqualTo("12345678901234567890");
        assertThat(typed.precision()).isEqualTo(20);
        // Kept to 15 significant digits by truncation (as Microsoft documents), not by rounding.
        assertThat(typed.round(new MathContext(15, RoundingMode.DOWN)).toPlainString())
                .isEqualTo(saved);
        assertThat(typed.round(new MathContext(15, RoundingMode.HALF_UP)).toPlainString())
                .isNotEqualTo(saved);
    }

    private static void overlapping(CorpusFile file) {
        problemsAre(file);
        List<List<String>> rows = dataRows(file);
        List<List<String>> template = SyntheticFiles.templateRows("glucose");
        Map<String, List<String>> templateByAccession = new LinkedHashMap<>();
        template.forEach(row -> templateByAccession.put(row.get(0), row));
        List<List<String>> shared = rows.stream()
                .filter(row -> templateByAccession.containsKey(row.get(0)))
                .toList();
        assertThat(shared).as("rows of samples also in the template").hasSize(2);
        assertThat(shared).allSatisfy(row -> assertThat(row).isEqualTo(templateByAccession.get(row.get(0))));
        assertThat(rows).hasSize(5);
        // The periods (Guyana receipt days) overlap.
        LocalDate[] mine = receiptDays(SyntheticFiles.HAEM_CHEM, rows);
        LocalDate[] theirs = receiptDays(SyntheticFiles.HAEM_CHEM, template);
        assertThat(!mine[0].isAfter(theirs[1]) && !theirs[0].isAfter(mine[1]))
                .as("the periods overlap")
                .isTrue();
        assertThat(mine).containsExactly(LocalDate.of(2026, 11, 24), LocalDate.of(2026, 11, 25));
        assertThat(theirs).containsExactly(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 24));
    }

    private static void resaved(CorpusFile file) throws Exception {
        problemsAre(file);
        byte[] template = SyntheticFiles.template("glucose").bytes();
        assertThat(sha256(file.bytes())).isNotEqualTo(sha256(template));
        assertThat(cellsOf(records(file))).isEqualTo(cellsOf(parse(CorpusChecks.text(template), ',')));
        String text = new String(file.bytes(), StandardCharsets.US_ASCII);
        assertThat(text).doesNotContain("\r").doesNotEndWith("\n");
    }

    private static void differentValue(CorpusFile file) {
        problemsAre(file);
        Map<String, List<String>> template = new LinkedHashMap<>();
        SyntheticFiles.templateRows("glucose").forEach(row -> template.put(row.get(0), row));
        List<String> differingColumns = new ArrayList<>();
        int differingRows = 0;
        for (List<String> row : dataRows(file)) {
            List<String> theirs = template.get(row.get(0));
            assertThat(theirs).as("every row's sample is in the template").isNotNull();
            if (!row.equals(theirs)) {
                differingRows++;
                for (int c = 0; c < row.size(); c++) {
                    if (!row.get(c).equals(theirs.get(c))) {
                        differingColumns.add(GLUCOSE_HEADER.get(c));
                    }
                }
            }
        }
        assertThat(differingRows).isEqualTo(1);
        assertThat(differingColumns).containsExactly("glucose.value");
    }

    private static void wrongProfile(CorpusFile file) {
        assertThat(file.test()).isEqualTo("dengue_igm");
        problemsAre(file, "header: NOT_THE_TEMPLATE");
        List<Rec> records = records(file);
        assertThat(records.getFirst().cells())
                .isEqualTo(CorpusChecks.specs().get("hiv_rapid").header())
                .isNotEqualTo(CorpusChecks.specs().get("dengue_igm").header());
        Pattern marker = Pattern.compile("X(NAME|ADDR|PHONE|NOTE|DOB|DOCTOR|STAFF)[- ][0-9]{4}|90000001");
        List<String> cells = records.subList(1, records.size()).stream()
                .flatMap(record -> record.cells().stream())
                .toList();
        assertThat(cells).hasSize(12).allSatisfy(cell -> assertThat(cell).matches(marker));
        Set<String> families =
                cells.stream().map(cell -> cell.replaceAll("[- ][0-9]{4}$", "")).collect(Collectors.toSet());
        assertThat(families)
                .containsExactlyInAnyOrder(
                        "XNAME", "XADDR", "XPHONE", "XNOTE", "XDOB", "XDOCTOR", "XSTAFF", "90000001");
        assertThat(cells).anyMatch(cell -> KIT_LOT.matcher(cell).matches());
        assertThat(cells).anyMatch(cell -> !KIT_LOT.matcher(cell).matches());
    }

    // ==== Claims about bytes and encodings ====

    private static void zipShaped(CorpusFile file) {
        byte[] bytes = file.bytes();
        assertThat(Arrays.copyOf(bytes, 4)).isEqualTo(bytes(0x50, 0x4B, 0x03, 0x04));
        assertThat(count(bytes, 0x00)).as("NUL bytes").isGreaterThan(0);
        assertThat(firstInvalidUtf8(bytes)).isEqualTo(11);
        for (int i = 2; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            assertThat(b < 0x20 || (b >= 0x80 && b <= 0x9F))
                    .as("byte %d is a control (no letter, no text)", i)
                    .isTrue();
        }
        problemsAre(file, "file: NOT_UTF8");
    }

    private static void utf16(CorpusFile file) {
        byte[] bytes = file.bytes();
        assertThat(Arrays.copyOf(bytes, 2)).isEqualTo(bytes(0xFF, 0xFE));
        assertThat(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE))
                .isEqualTo(SyntheticFiles.templateText("glucose"));
        assertThat(count(bytes, 0x00)).as("one NUL after every ASCII character").isEqualTo((bytes.length - 2) / 2);
        assertThat(firstInvalidUtf8(bytes)).isZero();
        problemsAre(file, "file: NOT_UTF8");
    }

    private static void latin1(CorpusFile file) {
        byte[] bytes = file.bytes();
        int[] high = offsetsAtOrAbove(bytes, 0x80);
        assertThat(high).as("exactly one byte above ASCII").hasSize(1);
        int at = high[0];
        assertThat(bytes[at] & 0xFF).isEqualTo(0xA0);
        assertThat(new String(bytes, StandardCharsets.ISO_8859_1).charAt(at)).isEqualTo('\u00A0');
        assertThat(firstInvalidUtf8(bytes)).isEqualTo(at);
        assertThat(new String(bytes, 0, at, StandardCharsets.US_ASCII))
                .as("after data row 2's value")
                .endsWith("NPHRL-261123-0102,6.8");
        assertThat(without(bytes, at))
                .isEqualTo(SyntheticFiles.template("glucose").bytes());
        problemsAre(file, "file: NOT_UTF8");
    }

    private static void nul(CorpusFile file) {
        byte[] bytes = file.bytes();
        int[] nuls = offsetsOf(bytes, 0x00);
        assertThat(nuls).as("exactly one NUL").hasSize(1);
        assertThat(firstInvalidUtf8(bytes)).as("otherwise valid UTF-8").isEqualTo(-1);
        assertThat(new String(bytes, 0, nuls[0], StandardCharsets.US_ASCII))
                .as("inside data row 3's value")
                .endsWith("NPHRL-261123-0103,4.");
        assertThat(without(bytes, nuls[0]))
                .isEqualTo(SyntheticFiles.template("glucose").bytes());
        problemsAre(file, "file: NUL");
    }

    private static void bom(CorpusFile file) {
        byte[] bytes = file.bytes();
        assertThat(Arrays.copyOf(bytes, 3)).isEqualTo(bytes(0xEF, 0xBB, 0xBF));
        assertThat(Arrays.copyOfRange(bytes, 3, bytes.length))
                .isEqualTo(SyntheticFiles.template("glucose").bytes());
        problemsAre(file);
    }

    private static void lateBadByte(CorpusFile file) {
        byte[] bytes = file.bytes();
        int at = firstInvalidUtf8(bytes);
        assertThat(at).as("a bad byte").isPositive();
        assertThat(bytes[at] & 0xFF).isEqualTo(0xFF);
        byte[] repaired = without(bytes, at);
        assertThat(firstInvalidUtf8(repaired)).as("it is the only bad byte").isEqualTo(-1);
        String before = new String(bytes, 0, at, StandardCharsets.US_ASCII);
        assertThat(count(before, "\r\n"))
                .as("record ends before it: the header and 1,000 data rows")
                .isEqualTo(1_001);
        List<Rec> records = parse(new String(repaired, StandardCharsets.US_ASCII), ',');
        assertThat(records).hasSize(1 + 1_006);
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        assertThat(records).allSatisfy(record -> assertThat(record.cells()).hasSize(3));
        problemsAre(file, "file: NOT_UTF8");
    }

    private static void truncatedEnd(CorpusFile file) {
        byte[] bytes = file.bytes();
        int end = bytes.length;
        assertThat(Arrays.copyOfRange(bytes, end - 2, end)).isEqualTo(bytes(0xE2, 0x82));
        assertThat((bytes[end - 2] & 0xF0)).as("a lead byte of three").isEqualTo(0xE0);
        assertThat((bytes[end - 1] & 0xC0)).as("a continuation byte").isEqualTo(0x80);
        assertThat(Arrays.copyOf(bytes, end - 2))
                .isEqualTo(SyntheticFiles.template("glucose").bytes());
        assertThat(firstInvalidUtf8(bytes)).isEqualTo(end - 2);
        problemsAre(file, "file: NOT_UTF8");
    }

    // ==== Claims about sizes ====

    /**
     * The glucose header, then one record of exactly {@code length} characters as E5 counts them, made of cells of at
     * most 1,000 characters, and (when {@code followed}) the template's second row after it.
     */
    private static void longRecord(CorpusFile file, int length, boolean followed, String... expectedProblems) {
        assertThat(asciiOnly(file.bytes())).isTrue();
        List<Rec> records = records(file);
        assertThat(records).hasSize(followed ? 3 : 2);
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        Rec record = records.get(1);
        assertThat(record.length()).as("the record's length").isEqualTo(length);
        assertThat(record.cells()).allSatisfy(cell -> assertThat(cell.length()).isLessThanOrEqualTo(1_000));
        if (followed) {
            assertThat(records.get(2).cells()).containsExactly("NPHRL-261123-0102", "6.8", "2026-11-23 11:45");
        }
        problemsAre(file, expectedProblems);
    }

    /**
     * Exactly {@code rows} generated data rows (the literal count), each of 3 cells, accession numbers well formed and
     * unique, values 3.0 to 9.9, ISO releases; and the expected problems.
     */
    private static void manyRows(CorpusFile file, int rows, String... expectedProblems) {
        assertThat(asciiOnly(file.bytes())).isTrue();
        List<Rec> records = records(file);
        assertThat(records.size() - 1).as("data rows").isEqualTo(rows);
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        Set<String> accessions = new HashSet<>();
        Pattern accession = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");
        for (Rec record : records.subList(1, records.size())) {
            List<String> cells = record.cells();
            assertThat(cells).hasSize(3);
            assertThat(accession.matcher(cells.get(0)).matches()).isTrue();
            assertThat(accessions.add(cells.get(0)))
                    .as("accession numbers once each")
                    .isTrue();
            BigDecimal value = new BigDecimal(cells.get(1));
            assertThat(value).isBetween(new BigDecimal("3.0"), new BigDecimal("9.9"));
            assertThat(cells.get(2)).matches("2026-11-0[1-3] 14:00");
        }
        if (expectedProblems.length > 0) {
            problemsAre(file, expectedProblems);
        } else {
            onlyUnknownSamples(file, rows);
        }
    }

    /**
     * No problem of the file as a whole: every data row (all {@code rows} of them) has exactly one problem, its
     * synthetic sample not being among the corpus's samples.
     */
    private static void onlyUnknownSamples(CorpusFile file, int rows) {
        List<String> problems = problems(file);
        assertThat(problems).hasSize(rows);
        for (int r = 0; r < rows; r++) {
            assertThat(problems.get(r)).isEqualTo("row " + (r + 1) + ": SAMPLE_UNKNOWN");
        }
    }

    private static void sixMiB(CorpusFile file) {
        assertThat(file.size()).isEqualTo(6_291_456).isGreaterThan(5_242_880).isLessThan(10_485_760);
        assertThat(asciiOnly(file.bytes())).isTrue();
        List<Rec> records = records(file);
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        assertThat(records).allSatisfy(record -> assertThat(record.cells()).hasSize(3));
        assertThat(new String(file.bytes(), StandardCharsets.US_ASCII)).endsWith("\r\n");
        problemsAre(file, "file: TOO_LARGE");
    }

    /**
     * Exactly 5 MiB (5,242,880 bytes): the glucose header and 9,000 rows, each widened by one extra cell of digits,
     * every record under 64 KiB and every cell under 1,000 characters: of the file-wide limits only the size is
     * reached, and exactly (no file problem; each row's problems are its unknown sample and its extra cell).
     */
    private static void fiveMiB(CorpusFile file) {
        assertThat(file.size()).isEqualTo(5_242_880);
        List<Rec> records = records(file);
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        assertThat(records).hasSize(9_001);
        assertThat(records).allSatisfy(record -> {
            assertThat(record.length()).isLessThan(65_536);
            assertThat(record.cells())
                    .allSatisfy(cell -> assertThat(cell.length()).isLessThan(1_000));
        });
        List<String> problems = problems(file);
        assertThat(problems).hasSize(18_000);
        for (int r = 1; r <= 9_000; r++) {
            assertThat(problems.subList(2 * r - 2, 2 * r))
                    .containsExactly("row " + r + ": SAMPLE_UNKNOWN", "row " + r + ": EXTRA_CELL");
        }
    }

    /** The 5 MiB body with exactly one more byte (one more digit in one row's extra cell). */
    private static void fiveMiBPlusOne(CorpusFile file) {
        assertThat(file.size()).isEqualTo(5_242_881);
        byte[] atTheLimit = file("size/body-5mib.csv").bytes();
        byte[] bytes = file.bytes();
        int differs = Arrays.mismatch(bytes, atTheLimit);
        assertThat(differs).isPositive();
        assertThat(bytes[differs]).isEqualTo((byte) '7');
        assertThat(without(bytes, differs)).isEqualTo(atTheLimit);
        problemsAre(file, "file: TOO_LARGE");
    }

    /**
     * The glucose template's first row, then empty cells, the record exactly {@code length} characters (E5) and every
     * cell after the third empty: under the limit a valid upload (the empty trailing cells are ignored only after the
     * record has been measured), over it refused.
     */
    private static void emptyCellsTo(CorpusFile file, int length, String... expectedProblems) {
        List<Rec> records = records(file);
        assertThat(records).hasSize(2);
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        Rec record = records.get(1);
        assertThat(record.length()).as("the record's length").isEqualTo(length);
        assertThat(record.cells().subList(0, 3)).containsExactly("NPHRL-261123-0101", "5.4", "2026-11-23 11:30");
        assertThat(record.cells().subList(3, record.cells().size())).containsOnly("");
        problemsAre(file, expectedProblems);
    }

    /**
     * Row 1's value is exactly {@code length} digits {@code 7}, its record far under 64 KiB; row 2 is valid.
     */
    private static void cellOfLength(CorpusFile file, int length, String expectedProblem) {
        List<Rec> records = records(file);
        assertThat(records).hasSize(3);
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        String value = records.get(1).cells().get(1);
        assertThat(value).hasSize(length).matches("7+");
        assertThat(records.get(1).cells()).hasSize(3);
        assertThat(records.get(1).length()).isLessThan(65_536);
        assertThat(records.get(2).cells()).containsExactly("NPHRL-261123-0102", "6.8", "2026-11-23 11:45");
        problemsAre(file, expectedProblem);
    }

    /**
     * The glucose header whose first cell is {@code spaces} spaces and then {@code name}, {@code width} characters in
     * all as read, the other header cells as the template's, the record under 64 KiB, then the template's five rows.
     */
    private static void paddedHeader(CorpusFile file, int width, String name, int spaces) {
        List<Rec> records = records(file);
        List<String> header = records.getFirst().cells();
        assertThat(header).hasSize(3);
        assertThat(header.getFirst()).hasSize(width).isEqualTo(" ".repeat(spaces) + name);
        assertThat(header.subList(1, 3)).containsExactly("glucose.value", "glucose.released_at");
        assertThat(records.getFirst().length()).isLessThan(65_536);
        assertThat(records).hasSize(6);
    }

    /** The glucose header with a fourth cell of exactly {@code spaces} spaces, then the template's five rows. */
    private static void trailingSpacesHeader(CorpusFile file, int spaces) {
        List<Rec> records = records(file);
        List<String> header = records.getFirst().cells();
        assertThat(header).hasSize(4);
        assertThat(header.subList(0, 3)).isEqualTo(GLUCOSE_HEADER);
        assertThat(header.get(3)).hasSize(spaces).isBlank().matches(" +");
        assertThat(records).hasSize(6);
    }

    /** Sample 1's valid row with a fourth cell of exactly {@code length} digits; the template's row 2 after it. */
    private static void beyondTheLastColumn(CorpusFile file, int length, String... expectedProblems) {
        List<Rec> records = records(file);
        assertThat(records).hasSize(3);
        List<String> cells = records.get(1).cells();
        assertThat(cells.subList(0, 3)).containsExactly("NPHRL-261123-0101", "5.4", "2026-11-23 11:30");
        assertThat(cells.get(3)).hasSize(length).matches("7+");
        assertThat(cells).hasSize(4);
        problemsAre(file, expectedProblems);
    }

    /**
     * Sample 1's row whose value cell is written in the file as {@code raw} (with its quotes) and read as
     * {@code content}; the template's row 2 after it.
     */
    private static void quotedValue(CorpusFile file, String content, String raw, String expectedProblem) {
        String text = new String(file.bytes(), StandardCharsets.US_ASCII);
        assertThat(text).contains("NPHRL-261123-0101," + raw + ",2026-11-23 11:30\r\n");
        Rec record = records(file).get(1);
        assertThat(record.cells().get(1)).isEqualTo(content);
        assertThat(record.quoted().get(1)).isTrue();
        assertThat(record.cells()).hasSize(3);
        problemsAre(file, expectedProblem);
    }

    /** U+1F600, built here from its code point (not taken from the corpus). */
    private static final String U1F600 = new String(Character.toChars(0x1F600));

    /**
     * Sample 1's value is {@code digits} digits {@code 7} and then U+1F600: {@code codePoints} code points,
     * {@code units} UTF-16 units and {@code bytes} UTF-8 bytes (all literals); the template's row 2 after it.
     */
    private static void supplementaryCell(
            CorpusFile file, int digits, int codePoints, int units, int bytes, String expectedProblem) {
        List<Rec> records = records(file);
        assertThat(records).hasSize(3);
        String value = records.get(1).cells().get(1);
        assertThat(value).isEqualTo("7".repeat(digits) + U1F600);
        assertThat(value.codePointCount(0, value.length())).as("code points").isEqualTo(codePoints);
        assertThat(value.length()).as("UTF-16 units").isEqualTo(units);
        assertThat(value.getBytes(StandardCharsets.UTF_8)).as("UTF-8 bytes").hasSize(bytes);
        assertThat(records.get(1).cells()).hasSize(3);
        assertThat(records.get(2).cells()).containsExactly("NPHRL-261123-0102", "6.8", "2026-11-23 11:45");
        problemsAre(file, expectedProblem);
    }

    /** The first header cell is {@code spaces} spaces, U+1F600 and {@code accession_no}; counts as literals. */
    private static void supplementaryHeaderCell(
            CorpusFile file, int spaces, int codePoints, int units, String expectedProblem) {
        List<Rec> records = records(file);
        String first = records.getFirst().cells().getFirst();
        assertThat(first).isEqualTo(" ".repeat(spaces) + U1F600 + "accession_no");
        assertThat(first.codePointCount(0, first.length())).as("code points").isEqualTo(codePoints);
        assertThat(first.length()).as("UTF-16 units").isEqualTo(units);
        assertThat(records.getFirst().cells().subList(1, 3)).containsExactly("glucose.value", "glucose.released_at");
        assertThat(records).hasSize(6);
        problemsAre(file, expectedProblem);
    }

    /**
     * Sample 1's valid row, empty cells and a last cell U+1F600: a record of {@code units} UTF-16 units (E5, its CRLF
     * included) and {@code codePoints} code points, both literals.
     */
    private static void supplementaryRecord(CorpusFile file, int units, int codePoints, String expectedProblem) {
        String text = CorpusChecks.text(file.bytes());
        List<Rec> records = records(file);
        assertThat(records).hasSize(2);
        Rec record = records.get(1);
        assertThat(record.length()).as("UTF-16 units").isEqualTo(units);
        assertThat(text.codePointCount(record.start(), record.end()))
                .as("code points")
                .isEqualTo(codePoints);
        assertThat(record.cells().subList(0, 3)).containsExactly("NPHRL-261123-0101", "5.4", "2026-11-23 11:30");
        assertThat(record.cells().getLast()).isEqualTo(U1F600);
        assertThat(record.cells().subList(3, record.cells().size() - 1)).containsOnly("");
        problemsAre(file, expectedProblem);
    }

    // ==== Claims about headers, numbers and formula-looking cells ====

    private static void duplicateHeaderName(CorpusFile file) {
        problemsAre(file, "header: NOT_THE_TEMPLATE");
        List<String> header = records(file).getFirst().cells();
        Map<String, Long> counts =
                header.stream().collect(Collectors.groupingBy(name -> name, TreeMap::new, Collectors.counting()));
        assertThat(counts.entrySet().stream().filter(entry -> entry.getValue() > 1))
                .singleElement()
                .satisfies(entry -> assertThat(entry.getValue()).isEqualTo(2));
        assertThat(header).doesNotContain("");
    }

    private static void emptyHeaderName(CorpusFile file) {
        problemsAre(file, "header: NOT_THE_TEMPLATE");
        List<String> header = records(file).getFirst().cells();
        assertThat(header.stream().filter(String::isEmpty)).hasSize(1);
        assertThat(header.indexOf(""))
                .as("an empty name before the last one, not trailing")
                .isEqualTo(1);
        assertThat(header.getLast()).isNotEmpty();
        assertThat(new HashSet<>(header)).hasSameSizeAs(header);
    }

    /**
     * A blank first record, then the glucose template, refuses the file at the header (approved (a); DEFERRED 88): the
     * header is the first record, blank or not.
     */
    private static void blankFirstRecord(CorpusFile file) {
        problemsAre(file, "header: NOT_THE_TEMPLATE");
        assertThat(records(file).getFirst().cells()).containsExactly("");
        assertThat(new String(file.bytes(), java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo("\r\n" + SyntheticFiles.templateText("glucose"));
    }

    private static void outOfBounds(CorpusFile file) {
        problemsAre(
                file,
                "row 1 glucose.value: ABOVE_MAXIMUM",
                "row 2 glucose.value: BELOW_MINIMUM",
                "row 3 glucose.value: NUMBER_BOUND",
                "row 4 glucose.value: NUMBER_BOUND",
                "row 5 glucose.value: NUMBER_BOUND");
        int maxLength = CorpusChecks.maxNumberLength();
        // Item 51's bounds, pinned as the plan's numbers (JsonRequestReader is the production source).
        assertThat(maxLength).isEqualTo(120);
        assertThat(JsonRequestReader.MAX_NUMBER_SCALE).isEqualTo(50);
        assertThat(JsonRequestReader.MAX_INTEGER_DIGITS).isEqualTo(30);
        assertThat(JsonRequestReader.MAX_NUMBER_PRECISION).isEqualTo(100);
        // Row 3: over the length bound only (leading zeros keep value, scale and digits small).
        String length = cells(file, 3).get(1);
        BigDecimal lengthValue = new BigDecimal(length);
        assertThat(length).hasSize(maxLength + 1);
        assertThat(lengthValue.scale()).isEqualTo(1);
        assertThat(CorpusChecks.integerDigits(lengthValue)).isEqualTo(1);
        assertThat(lengthValue).isEqualByComparingTo("5.4");
        // Row 4: over the scale bound only.
        String scale = cells(file, 4).get(1);
        BigDecimal scaleValue = new BigDecimal(scale);
        assertThat(scaleValue.scale()).isEqualTo(51);
        assertThat(scale.length()).isLessThanOrEqualTo(maxLength);
        assertThat(scaleValue).isBetween(new BigDecimal("0.5"), new BigDecimal("60.0"));
        // Row 5: 31 digits before the point (and above the form's maximum).
        BigDecimal digits = new BigDecimal(cells(file, 5).get(1));
        assertThat(CorpusChecks.integerDigits(digits)).isEqualTo(31);
        assertThat(digits.scale()).isZero();
    }

    private static void leadingSigns(CorpusFile file) {
        problemsAre(
                file,
                "row 1 dengue_igm.kit_lot: PATTERN",
                "row 2 dengue_igm.kit_lot: PATTERN",
                "row 3 dengue_igm.kit_lot: PATTERN",
                "row 4 dengue_igm.kit_lot: PATTERN",
                "row 5 dengue_igm.od_value: NOT_A_NUMBER");
        List<String> formulaCells = List.of(
                cells(file, 1).get(3),
                cells(file, 2).get(3),
                cells(file, 3).get(3),
                cells(file, 4).get(3),
                cells(file, 5).get(2));
        assertThat(formulaCells.stream().map(cell -> cell.charAt(0)).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder('=', '+', '@', '-');
        // Inert: after the sign, only digits and '+'; no function, no reference, no link.
        assertThat(formulaCells).allSatisfy(cell -> assertThat(cell).matches("[=+@-][0-9+]{1,8}"));
    }

    // ==== Claims about Excel's table ====

    private static void semicolon(CorpusFile file) {
        String text = new String(file.bytes(), StandardCharsets.US_ASCII);
        String headerLine = text.substring(0, text.indexOf("\r\n"));
        assertThat(headerLine).contains(";").doesNotContain(",");
        assertThat(text).doesNotContain(",");
        List<Rec> records = parse(text, ';');
        assertThat(records.getFirst().cells()).isEqualTo(GLUCOSE_HEADER);
        assertThat(cellsOf(records.subList(1, records.size()))).isEqualTo(SyntheticFiles.templateRows("glucose"));
        problemsAre(file, "header: NOT_THE_TEMPLATE");
    }

    private static void codePageAscii(CorpusFile file) {
        byte[] bytes = file.bytes();
        assertThat(asciiOnly(bytes)).isTrue();
        assertThat(new String(bytes, Charset.forName("windows-1252")))
                .isEqualTo(new String(bytes, StandardCharsets.UTF_8))
                .isEqualTo(SyntheticFiles.templateText("hiv_elisa"));
        problemsAre(file);
    }

    private static void codePageNonAscii(CorpusFile file) {
        byte[] bytes = file.bytes();
        int[] high = offsetsAtOrAbove(bytes, 0x80);
        assertThat(high).hasSize(1);
        int at = high[0];
        assertThat(bytes[at] & 0xFF).isEqualTo(0x96);
        assertThat(new String(bytes, Charset.forName("windows-1252")).charAt(at))
                .as("an en dash in the Windows code page")
                .isEqualTo('\u2013');
        assertThat(new String(bytes, StandardCharsets.ISO_8859_1).charAt(at))
                .as("a control in Latin-1: the byte is the code page's own")
                .isEqualTo('\u0096');
        assertThat(firstInvalidUtf8(bytes)).isEqualTo(at);
        assertThat(new String(bytes, 0, at, StandardCharsets.US_ASCII)).endsWith("NPHRL-261123-0201,POSITIVE,1.245,KL");
        problemsAre(file, "file: NOT_UTF8");
    }

    /**
     * Every release time written in one regional form: the plan's example first, each the rewrite (by {@code format})
     * of a known time, matching the form's shape, and none in the accepted form; the other cells as the template's.
     */
    private static void regionalDates(CorpusFile file, String format, String shape, String example) {
        problemsAre(
                file,
                "row 1 glucose.released_at: NOT_ISO_DATE_TIME",
                "row 2 glucose.released_at: NOT_ISO_DATE_TIME",
                "row 3 glucose.released_at: NOT_ISO_DATE_TIME");
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(format, Locale.ENGLISH);
        List<List<String>> rows = dataRows(file);
        assertThat(rows.getFirst().get(2)).isEqualTo(example);
        String[] iso = {"2027-01-04T10:30", "2027-01-04T15:45", "2027-01-05T09:05"};
        List<List<String>> firstCells = List.of(
                List.of("NPHRL-261123-0101", "5.4"),
                List.of("NPHRL-261123-0102", "6.8"),
                List.of("NPHRL-261123-0103", "4.2"));
        for (int r = 0; r < rows.size(); r++) {
            String released = rows.get(r).get(2);
            assertThat(released).matches(shape);
            assertThat(released).isEqualTo(formatter.format(LocalDateTime.parse(iso[r])));
            assertThat(rows.get(r).subList(0, 2)).isEqualTo(firstCells.get(r));
        }
        assertThat(rows).hasSize(3);
    }

    private static void dateWithoutTime(CorpusFile file) {
        problemsAre(
                file,
                "row 1 glucose.released_at: NOT_ISO_DATE_TIME",
                "row 2 glucose.released_at: NOT_ISO_DATE_TIME",
                "row 3 glucose.released_at: NOT_ISO_DATE_TIME");
        for (int r = 1; r <= 3; r++) {
            String released = cells(file, r).get(2);
            assertThat(released).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}");
            assertThat(LocalDate.parse(released)).isEqualTo(LocalDate.of(2026, 11, 23));
        }
    }

    private static void titreAsTime(CorpusFile file) {
        problemsAre(
                file,
                "row 1 syphilis_rpr.titre: NOT_AN_ALLOWED_VALUE",
                "row 2 syphilis_rpr.titre: NOT_AN_ALLOWED_VALUE");
        LocalTime eightAsTime = LocalTime.parse("1:8", DateTimeFormatter.ofPattern("H:m"));
        assertThat(cells(file, 1).get(2)).isEqualTo("1:08");
        assertThat(LocalTime.parse("1:08", DateTimeFormatter.ofPattern("H:mm"))).isEqualTo(eightAsTime);
        assertThat(cells(file, 2).get(2)).isEqualTo("01:08:00");
        assertThat(LocalTime.parse("01:08:00", DateTimeFormatter.ofPattern("HH:mm:ss")))
                .isEqualTo(eightAsTime);
        FieldSpec titre = field("syphilis_rpr", "titre");
        assertThat(titre.labels()).containsEntry("8", "1:8");
    }

    private static void titreAsFraction(CorpusFile file) {
        problemsAre(file, "row 1 syphilis_rpr.titre: NOT_AN_ALLOWED_VALUE");
        // 1:8 read as 01:08 is 68 minutes, a fraction of a day; Excel shows it with four decimals.
        BigDecimal fraction = BigDecimal.valueOf(68).divide(BigDecimal.valueOf(1440), 4, RoundingMode.HALF_UP);
        assertThat(cells(file, 1).get(2)).isEqualTo(fraction.toPlainString()).isEqualTo("0.0472");
    }

    private static void scientificKitLot(CorpusFile file) {
        problemsAre(file, "row 1 dengue_igm.kit_lot: PATTERN");
        String cell = cells(file, 1).get(3);
        assertThat(cell).isEqualTo("1.23457E+11");
        // A 12-digit kit lot shown by a General cell with six significant digits.
        BigDecimal typed = new BigDecimal("123456789012");
        assertThat(typed.round(new MathContext(6, RoundingMode.HALF_UP))).isEqualByComparingTo(new BigDecimal(cell));
    }

    private static void scientificNumber(CorpusFile file) {
        problemsAre(file, "row 1 glucose.value: NOT_A_NUMBER");
        String cell = cells(file, 1).get(1);
        assertThat(cell).matches("[0-9](\\.[0-9]+)?E[+-][0-9]{2}");
        assertThat(new BigDecimal(cell)).isEqualByComparingTo("0.00001");
    }

    private static void booleans(CorpusFile file) {
        assertThat(file.test()).isEqualTo("boolean_probe");
        problemsAre(file, "row 5 boolean_probe.control_passed: NOT_TRUE_OR_FALSE");
        assertThat(dataRows(file).stream().map(row -> row.get(1)))
                .containsExactly("TRUE", "FALSE", "true", "false", "YES");
    }

    private static void codeAsDate(CorpusFile file) {
        problemsAre(file, "row 1 dengue_igm.kit_lot: PATTERN");
        MonthDay typed = MonthDay.parse("3-12", DateTimeFormatter.ofPattern("M-d"));
        assertThat(cells(file, 1).get(3))
                .isEqualTo(DateTimeFormatter.ofPattern("dd-MMM", Locale.ENGLISH).format(typed))
                .isEqualTo("12-Mar");
    }

    private static void thousandsSeparator(CorpusFile file) {
        problemsAre(file, "row 1 glucose.value: NOT_A_NUMBER");
        Rec record = records(file).get(1);
        assertThat(record.cells()).hasSize(3);
        assertThat(record.cells().get(1)).isEqualTo("1,234");
        assertThat(record.quoted().get(1))
                .as("quoted in the file, as RFC 4180 needs")
                .isTrue();
    }

    private static void trailingEmpty(CorpusFile file) {
        problemsAre(file);
        List<Rec> records = records(file);
        assertThat(records).hasSize(1 + 5 + 2);
        assertThat(records).allSatisfy(record -> {
            assertThat(record.cells()).hasSize(5);
            assertThat(record.cells().subList(3, 5)).containsOnly("");
        });
        assertThat(records.subList(6, 8))
                .allSatisfy(record -> assertThat(record.cells()).containsOnly(""));
        assertThat(records.getFirst().cells().subList(0, 3)).isEqualTo(GLUCOSE_HEADER);
    }

    private static void leadingZerosDropped(CorpusFile file) {
        problemsAre(file);
        String kitLot = cells(file, 1).get(3);
        assertThat(kitLot).isEqualTo(new BigInteger("00123").toString()).matches(KIT_LOT);
    }

    private static void roundedDecimals(CorpusFile file) {
        problemsAre(file);
        String od = cells(file, 1).get(2);
        assertThat(od)
                .isEqualTo(new BigDecimal("0.512")
                        .setScale(1, RoundingMode.HALF_UP)
                        .toPlainString());
        int formDecimals = CorpusChecks.json("/config/forms/serology/dengue_igm.v1.schema.json")
                .get("properties")
                .get("od_value")
                .get("x-decimals")
                .asInt();
        assertThat(new BigDecimal(od).scale()).isLessThan(formDecimals);
    }

    private static void quotedComma(CorpusFile file) {
        problemsAre(file, "row 2 dengue_igm.kit_lot: PATTERN");
        List<Rec> records = records(file);
        assertThat(records).hasSize(3);
        assertThat(records).allSatisfy(record -> {
            assertThat(record.cells()).hasSize(5);
            assertThat(record.quoted()).containsOnly(true);
        });
        assertThat(records.stream().flatMap(record -> record.cells().stream()).filter(cell -> cell.contains(",")))
                .containsExactly("KL-2611,B");
    }

    // ==== Helpers ====

    private static void problemsAre(CorpusFile file, String... expected) {
        assertThat(problems(file)).as("problems").containsExactly(expected);
    }

    /** The records of a file that is valid UTF-8 (byte order mark dropped), with commas. */
    private static List<Rec> records(CorpusFile file) {
        assertThat(firstInvalidUtf8(file.bytes())).as("valid UTF-8").isEqualTo(-1);
        return parse(CorpusChecks.text(file.bytes()), ',');
    }

    private static List<String> cells(CorpusFile file, int dataRow) {
        return records(file).get(dataRow).cells();
    }

    private static List<List<String>> dataRows(CorpusFile file) {
        List<Rec> records = records(file);
        return cellsOf(records.subList(1, records.size()));
    }

    private static List<List<String>> cellsOf(List<Rec> records) {
        return records.stream().map(Rec::cells).toList();
    }

    private static FieldSpec field(String test, String name) {
        return CorpusChecks.specs().get(test).fields().stream()
                .filter(field -> field.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static LocalDate[] receiptDays(String department, List<List<String>> rows) {
        List<LocalDate> days = rows.stream()
                .map(row -> CorpusSamples.find(department, row.get(0))
                        .orElseThrow()
                        .receivedAt()
                        .toLocalDate())
                .sorted()
                .toList();
        return new LocalDate[] {days.getFirst(), days.getLast()};
    }

    private static CorpusFile file(String name) {
        return corpus().stream()
                .filter(file -> file.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static Map<String, String> digests(List<CorpusFile> files) {
        Map<String, String> digests = new TreeMap<>();
        files.forEach(file -> digests.put(file.name(), sha256(file.bytes())));
        return digests;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean asciiOnly(byte[] bytes) {
        for (byte b : bytes) {
            if (b < 0) {
                return false;
            }
        }
        return true;
    }

    private static int count(byte[] bytes, int value) {
        return offsetsOf(bytes, value).length;
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            count++;
        }
        return count;
    }

    private static int[] offsetsOf(byte[] bytes, int value) {
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < bytes.length; i++) {
            if ((bytes[i] & 0xFF) == value) {
                offsets.add(i);
            }
        }
        return offsets.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int[] offsetsAtOrAbove(byte[] bytes, int value) {
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < bytes.length; i++) {
            if ((bytes[i] & 0xFF) >= value) {
                offsets.add(i);
            }
        }
        return offsets.stream().mapToInt(Integer::intValue).toArray();
    }

    private static byte[] without(byte[] bytes, int at) {
        byte[] shorter = new byte[bytes.length - 1];
        System.arraycopy(bytes, 0, shorter, 0, at);
        System.arraycopy(bytes, at + 1, shorter, at, bytes.length - at - 1);
        return shorter;
    }

    private static byte[] bytes(int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            bytes[i] = (byte) values[i];
        }
        return bytes;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static Map<String, String> excelTable() {
        Map<String, String> table = new LinkedHashMap<>();
        table.put("The list separator of the regional settings", "excel/semicolon.csv");
        table.put("Saved in the Windows code page, not UTF-8 (ASCII only)", "excel/code-page-ascii.csv");
        table.put("Saved in the Windows code page, not UTF-8 (a non-ASCII byte)", "excel/code-page-non-ascii.csv");
        table.put("A byte order mark", "encoding/bom.csv");
        table.put("Every date or date-time cell rewritten in the regional form", "excel/date-us.csv");
        table.put("A date without its time", "excel/date-without-time.csv");
        table.put("A titre label read as a clock time", "excel/titre-as-time.csv");
        table.put("Scientific notation", "excel/scientific-kit-lot.csv");
        table.put("A boolean written TRUE or FALSE", "excel/booleans.csv");
        table.put("A code turned into a date", "excel/code-as-date.csv");
        table.put("Leading zeros dropped", "excel/leading-zeros-dropped.csv");
        table.put("Digits beyond 15 lost", "excel/kit-lot-20-digits.csv");
        table.put("Numbers rounded to the displayed decimals", "excel/rounded-decimals.csv");
        table.put("A thousands separator", "excel/thousands-separator.csv");
        table.put("Extra empty columns or rows at the end", "excel/trailing-empty.csv");
        table.put("Line endings CRLF", "template/glucose.csv");
        table.put("Quotes around a cell with a comma", "excel/quoted-comma.csv");
        return table;
    }
}
