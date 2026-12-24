package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * No obsolete offset-paging request comes back (main-application plan M1.20, as amended by Amendment 17): the four
 * keyset lists refuse the page-number parameter since M1.19, and this scan reads the frontend, performance, demo and
 * backend test files for a request or a fake answer that still uses it.
 *
 * <p><strong>The rule.</strong> A line in the scope that matches any of the six {@link #PATTERNS} fails the scan. The
 * patterns are evaluated only by {@code java.util.regex}, compiled without flags, with {@code matcher(line).find()} on
 * each line with its line ending removed. There are two exceptions: the two {@link #EXCEPTED_FILES} (this file, which
 * holds the patterns and every planted fixture as string literals, and {@code OffsetPagingRejection.java}), and a line
 * on the closed allow-list {@link #ALLOWED}.
 *
 * <p><strong>The allow-list.</strong> An entry is a path from the repository root, the full text of the line with
 * leading and trailing white space removed, and one of the six approved {@link Form forms}. A line is allowed only if
 * every check holds, in this order: the entry is listed once; it matches exactly one line of its file (trimmed text,
 * exact); that line matches at least one pattern; the whole trimmed line matches its form ({@code matches()}, never
 * {@code find()}) in a file its form allows, and for the "argument on its own line" form the nearest non-blank line
 * above is {@code await openTable(} or ends with {@code renderRoute(} and the nearest non-blank line below is
 * {@code )}; and, apart from the form, the request check ({@link #REQUEST_CODE}; an old address must not begin with
 * {@code /api/}). The first check that fails is the finding's reason, so a self-test can tell which one refused.
 *
 * <p><strong>The scope.</strong> {@link #ROOTS}: {@code frontend/src}, {@code frontend/e2e}, {@code perf/*.sh},
 * {@code perf/*.js}, {@code demo/} and {@code backend/src/test}, every file under them read as UTF-8, subfolders
 * included (under {@code perf}, the files named {@code *.sh} or {@code *.js} at any depth). Only directories named in
 * {@link #SKIPPED_DIRECTORIES} and the files {@code perf/results/*.json} are skipped. The coverage check fails the scan
 * when a root gives no file, when the {@link #REQUIRED_FILES} were not visited, when a file the walk found was not
 * read, or when a file cannot be read.
 *
 * <p>The two excepted files must hold no request code ({@link #EXCEPTED_FILE_REQUEST_CODE}) outside comments, string
 * literals, text blocks and character literals, so no unrelated request can hide in them.
 *
 * <p>{@link #scan} is the one scanner. The real test runs it on the repository; the self-tests run the same method on a
 * temporary tree laid out like the repository that passes without the planted line or entry, and assert each finding's
 * reason, file and line. Every planted string in this file is synthetic test data.
 */
class NoOffsetPagingRequestsTest {

    /** The six patterns, numbered 1 to 6 in this order (Amendment 17, "Engine and patterns"). */
    static final List<Pattern> PATTERNS = Stream.of(
                    "[?&\\]]page=",
                    "\\.page\\s*=[^=]",
                    "\\bpage\\s*:\\s*(-?\\d|String\\(|Number\\(|index\\b|n\\b|z\\.)",
                    "(set|append|get|has|delete)\\(\\s*['\"]page['\"]",
                    "[{,]\\s*['\"]page['\"]\\s*:",
                    "\\btotalPages\\b|\\b(AUDIT_)?MAX_PAGE\\b")
            .map(Pattern::compile)
            .toList();

    /** A folder the scan reads; {@code fileName} decides which files under it are in the scope. */
    record Root(String label, String directory, Predicate<String> fileName) {}

    static final List<Root> ROOTS = List.of(
            new Root("frontend/src", "frontend/src", name -> true),
            new Root("frontend/e2e", "frontend/e2e", name -> true),
            new Root("perf/*.sh", "perf", name -> name.endsWith(".sh")),
            new Root("perf/*.js", "perf", name -> name.endsWith(".js")),
            new Root("demo/", "demo", name -> true),
            new Root("backend/src/test", "backend/src/test", name -> true));

    /** The only directory names the walk skips, wherever they are. */
    static final Set<String> SKIPPED_DIRECTORIES = Set.of("node_modules", "dist", "target");

    /** The committed performance evidence, the only files skipped by path. */
    static final Pattern SKIPPED_FILES = Pattern.compile("perf/results/[^/]+\\.json");

    /** Files the scan must have read, so the browser tests and the results search are surely covered. */
    static final List<String> REQUIRED_FILES = List.of(
            "frontend/e2e/demo-story.spec.ts",
            "frontend/e2e/support/cursorPages.ts",
            "frontend/src/features/results/resultsSearch.ts");

    static final String SCANNER = "backend/src/test/java/gy/gov/moh/nphrl/labplatform/NoOffsetPagingRequestsTest.java";
    static final String REJECTION = "backend/src/test/java/gy/gov/moh/nphrl/labplatform/OffsetPagingRejection.java";

    /** The two excepted files, exactly: a copy of either at another path is scanned like any file. */
    static final Set<String> EXCEPTED_FILES = Set.of(SCANNER, REJECTION);

    /** Request code that neither excepted file may hold outside comments and literals (M1.20). */
    static final List<String> EXCEPTED_FILE_REQUEST_CODE =
            List.of("getAs(", "mockMvc", "fetch(", "request.get(", "http.get(");

    /** The request check of an allow-list entry, whatever its form (Amendment 17). */
    static final List<String> REQUEST_CODE = List.of(
            "fetch(",
            "request.",
            ".goto(",
            "/api/",
            "apiGet(",
            "apiPage(",
            ".set(",
            ".append(",
            "params:",
            "URLSearchParams",
            "route.fulfill(",
            "getAs(",
            "mockMvc",
            "http.get(");

    /** The test backends' shared refusal (Amendment 17), checked equal to the API's. */
    static final String FAKE_CURSOR = "frontend/src/test/fakeCursor.ts";

    /** The browser tests' refusal (Amendment 17), which answers with the envelope {@link #FAKE_CURSOR} defines. */
    static final String OFFSET_PAGE = "frontend/e2e/support/offsetPage.ts";

    static final String REFUSAL_START = "is no longer accepted";

    // The reasons of the findings.
    static final String NOT_ITS_FORM = "not its approved form";
    static final String NOT_A_SCREEN_CALL = "not the argument of a call that opens a screen";
    static final String REQUEST_CODE_REFUSED = "request code";
    static final String NOT_FOUND = "allowed line not found in its file";
    static final String FOUND_MORE_THAN_ONCE = "allowed line found more than once in its file";
    static final String MATCHES_NO_PATTERN = "allowed line matches no pattern";
    static final String LISTED_TWICE = "allow-list entry listed twice";
    static final String ROOT_GIVES_NO_FILE = "root gives no file";
    static final String REQUIRED_FILE_NOT_VISITED = "required file not visited";
    static final String FOUND_BUT_NOT_READ = "found by the walk but not read";
    static final String CANNOT_BE_READ = "cannot be read as UTF-8";
    static final String REQUEST_CODE_IN_EXCEPTED_FILE = "request code in an excepted file";

    /** The reason of a line that matches the given patterns (numbered 1 to 6) and is not allowed. */
    static String obsolete(List<Integer> patterns) {
        String numbers = patterns.stream().map(String::valueOf).collect(Collectors.joining(", "));
        return "obsolete paging request (" + (patterns.size() == 1 ? "pattern " : "patterns ") + numbers + ")";
    }

    /** The six approved forms of an allowed line (Amendment 17), each with the files it allows. */
    enum Form {
        /** Absence in an address, in a file in {@code frontend/e2e/}. */
        ABSENCE_IN_ADDRESS(
                "frontend/e2e/.+", false, false, "await expect\\(page\\)\\.not\\.toHaveURL\\(/\\[\\?&\\]page=/\\)"),
        /** Absence in a parsed address, in a file in {@code frontend/e2e/}. */
        ABSENCE_IN_PARSED_ADDRESS(
                "frontend/e2e/.+", false, false, "expect\\(\\w+\\.searchParams\\.has\\('page'\\)\\)\\.toBe\\(false\\)"),
        /** Schema key, in a {@code frontend/src/features/<area>/<name>Search.ts} file. */
        SCHEMA_KEY(
                "frontend/src/features/[^/]+/[^/]+Search\\.ts",
                false,
                false,
                "page: z\\.unknown\\(\\)\\.optional\\(\\),"),
        /** Schema assertion, in a {@code frontend/src/features/<area>/<name>Search.test.ts} file. */
        SCHEMA_ASSERTION(
                "frontend/src/features/[^/]+/[^/]+Search\\.test\\.ts",
                false,
                false,
                "expect\\(inUrl\\((\\w+\\.)?parse\\(\\{ page: \\d+ \\}\\)\\)\\)\\.toEqual\\(\\{\\}\\)",
                "expect\\((\\w+\\.)?parse\\(\\{ page: \\d+ \\}\\)\\.page\\)\\.toBeUndefined\\(\\)"),
        /** Old address opened in a page test, on one line, in a {@code *.test.tsx} file in the features. */
        OLD_ADDRESS_ON_ONE_LINE(
                "frontend/src/features/.+\\.test\\.tsx",
                true,
                false,
                "const \\{ router \\} = renderRoute\\('(/[^']*)'\\)"),
        /**
         * Old address opened in a page test, as the only argument on its own line, in a {@code *.test.tsx} file in the
         * features; the lines around it are checked too.
         */
        OLD_ADDRESS_AS_ARGUMENT("frontend/src/features/.+\\.test\\.tsx", true, true, "'(/[^']*)',");

        final Pattern file;
        final boolean capturesAddress;
        final boolean argumentOnItsOwnLine;
        final List<Pattern> wholeLine;

        Form(String file, boolean capturesAddress, boolean argumentOnItsOwnLine, String... wholeLine) {
            this.file = Pattern.compile(file);
            this.capturesAddress = capturesAddress;
            this.argumentOnItsOwnLine = argumentOnItsOwnLine;
            this.wholeLine = Stream.of(wholeLine).map(Pattern::compile).toList();
        }
    }

    /** An allow-list entry: the path from the repository root, the trimmed line, its form. */
    record AllowedLine(String path, String text, Form form) {}

    /**
     * The closed allow-list (Amendment 17): eleven lines, each copied from its file. Three assert that an address
     * carries no page number; eight deal with old bookmarked addresses that still carry one. Adding an entry means
     * changing this list, which review sees.
     */
    static final List<AllowedLine> ALLOWED = List.of(
            new AllowedLine(
                    "frontend/e2e/results.spec.ts",
                    "await expect(page).not.toHaveURL(/[?&]page=/)",
                    Form.ABSENCE_IN_ADDRESS),
            new AllowedLine(
                    "frontend/e2e/audit.spec.ts",
                    "await expect(page).not.toHaveURL(/[?&]page=/)",
                    Form.ABSENCE_IN_ADDRESS),
            new AllowedLine(
                    "frontend/e2e/qc.spec.ts",
                    "expect(three.searchParams.has('page')).toBe(false)",
                    Form.ABSENCE_IN_PARSED_ADDRESS),
            new AllowedLine(
                    "frontend/src/features/alerts/alertsSearch.ts", "page: z.unknown().optional(),", Form.SCHEMA_KEY),
            new AllowedLine(
                    "frontend/src/features/audit/auditSearch.ts", "page: z.unknown().optional(),", Form.SCHEMA_KEY),
            new AllowedLine("frontend/src/features/qc/qcSearch.ts", "page: z.unknown().optional(),", Form.SCHEMA_KEY),
            new AllowedLine(
                    "frontend/src/features/qc/qcSearch.test.ts",
                    "expect(inUrl(qcRunsSearchSchema.parse({ page: 3 }))).toEqual({})",
                    Form.SCHEMA_ASSERTION),
            new AllowedLine(
                    "frontend/src/features/results/resultsSearch.test.ts",
                    "expect(inUrl(parse({ page: 2 }))).toEqual({})",
                    Form.SCHEMA_ASSERTION),
            new AllowedLine(
                    "frontend/src/features/results/resultsSearch.test.ts",
                    "expect(parse({ page: 2 }).page).toBeUndefined()",
                    Form.SCHEMA_ASSERTION),
            new AllowedLine(
                    "frontend/src/features/alerts/AlertsPage.test.tsx",
                    "const { router } = renderRoute('/alerts?state=closed&page=-1&cursor=no%20cursor&row=51')",
                    Form.OLD_ADDRESS_ON_ONE_LINE),
            new AllowedLine(
                    "frontend/src/features/results/ResultsPage.test.tsx",
                    "'/d/haem-chem/results?test=Glucose%3B&status=gone&sort=sideways&page=0&cursor=not%20a%20cursor"
                            + "&row=0&size=7&range=12d',",
                    Form.OLD_ADDRESS_AS_ARGUMENT));

    /** One finding: why, which file (or root) from the repository root, and which line (0 for a whole file). */
    record Finding(String reason, String path, int line) {}

    /**
     * What one scan saw: its findings (sorted by path, line and reason), the files read per root label, and each
     * allow-list entry that passed every check with the line it allows.
     */
    record Scan(List<Finding> findings, Map<String, List<String>> visited, Map<AllowedLine, Integer> allowed) {

        Set<String> allVisited() {
            Set<String> all = new TreeSet<>();
            visited.values().forEach(all::addAll);
            return all;
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // The real tree.
    // ------------------------------------------------------------------------------------------------------------

    @Test
    void theRepositoryHoldsNoObsoletePagingRequest() {
        Scan scan = scan(repository(), SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings())
                .as("obsolete offset-paging requests or fields (plan M1.20, Amendment 17): page through a list with"
                        + " cursor (nextCursor or previousCursor); the only exceptions are the two excepted files and"
                        + " the eleven allowed lines")
                .isEmpty();

        // Every allowed line was found exactly once, in its form, without request code.
        assertThat(scan.allowed().keySet()).containsExactlyInAnyOrderElementsOf(ALLOWED);
        assertThat(ALLOWED).hasSize(11);
        Map<Form, Long> forms =
                ALLOWED.stream().collect(Collectors.groupingBy(AllowedLine::form, TreeMap::new, Collectors.counting()));
        assertThat(forms)
                .isEqualTo(Map.of(
                        Form.ABSENCE_IN_ADDRESS, 2L,
                        Form.ABSENCE_IN_PARSED_ADDRESS, 1L,
                        Form.SCHEMA_KEY, 3L,
                        Form.SCHEMA_ASSERTION, 3L,
                        Form.OLD_ADDRESS_ON_ONE_LINE, 1L,
                        Form.OLD_ADDRESS_AS_ARGUMENT, 1L));

        // Coverage, beyond the scanner's own check: every root, the named files, the excepted files, enough files.
        for (Root root : ROOTS) {
            assertThat(scan.visited().get(root.label()))
                    .as("files read under " + root.label())
                    .isNotEmpty();
        }
        assertThat(scan.allVisited())
                .containsAll(REQUIRED_FILES)
                .contains(SCANNER, REJECTION, FAKE_CURSOR, "frontend/e2e/results.spec.ts", "demo/start.sh");
        assertThat(scan.visited().get("perf/*.sh")).contains("perf/run.sh");
        assertThat(scan.visited().get("perf/*.js")).contains("perf/mvp-load.js");
        assertThat(scan.visited().get("frontend/src")).hasSizeGreaterThanOrEqualTo(300);
        assertThat(scan.visited().get("frontend/e2e")).hasSizeGreaterThanOrEqualTo(30);
        assertThat(scan.visited().get("backend/src/test")).hasSizeGreaterThanOrEqualTo(500);
        assertThat(SKIPPED_DIRECTORIES).containsExactlyInAnyOrder("node_modules", "dist", "target");
    }

    /** The two excepted files hold no request code (M1.20); this file's markers are all in literals or comments. */
    @Test
    void theExceptedFilesHoldNoRequestCode() throws IOException {
        Path repository = repository();
        for (String path : EXCEPTED_FILES) {
            String source = Files.readString(repository.resolve(path), StandardCharsets.UTF_8);
            assertThat(requestCodeLines(source))
                    .as("lines with request code in " + path)
                    .isEmpty();
        }
        // Not vacuous: this file names every marker, only inside literals and comments.
        String own = Files.readString(repository.resolve(SCANNER), StandardCharsets.UTF_8);
        for (String marker : EXCEPTED_FILE_REQUEST_CODE) {
            assertThat(own).contains(marker);
            assertThat(codeOnly(own)).doesNotContain(marker);
        }
    }

    /** The test backends' refusal text equals the API's, exactly, and is the only one of its kind (Amendment 17). */
    @Test
    void theTestBackendsRefuseThePageNumberWithTheApisText() throws IOException {
        String fakeCursor = Files.readString(repository().resolve(FAKE_CURSOR), StandardCharsets.UTF_8);

        assertThat(KeysetCursor.OFFSET_PAGE_REFUSED).startsWith(REFUSAL_START);
        assertThat(refusalTexts(fakeCursor))
                .as("quoted refusal texts in " + FAKE_CURSOR)
                .containsExactly(KeysetCursor.OFFSET_PAGE_REFUSED);
        assertThat(refusalField(KeysetCursor.OFFSET_PAGE).matcher(fakeCursor).find())
                .as("the refusal's field in " + FAKE_CURSOR + " is " + KeysetCursor.OFFSET_PAGE)
                .isTrue();

        // The whole validation answer, not only its field error (code review of unit M1-U7, round 1, finding 2): the
        // title and detail the fakes answer with are the API's, defined once in FAKE_CURSOR and used by its envelope,
        // which the browser tests' refusal answers with too.
        assertThat(constantText(fakeCursor, "INVALID_TITLE"))
                .as("INVALID_TITLE in " + FAKE_CURSOR)
                .isEqualTo(Problems.INVALID_TITLE);
        assertThat(constantText(fakeCursor, "INVALID_DETAIL"))
                .as("INVALID_DETAIL in " + FAKE_CURSOR)
                .isEqualTo(Problems.INVALID_DETAIL);
        assertThat(fakeCursor)
                .as("the envelope in " + FAKE_CURSOR + " takes both")
                .contains("title: INVALID_TITLE,", "detail: INVALID_DETAIL,");
        String offsetPage = Files.readString(repository().resolve(OFFSET_PAGE), StandardCharsets.UTF_8);
        assertThat(offsetPage)
                .as(OFFSET_PAGE + " answers with the shared envelope and has no title of its own")
                .contains("invalidRequest(")
                .doesNotContain("title:");
        for (String source : List.of(fakeCursor, offsetPage)) {
            assertThat(source).doesNotContain("Bad Request");
        }
    }

    /** The text of {@code export const <name> = '<text>'} (either quote) in {@code source}; null if none. */
    static String constantText(String source, String name) {
        Matcher matcher = Pattern.compile("export const " + Pattern.quote(name) + "\\s*=\\s*(['\"])(.*?)\\1")
                .matcher(source);
        return matcher.find() ? matcher.group(2) : null;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Self-tests on a temporary tree laid out like the repository.
    // ------------------------------------------------------------------------------------------------------------

    @Test
    void theBaselineTreePasses(@TempDir Path tree) {
        Map<AllowedLine, Integer> lines = plantBaseline(tree, ALLOWED);

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings()).isEmpty();
        assertThat(scan.allowed()).isEqualTo(lines);
        assertThat(scan.allVisited()).containsAll(REQUIRED_FILES).contains(SCANNER, REJECTION);
        for (Root root : ROOTS) {
            assertThat(scan.visited().get(root.label())).as(root.label()).isNotEmpty();
        }
    }

    static Stream<Arguments> allowedLinesWithTheirPatterns() {
        List<List<Integer>> patterns = List.of(
                List.of(1),
                List.of(1),
                List.of(4),
                List.of(3),
                List.of(3),
                List.of(3),
                List.of(3),
                List.of(3),
                List.of(3),
                List.of(1),
                List.of(1));
        assertThat(patterns).hasSameSizeAs(ALLOWED);
        return Stream.iterate(0, i -> i + 1).limit(ALLOWED.size()).map(i -> arguments(ALLOWED.get(i), patterns.get(i)));
    }

    /** Each of the eleven allowed lines passes on its own; without its entry, the same line fails on its pattern. */
    @ParameterizedTest
    @MethodSource("allowedLinesWithTheirPatterns")
    void eachAllowedLinePassesOnItsOwn(AllowedLine entry, List<Integer> patterns, @TempDir Path tree) {
        int line = plantBaseline(tree, List.of(entry)).get(entry);

        Scan allowed = scan(tree, SKIPPED_DIRECTORIES, List.of(entry));
        assertThat(allowed.findings()).isEmpty();
        assertThat(allowed.allowed()).isEqualTo(Map.of(entry, line));

        Scan unlisted = scan(tree, SKIPPED_DIRECTORIES, List.of());
        assertThat(unlisted.findings()).containsExactly(new Finding(obsolete(patterns), entry.path(), line));
    }

    static Stream<Arguments> plantedRequests() {
        return Stream.of(
                // M1.20's planted offset requests.
                arguments("fetch('/api/v1/results?page=2')", List.of(1)),
                arguments("toHaveURL(/[?&]page=2/)", List.of(1)),
                arguments("`/api/v1/audit-events?action=${action}&page=${n}`", List.of(1)),
                arguments("query.page = 1 + Math.floor(random() * 3)", List.of(2)),
                arguments("page: String(n)", List.of(3)),
                arguments("params: { department: DEPARTMENT, page: index, size: 200 }", List.of(3)),
                arguments("page: z.coerce.number()", List.of(3)),
                arguments("params.set('page', '2')", List.of(4)),
                arguments("body.get(\"page\")", List.of(4)),
                arguments("{\"page\": 0, \"size\": 50}", List.of(5)),
                arguments("totalPages: 1", List.of(6)),
                arguments("AUDIT_MAX_PAGE", List.of(6)),
                // Further forms of the same patterns.
                arguments("query.page=2", List.of(2)),
                arguments("page: -1,", List.of(3)),
                arguments("page: Number(raw)", List.of(3)),
                arguments("{ page: n }", List.of(3)),
                arguments("params.append('page', next)", List.of(4)),
                arguments("params.delete(\"page\")", List.of(4)),
                arguments("body.has( 'page')", List.of(4)),
                arguments("{ size: 50, 'page' : 1 }", List.of(5)),
                arguments("export const MAX_PAGE = 100", List.of(6)),
                arguments("const url = `/api/v1/results?page=${n}&size=${MAX_PAGE}`", List.of(1, 6)));
    }

    @ParameterizedTest
    @MethodSource("plantedRequests")
    void aPlantedOffsetRequestTripsItsPattern(String planted, List<Integer> patterns, @TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/src/api/planted.ts";
        append(tree, path, "// synthetic fixture");
        int line = append(tree, path, "  " + planted);

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings()).containsExactly(new Finding(obsolete(patterns), path, line));
    }

    /** M1.20's negative cases, Codex's five real examples among them: none trips any pattern. */
    @Test
    void parametersTypeAnnotationsAndProseDoNotMatch(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        List<String> negatives = List.of(
                "function pageRuns(objects: PdfObjects, page: PdfDict,",
                "  page: PdfDict,",
                "function renderPage(page: ReactNode) {",
                "  it('result page: received, collected, entered and released times', async () => {",
                "  'result entry and result page: loading and error states (S3.6)',",
                "if (text.includes(accession)) found.push(`accession number shown on the page: ${accession}`)",
                "async (page: Page) =>",
                "page: string",
                "page: name,",
                "{ page: '/Annots [] ' }",
                "'aria-current': item.current ? 'page' : undefined",
                "await expect(link).toHaveAttribute('aria-current', 'page')",
                "context.on('page', (page) => {",
                "PageRequest.of(0, 10)",
                "relpages",
                "if (query.page === 2) {");
        for (String negative : negatives) {
            assertThat(patternsIn(negative)).as(negative).isEmpty();
            append(tree, "frontend/src/features/planted/Negatives.test.tsx", negative);
            append(tree, "frontend/e2e/support/negatives.ts", negative);
        }

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings()).isEmpty();
        assertThat(scan.allVisited())
                .contains("frontend/src/features/planted/Negatives.test.tsx", "frontend/e2e/support/negatives.ts");
    }

    // Amendment 17's self-tests.

    @Test
    void aPageNumberInAListQueryOfTheResultsClientFails(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/src/api/results.ts";
        append(tree, path, "export function resultsQuery(department: string) {");
        int line = append(tree, path, "  return { department, page: 0, size: 50 }");
        append(tree, path, "}");

        assertThat(scan(tree, SKIPPED_DIRECTORIES, ALLOWED).findings())
                .containsExactly(new Finding(obsolete(List.of(3)), path, line));
    }

    @Test
    void aPageNumberInTheStorySpecsAuditReadFails(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/e2e/demo-story.spec.ts";
        int line = append(tree, path, "  const auditPath = `/api/v1/audit-events?action=${action}&page=0`");

        assertThat(scan(tree, SKIPPED_DIRECTORIES, ALLOWED).findings())
                .containsExactly(new Finding(obsolete(List.of(1)), path, line));
    }

    @Test
    void aPageNumberInTheBrowserTestsCursorWalkerFails(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/e2e/support/cursorPages.ts";
        int line = append(tree, path, "const first = '/api/v1/results?page=0'");

        assertThat(scan(tree, SKIPPED_DIRECTORIES, ALLOWED).findings())
                .containsExactly(new Finding(obsolete(List.of(1)), path, line));
    }

    /** {@code e2e} added to the skipped names: the coverage check catches it. */
    @Test
    void skippingTheBrowserTestsFailsTheCoverageCheck(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        Set<String> skipped = new HashSet<>(SKIPPED_DIRECTORIES);
        skipped.add("e2e");

        Scan scan = scan(tree, skipped, ALLOWED);

        assertThat(scan.findings())
                .containsExactlyInAnyOrder(
                        new Finding(ROOT_GIVES_NO_FILE, "frontend/e2e", 0),
                        new Finding(REQUIRED_FILE_NOT_VISITED, "frontend/e2e/demo-story.spec.ts", 0),
                        new Finding(REQUIRED_FILE_NOT_VISITED, "frontend/e2e/support/cursorPages.ts", 0),
                        new Finding(NOT_FOUND, "frontend/e2e/results.spec.ts", 0),
                        new Finding(NOT_FOUND, "frontend/e2e/audit.spec.ts", 0),
                        new Finding(NOT_FOUND, "frontend/e2e/qc.spec.ts", 0));
        assertThat(scan.visited().get("frontend/e2e")).isEmpty();
    }

    static Stream<Arguments> entriesTheFormAloneRefuses() {
        return Stream.of(
                // Amendment 17's three cases: none holds request code, so only the form refuses.
                arguments(
                        new AllowedLine(
                                "frontend/e2e/results.spec.ts",
                                "const query = { page: 2 }; expect(query).not.toBeNull()",
                                Form.ABSENCE_IN_ADDRESS),
                        List.of(3)),
                arguments(
                        new AllowedLine(
                                "frontend/src/features/results/resultsSearch.test.ts",
                                "const query = JSON.parse('{\"page\":2}')",
                                Form.SCHEMA_ASSERTION),
                        List.of(5)),
                arguments(
                        new AllowedLine("frontend/src/features/qc/qcSearch.ts", "page: 0,", Form.SCHEMA_KEY),
                        List.of(3)),
                // The right line in a file its form does not allow.
                arguments(
                        new AllowedLine(
                                "frontend/src/api/planted.ts", "page: z.unknown().optional(),", Form.SCHEMA_KEY),
                        List.of(3)),
                arguments(
                        new AllowedLine(
                                "frontend/src/features/results/planted.test.ts",
                                "await expect(page).not.toHaveURL(/[?&]page=/)",
                                Form.ABSENCE_IN_ADDRESS),
                        List.of(1)),
                // The form with a second statement beside it: whole-line matching, never a substring; the form is
                // checked first, so it is named although the request check would refuse too.
                arguments(
                        new AllowedLine(
                                "frontend/e2e/results.spec.ts",
                                "await expect(page).not.toHaveURL(/[?&]page=/); await page.goto('/results?page=1')",
                                Form.ABSENCE_IN_ADDRESS),
                        List.of(1)),
                // The form with a second statement that holds no request code: only whole-line matching refuses it
                // (with a substring test, the line would be allowed).
                arguments(
                        new AllowedLine(
                                "frontend/e2e/results.spec.ts",
                                "await expect(page).not.toHaveURL(/[?&]page=/); const next = { page: 2 }",
                                Form.ABSENCE_IN_ADDRESS),
                        List.of(1, 3)));
    }

    @ParameterizedTest
    @MethodSource("entriesTheFormAloneRefuses")
    void anEntryNotInItsApprovedFormIsRefused(AllowedLine entry, List<Integer> patterns, @TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        int line = append(tree, entry.path(), "    " + entry.text());

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, with(entry));

        assertThat(scan.findings())
                .containsExactlyInAnyOrder(
                        new Finding(NOT_ITS_FORM, entry.path(), line),
                        new Finding(obsolete(patterns), entry.path(), line));
        assertThat(scan.allowed()).doesNotContainKey(entry);
    }

    static Stream<Arguments> linesAroundThatOpenNoScreen() {
        return Stream.of(
                // Amendment 17's case: a valid address whose line above is a request.
                arguments("      await fetch(", "      )"),
                // The line below is not the end of the call.
                arguments("      await openTable(", "      ).then(done)"),
                arguments("      const { router } = renderRoute(", "        { replace: true },"),
                // Nothing above or below.
                arguments(null, "      )"),
                arguments("      await openTable(", null));
    }

    @ParameterizedTest
    @MethodSource("linesAroundThatOpenNoScreen")
    void anArgumentOutsideACallThatOpensAScreenIsRefused(String above, String below, @TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/src/features/results/Planted.test.tsx";
        String text = "'/d/haem-chem/results?status=gone&page=3',";
        AllowedLine entry = new AllowedLine(path, text, Form.OLD_ADDRESS_AS_ARGUMENT);
        if (above != null) {
            append(tree, path, above);
        }
        int line = append(tree, path, "        " + text);
        if (below != null) {
            append(tree, path, below);
        }

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, with(entry));

        assertThat(scan.findings())
                .containsExactlyInAnyOrder(
                        new Finding(NOT_A_SCREEN_CALL, path, line), new Finding(obsolete(List.of(1)), path, line));
    }

    /** The control for the case above: the same address as the only argument of a call that opens a screen passes. */
    @Test
    void anArgumentOfACallThatOpensAScreenPasses(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/src/features/results/Planted.test.tsx";
        AllowedLine byTable =
                new AllowedLine(path, "'/d/haem-chem/results?status=gone&page=3',", Form.OLD_ADDRESS_AS_ARGUMENT);
        AllowedLine byRoute = new AllowedLine(path, "'/alerts?state=closed&page=7',", Form.OLD_ADDRESS_AS_ARGUMENT);
        append(tree, path, "      await openTable(");
        int first = append(tree, path, "        " + byTable.text());
        append(tree, path, "      )");
        // Blank lines are passed over: the nearest non-blank line counts.
        append(tree, path, "      const { router } = renderRoute(");
        append(tree, path, "");
        int second = append(tree, path, "        " + byRoute.text());
        append(tree, path, "   ");
        append(tree, path, "      )");

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, with(byTable, byRoute));

        assertThat(scan.findings()).isEmpty();
        assertThat(scan.allowed()).containsEntry(byTable, first).containsEntry(byRoute, second);
    }

    static Stream<Arguments> entriesTheRequestCheckAloneRefuses() {
        return Stream.of(
                // Amendment 17's case: the entry matches its form, but its address is the API.
                arguments(
                        new AllowedLine(
                                "frontend/src/features/results/ResultsPage.test.tsx",
                                "const { router } = renderRoute('/api/v1/results?page=2')",
                                Form.OLD_ADDRESS_ON_ONE_LINE),
                        false),
                arguments(
                        new AllowedLine(
                                "frontend/src/features/qc/Planted.test.tsx",
                                "'/api/v1/qc/runs?page=1',",
                                Form.OLD_ADDRESS_AS_ARGUMENT),
                        true),
                // A marker of the request check inside an address that is not the API's.
                arguments(
                        new AllowedLine(
                                "frontend/src/features/alerts/Planted.test.tsx",
                                "const { router } = renderRoute('/alerts?next=URLSearchParams&page=1')",
                                Form.OLD_ADDRESS_ON_ONE_LINE),
                        false));
    }

    @ParameterizedTest
    @MethodSource("entriesTheRequestCheckAloneRefuses")
    void anEntryHoldingRequestCodeIsRefused(AllowedLine entry, boolean asArgument, @TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        int line;
        if (asArgument) {
            append(tree, entry.path(), "      await openTable(");
            line = append(tree, entry.path(), "        " + entry.text());
            append(tree, entry.path(), "      )");
        } else {
            line = append(tree, entry.path(), "    " + entry.text());
        }

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, with(entry));

        assertThat(scan.findings())
                .containsExactlyInAnyOrder(
                        new Finding(REQUEST_CODE_REFUSED, entry.path(), line),
                        new Finding(obsolete(List.of(1)), entry.path(), line));
    }

    @Test
    void anAllowedLineCopiedIntoASecondFileFails(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/e2e/alerts.spec.ts";
        int line = append(tree, path, "    " + ALLOWED.get(0).text());

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings()).containsExactly(new Finding(obsolete(List.of(1)), path, line));
        assertThat(scan.allowed().keySet()).containsExactlyInAnyOrderElementsOf(ALLOWED);
    }

    @Test
    void anAllowedLineTwiceInItsOwnFileFails(@TempDir Path tree) {
        AllowedLine entry = ALLOWED.get(3);
        int first = plantBaseline(tree, ALLOWED).get(entry);
        int second = append(tree, entry.path(), "    " + entry.text());

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings())
                .containsExactlyInAnyOrder(
                        new Finding(FOUND_MORE_THAN_ONCE, entry.path(), first),
                        new Finding(FOUND_MORE_THAN_ONCE, entry.path(), second),
                        new Finding(obsolete(List.of(3)), entry.path(), first),
                        new Finding(obsolete(List.of(3)), entry.path(), second));
        assertThat(scan.allowed()).doesNotContainKey(entry);
    }

    @Test
    void anEntryWhoseLineWasDeletedFails(@TempDir Path tree) {
        AllowedLine deleted = ALLOWED.get(2);
        List<AllowedLine> others =
                ALLOWED.stream().filter(entry -> !entry.equals(deleted)).toList();
        plantBaseline(tree, others);
        append(tree, deleted.path(), "test('planted qc pages', async () => {})");

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings()).containsExactly(new Finding(NOT_FOUND, deleted.path(), 0));
    }

    // Further checks of the scanner.

    @Test
    void anEntryWhoseLineMatchesNoPatternFails(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        AllowedLine entry = new AllowedLine(
                "frontend/src/features/alerts/AlertsPage.test.tsx",
                "const { router } = renderRoute('/alerts?state=closed')",
                Form.OLD_ADDRESS_ON_ONE_LINE);
        int line = append(tree, entry.path(), "    " + entry.text());

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, with(entry));

        assertThat(scan.findings()).containsExactly(new Finding(MATCHES_NO_PATTERN, entry.path(), line));
    }

    @Test
    void anEntryListedTwiceFails(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, with(ALLOWED.get(5)));

        assertThat(scan.findings())
                .containsExactly(new Finding(LISTED_TWICE, ALLOWED.get(5).path(), 0));
        assertThat(scan.allowed()).containsKey(ALLOWED.get(5));
    }

    /** Every root and its subfolders are read; only the skipped names, the evidence and files outside are not. */
    @Test
    void theScopeAndItsSkips(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        String planted = "fetch('/api/v1/results?page=2')";
        List<String> inScope = List.of(
                "frontend/src/features/planted/a.ts",
                "frontend/e2e/support/b.ts",
                "perf/c.sh",
                "perf/d.js",
                "perf/nested/e.sh",
                "demo/tests/f.sh",
                "backend/src/test/resources/planted/g.json",
                "backend/src/test/java/gy/gov/moh/nphrl/labplatform/planted/Planted.java",
                // A copy of an excepted file at another path is scanned like any file.
                "backend/src/test/java/gy/gov/moh/nphrl/labplatform/planted/OffsetPagingRejection.java");
        List<String> outOfScope = List.of(
                "frontend/src/node_modules/h.js",
                "frontend/e2e/dist/i.js",
                "backend/src/test/target/j.java",
                "demo/node_modules/k.sh",
                "perf/notes.md",
                "perf/results/l.json",
                "perf/results/m.log",
                "frontend/public/n.ts",
                "backend/src/main/java/o.java");
        for (String path : inScope) {
            append(tree, path, planted);
        }
        for (String path : outOfScope) {
            append(tree, path, planted);
        }

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings())
                .containsExactlyInAnyOrderElementsOf(inScope.stream()
                        .map(path -> new Finding(obsolete(List.of(1)), path, 1))
                        .toList());
        assertThat(scan.allVisited()).containsAll(inScope).doesNotContainAnyElementsOf(outOfScope);
    }

    @Test
    void aFileThatCannotBeReadFailsTheScan(@TempDir Path tree) throws IOException {
        plantBaseline(tree, ALLOWED);
        String path = "frontend/src/features/planted/broken.ts";
        Files.createDirectories(tree.resolve(path).getParent());
        // Not UTF-8: 0xC3 must be followed by a continuation byte.
        Files.write(tree.resolve(path), new byte[] {'a', (byte) 0xC3, (byte) 0x28, '\n'});

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings())
                .containsExactlyInAnyOrder(
                        new Finding(CANNOT_BE_READ, path, 0), new Finding(FOUND_BUT_NOT_READ, path, 0));
        assertThat(scan.allVisited()).doesNotContain(path);
    }

    @Test
    void aMissingRequiredFileFailsTheScan(@TempDir Path tree) throws IOException {
        plantBaseline(tree, ALLOWED);
        Files.delete(tree.resolve("frontend/src/features/results/resultsSearch.ts"));

        assertThat(scan(tree, SKIPPED_DIRECTORIES, ALLOWED).findings())
                .containsExactly(
                        new Finding(REQUIRED_FILE_NOT_VISITED, "frontend/src/features/results/resultsSearch.ts", 0));
    }

    @Test
    void anEmptyDirectoryFailsEveryCoverageCheck(@TempDir Path tree) {
        Scan scan = scan(tree, SKIPPED_DIRECTORIES, List.of());

        List<Finding> expected = new ArrayList<>();
        ROOTS.forEach(root -> expected.add(new Finding(ROOT_GIVES_NO_FILE, root.label(), 0)));
        REQUIRED_FILES.forEach(path -> expected.add(new Finding(REQUIRED_FILE_NOT_VISITED, path, 0)));
        assertThat(scan.findings()).containsExactlyInAnyOrderElementsOf(expected);
    }

    /** Lines end at a line feed; a carriage return before it is the line ending, not part of the line. */
    @Test
    void windowsLineEndingsAreRemoved(@TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        AllowedLine entry = ALLOWED.get(3);
        write(tree, entry.path(), "export const plantedSchema = 'synthetic'\r\n    " + entry.text() + "\r\n");
        String path = "frontend/src/api/planted.ts";
        write(tree, path, "const plantedQuery = {}\r\nquery.page =\r\nquery.page = 2\r\n");

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        // "query.page =" at the end of its line does not match once the carriage return is removed (with it left
        // in, [^=] would match the carriage return).
        assertThat(scan.findings()).containsExactly(new Finding(obsolete(List.of(2)), path, 3));
        assertThat(scan.allowed()).containsEntry(entry, 2);
    }

    static Stream<Arguments> requestCodeInAnExceptedFile() {
        List<String> code = List.of(
                "        var answer = rest.getAs(PLANTED_PATH);",
                "        mockMvc.perform(get(PLANTED_PATH));",
                "        fetch(PLANTED_PATH);",
                "        request.get(PLANTED_PATH);",
                "        http.get(PLANTED_PATH);");
        return Stream.of(SCANNER, REJECTION).flatMap(path -> code.stream().map(line -> arguments(path, line)));
    }

    /** Neither excepted file may hold request code (M1.20); in comments and literals the markers are only text. */
    @ParameterizedTest
    @MethodSource("requestCodeInAnExceptedFile")
    void requestCodeInAnExceptedFileFails(String path, String code, @TempDir Path tree) {
        plantBaseline(tree, ALLOWED);
        append(tree, path, "class PlantedRequests {");
        append(tree, path, "    void send() {");
        int line = append(tree, path, code);
        append(tree, path, "    }");
        append(tree, path, "}");

        Scan scan = scan(tree, SKIPPED_DIRECTORIES, ALLOWED);

        assertThat(scan.findings()).containsExactly(new Finding(REQUEST_CODE_IN_EXCEPTED_FILE, path, line));
    }

    @Test
    void codeOnlyBlanksCommentsAndLiteralsAndKeepsLines() {
        String source = """
                int a = 1; // fetch(here)
                /* mockMvc
                   getAs( */ String b = "request.get(\\"x\\")";
                char c = '"'; char d = '\\''; String e = "http.get(";
                String f = \"""
                        fetch(" \\\""" mockMvc
                        \""";
                rest.getAs(PATH);
                """;

        String code = codeOnly(source);

        assertThat(code.length()).isEqualTo(source.length());
        assertThat(code.lines().toList()).hasSameSizeAs(source.lines().toList());
        assertThat(requestCodeLines(source)).containsExactly(8);
        assertThat(code).contains("int a = 1;", "String b =", "char c =", "rest.getAs(PATH);");
        for (String marker : List.of("fetch(", "mockMvc", "request.get(", "http.get(")) {
            assertThat(code).doesNotContain(marker);
        }
    }

    @Test
    void theRefusalTextCheckSeesADriftedOrMissingCopy() {
        String api = KeysetCursor.OFFSET_PAGE_REFUSED;
        assertThat(refusalTexts("const OFFSET_PAGE_MESSAGE =\n  '" + api + "'\n"))
                .containsExactly(api);
        assertThat(refusalTexts("message: \"" + api + "\",")).containsExactly(api);
        // A drifted second copy, a shortened one, or none at all.
        assertThat(refusalTexts("a = '" + api + "'\nb = '" + api + " now'\n")).hasSize(2);
        assertThat(refusalTexts("message: 'is no longer accepted; page through the list with cursor'"))
                .doesNotContain(api)
                .hasSize(1);
        assertThat(refusalTexts("// is no longer accepted, in prose only\n")).isEmpty();
        assertThat(refusalField("page").matcher("{ field: 'page', message }").find())
                .isTrue();
        assertThat(refusalField("page").matcher("{ field: 'cursor', message }").find())
                .isFalse();
    }

    // ------------------------------------------------------------------------------------------------------------
    // The scanner.
    // ------------------------------------------------------------------------------------------------------------

    /**
     * The one scanner: reads every root under {@code repository}, skipping directories named in
     * {@code skippedDirectories}, and checks every line against the six patterns and {@code allowList}.
     */
    static Scan scan(Path repository, Set<String> skippedDirectories, List<AllowedLine> allowList) {
        List<Finding> findings = new ArrayList<>();
        Map<String, List<String>> visited = new LinkedHashMap<>();
        Map<String, List<String>> contents = new TreeMap<>();
        Set<String> found = new TreeSet<>();

        for (Root root : ROOTS) {
            List<String> inRoot = walk(repository, root, skippedDirectories, findings);
            if (inRoot.isEmpty()) {
                findings.add(new Finding(ROOT_GIVES_NO_FILE, root.label(), 0));
            }
            found.addAll(inRoot);
            List<String> readHere = new ArrayList<>();
            for (String path : inRoot) {
                if (!contents.containsKey(path)) {
                    Optional<List<String>> lines = readLines(repository.resolve(path));
                    if (lines.isEmpty()) {
                        findings.add(new Finding(CANNOT_BE_READ, path, 0));
                        continue;
                    }
                    contents.put(path, lines.get());
                }
                readHere.add(path);
            }
            visited.put(root.label(), List.copyOf(readHere));
        }

        // Coverage: every file the walk found was read, and the named files were visited.
        for (String path : found) {
            if (!contents.containsKey(path)) {
                findings.add(new Finding(FOUND_BUT_NOT_READ, path, 0));
            }
        }
        for (String path : REQUIRED_FILES) {
            if (!contents.containsKey(path)) {
                findings.add(new Finding(REQUIRED_FILE_NOT_VISITED, path, 0));
            }
        }

        // The excepted files: not matched against the patterns, but they must hold no request code.
        for (String path : EXCEPTED_FILES) {
            List<String> lines = contents.get(path);
            if (lines != null) {
                for (int line : requestCodeLines(String.join("\n", lines))) {
                    findings.add(new Finding(REQUEST_CODE_IN_EXCEPTED_FILE, path, line));
                }
            }
        }

        // Every other line against the six patterns.
        Map<String, Map<Integer, List<Integer>>> hits = new TreeMap<>();
        contents.forEach((path, lines) -> {
            if (EXCEPTED_FILES.contains(path)) {
                return;
            }
            for (int index = 0; index < lines.size(); index++) {
                List<Integer> matched = patternsIn(lines.get(index));
                if (!matched.isEmpty()) {
                    hits.computeIfAbsent(path, key -> new TreeMap<>()).put(index + 1, matched);
                }
            }
        });

        // The allow-list: each entry once, found exactly once, matching a pattern, in its form, without request code.
        Map<AllowedLine, Integer> allowed = new LinkedHashMap<>();
        Set<List<String>> listed = new HashSet<>();
        for (AllowedLine entry : allowList) {
            if (!listed.add(List.of(entry.path(), entry.text()))) {
                findings.add(new Finding(LISTED_TWICE, entry.path(), 0));
                continue;
            }
            List<String> lines = EXCEPTED_FILES.contains(entry.path()) ? null : contents.get(entry.path());
            List<Integer> at = new ArrayList<>();
            if (lines != null) {
                for (int index = 0; index < lines.size(); index++) {
                    if (lines.get(index).strip().equals(entry.text())) {
                        at.add(index + 1);
                    }
                }
            }
            if (at.isEmpty()) {
                findings.add(new Finding(NOT_FOUND, entry.path(), 0));
                continue;
            }
            if (at.size() > 1) {
                at.forEach(line -> findings.add(new Finding(FOUND_MORE_THAN_ONCE, entry.path(), line)));
                continue;
            }
            int line = at.get(0);
            if (patternsIn(lines.get(line - 1)).isEmpty()) {
                findings.add(new Finding(MATCHES_NO_PATTERN, entry.path(), line));
                continue;
            }
            String refusal = refusal(entry, lines, line - 1);
            if (refusal != null) {
                findings.add(new Finding(refusal, entry.path(), line));
                continue;
            }
            allowed.put(entry, line);
        }

        Set<String> allowedLines = new HashSet<>();
        allowed.forEach((entry, line) -> allowedLines.add(entry.path() + ":" + line));
        hits.forEach((path, byLine) -> byLine.forEach((line, matched) -> {
            if (!allowedLines.contains(path + ":" + line)) {
                findings.add(new Finding(obsolete(matched), path, line));
            }
        }));

        findings.sort(Comparator.comparing(Finding::path)
                .thenComparingInt(Finding::line)
                .thenComparing(Finding::reason));
        return new Scan(List.copyOf(findings), visited, allowed);
    }

    /** The numbers (1 to 6) of the patterns that {@code find()} a match in the line. */
    static List<Integer> patternsIn(String line) {
        List<Integer> matched = new ArrayList<>();
        for (int index = 0; index < PATTERNS.size(); index++) {
            if (PATTERNS.get(index).matcher(line).find()) {
                matched.add(index + 1);
            }
        }
        return matched;
    }

    /**
     * Why the entry is refused, or null: first its form (the whole trimmed line, the file, and for an argument the
     * lines around it), then the request check.
     */
    private static String refusal(AllowedLine entry, List<String> lines, int index) {
        Form form = entry.form();
        String text = lines.get(index).strip();
        Matcher whole = null;
        for (Pattern pattern : form.wholeLine) {
            Matcher matcher = pattern.matcher(text);
            if (matcher.matches()) {
                whole = matcher;
                break;
            }
        }
        if (whole == null || !form.file.matcher(entry.path()).matches()) {
            return NOT_ITS_FORM;
        }
        if (form.argumentOnItsOwnLine) {
            String above = nearestNonBlank(lines, index, -1);
            String below = nearestNonBlank(lines, index, 1);
            boolean opensAScreen =
                    above != null && (above.equals("await openTable(") || above.endsWith("renderRoute("));
            if (!opensAScreen || !")".equals(below)) {
                return NOT_A_SCREEN_CALL;
            }
        }
        if (form.capturesAddress && whole.group(1).startsWith("/api/")) {
            return REQUEST_CODE_REFUSED;
        }
        for (String marker : REQUEST_CODE) {
            if (text.contains(marker)) {
                return REQUEST_CODE_REFUSED;
            }
        }
        return null;
    }

    /** The nearest non-blank line from {@code index} in direction {@code step}, trimmed; null when there is none. */
    private static String nearestNonBlank(List<String> lines, int index, int step) {
        for (int other = index + step; other >= 0 && other < lines.size(); other += step) {
            String trimmed = lines.get(other).strip();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return null;
    }

    /** The in-scope files under one root, as paths from the repository root, sorted. */
    private static List<String> walk(
            Path repository, Root root, Set<String> skippedDirectories, List<Finding> findings) {
        Path directory = repository.resolve(root.directory());
        List<String> found = new ArrayList<>();
        if (!Files.isDirectory(directory)) {
            return found;
        }
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                    Path name = folder.getFileName();
                    return name != null && skippedDirectories.contains(name.toString())
                            ? FileVisitResult.SKIP_SUBTREE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String path = relative(repository, file);
                    if (!SKIPPED_FILES.matcher(path).matches()
                            && root.fileName().test(file.getFileName().toString())) {
                        found.add(path);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException failure) {
                    Path name = file.getFileName();
                    if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)
                            || (name != null && root.fileName().test(name.toString()))) {
                        findings.add(new Finding(CANNOT_BE_READ, relative(repository, file), 0));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        found.sort(Comparator.naturalOrder());
        return found;
    }

    private static String relative(Path repository, Path file) {
        return repository.relativize(file).toString().replace('\\', '/');
    }

    /** The file's lines read as UTF-8, each without its line ending; empty when the file cannot be read. */
    private static Optional<List<String>> readLines(Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException notReadable) {
            return Optional.empty();
        }
        List<String> lines = new ArrayList<>();
        for (String line : content.split("\n", -1)) {
            lines.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
        }
        return Optional.of(lines);
    }

    /** The lines (from 1) of a Java source whose code, outside comments and literals, holds request code. */
    static List<Integer> requestCodeLines(String source) {
        List<Integer> lines = new ArrayList<>();
        String[] code = codeOnly(source).split("\n", -1);
        for (int index = 0; index < code.length; index++) {
            for (String marker : EXCEPTED_FILE_REQUEST_CODE) {
                if (code[index].contains(marker)) {
                    lines.add(index + 1);
                    break;
                }
            }
        }
        return lines;
    }

    /**
     * The Java source with its comments, string literals, text blocks and character literals replaced by spaces, line
     * feeds kept, so line numbers and lengths stay as they were. Unicode escapes are not decoded.
     */
    static String codeOnly(String source) {
        StringBuilder code = new StringBuilder(source.length());
        int length = source.length();
        int index = 0;
        while (index < length) {
            char current = source.charAt(index);
            int stop;
            if (source.startsWith("//", index)) {
                int end = source.indexOf('\n', index);
                stop = end < 0 ? length : end;
            } else if (source.startsWith("/*", index)) {
                int end = source.indexOf("*/", index + 2);
                stop = end < 0 ? length : end + 2;
            } else if (source.startsWith("\"\"\"", index)) {
                int scan = index + 3;
                while (scan < length && !source.startsWith("\"\"\"", scan)) {
                    scan += source.charAt(scan) == '\\' ? 2 : 1;
                }
                stop = Math.min(length, scan + 3);
            } else if (current == '"' || current == '\'') {
                int scan = index + 1;
                while (scan < length && source.charAt(scan) != current && source.charAt(scan) != '\n') {
                    scan += source.charAt(scan) == '\\' ? 2 : 1;
                }
                stop = Math.min(length, scan + 1);
            } else {
                code.append(current);
                index++;
                continue;
            }
            for (int blank = index; blank < stop; blank++) {
                code.append(source.charAt(blank) == '\n' ? '\n' : ' ');
            }
            index = stop;
        }
        return code.toString();
    }

    /** The distinct quoted texts in {@code source} that begin like the API's refusal. */
    static List<String> refusalTexts(String source) {
        Matcher matcher = Pattern.compile("(['\"`])(" + Pattern.quote(REFUSAL_START) + "[^'\"`\\r\\n]*)\\1")
                .matcher(source);
        Set<String> texts = new TreeSet<>();
        while (matcher.find()) {
            texts.add(matcher.group(2));
        }
        return List.copyOf(texts);
    }

    /** The refusal's field written as {@code field: '<name>'} (either quote). */
    static Pattern refusalField(String name) {
        return Pattern.compile("field:\\s*(['\"])" + Pattern.quote(name) + "\\1");
    }

    // ------------------------------------------------------------------------------------------------------------
    // The repository and the temporary trees.
    // ------------------------------------------------------------------------------------------------------------

    /** The repository root: the folder above the backend module that Surefire's {@code basedir} names. */
    static Path repository() {
        Path module = NoAiServiceInMvpTest.moduleDirectory();
        assertThat(module.getFileName()).as("the backend module's folder").hasToString("backend");
        Path repository = module.getParent();
        assertThat(repository).as("the repository folder above " + module).isNotNull();
        assertThat(repository.resolve("frontend/package.json"))
                .as("the frontend in " + repository)
                .isRegularFile();
        return repository;
    }

    private static List<AllowedLine> with(AllowedLine... extra) {
        List<AllowedLine> entries = new ArrayList<>(ALLOWED);
        entries.addAll(List.of(extra));
        return entries;
    }

    /** A synthetic stand-in for OffsetPagingRejection.java: matching constants, and markers only as text. */
    private static final String PLANTED_REJECTION = """
            package gy.gov.moh.nphrl.labplatform;

            // Synthetic fixture: fetch( and mockMvc in a comment are not code.
            final class OffsetPagingRejection {
                static final String REPEATED_PAGE = "page=0&page=1";
                static final String TOTAL_PAGES_FIELD = "totalPages";
                static final String NOTE = "getAs( and http.get( in a string are not code";
            }
            """;

    /** A synthetic stand-in for this file: planted requests as literals, markers in comments and a text block. */
    private static final String PLANTED_SCANNER = """
            package gy.gov.moh.nphrl.labplatform;

            class NoOffsetPagingRequestsTest {
                static final String PLANTED = "fetch('/api/v1/results?page=2')";
                static final char QUOTE = '"';
                /* request.get( in a block comment is not code; neither is params.set('page', '2') */
                static final String BLOCK = \"""
                        mockMvc.perform(get("/api/v1/audit-events?page=1"))
                        \""";
            }
            """;

    /**
     * Writes a tree laid out like the repository that passes the scan: a file in every root, the required files, the
     * two excepted files, and the given allowed lines in their files (an argument between {@code await openTable(} and
     * {@code )}). Returns each entry's line.
     */
    static Map<AllowedLine, Integer> plantBaseline(Path tree, List<AllowedLine> entries) {
        append(tree, "frontend/src/features/results/resultsSearch.ts", "export const plantedSearch = 'synthetic'");
        append(tree, "frontend/e2e/demo-story.spec.ts", "test('planted story', async () => {})");
        append(tree, "frontend/e2e/support/cursorPages.ts", "export const plantedWalker = 'synthetic'");
        append(tree, "perf/run.sh", "echo planted");
        append(tree, "perf/mvp-load.js", "export default function () {}");
        append(tree, "demo/start.sh", "echo planted");
        write(tree, REJECTION, PLANTED_REJECTION);
        write(tree, SCANNER, PLANTED_SCANNER);
        Map<AllowedLine, Integer> lines = new LinkedHashMap<>();
        for (AllowedLine entry : entries) {
            if (entry.form() == Form.OLD_ADDRESS_AS_ARGUMENT) {
                append(tree, entry.path(), "      await openTable(");
                lines.put(entry, append(tree, entry.path(), "        " + entry.text()));
                append(tree, entry.path(), "      )");
            } else {
                lines.put(entry, append(tree, entry.path(), "    " + entry.text()));
            }
        }
        return lines;
    }

    /** Appends one line (and a line feed) to a file under the tree, creating it; returns the line's number. */
    static int append(Path tree, String path, String line) {
        Path file = tree.resolve(path);
        try {
            Files.createDirectories(file.getParent());
            String before = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
            String after = before + line + "\n";
            Files.writeString(file, after, StandardCharsets.UTF_8);
            return (int) after.chars().filter(character -> character == '\n').count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Path tree, String path, String content) {
        Path file = tree.resolve(path);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
