package gy.gov.moh.nphrl.labplatform.imports.internal;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import gy.gov.moh.nphrl.labplatform.CsvReaderRuleFixtures;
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
     * E55: the decoded buffer is the only copy of the text, so the reader (with its nested classes) never calls the two
     * methods the first reader copied it with. A copy made some other way and thrown away is left to code review.
     */
    static final DescribedPredicate<JavaMethodCall> COPY_CALLS = DescribedPredicate.describe(
            "CharBuffer.toString() or String.substring",
            (JavaMethodCall call) -> (call.getName().equals("toString")
                            && call.getTargetOwner().isAssignableTo(java.nio.CharBuffer.class))
                    || (call.getName().equals("substring")
                            && call.getTargetOwner().isEquivalentTo(String.class)));

    static final ArchRule NO_COPY_OF_THE_TEXT = noClasses()
            .that()
            .haveNameMatching(java.util.regex.Pattern.quote(CsvRowSource.class.getName()) + "(\\$.*)?")
            .should()
            .callMethodWhere(COPY_CALLS)
            .because("the decoded buffer is the only copy of the text (Erratum 2, E55)");

    @Test
    void theReaderMakesNoCopyOfTheText() {
        NO_COPY_OF_THE_TEXT.check(IMPORTS);
        assertThat(IMPORTS.stream().filter(javaClass -> javaClass.getName().startsWith(CsvRowSource.class.getName())))
                .as("the reader and its nested classes are in the scan")
                .hasSizeGreaterThan(1);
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

    /** The copy rule reports both calls when it is pointed at a planted copier (outside the reader's name). */
    @Test
    void theCopyRuleReportsAPlantedCopier() {
        ArchRule rule = noClasses().should().callMethodWhere(COPY_CALLS);

        assertThat(rule.evaluate(new ClassFileImporter().importClasses(CsvReaderRuleFixtures.TextCopier.class))
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("toString"))
                .anyMatch(line -> line.contains("substring"));
    }
}
