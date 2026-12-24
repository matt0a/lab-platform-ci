package gy.gov.moh.nphrl.labplatform.imports.internal;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import gy.gov.moh.nphrl.labplatform.ClassFileStrings;
import gy.gov.moh.nphrl.labplatform.CsvReaderRuleFixtures;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The reader's rules in bytecode (main-application plan S5.5, Erratum 1 E19), over every class of
 * {@code gy.gov.moh.nphrl.labplatform.imports..}, main and test sources: no class uses Commons CSV's header settings or
 * header accessors (their exceptions carry the file's header texts, E7), nor its {@code setMaxRows} (it stops silently,
 * E5), nor any {@code InputStreamReader} constructor (the reader decodes the whole buffer itself, E6). The planted
 * fixture {@link CsvReaderRuleFixtures.HeaderSetter}, outside the scanned packages, calls {@code setHeader} and is
 * reported by the same rules.
 */
class CsvReaderRulesTest {

    private static final String BUILDER = "org.apache.commons.csv.CSVFormat$Builder";
    private static final String FORMAT = "org.apache.commons.csv.CSVFormat";
    private static final String PARSER = "org.apache.commons.csv.CSVParser";

    /** The builder's header and row-limit settings, and the older {@code CSVFormat.with…} spellings of them. */
    private static final Set<String> HEADER_AND_ROW_SETTINGS = Set.of(
            "setHeader",
            "setHeaderComments",
            "setSkipHeaderRecord",
            "setAllowMissingColumnNames",
            "setDuplicateHeaderMode",
            "setMaxRows",
            "withHeader",
            "withFirstRecordAsHeader",
            "withSkipHeaderRecord",
            "withAllowMissingColumnNames",
            "withMaxRows");

    private static final Set<String> HEADER_ACCESSORS = Set.of("getHeaderMap", "getHeaderNames");

    private static final JavaClasses IMPORTS =
            new ClassFileImporter().importPackages("gy.gov.moh.nphrl.labplatform.imports");

    static final ArchRule NO_HEADER_SETTINGS_OR_ROW_LIMIT = noClasses()
            .should()
            .callMethodWhere(DescribedPredicate.describe(
                    "a Commons CSV header setting, header accessor or row limit",
                    (JavaMethodCall call) -> (HEADER_AND_ROW_SETTINGS.contains(call.getName())
                                    && (call.getTargetOwner().isAssignableTo(BUILDER)
                                            || call.getTargetOwner().isAssignableTo(FORMAT)))
                            || (HEADER_ACCESSORS.contains(call.getName())
                                    && call.getTargetOwner().isAssignableTo(PARSER))))
            .because("the header row is read as an ordinary record and the rows are counted by the reader (E5, E7)");

    static final ArchRule NO_INPUT_STREAM_READER = noClasses()
            .should()
            .callConstructorWhere(DescribedPredicate.describe(
                    "an InputStreamReader constructor",
                    (JavaConstructorCall call) ->
                            call.getTargetOwner().isAssignableTo(java.io.InputStreamReader.class)))
            .because("the reader decodes the whole buffer strictly before any row (E6)");

    /**
     * E55: the decoded buffer is the only copy of the text. Denied by default in the reader (with its nested classes),
     * every call that can copy it (privacy review of S5-U2, N1): {@code String.valueOf} of an object or a
     * {@code char[]}; a {@code String}, {@code StringBuilder} or {@code StringBuffer} built from a {@code char[]} or a
     * {@code CharSequence}; {@code append} of a {@code CharSequence}, an object or a {@code char[]}; the
     * {@code CharBuffer} methods {@code array}, {@code toString}, {@code subSequence}, {@code chars}, {@code duplicate}
     * and {@code slice}; {@code Arrays.copyOf}/{@code copyOfRange} of a {@code char[]}; {@code String.substring}; any
     * {@code StringReader} or {@code CharArrayReader}. String concatenation with a non-constant operand is compiled to
     * an {@code invokedynamic} call ArchUnit does not show, so it is read from the class files ({@link #concatenations}).
     * Stated limit: a copy made in another class the reader calls is that class's to show.
     */
    static final DescribedPredicate<JavaMethodCall> COPY_CALLS =
            DescribedPredicate.describe("a call that can copy the decoded text", (JavaMethodCall call) -> copies(call));

    static final DescribedPredicate<JavaConstructorCall> COPY_CONSTRUCTORS = DescribedPredicate.describe(
            "a constructor that can copy the decoded text", (JavaConstructorCall call) -> copies(call));

    private static final Set<String> CHAR_BUFFER_COPIES =
            Set.of("array", "toString", "subSequence", "chars", "duplicate", "slice");

    private static boolean copies(JavaMethodCall call) {
        String name = call.getName();
        List<JavaClass> parameters = call.getTarget().getRawParameterTypes();
        if (call.getTargetOwner().isEquivalentTo(String.class)) {
            return name.equals("substring")
                    || (name.equals("valueOf")
                            && !parameters.isEmpty()
                            && (parameters.getFirst().isEquivalentTo(Object.class)
                                    || parameters.getFirst().isEquivalentTo(char[].class)))
                    || (name.equals("copyValueOf"));
        }
        if (call.getTargetOwner().isAssignableTo(java.nio.CharBuffer.class)) {
            return CHAR_BUFFER_COPIES.contains(name);
        }
        if (call.getTargetOwner().isEquivalentTo(StringBuilder.class)
                || call.getTargetOwner().isEquivalentTo(StringBuffer.class)) {
            return (name.equals("append") || name.equals("insert"))
                    && parameters.stream().anyMatch(CsvReaderRulesTest::textLike);
        }
        if (call.getTargetOwner().isEquivalentTo(Arrays.class)) {
            return (name.equals("copyOf") || name.equals("copyOfRange"))
                    && parameters.getFirst().isEquivalentTo(char[].class);
        }
        return false;
    }

    private static boolean copies(JavaConstructorCall call) {
        JavaClass owner = call.getTargetOwner();
        if (owner.isEquivalentTo(java.io.StringReader.class) || owner.isEquivalentTo(java.io.CharArrayReader.class)) {
            return true;
        }
        if (owner.isEquivalentTo(String.class)
                || owner.isEquivalentTo(StringBuilder.class)
                || owner.isEquivalentTo(StringBuffer.class)) {
            return call.getTarget().getRawParameterTypes().stream().anyMatch(CsvReaderRulesTest::textLike);
        }
        return false;
    }

    /** A {@code char[]}, a {@code CharSequence} (a {@code String}, a builder, a {@code CharBuffer}) or an object. */
    private static boolean textLike(JavaClass type) {
        return type.isEquivalentTo(char[].class)
                || type.isAssignableTo(CharSequence.class)
                || type.isEquivalentTo(Object.class);
    }

    static final ArchRule NO_COPY_OF_THE_TEXT = noClasses()
            .that()
            .haveNameMatching(java.util.regex.Pattern.quote(CsvRowSource.class.getName()) + "(\\$.*)?")
            .should()
            .callMethodWhere(COPY_CALLS)
            .orShould()
            .callConstructorWhere(COPY_CONSTRUCTORS)
            .because("the decoded buffer is the only copy of the text (Erratum 2, E55)");

    /**
     * The string concatenations of {@code type} that have a non-constant operand: the recipes of its
     * {@code makeConcatWithConstants} call sites, held in its class file as string constants with one {@code \u0001} per
     * operand (JDK {@code java.lang.invoke.StringConcatFactory}). A concatenation of constants only is folded by the
     * compiler and has no recipe.
     */
    static List<String> concatenations(Class<?> type) {
        return ClassFileStrings.literals(type).stream()
                .filter(literal -> literal.indexOf('\u0001') >= 0)
                .toList();
    }

    /** The reader and its nested classes, as loaded classes. */
    private static List<Class<?>> readerClasses() {
        return IMPORTS.stream()
                .filter(javaClass -> javaClass.getName().equals(CsvRowSource.class.getName())
                        || javaClass.getName().startsWith(CsvRowSource.class.getName() + "$"))
                .<Class<?>>map(JavaClass::reflect)
                .toList();
    }

    @Test
    void theReaderMakesNoCopyOfTheText() {
        NO_COPY_OF_THE_TEXT.check(IMPORTS);
        List<Class<?>> reader = readerClasses();
        assertThat(reader)
                .as("the reader and its nested classes are in the scan")
                .hasSizeGreaterThan(5);
        for (Class<?> type : reader) {
            assertThat(concatenations(type))
                    .as("string concatenation with a non-constant operand in %s", type.getName())
                    .isEmpty();
        }
    }

    @Test
    void noImportsClassUsesCommonsCsvsHeaderSettingsOrRowLimit() {
        NO_HEADER_SETTINGS_OR_ROW_LIMIT.check(IMPORTS);
        assertThat(IMPORTS.contain(CsvRowSource.class))
                .as("the reader is in the scan")
                .isTrue();
        assertThat(IMPORTS.stream()
                        .filter(javaClass -> javaClass.getName().startsWith(CsvRowSource.class.getName()))
                        .flatMap(javaClass -> javaClass.getDirectDependenciesFromSelf().stream()))
                .as("and it (with its nested classes) really uses Commons CSV")
                .anyMatch(dependency -> dependency.getTargetClass().getName().equals(PARSER));
        assertThat(IMPORTS.containPackage("gy.gov.moh.nphrl.labplatform.imports.corpus"))
                .as("test sources are scanned too")
                .isTrue();
    }

    @Test
    void noImportsClassBuildsAnInputStreamReader() {
        NO_INPUT_STREAM_READER.check(IMPORTS);
    }

    @Test
    void theRulesReportThePlantedFixture() {
        JavaClasses fixtures = new ClassFileImporter()
                .importClasses(CsvReaderRuleFixtures.HeaderSetter.class, CsvReaderRuleFixtures.StreamingDecoder.class);

        assertThat(NO_HEADER_SETTINGS_OR_ROW_LIMIT
                        .evaluate(fixtures)
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line ->
                        line.contains(CsvReaderRuleFixtures.HeaderSetter.class.getName()) && line.contains("setHeader"))
                .anyMatch(line -> line.contains("setMaxRows"))
                .anyMatch(line -> line.contains("getHeaderNames"));
        assertThat(NO_INPUT_STREAM_READER.evaluate(fixtures).getFailureReport().getDetails())
                .anyMatch(line -> line.contains(CsvReaderRuleFixtures.StreamingDecoder.class.getName()));
    }

    /** The copy rule reports every kind of copy in a planted copier (outside the reader's name), concatenation too. */
    @Test
    void theCopyRuleReportsAPlantedCopier() {
        ArchRule rule =
                noClasses().should().callMethodWhere(COPY_CALLS).orShould().callConstructorWhere(COPY_CONSTRUCTORS);

        JavaClasses fixture = new ClassFileImporter().importClasses(CsvReaderRuleFixtures.TextCopier.class);
        assertThat(rule.evaluate(fixture).hasViolation()).isTrue();
        List<String> planted = new ArrayList<>();
        for (JavaMethod method :
                fixture.get(CsvReaderRuleFixtures.TextCopier.class).getMethods()) {
            boolean copying = method.getMethodCallsFromSelf().stream().anyMatch(COPY_CALLS)
                    || method.getConstructorCallsFromSelf().stream().anyMatch(COPY_CONSTRUCTORS);
            if (method.getName().equals("readsInPlace")) {
                assertThat(copying).as("reading the buffer in place is no copy").isFalse();
            } else if (!method.getName().equals("concatenates")) {
                assertThat(copying).as(method.getName()).isTrue();
                planted.add(method.getName());
            }
        }
        assertThat(planted).as("one planted method per kind of copy").hasSize(19);
        assertThat(concatenations(CsvReaderRuleFixtures.TextCopier.class))
                .as("the planted concatenation")
                .isNotEmpty();
    }
}
