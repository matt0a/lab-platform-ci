package gy.gov.moh.nphrl.labplatform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.ReferencedClassObject;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.EvaluationResult;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import gy.gov.moh.nphrl.labplatform.privacy.PlantedRecordReaderUse;
import gy.gov.moh.nphrl.labplatform.privacy.PlantedShownMaker;
import gy.gov.moh.nphrl.labplatform.privacyplanted.PlantedFigures;
import gy.gov.moh.nphrl.labplatform.privacyplanted.PlantedReaders;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.GenericDeclaration;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Controller;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * The privacy threshold's architecture rules (plan stage 4, (f); step M4.8a). They hold the contract of the
 * {@code privacy} module, to make it hard for a raw count in the listed packages to reach an HTTP answer or a named
 * file except through the shown types; a net over declarations, not a proof (what it does not hold is listed after the
 * rules):
 *
 * <ol>
 *   <li><b>The constructor rule.</b> No main class but {@code privacy.SmallCounts} calls (or references) a shown type's
 *       constructor, and none but {@code privacy.ShownText} a {@code FigureMark}'s. Tests make shown values through
 *       {@code privacy.ShownValuesForTests}; this rule reads main classes only.
 *   <li><b>The accessor rule.</b> No main class outside {@code privacy..} accesses a shown type's number accessor
 *       ({@code ShownCount.value}, {@code ShownRate.rate}, {@code lower}, {@code upper}, {@code ShownMeasure.value},
 *       {@code ShownChange.amount}), by a call or by a method reference: the rule is over every access a class makes
 *       ({@code accessTargetWhere}, ArchUnit's {@code getAccessesFromSelf()}). The queries of (f) answer a
 *       {@code boolean} or an enum and are not covered. Jackson reads the getters by reflection, which is no access.
 *   <li><b>The narrow-reader rule.</b> Only the classes on {@link #PLOT_VALUE_READERS} access {@code privacy.PlotValues},
 *       by call or by method reference.
 *   <li><b>The type rule.</b> In the packages on {@link #FIGURE_PACKAGES}, every record component and every field of a
 *       type reachable from a controller's answer, from a file writer's input or from the module's public API, whose
 *       type (generic arguments and arrays walked) holds {@code int}, {@code long}, {@code double}, a boxed number,
 *       {@code BigDecimal} or {@code BigInteger}, is a shown type or is on {@link #RAW_NUMBER_ALLOW_LIST} with its
 *       reason. On the writers' side, a component or field of type {@code Object}, {@code Number} or {@code String} is
 *       on {@link #TEXT_SLOT_ALLOW_LIST} with its reason: no figure slot may hide a count as text. Since code review
 *       round 2 the answer side is held to a closed shape (B), deny by default: a reached type is a record, an enum,
 *       or a sealed type whose whole permitted hierarchy is closed; a record or enum has no public instance method
 *       beyond its accessors and {@code equals}/{@code hashCode}/{@code toString}, across its whole hierarchy; any
 *       Jackson annotation on it, a supertype or a member is refused; exceptions are reviewed onto
 *       {@link #JACKSON_ALLOW_LIST} or {@link #CLOSED_TYPE_ALLOW_LIST}. Generics fail closed (C): a binding that cannot
 *       be resolved, or an expansion stopped at the cap, is a problem.
 *       Its roots are computed as the framework computes them (before round 3): every handler method Spring registers
 *       ({@code @RequestMapping}, {@code @HttpExchange} and {@code @ExceptionHandler} over a controller's whole
 *       hierarchy, static methods included, an advice's {@code @ExceptionHandler} methods), every type of a listed
 *       top-level package code outside can name, with its public static methods, and the named file writers. A
 *       handler's answer is a serialised value: a public interface there is refused, since Jackson writes the runtime
 *       class.
 *   <li><b>Rule A, the audience.</b> Outside {@code privacy..} no main class uses the type {@code Audience} in any way
 *       unless on {@link #AUDIENCE_USERS}. Inside it, deny by default: a class not on
 *       {@link #RECORD_READER_ACCESSORS_IN_PRIVACY} may, of {@code Audience}, read {@code FIGURES_ONLY}, call
 *       {@code leavingDepartment()} and declare or pass the type, and makes no enum reflection and no reflection by
 *       name (nor {@code getClass} on a value typed {@code Object} or an enum); no class of {@code privacy} holds an
 *       audience in an instance field or record component, takes one in a public setter or an {@code @Value}
 *       parameter, or in any parameter of a type configuration or Jackson binds (by declared types). Only
 *       {@code PrivacyConfiguration} constructs an engine or its settings, and nothing extends an engine.
 *   <li><b>Jackson and the other routes to a body.</b> No main class uses Jackson's data binding, Boot's Jackson support
 *       or a message converter unless on {@link #JACKSON_USERS}; and no main class, listed or not, is assignable to one
 *       of the hook types on {@link #JACKSON_HOOK_SUPERTYPES} (a module, a serializer, a customiser, a converter, the
 *       mapper or its builder, {@code WebMvcConfigurer}, {@code ResponseBodyAdvice}), carries one of Boot's Jackson
 *       annotations, or declares a {@code @Bean} method whose declared answer is assignable to a hook type, unless
 *       reviewed; and no Jackson module is registered in the main resources' {@code META-INF/services}. The Jackson
 *       and actuator settings of the {@code application*.properties}, {@code .yaml} and {@code .yml} files under the
 *       main resources (any depth, every document, every value) equal {@link #JACKSON_SETTINGS} and
 *       {@link #MANAGEMENT_SETTINGS}. Problem Details are held by type (B9: in the listed packages only a reviewed set
 *       of members; in all main code no unreviewed property, no subclass of {@code ProblemDetail}, no body or message
 *       arguments of one's own). In the listed packages no class depends on, or is assignable to, another route to a
 *       body (a servlet response, a filter or interceptor, a functional route, an emitter, an outbound client, an
 *       actuator endpoint, a health contributor, error attributes, messaging, a view) unless reviewed.
 * </ol>
 *
 * <p><b>What these rules do not hold</b> (each a stated limit; the evidence of M4.8a lists them with their reasons):
 *
 * <ul>
 *   <li>Text of any kind: titles, details, {@code instance} and {@code type} URIs, message arguments' text, headers,
 *       {@code String} answers, health status codes, email text: step M4.10f's rule over number-to-text (D278).
 *   <li>Code outside the listed packages, for the type rule and the route rule. The rules that cover ALL main code are:
 *       the constructor and accessor rules, the narrow-reader rule, rule A, the Problem Details properties and types
 *       (B9 (2) and (3)), the Jackson rules and the settings.
 *   <li>A route reached through a helper outside the list that a listed class calls without naming the route type in
 *       its own class file (an application supertype carrying the route is refused by assignability).
 *   <li>Handlers registered by code ({@code registerMapping}, a {@code HandlerMapping} bean, a return-value handler).
 *   <li>Decisions made at run time: a {@code @Bean} declared to answer {@code Object} or another non-hook type, a
 *       {@code BeanPostProcessor} that swaps a bean, a library's own registration ({@code ServiceLoader}, its own
 *       auto-configuration or mix-ins), reflection outside {@code privacy}.
 *   <li>Deployment settings and settings files not named {@code application*}: {@code spring.config.import},
 *       {@code @PropertySource}, an {@code EnvironmentPostProcessor}, environment variables, the command line.
 *   <li>File writers other than those on {@link #FILE_WRITERS}.
 *   <li>Reviewed {@code property:} helpers, judged by their reason, not by their callers (a caller can pass any value
 *       to {@code ExportProblems.tooManyRows(int)}).
 *   <li>Inside {@code privacy}: an audience held as {@code Object} or captured by a lambda, and Java deserialisation.
 *   <li>Generally: the rules read declarations and class files; they show each planted case refused, not that no other
 *       spelling exists.
 * </ul>
 *
 * <p>Each rule passes on the main classes and is red on its planted violations (test sources: the packages named
 * {@code privacyplanted*} and {@code labplatformtest.privacy}, and {@code privacy.Planted*}, which must sit in
 * {@code privacy} to reach package-private members or to be inside the module). The package list starts with
 * {@code alerts..} (no counts of people today); {@code analytics..} and {@code exports..} join in M4.11c, with their
 * allow lists and the figure-content and raw-row lists of {@code exports.internal}; stage 5 and stage 9 add their
 * packages before their first figure.
 */
class PrivacyArchitectureTest {

    private static final String APP = "gy.gov.moh.nphrl.labplatform";

    private static final String PRIVACY = APP + ".privacy";

    /**
     * The test-only tree of planted classes that carry Spring stereotypes, outside the main package (the application's
     * scan does not reach it), each nested in a {@code @TestConfiguration} holder so that Spring Boot's test filter
     * leaves it out of any test's component scan, as {@code TestSourceStereotypesTest} requires (code review round 3,
     * item 10).
     */
    static final String PLANTED_WEB_TREE = "gy.gov.moh.nphrl.labplatformtest.privacy";

    private static final String SMALL_COUNTS = PRIVACY + ".SmallCounts";

    private static final String SHOWN_TEXT = PRIVACY + ".ShownText";

    private static final String PLOT_VALUES = PRIVACY + ".PlotValues";

    private static final String FIGURE_MARK = PRIVACY + ".FigureMark";

    /** The shown types, each with its number accessors. */
    static final Map<String, Set<String>> NUMBER_ACCESSORS = Map.of(
            PRIVACY + ".ShownCount", Set.of("value"),
            PRIVACY + ".ShownRate", Set.of("rate", "lower", "upper"),
            PRIVACY + ".ShownMeasure", Set.of("value"),
            PRIVACY + ".ShownChange", Set.of("amount"));

    /**
     * The classes that may read a shown number through {@code PlotValues}, each with its reason (plan (f)). None calls it
     * yet; the first calls come in M4.10a, M4.10c and M4.11b, whose planted faults take their class off this list.
     */
    static final Map<String, String> PLOT_VALUE_READERS = Map.of(
            APP + ".exports.internal.ChartLayout",
            "Places a chart's points and bars and scales its value axis from them: a hidden value is a gap or no bar,"
                    + " and the axis scales from shown values only.",
            APP + ".exports.internal.XlsxExportWriter",
            "Writes a shown figure of the Excel summary as a numeric cell (R11), a hidden one as text.",
            APP + ".exports.internal.CultureXlsxWriter",
            "Writes a shown figure of the culture workbook's summary as a numeric cell (R11), a hidden one as text.");

    /** The packages whose figure types the type rule holds (prefixes of package names below the application's). */
    static final List<String> FIGURE_PACKAGES = List.of("alerts");

    /** The file writers whose inputs are roots of the type rule (by name: they are package-private). */
    static final List<String> FILE_WRITERS = List.of(
            APP + ".exports.internal.ExportFileWriter",
            APP + ".exports.internal.CultureFileWriter",
            APP + ".exports.internal.SummaryPdfWriter");

    /** Raw numbers that are not counts of people (R8), by member, each with its reason. */
    static final Map<String, String> RAW_NUMBER_ALLOW_LIST = Map.of(
            "alerts.internal.NotificationPageResponse.size",
            "The page size of the notification list: a limit, not a count of people (R8).",
            "alerts.internal.NotificationPageResponse.totalItems",
            "The reader's own notifications on the page's filter: a count about the platform, not of people (R8).",
            "alerts.internal.NotificationSummaryResponse.open",
            "The unread summary counts alerts, not people (R8).");

    /** Text slots on the writers' side that hold no figure (labels, units, names, codes, dates), each with its reason. */
    static final Map<String, String> TEXT_SLOT_ALLOW_LIST = Map.of();

    /**
     * The answer side's reviewed exceptions to B's member and annotation rules, each with its reason (privacy review,
     * finding 1 (b); deny by default since code review round 2). Keys, as tight as the refusals (before round 3,
     * suggestion 9): {@code method: <declaring type>#<method>} for a public instance method beyond a record's accessors
     * (declared or inherited, keyed by the type that declares it); {@code jackson: <type> as <annotation's full name>} for a
     * Jackson annotation on a type; {@code jackson: <type>.<member> as <annotation's full name>} for one on a field, method,
     * record component or parameter ({@code <init>} for a constructor). Types by name below the application's package.
     */
    static final Map<String, String> JACKSON_ALLOW_LIST = Map.of(
            "jackson: alerts.internal.NotificationResponse$Subject as com.fasterxml.jackson.annotation.JsonInclude",
            "@JsonInclude(NON_NULL) leaves out the fields that do not apply to the subject's type (ids, a time, a test);"
                    + " it removes members and writes no value, and no member of Subject holds a number (S3b.11).");

    /**
     * The answer side's reviewed exceptions to B's kind rule and to the open-type rule, each with its reason (privacy
     * review, finding 1 (a); "the declared types must be closed, or the walk proves nothing", plan section 5d). Keys by
     * kind, as tight as the refusals (before round 3, suggestion 9), types by name below the application's package:
     * {@code open type: <type>} (a reached interface or abstract type that is not sealed, or a public interface reached
     * as a serialised value); {@code open type: <type>.<member>} (a member declared with an open or foreign type);
     * {@code open type: <type>#<method>} (a handler's or API method's answer of a foreign type); {@code reopens: <type>}
     * (a permitted type that reopens a sealed hierarchy); {@code class: <type>} (a class that is not a record or enum,
     * admitted without review only when final, with no instance field and no public instance method);
     * {@code enum body: <type>} (an enum with a constant body); {@code generic: <type>} (a generic public type of a
     * listed top-level package, reviewed as a whole: it is then no root by itself, and each use with arguments is walked
     * where it occurs); {@code response parameter: <type>#<method>} (a handler writing its own body). Empty: none in the
     * listed packages.
     */
    static final Map<String, String> CLOSED_TYPE_ALLOW_LIST = Map.of();

    /**
     * Rule A's outside list: the main classes outside {@code privacy} that may use the type {@code Audience} in any way,
     * by top-level class, each with its reason (code review round 2; it replaces round 1's {@code RECORD_READER_CHOOSERS}).
     * Empty today. M4.10e adds {@code analytics.FigureAudiences} (which decides the audience from the access scope) and
     * each class that hands an audience to the engine, each with its reason.
     */
    static final Map<String, String> AUDIENCE_USERS = Map.of();

    /**
     * Rule A's inside list: the classes inside {@code privacy} that may access the constant {@code Audience.RECORD_READER},
     * by top-level class, each with its reason. Read from the code on 23 Dec 2026: only {@code Audience} itself does (the
     * engine's {@code hides} compares with {@code FIGURES_ONLY} only).
     */
    static final Map<String, String> RECORD_READER_ACCESSORS_IN_PRIVACY = Map.of(
            "gy.gov.moh.nphrl.labplatform.privacy.Audience",
            "Declares the constant: the enum's static initialiser makes it and its values() lists it.");

    private static final String AUDIENCE = PRIVACY + ".Audience";

    private static final String PRIVACY_PROPERTIES = PRIVACY + ".PrivacyProperties";

    private static final String PRIVACY_CONFIGURATION = PRIVACY + ".internal.PrivacyConfiguration";

    /**
     * The engines: module API beans Spring Modulith proxies, so they cannot be final, and nothing may extend them.
     * M4.10g adds {@code privacy.FileCounts}.
     */
    static final Set<String> ENGINES = Set.of(SMALL_COUNTS);

    /** The types only {@code PrivacyConfiguration} constructs in main code: the engines and their bound settings. */
    static final Set<String> ENGINE_CONSTRUCTED_TYPES = Set.of(SMALL_COUNTS, PRIVACY_PROPERTIES);

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(APP);

    /** The planted violations outside {@code privacy}: the test-only package {@code privacyplanted}. */
    private static final JavaClasses PLANTED = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
            .importPackages(APP + ".privacyplanted");

    /** The planted second makers, which must sit in {@code privacy} to reach the package-private constructors. */
    private static final JavaClasses PLANTED_MAKERS = new ClassFileImporter()
            .importClasses(
                    PlantedShownMaker.class, PlantedShownMaker.ByReference.class, PlantedShownMaker.MarkMaker.class);

    // ------------------------------------------------------------------ 1. constructors

    static final ArchRule ONLY_SMALL_COUNTS_MAKES_SHOWN_VALUES = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(SMALL_COUNTS)
            .should()
            .accessTargetWhere(constructorOf(NUMBER_ACCESSORS.keySet()))
            .because("plan (f): only the engine makes shown values, so no response can carry a raw number in one");

    static final ArchRule ONLY_SHOWN_TEXT_MAKES_FIGURE_MARKS = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(SHOWN_TEXT)
            .should()
            .accessTargetWhere(constructorOf(Set.of(FIGURE_MARK)))
            .because("plan (f), M4.12: a figure's mark is made only by the one formatter");

    @Test
    void onlyTheEngineMakesShownValuesAndOnlyTheFormatterMakesMarks() {
        ONLY_SMALL_COUNTS_MAKES_SHOWN_VALUES.check(PRODUCTION);
        ONLY_SHOWN_TEXT_MAKES_FIGURE_MARKS.check(PRODUCTION);
        // Not vacuous: the engine does call the shown types' constructors. No main class makes a mark yet: how the
        // formatter hands one out is M4.12's to plan (M4.8b's evidence); the rule waits for that caller.
        assertThat(constructorCallers(PRODUCTION, NUMBER_ACCESSORS.keySet())).containsExactly(SMALL_COUNTS);
        assertThat(constructorCallers(PRODUCTION, Set.of(FIGURE_MARK))).isEmpty();
    }

    @Test
    void aSecondMakerOfShownValuesIsRefusedByCallAndByReference() {
        EvaluationResult result = ONLY_SMALL_COUNTS_MAKES_SHOWN_VALUES.evaluate(PLANTED_MAKERS);

        assertThat(violators(result))
                .containsExactlyInAnyOrder(
                        PlantedShownMaker.class.getName(), PlantedShownMaker.ByReference.class.getName());
        assertThat(violators(ONLY_SHOWN_TEXT_MAKES_FIGURE_MARKS.evaluate(PLANTED_MAKERS)))
                .containsExactly(PlantedShownMaker.MarkMaker.class.getName());
    }

    // ------------------------------------------------------------------ 2. number accessors

    static final ArchRule NO_NUMBER_READ_OUTSIDE_PRIVACY = noClasses()
            .that()
            .resideOutsideOfPackage(PRIVACY + "..")
            .should()
            .accessTargetWhere(numberAccessor())
            .because("plan (f): a consumer formats shown values through ShownText; it never adds, subtracts or compares"
                    + " their numbers");

    @Test
    void noMainClassOutsidePrivacyReadsAShownNumber() {
        NO_NUMBER_READ_OUTSIDE_PRIVACY.check(PRODUCTION);
    }

    @Test
    void readingAShownNumberIsRefusedByCallAndByMethodReference() {
        EvaluationResult result = NO_NUMBER_READ_OUTSIDE_PRIVACY.evaluate(PLANTED);

        assertThat(violators(result))
                .contains(
                        PlantedReaders.ReadsByCall.class.getName(),
                        PlantedReaders.ReadsByMethodReference.class.getName(),
                        PlantedReaders.ReadsARateBound.class.getName())
                .doesNotContain(PlantedReaders.UsesQueriesAndText.class.getName());
    }

    // ------------------------------------------------------------------ 3. the narrow reader

    static ArchRule plotValuesOnlyFrom(Set<String> readers) {
        Set<String> allowed = new HashSet<>(readers);
        allowed.add(PLOT_VALUES);
        return noClasses()
                .that(fullyQualifiedNameNotIn(allowed))
                .should()
                .accessTargetWhere(ownerIn(Set.of(PLOT_VALUES)))
                .because("plan (f): only the classes on PLOT_VALUE_READERS read a shown number, through PlotValues");
    }

    @Test
    void onlyTheListedClassesReadThroughPlotValues() {
        plotValuesOnlyFrom(PLOT_VALUE_READERS.keySet()).check(PRODUCTION);
        Set<String> production = new HashSet<>();
        PRODUCTION.forEach(type -> production.add(type.getFullName()));
        assertThat(production).as("every class on PLOT_VALUE_READERS exists").containsAll(PLOT_VALUE_READERS.keySet());
        assertThat(PLOT_VALUE_READERS.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    @Test
    void plottingFromAnUnlistedClassIsRefusedByCallAndByMethodReference() {
        EvaluationResult result =
                plotValuesOnlyFrom(PLOT_VALUE_READERS.keySet()).evaluate(PLANTED);

        assertThat(violators(result))
                .contains(
                        PlantedReaders.PlotsByCall.class.getName(),
                        PlantedReaders.PlotsByMethodReference.class.getName())
                .doesNotContain(PlantedReaders.UsesQueriesAndText.class.getName());
        // The list is what allows: the same classes on it pass.
        assertThat(plotValuesOnlyFrom(Set.of(
                                PlantedReaders.PlotsByCall.class.getName(),
                                PlantedReaders.PlotsByMethodReference.class.getName()))
                        .evaluate(PLANTED)
                        .hasViolation())
                .isFalse();
    }

    // ------------------------------------------------------------------ 4. the type rule

    @Test
    void everyNumberInTheListedPackagesIsShownOrAllowed() {
        TypeRuleResult result = typeRule(
                PRODUCTION,
                FIGURE_PACKAGES,
                FILE_WRITERS,
                RAW_NUMBER_ALLOW_LIST,
                TEXT_SLOT_ALLOW_LIST,
                JACKSON_ALLOW_LIST,
                CLOSED_TYPE_ALLOW_LIST);

        assertThat(result.problems()).isEmpty();
        // Not vacuous: the alerts answers were reached, and every allowance is used.
        assertThat(result.checkedTypes())
                .contains(
                        "alerts.internal.NotificationPageResponse",
                        "alerts.internal.NotificationResponse",
                        "alerts.internal.NotificationResponse$Subject",
                        "alerts.internal.NotificationSummaryResponse",
                        "alerts.NotificationAcknowledged");
        Set<String> allowances = new HashSet<>(RAW_NUMBER_ALLOW_LIST.keySet());
        allowances.addAll(JACKSON_ALLOW_LIST.keySet());
        allowances.addAll(CLOSED_TYPE_ALLOW_LIST.keySet());
        assertThat(result.usedAllowances()).containsExactlyInAnyOrderElementsOf(allowances);
        assertThat(List.of(RAW_NUMBER_ALLOW_LIST, JACKSON_ALLOW_LIST, CLOSED_TYPE_ALLOW_LIST))
                .allSatisfy(list -> assertThat(list.values())
                        .allSatisfy(reason -> assertThat(reason).isNotBlank()));
        assertThat(result.writerRoots()).as("every file writer was found").isEqualTo(FILE_WRITERS.size());
    }

    @Test
    void thePlantedFiguresAreRefusedEachForItsReason() {
        TypeRuleResult result = typeRule(
                PLANTED,
                List.of("privacyplanted"),
                // By name, as the real writers are: the planted writer is package-private, like them.
                List.of(PlantedFigures.class.getName() + "$PlantedWriter"),
                Map.of("privacyplanted.PlantedFigures$ShownAndAllowed.pageSize", "a page size (R8)"),
                Map.of("privacyplanted.PlantedFigures$PlantedPdfContent.label", "a label"));

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        // A new response record with a long count, reached through ResponseEntity<List<...>>.
                        "number: privacyplanted.PlantedFigures$PlantedCountResponse.count",
                        // A class's field holding an array of counts, reached through Optional<...>.
                        "number: privacyplanted.PlantedFigures$PlantedHolder.perDay",
                        // Since code review round 2 the answer side takes records and enums only (B).
                        "class: privacyplanted.PlantedFigures$PlantedHolder (not a record or enum)",
                        // A PDF content record with a Long.
                        "number: privacyplanted.PlantedFigures$PlantedPdfContent.total",
                        // An Object-valued summary line.
                        "text slot: privacyplanted.PlantedFigures$PlantedLine.value",
                        // A content record with a pre-formatted String count.
                        "text slot: privacyplanted.PlantedFigures$PlantedCountText.count",
                        // A List<Long> bar.
                        "number: privacyplanted.PlantedFigures$PlantedBar.values",
                        // A public summary type with a raw count, read by another class.
                        "number: privacyplanted.PlantedSummary.count");
        assertThat(result.usedAllowances())
                .containsExactlyInAnyOrder(
                        "privacyplanted.PlantedFigures$ShownAndAllowed.pageSize",
                        "privacyplanted.PlantedFigures$PlantedPdfContent.label");
    }

    // ------------------------------------------------------------------ code review round 1 of unit M4-C2

    private static final String GENERICS = "privacyplantedgenerics.PlantedGenerics$";

    /**
     * Finding 1 and its siblings: a raw count held only through a type variable is refused wherever the variable is
     * bound: a container ({@code Box<Long>}), a generic superclass ({@code LongSub extends Base<Long>}), two superclass
     * levels, an array of the variable, two levels of containers, a record component of a nested generic type, a
     * wildcard with a numeric upper bound. A generic handler method's variable is reported unresolved since code review
     * round 2 (C: its bound is no binding). Each control binds the same variable to {@code ShownCount} and gives nothing.
     * The classes with a generic superclass are reviewed onto the closed-type list here, so the test holds the number
     * walk through them (without the review each is also refused as a class that is not a record or enum, B).
     */
    @Test
    void genericBindingsAreKeptThroughContainersSuperclassesAndArguments() {
        Map<String, String> reviewedClasses = Map.of(
                "class: " + GENERICS + "LongSub", "planted: holds the number walk through a generic superclass",
                "class: " + GENERICS + "ShownSub", "planted: the control of the same",
                "class: " + GENERICS + "TwoLevels", "planted: holds the number walk through two superclass levels");
        TypeRuleResult result = typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(APP + ".privacyplantedgenerics"),
                List.of("privacyplantedgenerics"),
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                reviewedClasses);

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: " + GENERICS + "Box.count in " + GENERICS + "Box<java.lang.Long>",
                        "number: " + GENERICS + "LongSub.count",
                        "number: " + GENERICS + "TwoLevels.count",
                        "number: " + GENERICS + "ArrayBox.counts in " + GENERICS + "ArrayBox<java.lang.Long>",
                        "unresolved binding at " + GENERICS + "Controller#method (variable N of " + GENERICS
                                + "Controller#method)",
                        "unresolved binding at " + GENERICS + "MethodBox.count (variable N of " + GENERICS
                                + "Controller#method)",
                        "number: " + GENERICS + "Outer.inner in " + GENERICS + "Outer<java.lang.Long>",
                        "number: " + GENERICS + "Inner.count in " + GENERICS + "Inner<java.lang.Long>",
                        "number: " + GENERICS + "Envelope.box",
                        "number: " + GENERICS + "Wrapped.value in " + GENERICS + "Wrapped<java.lang.Number>");
        assertThat(result.usedAllowances()).containsExactlyInAnyOrderElementsOf(reviewedClasses.keySet());
        // The controls were reached and checked, and gave nothing.
        assertThat(result.checkedTypes())
                .contains(
                        GENERICS + "ShownSub",
                        GENERICS + "Held",
                        GENERICS + "Box",
                        GENERICS + "Outer",
                        GENERICS + "Inner",
                        GENERICS + "Wrapped");
    }

    /**
     * Finding 2: a nested type of a listed package's top-level package that code outside it can name is a root, with no
     * handler or writer reaching it ({@code PlantedApi.Summary}, used from another package; a nested type in a nested
     * type, {@code Level1.Level2}). A package-private or private nested type, or a public one inside a package-private
     * class, is not; a public nested type with a shown count passes.
     */
    @Test
    void publicNestedApiTypesAreRootsAndHiddenOnesAreNot() {
        JavaClasses api = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + ".privacyplantedapi");

        TypeRuleResult result = typeRule(api, List.of("privacyplantedapi"), List.of(), Map.of(), Map.of());

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: privacyplantedapi.PlantedApi$Summary.count",
                        "number: privacyplantedapi.PlantedApi$Level1$Level2.count");
        assertThat(result.checkedTypes())
                .contains("privacyplantedapi.PlantedApi$ShownSummary")
                .doesNotContain(
                        "privacyplantedapi.PlantedApi$PackageSummary",
                        "privacyplantedapi.PlantedApi$PrivateSummary",
                        "privacyplantedapi.PlantedApi$Hidden$Inside");
        assertThat(api.stream()
                        .filter(PrivacyArchitectureTest::namedFromOutside)
                        .map(JavaClass::getSimpleName))
                .containsExactlyInAnyOrder("PlantedApi", "Summary", "ShownSummary", "Level1", "Level2");
    }

    /**
     * Finding 3: recursive bounds met unbound ({@code Ranked} raw with {@code T extends Comparable<T>}, {@code Kinded}
     * raw with {@code Enum}'s parameter, a self-bounded DTO) end, and so does a binding that grows at every step
     * ({@code Wrap<T>(Wrap<List<T>> deeper, T value)}), within a few seconds; a numeric argument is still found beside
     * them ({@code Ranked<Long>}).
     */
    @Test
    void recursiveBoundsEndInBoundedTimeAndNumbersAreStillFound() {
        JavaClasses recursion = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + ".privacyplantedrecursion");
        String recursive = "privacyplantedrecursion.PlantedRecursion$";

        TypeRuleResult result = assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () -> typeRule(recursion, List.of("privacyplantedrecursion"), List.of(), Map.of(), Map.of()));

        assertThat(result.problems())
                .contains(
                        "number: " + recursive + "Ranked.value in " + recursive + "Ranked<java.lang.Long>",
                        "number: " + recursive + "Wrap.value in " + recursive + "Wrap<java.lang.Long>",
                        "number: " + recursive + "Wrap.deeper in " + recursive + "Wrap<java.lang.Long>",
                        // Met raw, a generic's variables are unresolved and reported (code review round 2, C).
                        "unresolved binding at " + recursive + "Controller#rankedRaw (raw " + recursive + "Ranked (T))",
                        "unresolved binding at " + recursive + "Ranked.value (raw " + recursive + "Ranked (T))",
                        "unresolved binding at " + recursive + "Controller#kindedRaw (raw " + recursive + "Kinded (E))",
                        "unresolved binding at " + recursive + "Kinded.kind (raw " + recursive + "Kinded (E))",
                        "unresolved binding at " + recursive + "Controller#selfBounded (raw " + recursive
                                + "SelfBounded (T))",
                        "unresolved binding at " + recursive + "SelfBounded.me (raw " + recursive + "SelfBounded (T))",
                        // The growing binding ends at the cap, and says so (code review round 2, finding 1).
                        "expansion not completed at " + recursive + "Wrap (more than " + MAX_BINDINGS_PER_CLASS
                                + " bindings)")
                .allSatisfy(problem -> assertThat(problem).containsAnyOf("$Ranked", "$Kinded", "$SelfBounded", "$Wrap"))
                .hasSizeLessThanOrEqualTo(8 + 2 * MAX_BINDINGS_PER_CLASS);
        assertThat(result.checkedTypes())
                .contains(recursive + "Kinded", recursive + "SelfBounded", recursive + "Ranked");
    }

    /**
     * Finding 3, Codex's own probe: binding {@code Enum} and {@code Comparable} raw ends at once, and the leaves of
     * {@code Box<Long>} still hold {@code Long}.
     */
    @Test
    void bindingARecursiveBoundEndsAndKeepsNumericArguments() throws NoSuchMethodException {
        Type boxOfLong = gy.gov.moh.nphrl.labplatform.privacyplantedgenerics.PlantedGenerics.Controller.class
                .getDeclaredMethod("box")
                .getGenericReturnType();

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(bind(Enum.class, Map.of()).text())
                    .isEqualTo("java.lang.Enum<unresolved raw java.lang.Enum (E)>");
            assertThat(bind(Comparable.class, Map.of()).text())
                    .isEqualTo("java.lang.Comparable<unresolved raw java.lang.Comparable (T)>");
            assertThat(leaves(bind(boxOfLong, Map.of()))).contains(Long.class);
        });
    }

    // ------------------------------------------------------------------ privacy review of unit M4-C2

    private static final String CLOSED = "privacyplantedclosed.PlantedClosedTypes$";

    /**
     * Finding 1: a sealed interface's permitted record, a public API interface's method, a computed getter (record and
     * class), an overriding Jackson annotation, {@code OptionalLong}, {@code short}, and members declared with an open
     * interface or abstract class are each refused; each control passes.
     */
    @Test
    void sealedTypesApiInterfacesJacksonOutputsNumberFormsAndOpenTypesAreHeld() {
        TypeRuleResult result = typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(APP + ".privacyplantedclosed"),
                List.of("privacyplantedclosed"),
                List.of(),
                Map.of(),
                Map.of());

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: " + CLOSED + "RawFigure.count",
                        "number: " + CLOSED + "RawSummary.count",
                        // Since code review round 2 (B): any public method beyond the accessors, whatever its name;
                        // WeekWithHelper's size(), round 1's control, is refused too.
                        "method: " + CLOSED + "Week#getTotal",
                        "method: " + CLOSED + "WeekWithHelper#size",
                        "class: " + CLOSED + "Bean (not a record or enum)",
                        "method: " + CLOSED + "Bean#getShown",
                        "method: " + CLOSED + "Bean#getTotal",
                        "jackson: " + CLOSED + "Written.text (@JsonValue)",
                        "method: " + CLOSED + "Written#text",
                        "number: " + CLOSED + "WithOptionalLong.count",
                        "number: " + CLOSED + "WithShort.count",
                        "open type: " + CLOSED + "HoldsOpen.figure (" + CLOSED + "OpenFigure)",
                        "open type: " + CLOSED + "OpenFigure",
                        "open type: " + CLOSED + "HoldsAbstract.figure (" + CLOSED + "AbstractFigure)",
                        "open type: " + CLOSED + "AbstractFigure");
        // The controls were reached and checked, and gave nothing.
        assertThat(result.checkedTypes())
                .contains(CLOSED + "ShownFigure", CLOSED + "ShownSummary", CLOSED + "WithShown", CLOSED + "HoldsList");
    }

    // ------------------------------------------------------------------ code review round 2 of unit M4-C2

    private static final String ROUND_2 = "privacyplantedround2.";

    private static TypeRuleResult round2(String subpackage) {
        return typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(APP + "." + ROUND_2 + subpackage),
                List.of(ROUND_2 + subpackage),
                List.of(),
                Map.of(),
                Map.of());
    }

    /**
     * Finding 1: a finite answer with more bindings of one generic class than the cap (fifty safe {@code Box} bindings,
     * then {@code Box<RawSummary>}) fails with "expansion not completed"; exactly fifty passes.
     */
    @Test
    void aFiniteAnswerOverTheCapFailsAndOneAtTheCapPasses() {
        String cap = ROUND_2 + "cap.PlantedCap$";
        TypeRuleResult many = typeRule(
                new ClassFileImporter()
                        .importClasses(
                                gy.gov.moh.nphrl.labplatform.privacyplantedround2.cap.PlantedCap.ManyController.class),
                List.of(ROUND_2 + "cap"),
                List.of(),
                Map.of(),
                Map.of());
        TypeRuleResult fifty = typeRule(
                new ClassFileImporter()
                        .importClasses(
                                gy.gov.moh.nphrl.labplatform.privacyplantedround2.cap.PlantedCap.FiftyController.class),
                List.of(ROUND_2 + "cap"),
                List.of(),
                Map.of(),
                Map.of());

        assertThat(many.problems())
                .containsExactly("expansion not completed at " + cap + "Box (more than " + MAX_BINDINGS_PER_CLASS
                        + " bindings)");
        assertThat(fifty.problems()).isEmpty();
        assertThat(fifty.checkedTypes()).contains(cap + "Fifty", cap + "Box", cap + "S50");
    }

    /**
     * Finding 2: a getter beside a shown field of the same name, a getter on a record, an {@code is} method; each refused
     * (B: no public method beyond the accessors, no class that is not a record or enum). No getter is admitted, so the
     * controls are a record with components only and one overriding {@code toString}.
     */
    @Test
    void aGetterIsRefusedWhateverItsName() {
        String getters = ROUND_2 + "getter.PlantedGetters$";

        TypeRuleResult result = round2("getter");

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "class: " + getters + "FieldNamedLikeGetter (not a record or enum)",
                        "method: " + getters + "FieldNamedLikeGetter#getCount",
                        "method: " + getters + "GetterOnRecord#getCount",
                        "method: " + getters + "IsMethod#isSmall");
        assertThat(result.checkedTypes()).contains(getters + "OnlyComponents", getters + "WithToString");
    }

    /**
     * Finding 3: a non-getter {@code @JsonProperty} method, an inherited {@code @JsonValue}, an enum implementing a sealed
     * interface with {@code @JsonValue}, and an enum written as its ordinal by {@code @JsonFormat}; each refused. An
     * ordinary enum and a sealed interface closed by one pass.
     */
    @Test
    void everyJacksonAnnotationIsRefusedOnTheTypeItsMembersAndItsSupertypes() {
        String overrides = ROUND_2 + "overrides.PlantedOverrides$";

        TypeRuleResult result = round2("overrides");

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "jackson: " + overrides + "NonGetterProperty.total (@JsonProperty)",
                        "method: " + overrides + "NonGetterProperty#total",
                        "jackson: " + overrides + "Valued.code (@JsonValue)",
                        "method: " + overrides + "InheritsValue#code (from " + overrides + "Valued)",
                        "jackson: " + overrides + "Level.code (@JsonValue)",
                        "method: " + overrides + "Level#code",
                        "jackson: " + overrides + "Ordinal (@JsonFormat)");
        // A reviewed entry is what allows, keyed by annotation and member.
        TypeRuleResult reviewed = typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(APP + "." + ROUND_2 + "overrides"),
                List.of(ROUND_2 + "overrides"),
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(
                        "jackson: " + overrides + "Ordinal as com.fasterxml.jackson.annotation.JsonFormat",
                        "planted: the review admits it"),
                Map.of());
        assertThat(reviewed.problems()).doesNotContain("jackson: " + overrides + "Ordinal (@JsonFormat)");
        assertThat(reviewed.usedAllowances())
                .containsExactly("jackson: " + overrides + "Ordinal as com.fasterxml.jackson.annotation.JsonFormat");
    }

    /**
     * Finding 4: a public API interface's inherited abstract method, default method and a method two levels up are bound
     * through the declaring interface's environment (the raw counts are found, the shown controls pass); an inherited
     * method whose variable nothing binds and a generic method are reported unresolved; a default method inherited by a
     * record is refused.
     */
    @Test
    void inheritedMethodsKeepTheirBindingsAndUnboundOnesAreReported() {
        String inherited = ROUND_2 + "inherited.PlantedInherited$";

        TypeRuleResult result = round2("inherited");

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: " + inherited + "RawSummary.count",
                        "number: " + inherited + "RawDefault.count",
                        "number: " + inherited + "RawDeep.count",
                        "unresolved binding at " + inherited + "Unbound#summary (raw " + inherited + "Parent (T))",
                        "unresolved binding at " + inherited + "GenericMethod#find (variable T of " + inherited
                                + "GenericMethod#find)",
                        "method: " + inherited + "DefaultOnRecord#first (from " + inherited + "WithDefault)");
        assertThat(result.checkedTypes()).contains(inherited + "ShownSummary", inherited + "DefaultOnRecord");
    }

    /**
     * Finding 5: a generic permitted record is bound from the sealed parent's arguments through its clause, also nested
     * ({@code ListFigure<List<A>>}); {@code Long} is found and {@code ShownCount} passes; a permitted type's own variable
     * the clause does not map is reported unresolved.
     */
    @Test
    void permittedGenericSubtypesAreBoundFromTheirParent() {
        String permitted = ROUND_2 + "permitted.PlantedPermitted$";
        String unmapped = "variable U of " + permitted + "LooseConcrete, not bound from " + permitted + "Loose";

        TypeRuleResult result = round2("permitted");

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: " + permitted + "GenericConcrete.count in " + permitted
                                + "GenericConcrete<java.lang.Long>",
                        "number: " + permitted + "ListConcrete.counts in " + permitted + "ListConcrete<java.lang.Long>",
                        "unresolved binding at " + permitted + "Loose permits " + permitted + "LooseConcrete ("
                                + unmapped + ")",
                        "unresolved binding at " + permitted + "LooseConcrete.extra (" + unmapped + ")");
        assertThat(result.checkedTypes()).contains(permitted + "GenericConcrete", permitted + "ListConcrete");
    }

    /**
     * Finding 6: a sealed hierarchy reopened by a {@code non-sealed} interface, by a {@code non-sealed} class and one level
     * down is refused where it reopens; a hierarchy closed by a record, a sealed sub-interface, an enum and a final class
     * with no state passes.
     */
    @Test
    void aSealedHierarchyThatReopensIsRefusedWhereItReopens() {
        String reopened = ROUND_2 + "reopened.PlantedReopened$";

        TypeRuleResult result = round2("reopened");

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "open type: " + reopened + "OpenEnd (reopens " + reopened + "Reopens)",
                        "open type: " + reopened + "OpenEnd",
                        "open type: " + reopened + "OpenClass (reopens " + reopened + "ReopensByClass)",
                        "class: " + reopened + "OpenClass (not a record or enum)",
                        "open type: " + reopened + "DeepOpen (reopens " + reopened + "DeepMiddle)",
                        "open type: " + reopened + "DeepOpen");
        assertThat(result.checkedTypes())
                .contains(reopened + "ShownLeaf", reopened + "ClosedLeaf", reopened + "ClosedFinal");
    }

    // ------------------------------------------------------------------ B9: Problem Details, deny by default by type

    /*
     * B9, deny by default since code review round 3 (finding 1). Problem Details are written from values set at run time,
     * which no type rule can read, and shared.internal.ApiExceptionHandler writes the body of every application
     * ErrorResponseException, whatever module throws it. Round 2 matched the exact owner ProblemDetail and the names
     * setProperty/setProperties; a write into the live map getProperties() returns, an unqualified call inside a subclass
     * (whose owner is the subclass) and a subclass with a getter passed it. Three rules now, each matched by TYPE
     * (assignability), never by an exact owner: problemDetailAccessesIn (the listed packages, every member but a short
     * reviewed set), problemPropertyKeys (all main code, the properties), problemTypes (all main code, the types).
     */

    /**
     * The members of {@code ProblemDetail} (or of a type assignable to it) a class of the listed packages may access,
     * each with its reason (code review round 3, finding 1). Today's listed code (alerts) uses none of them: these are
     * the reviewed set the main session named, nothing more. The title and detail are text: a count turned into text is
     * held by M4.10f's rule over number-to-text (D278), not here.
     */
    static final Map<String, String> PROBLEM_DETAIL_MEMBERS = Map.of(
            "forStatus", "Makes a problem from its status alone; no value of the caller's but the status.",
            "forStatusAndDetail",
                    "Makes a problem from its status and a detail text (text: M4.10f's, not this rule's).",
            "setTitle", "Sets the title, a text (M4.10f's, not this rule's).",
            "setDetail", "Sets the detail, a text (M4.10f's, not this rule's).",
            "setType", "Sets the type, a URI naming the kind of problem (a URI is text: M4.10f's).",
            "setInstance", "Sets the instance, a URI (a URI is text: M4.10f's).",
            "getStatus", "Reads the status code back.");

    /** The members that read or write a Problem Details answer's properties, which Jackson writes as top-level fields. */
    static final Set<String> PROBLEM_PROPERTY_MEMBERS = Set.of("getProperties", "setProperty", "setProperties");

    private static final String FIXED_FIELD_ERRORS =
            "Sets \"errors\" to field errors whose messages are fixed texts, never a submitted value or a count (a"
                    + " text slot is M4.10f's)";

    /**
     * The main methods that read or write a Problem Details property, keyed {@code property: <class>#<method>(<raw parameter types>)}
     * (class below the application's package, the method that makes the access, {@code <init>} for a constructor, with
     * its raw parameter types so that a key names one overload: code review round 4, suggestion 4), each with
     * its reason (code review round 3, suggestion 9, and finding 1 by type in all main code: a helper of an unlisted
     * module, such as {@code shared.Problems}, could otherwise carry a count a listed package hands it). Computed from
     * the class files on 24 Dec 2026; the test asserts the keys used equal this list exactly.
     */
    static final Map<String, String> PROBLEM_PROPERTY_ALLOW_LIST = Map.of(
            "property: shared.Problems#invalid(java.util.List)",
            FIXED_FIELD_ERRORS + "; used by every module's validation, alerts' included.",
            "property: shared.Problems#malformed()",
            "Sets \"errors\" to an empty list.",
            "property: shared.Problems#tooComplex()",
            "Sets \"errors\" to an empty list.",
            "property: identity.internal.LoginProblems#invalid(java.util.List)",
            FIXED_FIELD_ERRORS + "; the sign-in form.",
            "property: identity.internal.LoginProblems#malformed()",
            "Sets \"errors\" to an empty list.",
            "property: config.internal.DepartmentConfigService#testMissing()",
            FIXED_FIELD_ERRORS + "; one fixed field error.",
            "property: exports.internal.ExportProblems#tooManyRows(int)",
            "Sets \"maxRows\", the configured export row limit: a setting, not a count of people (R8). The one raw"
                    + " number a Problem Details answer carries today; M4.11c's review of exports reads it again.");

    /**
     * Reviewed exceptions to {@link #problemTypes}, keyed {@code subclass: <class>} or {@code override: <class>#<method>}.
     * Empty: no main class extends {@code ProblemDetail} or declares the body of an {@code ErrorResponse} (read 24 Dec
     * 2026).
     */
    static final Map<String, String> PROBLEM_TYPE_ALLOW_LIST = Map.of();

    /**
     * The {@code ErrorResponse} methods whose override changes the detail or title Spring writes (code review round 4,
     * suggestion 6; none is final in spring-web 7.0.12): the message arguments (both overloads) and the message codes.
     * Refused by {@link #problemTypes} beside {@code getBody} and {@code updateAndGetBody}.
     */
    static final Set<String> MESSAGE_OVERRIDES =
            Set.of("getDetailMessageArguments", "getDetailMessageCode", "getTitleMessageCode");

    /**
     * Rule B9 (1), in the listed packages: every access to a member of {@code ProblemDetail} or of a type assignable to
     * it (so an unqualified call inside a subclass, whose owner is the subclass; a field of a subclass; a constructor) is
     * refused, except the members on {@code members}; the property members, and an {@code ErrorResponse.Builder}'s
     * {@code property}, are admitted only by their key on {@code propertyKeys}. One line per refused access:
     * {@code problem detail: <class>#<method>(<raw parameter types>) (<owner>.<member>)}.
     */
    static Set<String> problemDetailAccessesIn(
            JavaClasses classes, List<String> packages, Set<String> members, Set<String> propertyKeys) {
        Set<String> problems = new TreeSet<>();
        for (JavaClass type : classes) {
            if (!inPackages(type, packages)) {
                continue;
            }
            for (JavaAccess<?> access : type.getAccessesFromSelf()) {
                String name = access.getTarget().getName();
                boolean problemDetail = assignableTo(access.getTargetOwner(), ProblemDetail.class);
                boolean builderProperty = isBuilderProperty(access);
                if (!problemDetail && !builderProperty) {
                    continue;
                }
                if (problemDetail && members.contains(name)) {
                    continue;
                }
                boolean property = builderProperty || PROBLEM_PROPERTY_MEMBERS.contains(name);
                if (property && propertyKeys.contains(propertyKey(access))) {
                    continue;
                }
                problems.add("problem detail: " + originName(access) + " ("
                        + relative(access.getTargetOwner().getName()) + "."
                        + name + ")");
            }
        }
        return problems;
    }

    /**
     * Rule B9 (2), in all the classes given: the key of every access that reads or writes a Problem Details property
     * ({@link #PROBLEM_PROPERTY_MEMBERS} on a type assignable to {@code ProblemDetail}, or {@code property} on a type
     * assignable to {@code ErrorResponse.Builder}), {@code property: <class>#<method>(<raw parameter types>)}. The rule refuses each key not
     * on {@link #PROBLEM_PROPERTY_ALLOW_LIST}.
     */
    static Set<String> problemPropertyKeys(JavaClasses classes) {
        Set<String> keys = new TreeSet<>();
        for (JavaClass type : classes) {
            for (JavaAccess<?> access : type.getAccessesFromSelf()) {
                boolean property =
                        PROBLEM_PROPERTY_MEMBERS.contains(access.getTarget().getName())
                                && assignableTo(access.getTargetOwner(), ProblemDetail.class);
                if (property || isBuilderProperty(access)) {
                    keys.add(propertyKey(access));
                }
            }
        }
        return keys;
    }

    /**
     * Rule B9 (3), in all the classes given: a class assignable to {@code ProblemDetail} other than {@code ProblemDetail}
     * itself ({@code subclass: <class>}: Jackson writes its getters and fields, with no call at all), and a class
     * assignable to {@code ErrorResponse} that declares {@code getBody()} or {@code updateAndGetBody(MessageSource,
     * Locale)} ({@code override: <class>#<method>}: the body Spring's handler writes), or one of
     * {@link #MESSAGE_OVERRIDES} (the detail's message arguments and codes). Bridges and synthetic methods are
     * skipped; a covariant override is the real method beside its bridge.
     */
    static Set<String> problemTypes(JavaClasses classes) {
        Set<String> problems = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            Class<?> type = load(javaClass.getName());
            String name = relative(type.getName());
            if (type != ProblemDetail.class && ProblemDetail.class.isAssignableFrom(type)) {
                problems.add("subclass: " + name);
            }
            if (ErrorResponse.class.isAssignableFrom(type)) {
                for (Method method : type.getDeclaredMethods()) {
                    boolean body = method.getName().equals("getBody") && method.getParameterCount() == 0;
                    boolean updated = method.getName().equals("updateAndGetBody") && method.getParameterCount() == 2;
                    boolean message = MESSAGE_OVERRIDES.contains(method.getName());
                    if ((body || updated || message) && !method.isSynthetic() && !method.isBridge()) {
                        problems.add("override: " + name + "#" + method.getName());
                    }
                }
            }
        }
        return problems;
    }

    private static boolean isBuilderProperty(JavaAccess<?> access) {
        return Set.of("property", "properties").contains(access.getTarget().getName())
                && assignableTo(access.getTargetOwner(), ErrorResponse.Builder.class);
    }

    /**
     * The key of a property access: the method that makes it, with its raw parameter types (code review round 4,
     * suggestion 4: a key names one overload, not every method of the name).
     */
    private static String propertyKey(JavaAccess<?> access) {
        return "property: " + originName(access);
    }

    /** {@code <class>#<method>(<raw parameter types>)} of the code unit that makes the access. */
    private static String originName(JavaAccess<?> access) {
        JavaCodeUnit origin = access.getOrigin();
        return relative(origin.getOwner().getName()) + "#" + origin.getName() + "("
                + origin.getRawParameterTypes().stream().map(JavaClass::getName).collect(Collectors.joining(","))
                + ")";
    }

    @Test
    void noListedClassSetsAProblemProperty() {
        assertThat(problemDetailAccessesIn(
                        PRODUCTION,
                        FIGURE_PACKAGES,
                        PROBLEM_DETAIL_MEMBERS.keySet(),
                        PROBLEM_PROPERTY_ALLOW_LIST.keySet()))
                .isEmpty();
        // Round 2's planted case and its control, under the deny-by-default rule.
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_2 + "attack");
        assertThat(problemDetailAccessesIn(
                        planted, List.of(ROUND_2 + "attack"), PROBLEM_DETAIL_MEMBERS.keySet(), Set.of()))
                .containsExactly("problem detail: " + ROUND_2 + "attack.PlantedProblem$SetsAProperty#problem()"
                        + " (org.springframework.http.ProblemDetail.setProperty)");
    }

    /**
     * Code review round 3, finding 1: the careless forms are refused, each by type. (a) a write into the live map of an
     * exception's body; (b) a subclass calling {@code setProperty} unqualified; (c) a subclass with a getter and no call;
     * an override of {@code getBody()} and of {@code updateAndGetBody}; a builder's {@code property}. The control, a
     * {@code ProblemDetail.forStatusAndDetail(...)} that only sets the title, is in no rule's report.
     */
    @Test
    void problemDetailsAreHeldByTypeInTheListedPackagesAndInAllMainCode() {
        String problems = ROUND_4 + "problems.PlantedProblems$";
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_4 + "problems");

        // (1) the listed packages: every member but the reviewed set.
        assertThat(problemDetailAccessesIn(
                        planted, List.of(ROUND_4 + "problems"), PROBLEM_DETAIL_MEMBERS.keySet(), Set.of()))
                .containsExactlyInAnyOrder(
                        "problem detail: " + problems
                                + "ReadsTheLiveMap#open(org.springframework.web.ErrorResponseException,long)"
                                + " (org.springframework.http.ProblemDetail.getProperties)",
                        "problem detail: " + problems + "PropertySubclass#<init>(long)"
                                + " (org.springframework.http.ProblemDetail.<init>)",
                        "problem detail: " + problems + "PropertySubclass#<init>(long) (" + problems
                                + "PropertySubclass.setProperty)",
                        "problem detail: " + problems + "GetterSubclass#<init>(long)"
                                + " (org.springframework.http.ProblemDetail.<init>)",
                        "problem detail: " + problems + "GetterSubclass#<init>(long) (" + problems
                                + "GetterSubclass.open)",
                        "problem detail: " + problems + "GetterSubclass#getOpen() (" + problems
                                + "GetterSubclass.open)",
                        "problem detail: " + problems + "BuilderProperty#response(java.lang.Throwable)"
                                + " (org.springframework.web.ErrorResponse$Builder.property)");
        // A reviewed property key admits exactly that method's property access, nothing else of it.
        assertThat(problemDetailAccessesIn(
                        planted,
                        List.of(ROUND_4 + "problems"),
                        PROBLEM_DETAIL_MEMBERS.keySet(),
                        Set.of("property: " + problems + "PropertySubclass#<init>(long)")))
                .contains("problem detail: " + problems + "PropertySubclass#<init>(long)"
                        + " (org.springframework.http.ProblemDetail.<init>)")
                .doesNotContain("problem detail: " + problems + "PropertySubclass#<init>(long) (" + problems
                        + "PropertySubclass.setProperty)");
        // (2) all main code: the properties.
        assertThat(problemPropertyKeys(planted))
                .containsExactlyInAnyOrder(
                        "property: " + problems
                                + "ReadsTheLiveMap#open(org.springframework.web.ErrorResponseException,long)",
                        "property: " + problems + "PropertySubclass#<init>(long)",
                        "property: " + problems + "BuilderProperty#response(java.lang.Throwable)");
        // (3) all main code: the types.
        assertThat(problemTypes(planted))
                .containsExactlyInAnyOrder(
                        "subclass: " + problems + "PropertySubclass",
                        "subclass: " + problems + "GetterSubclass",
                        "override: " + problems + "OwnBody#getBody",
                        "override: " + problems + "UpdatedBody#updateAndGetBody");
    }

    /**
     * Rule B9 (2) and (3) on the main classes: the property keys used are exactly the reviewed list (so each entry is
     * needed, and a new one fails), and no main class extends {@code ProblemDetail} or declares an answer's body.
     */
    @Test
    void everyProblemPropertyInMainCodeIsReviewedAndNoClassMakesItsOwnBody() {
        assertThat(problemPropertyKeys(PRODUCTION))
                .containsExactlyInAnyOrderElementsOf(PROBLEM_PROPERTY_ALLOW_LIST.keySet());
        Set<String> types = new TreeSet<>(problemTypes(PRODUCTION));
        types.removeAll(PROBLEM_TYPE_ALLOW_LIST.keySet());
        assertThat(types).isEmpty();
        assertThat(List.of(PROBLEM_DETAIL_MEMBERS, PROBLEM_PROPERTY_ALLOW_LIST, PROBLEM_TYPE_ALLOW_LIST))
                .allSatisfy(list -> assertThat(list.values())
                        .allSatisfy(reason -> assertThat(reason).isNotBlank()));
    }

    /**
     * Code review round 4, suggestion 4: a {@code property:} key names one overload. With
     * {@code invalid(java.util.List)} reviewed, a second overload of the same name that sets a property is refused.
     */
    @Test
    void aPropertyKeyAdmitsOnlyTheOverloadItNames() {
        String overloads = ROUND_5 + "problems.PlantedOverloads$Problems#";
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_5 + "problems");

        assertThat(problemPropertyKeys(planted))
                .containsExactlyInAnyOrder(
                        "property: " + overloads + "invalid(java.util.List)",
                        "property: " + overloads + "invalid(java.lang.String,long)");
        assertThat(problemDetailAccessesIn(
                        planted,
                        List.of(ROUND_5 + "problems"),
                        PROBLEM_DETAIL_MEMBERS.keySet(),
                        Set.of("property: " + overloads + "invalid(java.util.List)")))
                .containsExactly("problem detail: " + overloads + "invalid(java.lang.String,long)"
                        + " (org.springframework.http.ProblemDetail.setProperty)");
    }

    /**
     * Code review round 4, suggestion 6: an exception that overrides the detail's message arguments (which Spring's
     * handler feeds into the detail through {@code updateAndGetBody}) is refused like a body of its own.
     */
    @Test
    void anErrorResponseOverridingItsMessageArgumentsIsRefused() {
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_5 + "problems");

        assertThat(problemTypes(planted))
                .containsExactly("override: " + ROUND_5
                        + "problems.PlantedOverloads$ArgumentsException#getDetailMessageArguments");
    }

    /**
     * The builder's own attacks after the fix (recorded in the evidence): {@code Object}, a map of {@code Object}, a
     * Jackson tree and a {@code Duration} as members; another package's record with a raw count; an {@code Iterable}
     * record; handler answers that are a number, a list of numbers, {@code Object}, {@code ResponseEntity<Object>}. Each
     * refused; the record of admitted JDK value types passes.
     */
    @Test
    void theSelfAttackCasesAreRefused() {
        String attack = ROUND_2 + "attack.PlantedAttacks$";

        TypeRuleResult result = round2("attack");

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "open type: " + attack + "HoldsObject.value (java.lang.Object)",
                        "open type: " + attack + "HoldsMapOfObject.values (java.lang.Object)",
                        "open type: " + attack + "HoldsNode.data (tools.jackson.databind.node.ObjectNode)",
                        "open type: " + attack + "HoldsDuration.delay (java.time.Duration)",
                        "number: privacyplanted.PlantedSummary.count",
                        "method: " + attack + "ActsAsIterable#forEach (from java.lang.Iterable)",
                        "method: " + attack + "ActsAsIterable#iterator",
                        "method: " + attack + "ActsAsIterable#spliterator (from java.lang.Iterable)",
                        "number: " + attack + "Controller#count",
                        "number: " + attack + "Controller#counts",
                        "open type: " + attack + "Controller#anything (java.lang.Object)",
                        "open type: " + attack + "Controller#wrapped (java.lang.Object)");
        assertThat(result.checkedTypes()).contains(attack + "HoldsValues", "privacyplanted.PlantedSummary");
    }

    /**
     * B5, deny by default since before round 3 (suggestion 3): what Jackson writes is decided by the types' declarations
     * only if nothing changes the HTTP mapper, so no main class depends on Jackson's data-binding packages (version 3 and
     * 2), Boot's Jackson packages (version 3 and 2), Spring's message converters, {@code WebMvcConfigurer} or
     * {@code ResponseBodyAdvice}, unless its top-level class is on {@link #JACKSON_USERS} with its reason. Annotations
     * ({@code com.fasterxml.jackson.annotation}) and Jackson's core ({@code tools.jackson.core}) are not data binding;
     * annotations on answer types are B3's.
     */
    static final List<String> JACKSON_BINDING_PREFIXES = List.of(
            "tools.jackson.databind.",
            "com.fasterxml.jackson.databind.",
            "org.springframework.boot.jackson.",
            "org.springframework.boot.jackson2.",
            "org.springframework.http.converter.",
            // Code review round 3 (the self-attack of suggestion 3): Boot's converter customisers live here, outside
            // Spring's converter package.
            "org.springframework.boot.http.converter.");

    /** Single types that change what is written, outside the packages above. */
    static final Set<String> JACKSON_HOOK_TYPES = Set.of(
            "org.springframework.web.servlet.config.annotation.WebMvcConfigurer",
            "org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice");

    private static final String JSON_TREE =
            "Holds or passes a JSON tree (JsonNode) of configuration, a form schema or result attributes; it names no"
                    + " mapper, builder or feature, so it cannot change what is written.";

    private static final String OWN_MAPPER =
            "Reads or writes its own JSON (files, columns or payloads) with a mapper it builds for itself; it is no bean"
                    + " and replaces nothing, so the HTTP layer's mapper is untouched.";

    private static final String INJECTED_MAPPER =
            "Uses the application's JsonMapper bean to read or write its own JSON; Jackson 3 mappers are immutable"
                    + " (configuration makes a new mapper), so it cannot change what the HTTP layer writes.";

    /**
     * The main classes that use Jackson's data binding today, computed from the class files on 23 Dec 2026 (before round
     * 3) and each reviewed: none makes a {@code JsonMapper} bean, a serializer, a module, a mix-in or a customiser. The
     * test asserts the rule's violators without this list equal it exactly, so an entry nothing needs fails. An entry
     * admits only reading and writing JSON of the class's own: whatever this list says, {@link #jacksonHooks} refuses in
     * every class (nested ones of a listed class included) what changes the HTTP mapper (code review round 3, suggestion
     * 3, the reviewer's second form).
     */
    static final Map<String, String> JACKSON_USERS = Map.ofEntries(
            Map.entry(APP + ".accessioning.internal.SampleController", JSON_TREE),
            Map.entry(APP + ".audit.internal.AuditEvent", JSON_TREE),
            Map.entry(APP + ".audit.internal.AuditLog", INJECTED_MAPPER + " (the audit row's details)"),
            Map.entry(APP + ".config.ResultForms", JSON_TREE),
            Map.entry(APP + ".config.internal.ConfigCatalog", JSON_TREE),
            Map.entry(APP + ".config.internal.ConfigFileReader", OWN_MAPPER + " (the configuration files, read only)"),
            Map.entry(APP + ".config.internal.ConfigFiles", JSON_TREE),
            Map.entry(APP + ".config.internal.ConfigLoader", JSON_TREE),
            Map.entry(APP + ".config.internal.DepartmentController", JSON_TREE),
            Map.entry(APP + ".config.internal.FormSchema", JSON_TREE),
            Map.entry(APP + ".config.internal.FormSchemaDialect", JSON_TREE),
            Map.entry(APP + ".config.internal.IsolateVocabulariesAdapter", JSON_TREE),
            Map.entry(APP + ".config.internal.IsolateVocabularyParser", JSON_TREE),
            Map.entry(APP + ".config.internal.QcConfigDirectoryAdapter", JSON_TREE),
            Map.entry(APP + ".config.internal.ResultFormsAdapter", JSON_TREE),
            Map.entry(APP + ".config.internal.SchemaConventionChecker", JSON_TREE),
            Map.entry(APP + ".exports.internal.ExportJdbc", OWN_MAPPER + " (isolate columns read from the database)"),
            Map.entry(APP + ".identity.IdempotentCreates", JSON_TREE),
            Map.entry(APP + ".identity.internal.IdempotencyRecord", JSON_TREE),
            Map.entry(
                    APP + ".identity.internal.IdempotentCreatesService",
                    INJECTED_MAPPER + " (stored responses of repeated creates)"),
            Map.entry(APP + ".identity.internal.LoginRequestReader", INJECTED_MAPPER + " (the login body, read only)"),
            Map.entry(APP + ".jobs.internal.JdbcJobQueue", INJECTED_MAPPER + " (job payloads)"),
            Map.entry(APP + ".jobs.internal.JobRunner", INJECTED_MAPPER + " (job payloads)"),
            Map.entry(APP + ".qc.internal.QcController", JSON_TREE),
            Map.entry(APP + ".qc.internal.QcEntryService", JSON_TREE),
            Map.entry(APP + ".qc.internal.QcReadingRequest", JSON_TREE),
            Map.entry(APP + ".results.internal.EnterResultRequest", JSON_TREE),
            Map.entry(APP + ".results.internal.Result", JSON_TREE),
            Map.entry(APP + ".results.internal.ResultController", JSON_TREE),
            Map.entry(APP + ".results.internal.ResultResponse", JSON_TREE),
            Map.entry(APP + ".results.internal.ResultService", JSON_TREE),
            Map.entry(APP + ".seed.internal.ClinicalSeed", JSON_TREE),
            Map.entry(APP + ".seed.internal.ClinicalSeedData", JSON_TREE),
            Map.entry(APP + ".seed.internal.ClinicalSeedGenerator", OWN_MAPPER + " (synthetic attributes, dev only)"),
            Map.entry(APP + ".seed.internal.MicroSeed", JSON_TREE),
            Map.entry(APP + ".seed.internal.MicroSeedGenerator", OWN_MAPPER + " (synthetic attributes, dev only)"),
            Map.entry(APP + ".seed.internal.SeedJdbc", OWN_MAPPER + " (synthetic rows, dev only)"),
            Map.entry(APP + ".shared.CanonicalJson", OWN_MAPPER + " (canonical text for checksums)"),
            Map.entry(APP + ".shared.ExactJson", OWN_MAPPER + " (exact decimals for stored attributes)"),
            Map.entry(APP + ".shared.JsonRequestReader", INJECTED_MAPPER + " (request bodies, read only)"),
            Map.entry(APP + ".shared.KeysetCursor", OWN_MAPPER + " (the opaque paging cursor)"),
            Map.entry(
                    APP + ".shared.internal.ExactDecimalJsonFormatMapper",
                    OWN_MAPPER + " (Hibernate's JSONB columns, not the HTTP layer)"));

    /** Jackson data binding, Boot's Jackson support, a message converter or a body hook, by full class name. */
    static boolean isJacksonBinding(String name) {
        return JACKSON_HOOK_TYPES.contains(name)
                || JACKSON_BINDING_PREFIXES.stream().anyMatch(name::startsWith);
    }

    static ArchRule noJacksonBindingOutside(Set<String> allowed) {
        return noClasses()
                .that(DescribedPredicate.describe(
                        "whose top-level class is not on " + allowed,
                        (JavaClass type) -> !allowed.contains(topLevel(type))))
                .should()
                .dependOnClassesThat(DescribedPredicate.describe(
                        "are Jackson data binding, Boot's Jackson support, a message converter or a body hook",
                        (JavaClass type) -> isJacksonBinding(type.getFullName())))
                .orShould()
                .accessTargetWhere(signatureNames(
                        "a member whose signature names Jackson data binding",
                        PrivacyArchitectureTest::isJacksonBinding))
                .because("the type rule reads what Jackson writes from the declarations, so nothing may change the HTTP"
                        + " mapper unreviewed (before round 3 of unit M4-C2, suggestion 3)");
    }

    /**
     * What changes the HTTP mapper, refused in EVERY class whatever {@link #JACKSON_USERS} says (code review round 3,
     * suggestion 3, the reviewer's second form; matched by TYPE, so a subclass or an implementation at any depth counts):
     * a class assignable to one of these types, and a {@code @Bean} method (directly or as a meta-annotation) whose
     * declared answer is assignable to one. Each name must load (the test checks), so a misspelt type cannot make the rule
     * vacuous. {@code JacksonSerializable} writes itself; {@code ObjectMapper} and {@code MapperBuilder} are the mapper
     * and its builder, which a bean replaces (Boot backs off).
     */
    static final List<String> JACKSON_HOOK_SUPERTYPES = List.of(
            "tools.jackson.databind.JacksonModule",
            "tools.jackson.databind.ValueSerializer",
            "tools.jackson.databind.JacksonSerializable",
            "tools.jackson.databind.ObjectMapper",
            "tools.jackson.databind.cfg.MapperBuilder",
            "org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer",
            "org.springframework.http.converter.HttpMessageConverter",
            "org.springframework.boot.http.converter.autoconfigure.ServerHttpMessageConvertersCustomizer",
            "org.springframework.web.servlet.config.annotation.WebMvcConfigurer",
            "org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice");

    /**
     * The same for Jackson 2, held when its classes are on the class path (some libraries bring jackson-databind 2; the
     * application's HTTP mapper is Jackson 3's, but a Jackson 2 converter could be added).
     */
    static final List<String> JACKSON_2_HOOK_SUPERTYPES = List.of(
            "com.fasterxml.jackson.databind.Module",
            "com.fasterxml.jackson.databind.JsonSerializer",
            "com.fasterxml.jackson.databind.JsonSerializable",
            "com.fasterxml.jackson.databind.ObjectMapper",
            "org.springframework.http.converter.json.Jackson2ObjectMapperBuilder",
            "org.springframework.boot.jackson2.autoconfigure.Jackson2ObjectMapperBuilderCustomizer");

    /** Boot's Jackson annotations ({@code @JacksonComponent}, {@code @JacksonMixin}), by package prefix. */
    static final List<String> JACKSON_HOOK_ANNOTATION_PREFIXES =
            List.of("org.springframework.boot.jackson.", "org.springframework.boot.jackson2.");

    /**
     * Reviewed exceptions to {@link #jacksonHooks}, keyed exactly as its lines ({@code hook: <class> as <type>},
     * {@code hook: <class>[.<member>] as <annotation>}, {@code bean: <class>#<method>}). Empty: no main class has one
     * (computed 24 Dec 2026).
     */
    static final Map<String, String> JACKSON_HOOK_ALLOW_LIST = Map.of();

    /** The hook types that load: every Jackson 3 and Spring one (else the test fails), and the Jackson 2 ones present. */
    static List<Class<?>> jacksonHookTypes() {
        List<Class<?>> types = new ArrayList<>();
        for (String name : JACKSON_HOOK_SUPERTYPES) {
            types.add(load(name));
        }
        for (String name : JACKSON_2_HOOK_SUPERTYPES) {
            try {
                types.add(Class.forName(name, false, PrivacyArchitectureTest.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError absent) {
                // not on the class path: nothing can use it
            }
        }
        return types;
    }

    /**
     * Every hook of the classes given, one line each, minus {@code allowed}: {@code hook: <class> as <type>} for a class
     * assignable to a hook type; {@code hook: <class> as <annotation>} or {@code hook: <class>.<member> as <annotation>} for
     * one of Boot's Jackson annotations, directly or as a meta-annotation at any depth, on the class, a field, method,
     * constructor or parameter; {@code bean: <class>#<method>} for a {@code @Bean} method answering a hook type.
     */
    static Set<String> jacksonHooks(JavaClasses classes, Set<String> allowed) {
        List<Class<?>> hooks = jacksonHookTypes();
        Set<String> found = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            Class<?> type = load(javaClass.getName());
            String name = relative(type.getName());
            for (Class<?> hook : hooks) {
                if (hook != type && hook.isAssignableFrom(type)) {
                    found.add("hook: " + name + " as " + hook.getName());
                }
            }
            for (Annotation annotation : type.getDeclaredAnnotations()) {
                bootJacksonAnnotation(annotation).ifPresent(full -> found.add("hook: " + name + " as " + full));
            }
            List<Member> members = new ArrayList<>();
            members.addAll(Arrays.asList(type.getDeclaredFields()));
            members.addAll(Arrays.asList(type.getDeclaredMethods()));
            members.addAll(Arrays.asList(type.getDeclaredConstructors()));
            for (Member member : members) {
                String where =
                        name + "." + (member instanceof java.lang.reflect.Constructor<?> ? "<init>" : member.getName());
                List<Annotation> annotations =
                        new ArrayList<>(Arrays.asList(((AnnotatedElement) member).getDeclaredAnnotations()));
                if (member instanceof Executable executable) {
                    for (Annotation[] parameter : executable.getParameterAnnotations()) {
                        annotations.addAll(Arrays.asList(parameter));
                    }
                }
                for (Annotation annotation : annotations) {
                    bootJacksonAnnotation(annotation).ifPresent(full -> found.add("hook: " + where + " as " + full));
                }
                if (member instanceof Method method
                        && !method.isSynthetic()
                        && !method.isBridge()
                        && AnnotatedElementUtils.hasAnnotation(method, Bean.class)
                        && hooks.stream().anyMatch(hook -> hook.isAssignableFrom(method.getReturnType()))) {
                    found.add("bean: " + name + "#" + method.getName());
                }
            }
        }
        found.removeAll(allowed);
        return found;
    }

    /** The full name of the Boot Jackson annotation this annotation is or carries (at any depth), if any. */
    private static Optional<String> bootJacksonAnnotation(Annotation annotation) {
        Deque<Class<? extends Annotation>> queue = new ArrayDeque<>(List.of(annotation.annotationType()));
        Set<Class<?>> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Class<? extends Annotation> current = queue.pop();
            if (!seen.add(current) || current.getName().startsWith("java.lang.annotation.")) {
                continue;
            }
            if (JACKSON_HOOK_ANNOTATION_PREFIXES.stream().anyMatch(current.getName()::startsWith)) {
                return Optional.of(current.getName());
            }
            for (Annotation meta : current.getDeclaredAnnotations()) {
                queue.add(meta.annotationType());
            }
        }
        return Optional.empty();
    }

    /**
     * Code review round 3, suggestion 3: the hooks are refused in every main class whatever the Jackson users' list says,
     * and no main resource registers a Jackson module through {@code META-INF/services}; planted hooks nested in a class
     * that is ON the list (the reviewer's nested customiser among them) are each refused, while the control, a tree
     * reader, is not, and the dependency rule itself is green for them (the list admits the top-level class).
     */
    @Test
    void whatChangesTheHttpMapperIsRefusedWhateverTheJacksonUsersListSays() {
        assertThat(jacksonHooks(PRODUCTION, JACKSON_HOOK_ALLOW_LIST.keySet())).isEmpty();
        assertThat(JACKSON_HOOK_ALLOW_LIST.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
        java.nio.file.Path services = java.nio.file.Path.of("src", "main", "resources", "META-INF", "services");
        // Not vacuous (code review round 4, suggestion 7): the folder is there (two files today).
        assertThat(services).isDirectory();
        assertThat(services.resolve("tools.jackson.databind.JacksonModule")).doesNotExist();
        assertThat(services.resolve("com.fasterxml.jackson.databind.Module")).doesNotExist();

        String listed = APP + "." + ROUND_4 + "hooks.PlantedListedUser";
        String user = ROUND_4 + "hooks.PlantedListedUser$";
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_4 + "hooks");
        // The planted class does use Jackson's data binding, and the list is what admits it to the dependency rule.
        assertThat(noJacksonBindingOutside(Set.of()).evaluate(planted).hasViolation())
                .as("unlisted, the planted class breaks the dependency rule")
                .isTrue();
        assertThat(noJacksonBindingOutside(Set.of(listed))
                        .allowEmptyShould(true)
                        .evaluate(planted)
                        .hasViolation())
                .as("listed, the dependency rule admits the planted class's every dependency")
                .isFalse();
        assertThat(jacksonHooks(planted, Set.of()))
                .containsExactlyInAnyOrder(
                        "hook: " + user + "HttpDecimals as org.springframework.boot.jackson.autoconfigure"
                                + ".JsonMapperBuilderCustomizer",
                        "hook: " + user + "Decimals as tools.jackson.databind.JacksonModule",
                        "hook: " + user + "Writer as tools.jackson.databind.ValueSerializer",
                        "hook: " + user + "Mixin as org.springframework.boot.jackson.JacksonMixin",
                        "bean: " + user + "Beans#mapper",
                        "bean: " + user + "Beans#builder",
                        "hook: " + user + "Converters as org.springframework.boot.http.converter.autoconfigure"
                                + ".ServerHttpMessageConvertersCustomizer");
        // A reviewed line is what admits, that line only.
        assertThat(jacksonHooks(planted, Set.of("bean: " + user + "Beans#mapper")))
                .contains("bean: " + user + "Beans#builder")
                .doesNotContain("bean: " + user + "Beans#mapper");
    }

    /**
     * The reviewed Jackson settings of the main configuration files, keys in Spring Boot's uniform form (each element
     * lower case, letters and digits only, as {@code ConfigurationPropertyName} binds them), each with its exact value.
     * Read on 23 Dec 2026 from {@code application.yaml}: times as ISO-8601 text in UTC, dates and durations not as
     * numbers. None writes a count.
     */
    static final Map<String, String> JACKSON_SETTINGS = Map.of(
            "spring.jackson.timezone", "UTC",
            "spring.jackson.datatype.datetime.writedatesastimestamps", "false",
            "spring.jackson.datatype.datetime.writedurationsastimestamps", "false");

    /** The setting prefixes that reach the HTTP mapper or its converters, in uniform form. */
    static final List<String> JACKSON_SETTING_PREFIXES =
            List.of("spring.jackson.", "spring.jackson2.", "spring.http.converters.");

    /** A property name in Spring Boot's uniform form, as relaxed binding compares it. */
    static String uniform(String property) {
        org.springframework.boot.context.properties.source.ConfigurationPropertyName name =
                org.springframework.boot.context.properties.source.ConfigurationPropertyName.adapt(property, '.');
        List<String> elements = new ArrayList<>();
        for (int index = 0; index < name.getNumberOfElements(); index++) {
            elements.add(name.getElement(
                    index, org.springframework.boot.context.properties.source.ConfigurationPropertyName.Form.UNIFORM));
        }
        return String.join(".", elements);
    }

    /**
     * The reviewed actuator settings of the main configuration files (code review round 3, suggestion 4), keys in uniform
     * form, each with its exact value: which endpoints the web exposes ({@code management.endpoints.web.exposure.*}) and
     * whether health shows details or components ({@code management.endpoint.health.show-details}, {@code
     * show-components}, in any group). Read on 24 Dec 2026 from {@code application.yaml}: health and info only; details
     * and components never set, so never shown (Boot's default). A health indicator's details (a count among them) reach
     * a body only if one of these changes.
     */
    static final Map<String, String> MANAGEMENT_SETTINGS =
            Map.of("management.endpoints.web.exposure.include", "health,info");

    /** Whether a uniform setting name is one {@link #MANAGEMENT_SETTINGS} pins. */
    static boolean isPinnedManagementSetting(String name) {
        return name.startsWith("management.endpoints.web.exposure.")
                || name.matches("management\\.endpoint\\.health\\.(group\\..+\\.)?show(details|components)");
    }

    /**
     * Every setting under {@link #JACKSON_SETTING_PREFIXES}, in uniform form, with EVERY value it is given (code review
     * round 3, suggestion 8: each file and each document, not the last one read), of the {@code application*.properties},
     * {@code .yaml} or {@code .yml} files under {@code resources} at any depth (Boot reads the root and {@code config/};
     * any depth is stricter, as {@code ProfileConfigFilesTest} reads them).
     */
    static Map<String, Set<String>> jacksonSettings(java.nio.file.Path resources) throws java.io.IOException {
        return settings(resources, name -> JACKSON_SETTING_PREFIXES.stream().anyMatch(name::startsWith));
    }

    /** The same for the actuator settings {@link #MANAGEMENT_SETTINGS} pins. */
    static Map<String, Set<String>> managementSettings(java.nio.file.Path resources) throws java.io.IOException {
        return settings(resources, PrivacyArchitectureTest::isPinnedManagementSetting);
    }

    /**
     * Every selected setting of the configuration files under {@code resources}, each with every value any file or any
     * document of a file gives it. The files are read with Spring Boot's own loaders, one property source per document
     * (YAML {@code ---}, properties {@code #---}), as Boot reads them; names in uniform form.
     */
    static Map<String, Set<String>> settings(
            java.nio.file.Path resources, java.util.function.Predicate<String> selected) throws java.io.IOException {
        Map<String, Set<String>> found = new java.util.TreeMap<>();
        List<java.nio.file.Path> files;
        try (var walked = java.nio.file.Files.walk(resources)) {
            files = walked.filter(java.nio.file.Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().matches("application.*\\.(properties|ya?ml)"))
                    .toList();
        }
        assertThat(files).as("configuration files under %s", resources).isNotEmpty();
        for (java.nio.file.Path file : files) {
            org.springframework.boot.env.PropertySourceLoader loader =
                    file.getFileName().toString().endsWith(".properties")
                            ? new org.springframework.boot.env.PropertiesPropertySourceLoader()
                            : new org.springframework.boot.env.YamlPropertySourceLoader();
            List<org.springframework.core.env.PropertySource<?>> documents =
                    loader.load(file.toString(), new org.springframework.core.io.FileSystemResource(file));
            for (org.springframework.core.env.PropertySource<?> document : documents) {
                if (!(document instanceof org.springframework.core.env.EnumerablePropertySource<?> enumerable)) {
                    throw new AssertionError("a document that cannot list its settings: " + file);
                }
                for (String key : enumerable.getPropertyNames()) {
                    String name = uniform(key);
                    if (selected.test(name)) {
                        found.computeIfAbsent(name, any -> new TreeSet<>())
                                .add(String.valueOf(enumerable.getProperty(key)));
                    }
                }
            }
        }
        return found;
    }

    /**
     * What differs from the reviewed settings: a selected setting nobody reviewed, any value of a reviewed one other
     * than its reviewed value, and a reviewed setting no file gives.
     */
    static Set<String> settingProblems(Map<String, Set<String>> found, Map<String, String> reviewed) {
        Set<String> problems = new TreeSet<>();
        found.forEach((name, values) -> {
            if (!reviewed.containsKey(name)) {
                problems.add("unreviewed setting: " + name + " = " + String.join(", ", values));
            } else {
                for (String value : values) {
                    if (!value.equals(reviewed.get(name))) {
                        problems.add("setting " + name + " = " + value + " (reviewed: " + reviewed.get(name) + ")");
                    }
                }
            }
        });
        reviewed.keySet().stream()
                .filter(name -> !found.containsKey(name))
                .forEach(name -> problems.add("missing setting: " + name));
        return problems;
    }

    @Test
    void nothingChangesWhatJacksonWritesUnreviewed() throws java.io.IOException {
        noJacksonBindingOutside(JACKSON_USERS.keySet()).check(PRODUCTION);
        // The list is exactly today's users: each entry is needed.
        Set<String> users = new TreeSet<>();
        EvaluationResult unlisted = noJacksonBindingOutside(Set.of()).evaluate(PRODUCTION);
        violatingClasses(unlisted, PRODUCTION).forEach(name -> users.add(topLevel(PRODUCTION.get(name))));
        assertThat(users).containsExactlyInAnyOrderElementsOf(JACKSON_USERS.keySet());
        assertThat(JACKSON_USERS.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
        // Nor a setting (Maven runs the tests from backend/), in any file or document (code review round 3, 8).
        Map<String, Set<String>> settings = jacksonSettings(java.nio.file.Path.of("src", "main", "resources"));
        assertThat(settingProblems(settings, JACKSON_SETTINGS)).isEmpty();
        assertThat(settings.keySet()).containsExactlyInAnyOrderElementsOf(JACKSON_SETTINGS.keySet());

        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_2 + "hooks");
        String hooks = APP + "." + ROUND_2 + "hooks.PlantedHooks$";
        assertThat(violatingClasses(noJacksonBindingOutside(Set.of()).evaluate(planted), planted))
                .containsExactlyInAnyOrder(
                        hooks + "Serializer",
                        hooks + "MixIn",
                        hooks + "Customiser",
                        hooks + "ReadsJson",
                        hooks + "BuildsAMapperBean");
    }

    /**
     * The settings reader on planted files in a temporary folder (never in the test resources, which other tests read):
     * a key in another case and with dashes, under {@code spring.jackson2} and {@code spring.http.converters}, in a
     * {@code config/} folder, in upper case with underscores, are each found in uniform form; a setting under another
     * prefix is not.
     */
    @Test
    void jacksonSettingsAreReadInEveryFormAndFolder(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws java.io.IOException {
        java.nio.file.Files.writeString(root.resolve("application.yaml"), """
                spring:
                  Jackson:
                    Default-Property-Inclusion: non_null
                  jackson2:
                    serialization:
                      write-dates-as-timestamps: true
                server:
                  port: 0
                """);
        java.nio.file.Files.createDirectories(root.resolve("config"));
        java.nio.file.Files.writeString(root.resolve("config").resolve("application-planted.properties"), """
                spring.http.converters.preferred-json-mapper=jackson2
                spring.JACKSON.serialization.WRITE_ENUMS_USING_TO_STRING=true
                """);

        assertThat(jacksonSettings(root))
                .containsOnlyKeys(
                        "spring.jackson.defaultpropertyinclusion",
                        "spring.jackson2.serialization.writedatesastimestamps",
                        "spring.http.converters.preferredjsonmapper",
                        "spring.jackson.serialization.writeenumsusingtostring");
    }

    /**
     * Code review round 3, suggestion 8: a pinned key set otherwise in a profile file, or in a second document of the
     * base file, is refused, whatever order the files are walked in (on NTFS {@code application-dev.yaml} sorts before
     * {@code application.yaml}, so the old reader, which kept the last value, let the base value win); and suggestion 4:
     * the actuator's exposure and health details are pinned the same way, groups included.
     */
    @Test
    void everyOccurrenceOfAPinnedSettingIsHeldInEveryFileAndDocument(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws java.io.IOException {
        // The divergent values come first in walk and document order, the reviewed ones last: a reader that keeps the
        // last value read would see only the reviewed ones (on NTFS application-dev.yaml is walked first).
        java.nio.file.Files.writeString(root.resolve("application.yaml"), """
                spring:
                  config:
                    activate:
                      on-profile: planted
                  jackson:
                    time-zone: America/Guyana
                ---
                spring:
                  jackson:
                    time-zone: UTC
                    datatype:
                      datetime:
                        write-dates-as-timestamps: false
                        write-durations-as-timestamps: false
                management:
                  endpoints:
                    web:
                      exposure:
                        include: health,info
                """);
        java.nio.file.Files.writeString(root.resolve("application-dev.yaml"), """
                spring:
                  jackson:
                    datatype:
                      datetime:
                        write-dates-as-timestamps: true
                """);
        java.nio.file.Files.createDirectories(root.resolve("config"));
        java.nio.file.Files.writeString(root.resolve("config").resolve("application-demo.properties"), """
                management.endpoints.web.exposure.include=*
                management.endpoint.health.show-details=always
                management.endpoint.health.group.readiness.show-components=always
                """);

        assertThat(settingProblems(jacksonSettings(root), JACKSON_SETTINGS))
                .containsExactlyInAnyOrder(
                        "setting spring.jackson.timezone = America/Guyana (reviewed: UTC)",
                        "setting spring.jackson.datatype.datetime.writedatesastimestamps = true (reviewed: false)");
        assertThat(settingProblems(managementSettings(root), MANAGEMENT_SETTINGS))
                .containsExactlyInAnyOrder(
                        "setting management.endpoints.web.exposure.include = * (reviewed: health,info)",
                        "unreviewed setting: management.endpoint.health.showdetails = always",
                        "unreviewed setting: management.endpoint.health.group.readiness.showcomponents = always");
    }

    /** Suggestion 4: the actuator settings of the main configuration files equal the reviewed ones. */
    @Test
    void theActuatorExposesOnlyTheReviewedEndpointsWithoutDetails() throws java.io.IOException {
        Map<String, Set<String>> settings = managementSettings(java.nio.file.Path.of("src", "main", "resources"));
        assertThat(settingProblems(settings, MANAGEMENT_SETTINGS)).isEmpty();
        assertThat(settings.keySet()).containsExactlyInAnyOrderElementsOf(MANAGEMENT_SETTINGS.keySet());
    }

    // ------------------------------------------------------------------ before round 3 of unit M4-C2 (the fresh
    // reading)

    private static final String ROUND_3 = "privacyplantedround3.";

    /** The planted packages of code review round 3 (a fourth set of planted classes, hence the name). */
    private static final String ROUND_4 = "privacyplantedround4.";

    /** The planted packages of code review round 4 (a fifth set of planted classes). */
    private static final String ROUND_5 = "privacyplantedround5.";

    private static final String HANDLERS = PLANTED_WEB_TREE + ".handlers";

    private static TypeRuleResult round3(String subpackage) {
        return typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(APP + "." + ROUND_3 + subpackage),
                List.of(ROUND_3 + subpackage),
                List.of(),
                Map.of(),
                Map.of());
    }

    /**
     * Finding 1: a handler answering a public interface that is not sealed, directly or in a list, is refused, since
     * Jackson writes the runtime class ({@code SummaryImpl}, with a raw count, is reached from nothing); a sealed
     * interface and a record pass. The same interface reached as an API root (named from outside) is a service and is
     * walked, not refused.
     */
    @Test
    void aHandlerAnsweringAnOpenInterfaceIsRefused() {
        String serialised = ROUND_3 + "serialised.PlantedSerialised$";
        String refusal = "open type: " + serialised + "SummaryView";
        Class<?>[] direct = {
            gy.gov.moh.nphrl.labplatform.privacyplantedround3.serialised.PlantedSerialised.DirectController.class
        };
        Class<?>[] list = {
            gy.gov.moh.nphrl.labplatform.privacyplantedround3.serialised.PlantedSerialised.ListController.class
        };
        Class<?>[] controls = {
            gy.gov.moh.nphrl.labplatform.privacyplantedround3.serialised.PlantedSerialised.ControlController.class
        };
        List<String> packages = List.of(ROUND_3 + "serialised");

        assertThat(typeRule(new ClassFileImporter().importClasses(direct), packages, List.of(), Map.of(), Map.of())
                        .problems())
                .containsExactly(refusal);
        assertThat(typeRule(new ClassFileImporter().importClasses(list), packages, List.of(), Map.of(), Map.of())
                        .problems())
                .containsExactly(refusal);
        TypeRuleResult control =
                typeRule(new ClassFileImporter().importClasses(controls), packages, List.of(), Map.of(), Map.of());
        assertThat(control.problems()).isEmpty();
        assertThat(control.checkedTypes()).contains(serialised + "SealedImpl", serialised + "RecordView");
        // Named from outside, the same interface is an API root: walked, not refused. Code review round 3, suggestion
        // 6:
        // the whole-package assertion could not fail (DirectController gives the same line, and problems are a set), so
        // the API-root interface is imported alone and must give nothing; a second API interface imported alone shows
        // the walk does go through such an interface's methods (its raw count is found, the interface is not refused).
        assertThat(typeRule(
                                new ClassFileImporter()
                                        .importClasses(
                                                gy.gov.moh.nphrl.labplatform.privacyplantedround3.serialised
                                                        .PlantedSerialised.SummaryView.class),
                                packages,
                                List.of(),
                                Map.of(),
                                Map.of())
                        .problems())
                .isEmpty();
        assertThat(typeRule(
                                new ClassFileImporter()
                                        .importClasses(
                                                gy.gov.moh.nphrl.labplatform.privacyplantedround3.serialised
                                                        .PlantedSerialised.CountingView.class),
                                packages,
                                List.of(),
                                Map.of(),
                                Map.of())
                        .problems())
                .containsExactly("number: " + serialised + "RawPart.count");
        assertThat(round3("serialised").problems())
                .containsExactlyInAnyOrder(refusal, "number: " + serialised + "RawPart.count");
    }

    /**
     * Finding 2: handlers as Spring registers them. An {@code @ExceptionHandler} in a controller and in a controller
     * advice, a mapped method inherited from an abstract controller of another package and a mapped default method of
     * an interface of another package, each bound through the controller's own environment: each raw count is refused;
     * each {@code ShownCount} control passes.
     */
    @Test
    void everyHandlerSpringRegistersIsARoot() {
        String internal = HANDLERS + ".internal.";

        TypeRuleResult result = typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(HANDLERS),
                List.of(HANDLERS),
                List.of(),
                Map.of(),
                Map.of());

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: " + internal + "ExceptionAnswers$Pending.open",
                        "number: " + internal + "AdviceAnswers$AdvicePending.open",
                        "number: " + internal + "Bodies$RawBody.count",
                        "number: " + internal + "Bodies$RawDefault.count",
                        // Since code review round 3 (item 10) each planted controller is nested in a
                        // @TestConfiguration holder, so the test filter leaves it out of any component scan.
                        "response parameter: " + internal + "WritesItsOwnBody$Controller#own"
                                + " (jakarta.servlet.http.HttpServletResponse)",
                        "response parameter: " + internal
                                + "WritesItsOwnBody$Controller#stream (java.io.OutputStream)");
        assertThat(result.checkedTypes())
                .contains(
                        internal + "ExceptionAnswers$ShownPending",
                        internal + "AdviceAnswers$ShownAdvice",
                        internal + "Bodies$ShownBody",
                        // The mapped default method's control (code review round 3, suggestion 6).
                        internal + "Bodies$ShownDefault");
        // The roots are the methods Spring registers, computed the same way.
        assertThat(
                        handlerMethods(
                                        gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal.InheritedFigures
                                                .Controller.class)
                                .stream()
                                .map(method -> method.getDeclaringClass().getSimpleName() + "#" + method.getName()))
                .containsExactly("FigureController#figure");
        // The holders are no handlers: they carry no mapping.
        assertThat(handlerMethods(gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal.ExceptionAnswers.class))
                .isEmpty();
    }

    /**
     * Code review round 3, findings 2 and 5 and suggestion 6: handler methods Spring registers that the guard once
     * skipped or never planted, each refused with a raw count and passing with a shown one: a STATIC {@code @GetMapping}
     * and a STATIC {@code @ExceptionHandler}; {@code @HttpExchange} directly and through {@code @GetExchange}; a mapping
     * on an abstract interface method of another package, implemented with no annotation; a home-made annotation
     * carrying {@code @RequestMapping}.
     */
    @Test
    void staticExchangeAbstractAndHomeMadeMappingsAreRoots() {
        String registered = PLANTED_WEB_TREE + ".registered";
        String holder = registered + ".internal.RegisteredHandlers$";

        TypeRuleResult result = typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(registered),
                List.of(registered),
                List.of(),
                Map.of(),
                Map.of());

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: " + holder + "StaticRaw.count",
                        "number: " + holder + "StaticPending.open",
                        "number: " + holder + "Exchanged.count",
                        "number: " + holder + "ExchangedDirect.count",
                        "number: " + holder + "RawAbstract.count",
                        "number: " + holder + "RawMeta.count");
        assertThat(result.checkedTypes())
                .contains(
                        holder + "ShownStatic",
                        holder + "ShownStaticPending",
                        holder + "ShownExchanged",
                        holder + "ShownAbstract",
                        holder + "ShownMeta");
        assertThat(handlerMethods(
                                gy.gov.moh.nphrl.labplatformtest.privacy.registered.internal.RegisteredHandlers
                                        .StaticHandlers.class)
                        .stream()
                        .map(Method::getName))
                .containsExactlyInAnyOrder("count", "tooMany");
    }

    /** Suggestion 4: an enum whose constant has a body is refused unless reviewed; a plain enum passes. */
    @Test
    void anEnumWithAConstantBodyIsRefused() {
        String enums = ROUND_3 + "enums.PlantedEnums$";

        // The body's @JsonValue is on the constant's own class, which neither the methods nor the annotation checks
        // see.
        assertThat(round3("enums").problems())
                .containsExactly("enum body: " + enums + "WithBody (a constant has a class body)");
    }

    /**
     * Suggestion 7: the public static methods of a listed top-level package's public types are walked like API methods
     * (a raw count answered, and a record reached only through one); a generic public type is reported unresolved unless
     * reviewed as a whole with {@code generic: <type>}.
     */
    @Test
    void publicStaticMethodsAreApiAndAGenericApiTypeIsReviewedAsAWhole() {
        String statics = ROUND_3 + "statics.";

        TypeRuleResult result = round3("statics");
        TypeRuleResult reviewed = typeRule(
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                        .importPackages(APP + "." + ROUND_3 + "statics"),
                List.of(ROUND_3 + "statics"),
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of("generic: " + statics + "Page", "planted: each use of Page with an argument is walked"));

        assertThat(result.problems())
                .containsExactlyInAnyOrder(
                        "number: " + statics + "AlertCounts#open",
                        "number: " + statics + "AlertCounts$Raw.count",
                        "unresolved binding at " + statics + "Page (raw " + statics + "Page (T))",
                        "unresolved binding at " + statics + "Page.items (raw " + statics + "Page (T))");
        assertThat(reviewed.problems())
                .containsExactlyInAnyOrder(
                        "number: " + statics + "AlertCounts#open", "number: " + statics + "AlertCounts$Raw.count");
        assertThat(reviewed.usedAllowances()).containsExactly("generic: " + statics + "Page");
    }

    /**
     * The other routes to a body, refused in the listed packages unless reviewed (suggestion 8 and the table of roots in
     * the evidence): a servlet response, a functional route, an emitter or streaming body, an outbound HTTP client, an
     * actuator endpoint, messaging and websockets, views.
     */
    static final List<String> WRITE_ROUTE_PREFIXES = List.of(
            "jakarta.servlet.ServletResponse",
            "jakarta.servlet.ServletOutputStream",
            "jakarta.servlet.http.HttpServletResponse",
            "org.springframework.web.servlet.function.",
            "org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter",
            "org.springframework.web.servlet.mvc.method.annotation.SseEmitter",
            "org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody",
            "org.springframework.http.server.",
            "org.springframework.web.client.",
            "org.springframework.web.reactive.",
            "java.net.http.",
            "org.springframework.boot.actuate.",
            // Code review round 3, suggestion 4: Boot 4 moved health contributors and the error controller and its
            // attributes out of the actuator package (a health detail or an error attribute can carry a count).
            "org.springframework.boot.health.",
            "org.springframework.boot.webmvc.error.",
            "org.springframework.messaging.",
            "org.springframework.web.socket.",
            "org.springframework.web.servlet.ModelAndView",
            "org.springframework.web.servlet.View",
            "org.springframework.ui.");

    /**
     * Classes of the listed packages that may use another route to a body, each with its reason, keyed by the class and
     * the route type it may use (code review round 3, suggestion 9): {@code route: <class> as <route type's full name>},
     * the class below the application's package (a nested class by its own name). Empty.
     */
    // Known collision (code review round 4, suggestion 2): when step M4.11c lists analytics,
    // analytics.internal.RollupsHealthIndicator needs a reviewed route: entry (status only; details unset, held by
    // MANAGEMENT_SETTINGS).
    static final Map<String, String> WRITE_ROUTE_ALLOW_LIST = Map.of();

    /**
     * The interface and class types the route prefixes stand for (code review round 4, suggestion 3): a listed class
     * assignable to one is refused even when its only dependency is an application supertype outside the list (a base
     * in {@code shared} carrying the route). Each must load, so a misspelt name fails the test.
     */
    static final List<String> WRITE_ROUTE_SUPERTYPES = List.of(
            "jakarta.servlet.ServletResponse",
            "jakarta.servlet.Filter",
            "org.springframework.web.servlet.HandlerInterceptor",
            "org.springframework.web.servlet.function.HandlerFunction",
            "org.springframework.web.servlet.function.RouterFunction",
            "org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter",
            "org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody",
            "org.springframework.web.servlet.View",
            "org.springframework.boot.health.contributor.HealthContributor",
            "org.springframework.boot.webmvc.error.ErrorAttributes",
            "org.springframework.boot.webmvc.error.ErrorController");

    static ArchRule noOtherWriteRouteIn(List<String> packages, Set<String> allowed) {
        List<Class<?>> supertypes = WRITE_ROUTE_SUPERTYPES.stream()
                .<Class<?>>map(PrivacyArchitectureTest::load)
                .toList();
        return noClasses()
                .that(DescribedPredicate.describe("are in " + packages, (JavaClass type) -> inPackages(type, packages)))
                .should(
                        new ArchCondition<JavaClass>(
                                "depend on another route to a body, unless reviewed for that class and that route "
                                        + allowed) {
                            @Override
                            public void check(JavaClass type, ConditionEvents events) {
                                for (Dependency dependency : type.getDirectDependenciesFromSelf()) {
                                    String target = dependency
                                            .getTargetClass()
                                            .getBaseComponentType()
                                            .getName();
                                    boolean route =
                                            WRITE_ROUTE_PREFIXES.stream().anyMatch(target::startsWith);
                                    if (route
                                            && !allowed.contains(
                                                    "route: " + relative(type.getName()) + " as " + target)) {
                                        events.add(SimpleConditionEvent.satisfied(type, dependency.getDescription()));
                                    }
                                }
                                // By assignability (code review round 4, suggestion 3): the route carried by a
                                // supertype, at any depth, wherever the supertype lives.
                                Class<?> loaded = load(type.getName());
                                for (Class<?> supertype : supertypes) {
                                    if (supertype.isAssignableFrom(loaded)
                                            && !allowed.contains("route: " + relative(type.getName()) + " as "
                                                    + supertype.getName())) {
                                        events.add(SimpleConditionEvent.satisfied(
                                                type,
                                                "Class <" + type.getName() + "> is assignable to <"
                                                        + supertype.getName() + ">"));
                                    }
                                }
                            }
                        })
                .because("only handler answers and named writers carry figures, and the type rule reads those"
                        + " (before round 3 of unit M4-C2)");
    }

    @Test
    void noListedClassUsesAnotherRouteToABody() {
        noOtherWriteRouteIn(FIGURE_PACKAGES, WRITE_ROUTE_ALLOW_LIST.keySet()).check(PRODUCTION);
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_3 + "routes");
        String routes = APP + "." + ROUND_3 + "routes.PlantedRoutes$";
        EvaluationResult result =
                noOtherWriteRouteIn(List.of(ROUND_3 + "routes"), Set.of()).evaluate(planted);

        assertThat(violatingClasses(result, planted))
                .containsExactlyInAnyOrder(
                        routes + "ServletWriter", routes + "FunctionalRoute", routes + "Outbound", routes + "Emitter");
        assertThat(String.join("\n", result.getFailureReport().getDetails())).doesNotContain("NoRoute");
        // Keyed by class AND route (code review round 3, suggestion 9): the reviewed route admits that class's use of
        // it; a key for another route admits nothing.
        String servlet = "route: " + ROUND_3 + "routes.PlantedRoutes$ServletWriter as ";
        assertThat(violatingClasses(
                        noOtherWriteRouteIn(
                                        List.of(ROUND_3 + "routes"),
                                        Set.of(servlet + "jakarta.servlet.http.HttpServletResponse"))
                                .evaluate(planted),
                        planted))
                .containsExactlyInAnyOrder(routes + "FunctionalRoute", routes + "Outbound", routes + "Emitter");
        assertThat(violatingClasses(
                        noOtherWriteRouteIn(
                                        List.of(ROUND_3 + "routes"),
                                        Set.of(servlet + "org.springframework.web.client.RestClient"))
                                .evaluate(planted),
                        planted))
                .contains(routes + "ServletWriter");
    }

    /**
     * Code review round 3, suggestion 4: a health contributor and Boot's error attributes are routes to a body in the
     * listed packages; each is refused, the control is not.
     */
    @Test
    void healthDetailsAndErrorAttributesAreRoutesToABody() {
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_4 + "routes");
        String routes = APP + "." + ROUND_4 + "routes.PlantedBootRoutes$";

        EvaluationResult result =
                noOtherWriteRouteIn(List.of(ROUND_4 + "routes"), Set.of()).evaluate(planted);

        assertThat(violatingClasses(result, planted))
                .containsExactlyInAnyOrder(routes + "OpenAlertsHealth", routes + "CountingErrorAttributes");
        assertThat(String.join("\n", result.getFailureReport().getDetails())).doesNotContain("NoBootRoute");
    }

    /**
     * Code review round 4, suggestion 3: a listed class whose only dependency is an application base outside the list
     * that implements {@code HealthIndicator} is refused by assignability; a subclass of a base with no route is not.
     */
    @Test
    void aRouteInheritedFromAnApplicationBaseOutsideTheListIsRefused() {
        JavaClasses planted = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
                .importPackages(APP + "." + ROUND_5 + "base", APP + "." + ROUND_5 + "routes");
        String routes = APP + "." + ROUND_5 + "routes.PlantedInheritedRoutes$";

        EvaluationResult result =
                noOtherWriteRouteIn(List.of(ROUND_5 + "routes"), Set.of()).evaluate(planted);

        assertThat(violatingClasses(result, planted)).containsExactly(routes + "OpenAlerts");
        assertThat(result.getFailureReport().getDetails())
                .containsExactly("Class <" + routes + "OpenAlerts> is assignable to"
                        + " <org.springframework.boot.health.contributor.HealthContributor>");
        // The reviewed key admits it, by class and route type.
        assertThat(noOtherWriteRouteIn(
                                List.of(ROUND_5 + "routes"),
                                Set.of("route: " + ROUND_5 + "routes.PlantedInheritedRoutes$OpenAlerts as"
                                        + " org.springframework.boot.health.contributor.HealthContributor"))
                        .evaluate(planted)
                        .hasViolation())
                .isFalse();
    }

    // ------------------------------------------------------------------ rule A: who may use an audience

    /**
     * Rule A, outside half (code review round 2, findings 7 and 8; replaces round 1's route-naming rules): no main class
     * outside {@code privacy..} uses the type {@code Audience} in any way, unless its top-level class is on
     * {@link #AUDIENCE_USERS}. "In any way": a dependency of any kind ArchUnit records (a field, parameter, return or
     * generic type argument, an array of it, a class literal such as {@code Enum.valueOf(Audience.class, text)}, a call,
     * method reference or field access on {@code Audience}, a cast, an annotation), or an access to any member whose
     * signature names it (calling {@code SmallCounts.count(..., audience)} or a method that returns one). A nested, local
     * or anonymous class counts as its top-level class (as M4.10f defines membership).
     */
    static ArchRule audienceUsedOnlyBy(Set<String> users) {
        return noClasses()
                .that(DescribedPredicate.describe(
                        "are outside privacy and whose top-level class is not on " + users,
                        (JavaClass type) -> !inPrivacy(type) && !users.contains(topLevel(type))))
                .should()
                .dependOnClassesThat(DescribedPredicate.describe(
                        "are Audience or an array of it",
                        (JavaClass type) ->
                                type.getBaseComponentType().getFullName().equals(AUDIENCE)))
                .orShould()
                .accessTargetWhere(signatureNames(AUDIENCE))
                .because("code review round 2 of unit M4-C2: an audience is chosen only by the reviewed classes on"
                        + " AUDIENCE_USERS; no request, parser or list can produce one");
    }

    /**
     * Rule A, inside half, deny by default since before round 3 (suggestion 5; the coordinator's addition of 23 Dec
     * 2026, about 12:38, first written as a list of routes): inside {@code privacy..}, a class whose top-level class is
     * not on {@link #RECORD_READER_ACCESSORS_IN_PRIVACY} may, of {@code Audience}, only read {@code FIGURES_ONLY} and
     * call {@code leavingDepartment()} ({@link #AUDIENCE_MEMBERS_IN_PRIVACY}); it may declare and pass the type (a
     * parameter, a field, a return, an argument to the engine), which is no access to {@code Audience}. Every other
     * access to a member of {@code Audience} is refused, whatever it is (the constant, {@code values}, {@code valueOf},
     * {@code name}, {@code ordinal}, {@code getDeclaringClass}, a method reference), and so is the class literal
     * {@code Audience.class} and any call of enum reflection ({@link #ENUM_REFLECTION}: {@code EnumSet},
     * {@code EnumMap}, {@code Enum.valueOf}, {@code Enum.getDeclaringClass}, {@code Class.getEnumConstants}), on any
     * enum, so that no library call can hand back {@code RECORD_READER}. A {@code switch} over an audience reads
     * {@code values()} through the compiler's switch map, so it is refused too unless reviewed. This agrees with Erratum
     * 2, item E2-15 (approved 23 Dec): {@code FileCounts} makes only accesses this rule allows (its closed list in
     * M4.10f/M4.10g is narrower still), so it needs no entry here.
     */
    static ArchRule recordReaderReadInPrivacyOnlyBy(Set<String> accessors) {
        return noClasses()
                .that(DescribedPredicate.describe(
                        "are in privacy and whose top-level class is not on " + accessors,
                        (JavaClass type) -> inPrivacy(type) && !accessors.contains(topLevel(type))))
                .should(
                        new ArchCondition<JavaClass>(
                                "access Audience beyond FIGURES_ONLY and leavingDepartment(), name its class, or use"
                                        + " enum reflection") {
                            @Override
                            public void check(JavaClass type, ConditionEvents events) {
                                for (JavaAccess<?> access : type.getAccessesFromSelf()) {
                                    String owner = access.getTargetOwner().getFullName();
                                    String name = access.getTarget().getName();
                                    boolean audience =
                                            owner.equals(AUDIENCE) && !AUDIENCE_MEMBERS_IN_PRIVACY.contains(name);
                                    boolean reflection = (isEnumReflection(access)
                                                    || isReflectionByName(owner, name)
                                                    || isClassOfAnEnumOrObject(access))
                                            && !isAnEnumsOwnValueOf(access);
                                    if (audience || reflection) {
                                        events.add(SimpleConditionEvent.satisfied(
                                                type,
                                                "<" + access.getOrigin().getFullName() + "> "
                                                        + access.getDescription()));
                                    }
                                }
                                for (ReferencedClassObject reference : type.getReferencedClassObjects()) {
                                    // The base component type (code review round 4, suggestion 5 (a)): Audience[].class
                                    // names the type as well.
                                    if (reference
                                            .getValue()
                                            .getBaseComponentType()
                                            .getFullName()
                                            .equals(AUDIENCE)) {
                                        events.add(SimpleConditionEvent.satisfied(
                                                type,
                                                "<" + reference.getOwner().getFullName()
                                                        + "> references Audience.class"));
                                    }
                                }
                            }
                        })
                .because("the record readers' audience is never picked inside privacy except by the reviewed classes");
    }

    /**
     * The compiler's {@code valueOf(String)} of an enum, which calls {@code Enum.valueOf} with that enum's own class
     * (every enum of {@code privacy} has one; a hand-written method of that signature cannot exist beside it).
     */
    private static boolean isAnEnumsOwnValueOf(JavaAccess<?> access) {
        JavaCodeUnit origin = access.getOrigin();
        return origin.getOwner().isEnum()
                && origin.getName().equals("valueOf")
                && origin.getRawParameterTypes().size() == 1
                && origin.getRawParameterTypes().get(0).getFullName().equals(String.class.getName())
                && access.getTargetOwner().getFullName().equals(Enum.class.getName());
    }

    /** What a class inside {@code privacy} not on the list may access of {@code Audience}, by member name. */
    static final Set<String> AUDIENCE_MEMBERS_IN_PRIVACY = Set.of("FIGURES_ONLY", "leavingDepartment");

    /**
     * Enum reflection, by owner and member name ({@code *}: every member, constructors included). Matched by TYPE since
     * code review round 3 (the self-attack's V20): an owner assignable to the listed type counts, so the static
     * {@code Enum.valueOf(Class, String)} called through another enum ({@code ChangeBasis.valueOf(type, name)}, whose
     * owner in the class file is {@code ChangeBasis}) and {@code getDeclaringClass()} on another enum's constant are
     * refused; see {@link #isEnumReflection}.
     */
    static final Map<String, Set<String>> ENUM_REFLECTION = Map.of(
            "java.util.EnumSet", Set.of("*"),
            "java.util.EnumMap", Set.of("*"),
            "java.lang.Enum", Set.of("valueOf", "getDeclaringClass"),
            "java.lang.Class", Set.of("getEnumConstants"));

    /**
     * Whether an access is enum reflection: its owner is assignable to a type on {@link #ENUM_REFLECTION} and its member
     * is listed there. An enum's own one-argument {@code valueOf(String)}, called through that enum's name, is its own
     * member and not reflection (it can answer only that enum's constants).
     */
    static boolean isEnumReflection(JavaAccess<?> access) {
        String name = access.getTarget().getName();
        for (Map.Entry<String, Set<String>> entry : ENUM_REFLECTION.entrySet()) {
            boolean member = entry.getValue().contains("*") || entry.getValue().contains(name);
            if (!member || !assignableTo(access.getTargetOwner(), load(entry.getKey()))) {
                continue;
            }
            boolean ownValueOf = name.equals("valueOf")
                    && !access.getTargetOwner().getName().equals(Enum.class.getName())
                    && access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget unit
                    && unit.getRawParameterTypes().size() == 1;
            if (!ownValueOf) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reflection that reaches a constant by its name (code review round 3, suggestion 7 (b), and the self-attack's
     * careless spellings of it), refused inside {@code privacy} for every class not on the list: any member of
     * {@code java.lang.reflect} ({@code Field.get*}, {@code Method.invoke}, {@code Constructor.newInstance},
     * {@code RecordComponent}) and of {@code java.lang.invoke} ({@code MethodHandles.Lookup.find*}, {@code unreflect*},
     * a {@code VarHandle}); and, of {@code java.lang.Class}, the members whose names start as in
     * {@link #CLASS_REFLECTION_PREFIXES}. Read on 24 Dec 2026: no class of {@code privacy} uses any of them.
     */
    static final List<String> REFLECTION_PACKAGES = List.of("java.lang.reflect.", "java.lang.invoke.");

    /** The members of {@code java.lang.Class} that find a class, a field, a method or a constructor by name. */
    static final List<String> CLASS_REFLECTION_PREFIXES = List.of(
            "forName",
            "getField",
            "getDeclaredField",
            "getMethod",
            "getDeclaredMethod",
            "getConstructor",
            "getDeclaredConstructor",
            "getRecordComponents",
            "getEnumConstants");

    /**
     * {@code getClass()} on a value typed {@code Object} or an enum (code review round 4, suggestion 5 (c)): the class of
     * an audience held as {@code Object} or {@code Enum<?>}, which a converter could then use to reach a constant by
     * name. No class of {@code privacy} calls it today (read 24 Dec 2026).
     */
    static boolean isClassOfAnEnumOrObject(JavaAccess<?> access) {
        return access.getTarget().getName().equals("getClass")
                && (access.getTargetOwner().getName().equals(Object.class.getName())
                        || assignableTo(access.getTargetOwner(), Enum.class));
    }

    /** Whether an access by owner and member name is reflection by name ({@link #REFLECTION_PACKAGES}, {@code Class}). */
    static boolean isReflectionByName(String owner, String name) {
        return REFLECTION_PACKAGES.stream().anyMatch(owner::startsWith)
                || (owner.equals(Class.class.getName())
                        && CLASS_REFLECTION_PREFIXES.stream().anyMatch(name::startsWith));
    }

    /**
     * Reviewed exceptions to {@link #audienceHeldOrBoundInPrivacy}, keyed exactly as its lines. Empty: no type of
     * {@code privacy} holds or binds an audience (read 24 Dec 2026).
     */
    static final Map<String, String> BOUND_AUDIENCE_ALLOW_LIST = Map.of();

    /**
     * Rule A, inside half, what no bytecode access shows (code review round 3, suggestion 7 (a)): configuration or JSON
     * sets a field, a record component or a setter by reflection, so {@code RECORD_READER} could be chosen by a setting
     * with no access to {@code Audience} at all. Deny by default, matched by type (generic arguments and arrays walked),
     * in every class of {@code privacy} but {@code Audience}: an instance field or record component that holds an
     * audience ({@code audience field: <class>.<field>}); a public method named {@code set...} with one parameter that
     * holds one, which a binder or Jackson calls ({@code audience binding: <class>#<method>}); a parameter carrying
     * {@code @Value}, directly or as a meta-annotation, that holds one (code review round 4, suggestion 5 (b)); and, in a type
     * configuration or Jackson binds ({@code @ConfigurationProperties} on it or its hierarchy, directly or as a
     * meta-annotation, or any Jackson annotation on it or a member), any constructor or method parameter that holds one.
     * An audience passed to a method as a parameter, as the engine takes it, is not refused.
     */
    static Set<String> audienceHeldOrBoundInPrivacy(JavaClasses classes, Set<String> allowed) {
        Set<String> found = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            if (!inPrivacy(javaClass) || javaClass.getName().equals(AUDIENCE)) {
                continue;
            }
            Class<?> type = load(javaClass.getName());
            String name = relative(type.getName());
            for (Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && holdsAudience(field.getGenericType())) {
                    found.add("audience field: " + name + "." + field.getName());
                }
            }
            boolean bound = AnnotatedElementUtils.hasAnnotation(type, ConfigurationProperties.class)
                    || Arrays.stream(type.getDeclaredAnnotations()).anyMatch(PrivacyArchitectureTest::isJackson)
                    || jacksonOnAMember(type);
            List<Executable> executables = new ArrayList<>(Arrays.asList(type.getDeclaredMethods()));
            executables.addAll(Arrays.asList(type.getDeclaredConstructors()));
            for (Executable executable : executables) {
                if (executable.isSynthetic()) {
                    continue;
                }
                boolean holds = Arrays.stream(executable.getGenericParameterTypes())
                        .anyMatch(PrivacyArchitectureTest::holdsAudience);
                boolean setter = executable instanceof Method method
                        && Modifier.isPublic(method.getModifiers())
                        && !Modifier.isStatic(method.getModifiers())
                        && method.getName().startsWith("set")
                        && method.getParameterCount() == 1;
                // A parameter Spring fills from a setting (code review round 4, suggestion 5 (b)): @Value, directly
                // or as a meta-annotation, on a parameter that holds an audience.
                boolean injected = Arrays.stream(executable.getParameters())
                        .anyMatch(parameter -> holdsAudience(parameter.getParameterizedType())
                                && AnnotatedElementUtils.hasAnnotation(
                                        parameter, org.springframework.beans.factory.annotation.Value.class));
                if (injected || (holds && (bound || setter))) {
                    String member = executable instanceof Method ? executable.getName() : "<init>";
                    found.add("audience binding: " + name + "#" + member);
                }
            }
        }
        found.removeAll(allowed);
        return found;
    }

    /** Whether any field, method, constructor or parameter of the type carries a Jackson annotation. */
    private static boolean jacksonOnAMember(Class<?> type) {
        List<AnnotatedElement> elements = new ArrayList<>();
        elements.addAll(Arrays.asList(type.getDeclaredFields()));
        elements.addAll(Arrays.asList(type.getDeclaredMethods()));
        elements.addAll(Arrays.asList(type.getDeclaredConstructors()));
        for (AnnotatedElement element : elements) {
            if (Arrays.stream(element.getDeclaredAnnotations()).anyMatch(PrivacyArchitectureTest::isJackson)) {
                return true;
            }
            if (element instanceof Executable executable) {
                for (Annotation[] parameter : executable.getParameterAnnotations()) {
                    if (Arrays.stream(parameter).anyMatch(PrivacyArchitectureTest::isJackson)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Whether a declared type holds {@code Audience}: itself, an array of it, a type argument or a bound of one. */
    static boolean holdsAudience(Type type) {
        Deque<Type> queue = new ArrayDeque<>(List.of(type));
        Set<Type> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Type current = queue.pop();
            if (!seen.add(current)) {
                continue;
            }
            switch (current) {
                case Class<?> plain when plain.isArray() -> queue.add(plain.getComponentType());
                case Class<?> plain -> {
                    if (plain.getName().equals(AUDIENCE)) {
                        return true;
                    }
                }
                case ParameterizedType parameterized ->
                    queue.addAll(Arrays.asList(parameterized.getActualTypeArguments()));
                case GenericArrayType array -> queue.add(array.getGenericComponentType());
                case WildcardType wildcard -> {
                    queue.addAll(Arrays.asList(wildcard.getUpperBounds()));
                    queue.addAll(Arrays.asList(wildcard.getLowerBounds()));
                }
                case TypeVariable<?> variable -> queue.addAll(Arrays.asList(variable.getBounds()));
                default -> throw new IllegalStateException("A kind of type the rule does not know: " + current);
            }
        }
        return false;
    }

    /**
     * Code review round 3, suggestion 7: inside {@code privacy} an audience is neither held nor bound by configuration
     * or JSON (main classes: nothing; planted: the reviewer's settings component, a setter that keeps no field, a map of
     * audiences; the control takes one as a parameter only), and reflection by name ({@code Class.forName},
     * {@code Field.get}, {@code MethodHandles.Lookup.find*}, {@code unreflectGetter}) is refused like enum reflection,
     * which is now matched by type (enum reflection called through another enum, the self-attack's V20).
     */
    @Test
    void insidePrivacyNoAudienceIsBoundAndNoConstantIsReachedByReflection() {
        assertThat(audienceHeldOrBoundInPrivacy(PRODUCTION, BOUND_AUDIENCE_ALLOW_LIST.keySet()))
                .isEmpty();
        assertThat(BOUND_AUDIENCE_ALLOW_LIST.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());

        String bound = "privacy.PlantedBoundAudience$";
        JavaClasses boundPlants = new ClassFileImporter()
                .importClasses(
                        gy.gov.moh.nphrl.labplatform.privacy.PlantedBoundAudience.class,
                        gy.gov.moh.nphrl.labplatform.privacy.PlantedBoundAudience.DefaultAudience.class,
                        gy.gov.moh.nphrl.labplatform.privacy.PlantedBoundAudience.Setter.class,
                        gy.gov.moh.nphrl.labplatform.privacy.PlantedBoundAudience.HeldInAMap.class,
                        gy.gov.moh.nphrl.labplatform.privacy.PlantedBoundAudience.ValueInjected.class,
                        gy.gov.moh.nphrl.labplatform.privacy.PlantedBoundAudience.MetaValueInjected.class,
                        gy.gov.moh.nphrl.labplatform.privacy.PlantedBoundAudience.ParameterOnly.class);
        assertThat(audienceHeldOrBoundInPrivacy(boundPlants, Set.of()))
                .containsExactlyInAnyOrder(
                        "audience field: " + bound + "DefaultAudience.defaultAudience",
                        "audience binding: " + bound + "DefaultAudience#<init>",
                        "audience binding: " + bound + "Setter#setAudience",
                        "audience field: " + bound + "HeldInAMap.byName",
                        // Code review round 4, suggestion 5 (b): @Value, directly and through a home-made annotation.
                        "audience binding: " + bound + "ValueInjected#<init>",
                        "audience binding: " + bound + "MetaValueInjected#<init>");

        JavaClasses reflection = new ClassFileImporter()
                .importClasses(
                        PlantedRecordReaderUse.ByClassForName.class,
                        PlantedRecordReaderUse.ByFieldGet.class,
                        PlantedRecordReaderUse.ByMethodHandles.class,
                        PlantedRecordReaderUse.ByUnreflect.class,
                        PlantedRecordReaderUse.ThroughAnotherEnum.class,
                        PlantedRecordReaderUse.ThroughTheArrayLiteral.class,
                        PlantedRecordReaderUse.ThroughGetClass.class,
                        PlantedRecordReaderUse.ThroughEnumGetClass.class,
                        PlantedRecordReaderUse.UsesFiguresOnlyAndTheEngine.class);
        EvaluationResult result = recordReaderReadInPrivacyOnlyBy(RECORD_READER_ACCESSORS_IN_PRIVACY.keySet())
                .evaluate(reflection);
        assertThat(violatingClasses(result, reflection))
                .containsExactlyInAnyOrder(
                        PlantedRecordReaderUse.ByClassForName.class.getName(),
                        PlantedRecordReaderUse.ByFieldGet.class.getName(),
                        PlantedRecordReaderUse.ByMethodHandles.class.getName(),
                        PlantedRecordReaderUse.ByUnreflect.class.getName(),
                        // The self-attack's V20: enum reflection through another enum, matched by type.
                        PlantedRecordReaderUse.ThroughAnotherEnum.class.getName(),
                        // Code review round 4, suggestion 5 (a) and (c).
                        PlantedRecordReaderUse.ThroughTheArrayLiteral.class.getName(),
                        PlantedRecordReaderUse.ThroughGetClass.class.getName(),
                        PlantedRecordReaderUse.ThroughEnumGetClass.class.getName());
    }

    /**
     * The public methods of {@code privacy} whose answer holds an {@code Audience}, each with the reason it cannot carry a
     * request's choice past rule A. Every one is declared in {@code Audience}, so any call of it from outside
     * {@code privacy} is a dependency on {@code Audience} (refused by the outside half). The test fails if a new one
     * appears, in any class of {@code privacy}.
     */
    static final Map<String, String> AUDIENCE_SOURCES = Map.of(
            "privacy.Audience#valueOf(java.lang.String)",
            "The enum's own parser: the only public method of privacy that turns input into an Audience. Declared in"
                    + " Audience, so a call from outside privacy is refused by rule A.",
            "privacy.Audience#values()",
            "The enum's own list. Declared in Audience: refused from outside by rule A.",
            "privacy.Audience#leavingDepartment()",
            "Answers FIGURES_ONLY, takes no input. Declared in Audience: refused from outside by rule A unless the"
                    + " caller is on AUDIENCE_USERS.");

    static final ArchRule ONLY_THE_CONFIGURATION_MAKES_AN_ENGINE = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(PRIVACY_CONFIGURATION)
            .should()
            .accessTargetWhere(constructorOf(ENGINE_CONSTRUCTED_TYPES))
            .because("privacy review, finding 2: one engine, with the application's bound settings");

    static final ArchRule NO_SUBCLASS_OF_AN_ENGINE = noClasses()
            .that(fullyQualifiedNameNotIn(ENGINES))
            .should()
            .beAssignableTo(DescribedPredicate.describe(
                    "an engine " + ENGINES, (JavaClass type) -> ENGINES.contains(type.getFullName())))
            .because("privacy review, finding 2: an engine is not final only because Spring Modulith proxies it");

    private static final JavaClasses PLANTED_AUDIENCE = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
            .importPackages(APP + ".privacyplantedaudience");

    private static final String USES = APP + ".privacyplantedaudience.PlantedAudienceUses$";

    private static final String REQUESTS = APP + ".privacyplantedaudience.PlantedAudienceRequests$";

    /**
     * Rule A, outside half, on the main classes and on the planted uses: choosing the record readers, parsing by
     * {@code valueOf} and by method reference, {@code Enum.valueOf(Audience.class, text)} and its method-reference form
     * (finding 7), listing, {@code leavingDepartment()}, a request DTO carrying an audience, nested, in a list, in a map,
     * in an array, a generic DTO bound to it, a handler parameter (finding 8), and a class that only passes along an
     * audience it got elsewhere into the engine, are each refused; the audience-free DTO and the class that uses
     * {@code privacy}'s other types are not.
     */
    @Test
    void outsidePrivacyOnlyTheListedClassesUseAnAudience() {
        audienceUsedOnlyBy(AUDIENCE_USERS.keySet()).check(PRODUCTION);
        assertThat(AUDIENCE_USERS.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());

        EvaluationResult planted = audienceUsedOnlyBy(AUDIENCE_USERS.keySet()).evaluate(PLANTED_AUDIENCE);

        assertThat(violatingClasses(planted, PLANTED_AUDIENCE))
                .containsExactlyInAnyOrder(
                        USES + "ChoosesRecordReader",
                        USES + "ParsesAudience",
                        USES + "ParsesAudienceByReference",
                        USES + "ListsAudiences",
                        USES + "UsesLeavingDepartment",
                        USES + "EnumValueOf",
                        USES + "EnumValueOfByReference",
                        USES + "PassesAnAudienceOn",
                        USES + "AudienceMark",
                        USES + "MarkedWithAudience",
                        REQUESTS + "Request",
                        REQUESTS + "Nested",
                        REQUESTS + "Listed",
                        REQUESTS + "Mapped",
                        REQUESTS + "Arrayed",
                        REQUESTS + "Generic",
                        REQUESTS + "Controller");
        // The controls: in no line of the report.
        assertThat(String.join("\n", planted.getFailureReport().getDetails()))
                .doesNotContain("AudienceFree")
                .doesNotContain("UsesOtherPrivacyTypes");
        // The list is what allows: the same classes on it pass.
        Set<String> all = new HashSet<>();
        PLANTED_AUDIENCE.forEach(type -> all.add(topLevel(type)));
        assertThat(audienceUsedOnlyBy(all)
                        .allowEmptyShould(true)
                        .evaluate(PLANTED_AUDIENCE)
                        .hasViolation())
                .isFalse();
    }

    /**
     * Rule A, inside half, deny by default: inside {@code privacy} only {@code Audience} itself goes beyond
     * {@code FIGURES_ONLY} and {@code leavingDepartment()} today, and the engine passes the check; planted classes in
     * {@code privacy} (test sources) that read the constant, by position, by name, through the class, the literal,
     * {@code EnumSet.complementOf}, enum reflection on {@code Enum}, or any other member such as {@code name()}, are
     * refused; one that only calls {@code leavingDepartment()}, and one that reads {@code FIGURES_ONLY} and declares and
     * passes the type to the engine, are not, and they pass the outside half too, being inside.
     */
    @Test
    void insidePrivacyOnlyTheListedClassesReadTheRecordReaders() {
        recordReaderReadInPrivacyOnlyBy(RECORD_READER_ACCESSORS_IN_PRIVACY.keySet())
                .check(PRODUCTION);
        assertThat(RECORD_READER_ACCESSORS_IN_PRIVACY.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
        // Not vacuous: Audience does access its constant (its static initialiser).
        assertThat(recordReaderReadInPrivacyOnlyBy(Set.of())
                        .evaluate(PRODUCTION)
                        .hasViolation())
                .isTrue();

        JavaClasses planted = new ClassFileImporter()
                .importClasses(
                        PlantedRecordReaderUse.class,
                        PlantedRecordReaderUse.ReadsRecordReader.class,
                        PlantedRecordReaderUse.ReadsRecordReaderByReference.class,
                        PlantedRecordReaderUse.PicksByPosition.class,
                        PlantedRecordReaderUse.ParsesItsName.class,
                        PlantedRecordReaderUse.ThroughTheClass.class,
                        PlantedRecordReaderUse.ThroughTheLiteral.class,
                        PlantedRecordReaderUse.ComplementOfTheLeavingOne.class,
                        PlantedRecordReaderUse.ThroughEnumReflection.class,
                        PlantedRecordReaderUse.NamesIt.class,
                        PlantedRecordReaderUse.UsesFiguresOnlyAndTheEngine.class,
                        PlantedRecordReaderUse.UsesLeavingDepartment.class);
        EvaluationResult result = recordReaderReadInPrivacyOnlyBy(RECORD_READER_ACCESSORS_IN_PRIVACY.keySet())
                .evaluate(planted);

        assertThat(violatingClasses(result, planted))
                .containsExactlyInAnyOrder(
                        PlantedRecordReaderUse.ReadsRecordReader.class.getName(),
                        PlantedRecordReaderUse.ReadsRecordReaderByReference.class.getName(),
                        PlantedRecordReaderUse.PicksByPosition.class.getName(),
                        PlantedRecordReaderUse.ParsesItsName.class.getName(),
                        PlantedRecordReaderUse.ThroughTheClass.class.getName(),
                        PlantedRecordReaderUse.ThroughTheLiteral.class.getName(),
                        PlantedRecordReaderUse.ComplementOfTheLeavingOne.class.getName(),
                        PlantedRecordReaderUse.ThroughEnumReflection.class.getName(),
                        PlantedRecordReaderUse.NamesIt.class.getName());
        assertThat(String.join("\n", result.getFailureReport().getDetails()))
                .doesNotContain("UsesLeavingDepartment")
                .doesNotContain("UsesFiguresOnlyAndTheEngine");
        assertThat(audienceUsedOnlyBy(Set.of())
                        .allowEmptyShould(true)
                        .evaluate(planted)
                        .hasViolation())
                .as("the outside half does not hold classes inside privacy")
                .isFalse();
    }

    /** The statement of rule A: which public methods of {@code privacy} answer an {@code Audience} (see the list). */
    @Test
    void onlyTheAudienceItselfAnswersAnAudience() {
        Set<String> sources = new TreeSet<>();
        for (JavaClass type : PRODUCTION) {
            if (!inPrivacy(type)) {
                continue;
            }
            for (JavaMethod method : type.getMethods()) {
                boolean names = method.getReturnType().getAllInvolvedRawTypes().stream()
                        .anyMatch(
                                raw -> raw.getBaseComponentType().getFullName().equals(AUDIENCE));
                if (names && method.getModifiers().contains(JavaModifier.PUBLIC)) {
                    sources.add(relative(type.getFullName()) + "#" + method.getName() + "("
                            + method.getRawParameterTypes().stream()
                                    .map(JavaClass::getFullName)
                                    .collect(Collectors.joining(","))
                            + ")");
                }
            }
        }
        assertThat(sources).containsExactlyInAnyOrderElementsOf(AUDIENCE_SOURCES.keySet());
    }

    /**
     * Finding 2 of the privacy review: only {@code PrivacyConfiguration} calls the constructors on
     * {@link #ENGINE_CONSTRUCTED_TYPES} in main code, and no main class extends an engine on {@link #ENGINES}.
     */
    @Test
    void onlyTheConfigurationMakesAnEngineAndNoClassExtendsIt() {
        ONLY_THE_CONFIGURATION_MAKES_AN_ENGINE.check(PRODUCTION);
        NO_SUBCLASS_OF_AN_ENGINE.check(PRODUCTION);
        // Not vacuous: the configuration does make the one engine (Spring binds the settings by reflection).
        assertThat(constructorCallers(PRODUCTION, Set.of(SMALL_COUNTS))).containsExactly(PRIVACY_CONFIGURATION);

        assertThat(violators(ONLY_THE_CONFIGURATION_MAKES_AN_ENGINE.evaluate(PLANTED_AUDIENCE)))
                .containsExactlyInAnyOrder(USES + "MakesAnEngine", USES + "ExtendsTheEngine");
        EvaluationResult subclass = NO_SUBCLASS_OF_AN_ENGINE.evaluate(PLANTED_AUDIENCE);
        assertThat(subclass.hasViolation()).isTrue();
        assertThat(subclass.getFailureReport().getDetails())
                .hasSize(1)
                .allSatisfy(detail -> assertThat(detail).contains(USES + "ExtendsTheEngine"));
    }

    private static boolean inPrivacy(JavaClass type) {
        return type.getPackageName().equals(PRIVACY) || type.getPackageName().startsWith(PRIVACY + ".");
    }

    /** Whether the class is in one of the packages below the application's named by {@code packages}, or below one. */
    static boolean inPackages(JavaClass type, List<String> packages) {
        String relative = relative(type.getPackageName());
        return packages.stream().anyMatch(prefix -> relative.equals(prefix) || relative.startsWith(prefix + "."));
    }

    /** A class by its binary name, not initialised; a class that cannot load fails the test (fail closed). */
    static Class<?> load(String name) {
        try {
            return Class.forName(name, false, PrivacyArchitectureTest.class.getClassLoader());
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("cannot load " + name, missing);
        }
    }

    private static final Map<String, Boolean> ASSIGNABLE = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether the class (never an array or a primitive) is assignable to {@code supertype}, by its loaded class. */
    static boolean assignableTo(JavaClass type, Class<?> supertype) {
        if (type.isArray() || type.isPrimitive()) {
            return false;
        }
        return ASSIGNABLE.computeIfAbsent(
                type.getName() + ">" + supertype.getName(), key -> supertype.isAssignableFrom(load(type.getName())));
    }

    /** The full name of a class's top-level class, following the class files' enclosing classes. */
    static String topLevel(JavaClass type) {
        JavaClass current = type;
        while (current.getEnclosingClass().isPresent()) {
            current = current.getEnclosingClass().get();
        }
        return current.getFullName();
    }

    /**
     * An access to a member whose signature names {@code typeName}: a raw parameter or return type of a method or
     * constructor, a field's type, or, when the target resolves to an imported member, any type argument of them.
     */
    static DescribedPredicate<JavaAccess<?>> signatureNames(String typeName) {
        return signatureNames("a member whose signature names " + typeName, name -> name.equals(typeName));
    }

    /** An access to a member whose signature names a class whose full name satisfies {@code names}. */
    static DescribedPredicate<JavaAccess<?>> signatureNames(
            String description, java.util.function.Predicate<String> names) {
        return DescribedPredicate.describe(description, access -> {
            Set<JavaClass> involved = new HashSet<>();
            if (access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget unit) {
                involved.addAll(unit.getRawParameterTypes());
                involved.add(unit.getRawReturnType());
            } else if (access.getTarget() instanceof AccessTarget.FieldAccessTarget field) {
                involved.add(field.getRawType());
            }
            access.getTarget().resolveMember().ifPresent(member -> {
                if (member instanceof JavaCodeUnit unit) {
                    unit.getParameterTypes().forEach(type -> involved.addAll(type.getAllInvolvedRawTypes()));
                    involved.addAll(unit.getReturnType().getAllInvolvedRawTypes());
                } else if (member instanceof JavaField field) {
                    involved.addAll(field.getType().getAllInvolvedRawTypes());
                }
            });
            return involved.stream()
                    .anyMatch(type -> names.test(type.getBaseComponentType().getFullName()));
        });
    }

    /**
     * The classes named as origins in a rule's report, whatever the kind of line (an access, a field type, a parameter, a
     * class literal, a supertype): the longest imported class name that the first {@code <...>} of each line starts
     * with.
     */
    static Set<String> violatingClasses(EvaluationResult result, JavaClasses classes) {
        assertThat(result.hasViolation()).as("the rule is red").isTrue();
        List<String> names = new ArrayList<>();
        classes.forEach(type -> names.add(type.getFullName()));
        names.sort(Comparator.comparingInt(String::length).reversed());
        Set<String> found = new TreeSet<>();
        for (String line : result.getFailureReport().getDetails()) {
            int open = line.indexOf('<');
            assertThat(open).as("a detail line names its origin: %s", line).isNotNegative();
            String token = line.substring(open + 1);
            String owner = names.stream()
                    .filter(name -> token.startsWith(name)
                            && (token.length() == name.length()
                                    || token.charAt(name.length()) == '.'
                                    || token.charAt(name.length()) == '>'))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no imported class begins the line: " + line));
            found.add(owner);
        }
        return found;
    }

    // ------------------------------------------------------------------ the type rule's walk

    /**
     * What the type rule found, and what it checked. Problems, one line each:
     *
     * <ul>
     *   <li>{@code number: <member>} and {@code text slot: <member>} (writers' side), each followed by
     *       {@code " in <owner as bound>"} when the owner is generic;
     *   <li>{@code open type: <member> (<type>)}: a member whose declared type holds an interface or abstract class that is
     *       not sealed (both sides);
     *   <li>answer side, the shape (code review round 2, B): {@code open type: <type>} (a reached interface or abstract type
     *       that is not sealed and not a public API interface), {@code open type: <type> (reopens <sealed type>)} (a
     *       permitted type that is neither final, a record, an enum nor sealed), {@code class: <type> (not a record or
     *       enum)}, {@code method: <type>#<method>} (a public instance method that is not a record component's accessor,
     *       declared in the type or inherited, {@code " (from <declaring type>)"} when inherited), {@code jackson: <where>
     *       (@<annotation>)} (any annotation of a Jackson package on the type, a supertype or any member of either);
     *   <li>generics, fail closed (C): {@code unresolved binding at <where> (<what>)} and {@code expansion not completed
     *       at <type> (more than 50 bindings)}.
     * </ul>
     */
    record TypeRuleResult(
            Set<String> problems, Set<String> checkedTypes, Set<String> usedAllowances, int writerRoots) {}

    /**
     * The types Jackson writes as a number, or that hold one (code review round 1 and the privacy review, finding 1:
     * every primitive number and {@code char}, {@code Number} on either side, the optional and atomic forms). Any
     * subclass of {@code Number} counts too ({@link #isNumber}).
     */
    private static final Set<Class<?>> NUMBER_TYPES = Set.of(
            int.class,
            long.class,
            double.class,
            short.class,
            byte.class,
            float.class,
            char.class,
            Integer.class,
            Long.class,
            Double.class,
            Short.class,
            Byte.class,
            Float.class,
            Number.class,
            BigDecimal.class,
            BigInteger.class,
            OptionalInt.class,
            OptionalLong.class,
            OptionalDouble.class,
            AtomicInteger.class,
            AtomicLong.class,
            LongAdder.class,
            DoubleAdder.class);

    private static final Set<Class<?>> TEXT_SLOT_TYPES = Set.of(Object.class, Number.class, String.class);

    /**
     * Open types a member may be declared with without refusal: the JDK collections, which the walk reads through their
     * type arguments (as plan section 5d's closed-types rule for {@code ReadAuditArchitectureTest} allows "the JDK
     * collections").
     */
    private static final Set<Class<?>> JDK_COLLECTIONS = Set.of(
            Iterable.class,
            Collection.class,
            List.class,
            Set.class,
            SortedSet.class,
            NavigableSet.class,
            Map.class,
            SortedMap.class,
            NavigableMap.class);

    /**
     * The types outside the application an answer may hold (self-attack, round 2; deny by default): JDK value types
     * Jackson writes as text or a boolean, and {@code Optional}, read through its argument. Not here, so refused unless
     * reviewed: {@code Object}, any library type ({@code JsonNode}, {@code ObjectNode}), and JDK types Jackson may write as
     * a number ({@code Duration}, {@code Period}, {@code Year}, {@code Date}, {@code Calendar}).
     */
    static final Set<Class<?>> ANSWER_VALUE_TYPES = Set.of(
            String.class,
            boolean.class,
            Boolean.class,
            java.util.UUID.class,
            java.time.Instant.class,
            java.time.LocalDate.class,
            java.time.LocalDateTime.class,
            java.time.LocalTime.class,
            java.time.OffsetDateTime.class,
            java.time.ZonedDateTime.class,
            java.time.YearMonth.class,
            java.time.DayOfWeek.class,
            java.time.Month.class,
            java.net.URI.class,
            java.util.Locale.class,
            Optional.class);

    /** What a handler's answer may be wrapped in, read through its arguments. */
    static final Set<Class<?>> ANSWER_WRAPPERS =
            Set.of(void.class, Void.class, org.springframework.http.ResponseEntity.class);

    /**
     * How many bindings of one application class the walk expands on one side. A declaration such as
     * {@code record Wrap<T>(Wrap<List<T>> deeper)} gives a new binding at every step. When a class reaches the cap the
     * walk reports {@code expansion not completed} and fails closed (code review round 2, finding 1: the round 1 cap
     * dropped the rest silently, and its claim that a deeper number is a leaf of a shallower binding was false: 50 safe
     * {@code Box} bindings hid a 51st, {@code Box<RawSummary>}).
     */
    static final int MAX_BINDINGS_PER_CLASS = 50;

    /** The type rule with no reviewed Jackson members and no reviewed open types (the planted cases). */
    static TypeRuleResult typeRule(
            JavaClasses classes,
            List<String> packages,
            List<String> writers,
            Map<String, String> numberAllowances,
            Map<String, String> textAllowances) {
        return typeRule(classes, packages, writers, numberAllowances, textAllowances, Map.of(), Map.of());
    }

    /**
     * The type rule over {@code classes}. Roots: the answers of every handler method as Spring registers it
     * ({@link #handlerMethods}), the parameters of every non-private method of the named writers
     * (the writers' side), and every type of a listed package's top-level package that code outside the package can
     * name (a public top-level type, and a nested type public or protected all the way out, by the class files' flags
     * and enclosing classes).
     *
     * <p>Types are walked with their type arguments bound; a variable nothing binds, a raw generic, a wildcard without a
     * usable upper bound are unresolved and reported, never replaced by a bound (C). A sealed type is followed into its
     * permitted types with the parent's arguments mapped through their {@code extends}/{@code implements} clauses; a
     * public interface of a listed package is walked through its public methods, each bound through the environment of
     * the interface that declares it. Members are checked on types of the listed packages: numbers, text slots
     * (writers' side), open declared types (both sides), and on the answer side the shape of B.
     *
     * @param jacksonAllowances reviewed members: {@code <declaring type>#<method>} for a public method,
     *     {@code <type>@<Annotation>} or {@code <type>.<member>@<Annotation>} for a Jackson annotation
     * @param openTypeAllowances reviewed types (by name below the application's package): an open type, or a class that
     *     is not a record or enum, admitted on the answer side; or a member declared with an open type, by member
     */
    static TypeRuleResult typeRule(
            JavaClasses classes,
            List<String> packages,
            List<String> writers,
            Map<String, String> numberAllowances,
            Map<String, String> textAllowances,
            Map<String, String> jacksonAllowances,
            Map<String, String> openTypeAllowances) {
        Walk walk = new Walk(packages, numberAllowances, textAllowances, jacksonAllowances, openTypeAllowances);
        Deque<Item> controllerSide = new ArrayDeque<>();
        Deque<Item> writerSide = new ArrayDeque<>();
        int writerRoots = 0;
        for (JavaClass javaClass : classes) {
            Class<?> type = javaClass.reflect();
            boolean listedType = packages.stream().anyMatch(prefix -> inPackage(type, prefix));
            if (writers.contains(type.getName())) {
                writerRoots++;
                for (Method method : type.getDeclaredMethods()) {
                    if (!Modifier.isPrivate(method.getModifiers()) && !method.isSynthetic()) {
                        for (Type parameter : method.getGenericParameterTypes()) {
                            writerSide.add(new Item(
                                    bind(parameter, Map.of()),
                                    relative(type.getName()) + "#" + method.getName(),
                                    listedType,
                                    true));
                        }
                    }
                }
            }
            // Handlers, computed as Spring registers them (before round 3, finding 2): every handler method of the
            // class's whole hierarchy, its answer bound through the class's own environment, listed by the class.
            BoundClass self = bind(type, Map.of()) instanceof BoundClass bound ? bound : null;
            for (Method method : handlerMethods(type)) {
                Bound answer = bind(method.getGenericReturnType(), environmentOf(self, method.getDeclaringClass()));
                String origin = relative(type.getName()) + "#" + method.getName();
                if (listedType) {
                    walk.checkAnswer(answer, origin);
                    for (Class<?> parameter : method.getParameterTypes()) {
                        if (RESPONSE_PARAMETER_TYPES.stream().anyMatch(writes -> writes.isAssignableFrom(parameter))) {
                            walk.refuseWith(
                                    openTypeAllowances,
                                    "response parameter: " + origin,
                                    "response parameter: " + origin + " (" + parameter.getName() + ")");
                        }
                    }
                }
                controllerSide.add(new Item(answer, origin, listedType, true));
            }
            if (packages.contains(relative(javaClass.getPackageName())) && namedFromOutside(javaClass)) {
                String name = relative(type.getName());
                boolean reviewedGeneric =
                        type.getTypeParameters().length > 0 && walk.allowed(openTypeAllowances, "generic: " + name);
                if (!reviewedGeneric) {
                    // An API root: not itself a serialised value (before round 3, finding 1).
                    controllerSide.add(new Item(bind(type, Map.of()), name, true, false));
                }
                // Its public static methods, like an API interface's methods (before round 3, suggestion 7).
                for (Method method : type.getDeclaredMethods()) {
                    if (Modifier.isStatic(method.getModifiers())
                            && Modifier.isPublic(method.getModifiers())
                            && !method.isSynthetic()) {
                        String origin = name + "#" + method.getName();
                        Bound answer = bind(method.getGenericReturnType(), Map.of());
                        walk.checkAnswer(answer, origin);
                        controllerSide.add(new Item(answer, origin, true, false));
                        for (Type parameter : method.getGenericParameterTypes()) {
                            controllerSide.add(new Item(bind(parameter, Map.of()), origin, true, false));
                        }
                    }
                }
            }
        }
        walk.run(controllerSide, false);
        walk.run(writerSide, true);
        return new TypeRuleResult(walk.problems, walk.checked, walk.used, writerRoots);
    }

    /**
     * A bound type queued with where it was met, whether that place is in a listed package, and whether the value is
     * serialised (before round 3, finding 1): true for a handler's answer, a writer's input and everything reached from
     * them, where Jackson writes the runtime class; false only for an API root named from outside and the types of its
     * methods, where a public interface is a service, not a value.
     */
    record Item(Bound bound, String origin, boolean listed, boolean serialised) {}

    /** Parameter types through which a handler writes its own body (before round 3, suggestion 8). */
    static final List<Class<?>> RESPONSE_PARAMETER_TYPES =
            List.of(jakarta.servlet.ServletResponse.class, java.io.OutputStream.class, java.io.Writer.class);

    /**
     * The handler methods of a class as Spring registers them (before round 3, finding 2): for a class Spring treats as a
     * controller ({@code @Controller} on it or its hierarchy, as {@code RequestMappingHandlerMapping.isHandler} and
     * {@code WebArchitectureTest.springWebClasses} decide), every method of its whole hierarchy (superclasses and
     * interfaces, default methods included) that carries {@code @RequestMapping} or {@code @HttpExchange} (code review
     * round 3, suggestion 5: {@code RequestMappingHandlerMapping} registers both) or {@code @ExceptionHandler} on any
     * declaration of it, directly or as a meta-annotation; for a controller advice, the {@code @ExceptionHandler}
     * methods. Static methods count (code review round 3, finding 2): Spring's {@code MethodIntrospector} skips only
     * bridge and synthetic methods and those {@code Object} declares, and neither the mapping nor the exception resolver
     * tests {@code static}; so this skips only bridge and synthetic methods ({@code Object} is never walked). Deny by
     * default beyond Spring: any other concrete class with such a method is read the same way. Each method once, its
     * most specific declaration (the class's own before a superclass's before an interface's). Interfaces and abstract
     * classes are no roots: Spring makes no bean of them.
     */
    static List<Method> handlerMethods(Class<?> type) {
        if (type.isInterface() || Modifier.isAbstract(type.getModifiers()) || type.isAnnotation()) {
            return List.of();
        }
        boolean advice = AnnotatedElementUtils.hasAnnotation(type, ControllerAdvice.class);
        boolean controller = AnnotatedElementUtils.hasAnnotation(type, Controller.class);
        Map<String, Method> mostSpecific = new LinkedHashMap<>();
        Set<String> handlers = new HashSet<>();
        for (Class<?> current : typesInOrder(type)) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                String key = method.getName() + Arrays.toString(method.getParameterTypes());
                mostSpecific.putIfAbsent(key, method);
                boolean mapping = AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)
                        || AnnotatedElementUtils.hasAnnotation(method, HttpExchange.class);
                boolean exceptions = AnnotatedElementUtils.hasAnnotation(method, ExceptionHandler.class);
                if (exceptions || (mapping && (controller || !advice))) {
                    handlers.add(key);
                }
            }
        }
        List<Method> found = new ArrayList<>();
        mostSpecific.forEach((key, method) -> {
            if (handlers.contains(key)) {
                found.add(method);
            }
        });
        return found;
    }

    /** The class, its superclasses below {@code Object}, then all its interfaces, breadth first, each once. */
    private static List<Class<?>> typesInOrder(Class<?> type) {
        List<Class<?>> types = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            types.add(current);
        }
        Deque<Class<?>> interfaces = new ArrayDeque<>();
        for (Class<?> current : List.copyOf(types)) {
            interfaces.addAll(Arrays.asList(current.getInterfaces()));
        }
        while (!interfaces.isEmpty()) {
            Class<?> current = interfaces.pop();
            if (!types.contains(current)) {
                types.add(current);
                interfaces.addAll(Arrays.asList(current.getInterfaces()));
            }
        }
        return types;
    }

    /**
     * Whether code outside the class's package can name it: a top-level class that is public, or a member class that is
     * public or protected inside such a chain, following ArchUnit's enclosing classes (from the class files'
     * {@code InnerClasses} attributes, as {@code ScopingArchitectureTest} does; never by splitting the name at
     * {@code $}). A local or anonymous class never.
     */
    static boolean namedFromOutside(JavaClass javaClass) {
        if (javaClass.isAnonymousClass() || javaClass.isLocalClass()) {
            return false;
        }
        for (Optional<JavaClass> current = Optional.of(javaClass);
                current.isPresent();
                current = current.get().getEnclosingClass()) {
            Set<JavaModifier> modifiers = current.get().getModifiers();
            boolean topLevel = current.get().getEnclosingClass().isEmpty();
            boolean visible = modifiers.contains(JavaModifier.PUBLIC)
                    || (!topLevel && modifiers.contains(JavaModifier.PROTECTED));
            if (!visible || current.get().isAnonymousClass() || current.get().isLocalClass()) {
                return false;
            }
        }
        return true;
    }

    /** Whether Jackson writes the class as a number, or it holds one (any {@code Number} subclass included). */
    static boolean isNumber(Class<?> type) {
        return NUMBER_TYPES.contains(type) || Number.class.isAssignableFrom(type);
    }

    /** An interface or an abstract class that is not sealed (a primitive, an array or an enum is neither). */
    static boolean isOpen(Class<?> type) {
        return !type.isPrimitive()
                && !type.isArray()
                && !type.isEnum()
                && Modifier.isAbstract(type.getModifiers())
                && !type.isSealed();
    }

    /** A type that closes a sealed hierarchy at its place: final, a record, an enum, or itself sealed. */
    static boolean closesHierarchy(Class<?> type) {
        return type.isRecord() || type.isEnum() || type.isSealed() || Modifier.isFinal(type.getModifiers());
    }

    /** Whether the annotation is Jackson's, directly or as a meta-annotation one level up. */
    static boolean isJackson(Annotation annotation) {
        if (isJacksonName(annotation.annotationType().getName())) {
            return true;
        }
        for (Annotation meta : annotation.annotationType().getAnnotations()) {
            if (isJacksonName(meta.annotationType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isJacksonName(String name) {
        return name.startsWith("com.fasterxml.jackson.") || name.startsWith("tools.jackson.");
    }

    /** One walk over bound types; the writers' side also checks text slots, the answer side the shape of B. */
    private static final class Walk {

        private final List<String> packages;
        private final Map<String, String> numberAllowances;
        private final Map<String, String> textAllowances;
        private final Map<String, String> jacksonAllowances;
        private final Map<String, String> openTypeAllowances;
        private final Set<String> problems = new TreeSet<>();
        private final Set<String> checked = new TreeSet<>();
        private final Set<String> used = new TreeSet<>();
        private final Set<String> visited = new HashSet<>();
        private final Map<String, Integer> bindingsPerClass = new HashMap<>();

        Walk(
                List<String> packages,
                Map<String, String> numberAllowances,
                Map<String, String> textAllowances,
                Map<String, String> jacksonAllowances,
                Map<String, String> openTypeAllowances) {
            this.packages = packages;
            this.numberAllowances = numberAllowances;
            this.textAllowances = textAllowances;
            this.jacksonAllowances = jacksonAllowances;
            this.openTypeAllowances = openTypeAllowances;
        }

        void run(Deque<Item> roots, boolean writerSide) {
            String side = writerSide ? "#writer" : "#answer";
            Deque<Item> queue = new ArrayDeque<>(roots);
            while (!queue.isEmpty()) {
                Item item = queue.pop();
                switch (item.bound()) {
                    case BoundArray array ->
                        queue.add(new Item(array.component(), item.origin(), item.listed(), item.serialised()));
                    case BoundUnresolved unresolved -> {
                        if (item.listed()) {
                            problems.add("unresolved binding at " + item.origin() + " (" + unresolved.what() + ")");
                        }
                    }
                    case BoundVar variable -> {
                        // Only met while a permitted type is matched to its parent; reported should it ever escape.
                        if (item.listed()) {
                            problems.add("unresolved binding at " + item.origin() + " (" + variable.text() + ")");
                        }
                    }
                    case BoundClass bound -> visit(bound, item, writerSide, side, queue);
                }
            }
        }

        private void visit(BoundClass bound, Item item, boolean writerSide, String side, Deque<Item> queue) {
            Class<?> type = bound.raw();
            // A type reached from a listed place is checked wherever it lives (self-attack, round 2: an alerts answer
            // holding another module's public record with a raw count passed while only listed packages were checked).
            boolean inListedPackage = inListedPackage(type) || item.listed();
            if (!visited.add(bound.text() + side + inListedPackage + item.serialised())) {
                return;
            }
            boolean application = isApplicationType(type);
            if (application && !isShownType(type)) {
                int bindings = bindingsPerClass.merge(type.getName() + side, 1, Integer::sum);
                if (bindings > MAX_BINDINGS_PER_CLASS) {
                    // Fail closed (C): never drop the rest silently.
                    problems.add("expansion not completed at " + relative(type.getName()) + " (more than "
                            + MAX_BINDINGS_PER_CLASS + " bindings)");
                    return;
                }
            }
            for (Bound argument : bound.arguments()) {
                queue.add(new Item(argument, item.origin(), item.listed(), item.serialised()));
            }
            if (!application || isShownType(type)) {
                return;
            }
            if (inListedPackage && !writerSide) {
                checkShape(bound, item.serialised());
            }
            if (type.isEnum()) {
                return;
            }
            if (type.isSealed()) {
                for (Class<?> permitted : type.getPermittedSubclasses()) {
                    queue.add(new Item(
                            bindPermitted(bound, permitted),
                            relative(type.getName()) + " permits " + relative(permitted.getName()),
                            inListedPackage,
                            item.serialised()));
                }
            }
            if (type.isInterface()) {
                if (inListedPackage && Modifier.isPublic(type.getModifiers()) && !item.serialised()) {
                    // A public interface reached as an API root, not as a serialised value: a service; its methods'
                    // types are walked, each through the environment of the interface that declares it (code review
                    // round 2, finding 4). As a serialised value it is refused by checkShape (before round 3, 1).
                    for (Method method : type.getMethods()) {
                        if (Modifier.isStatic(method.getModifiers())) {
                            continue;
                        }
                        Map<TypeVariable<?>, Bound> declaring = environmentOf(bound, method.getDeclaringClass());
                        String origin = relative(type.getName()) + "#" + method.getName();
                        Bound answer = bind(method.getGenericReturnType(), declaring);
                        if (!writerSide) {
                            checkAnswer(answer, origin);
                        }
                        queue.add(new Item(answer, origin, true, false));
                        for (Type parameter : method.getGenericParameterTypes()) {
                            queue.add(new Item(bind(parameter, declaring), origin, true, false));
                        }
                    }
                }
                return;
            }
            if (inListedPackage) {
                checked.add(relative(type.getName()));
            }
            for (Map.Entry<String, Bound> member : members(bound).entrySet()) {
                String key = relative(type.getName()) + "." + member.getKey();
                if (inListedPackage) {
                    check(bound, member.getKey(), member.getValue(), writerSide);
                }
                queue.add(new Item(member.getValue(), key, inListedPackage, true));
            }
        }

        /**
         * A handler's or an API method's answer itself, in a listed package (self-attack, round 2: a handler answering
         * {@code long}, {@code List<Long>}, {@code Object} or {@code ResponseEntity<Object>} passed, since only members
         * were checked): a number in it is refused by the origin's name, and so is a type outside the application that
         * is not a JDK value type, collection, {@code Optional}, {@code ResponseEntity} or {@code void}.
         */
        void checkAnswer(Bound answer, String origin) {
            for (Class<?> leaf : answerLeaves(answer)) {
                if (isNumber(leaf)) {
                    refuse(numberAllowances, origin, "number: " + origin);
                } else if (!isApplicationType(leaf)
                        && !JDK_COLLECTIONS.contains(leaf)
                        && !ANSWER_VALUE_TYPES.contains(leaf)
                        && !ANSWER_WRAPPERS.contains(leaf)) {
                    refuse(
                            openTypeAllowances,
                            "open type: " + origin,
                            "open type: " + origin + " (" + leaf.getName() + ")");
                }
            }
        }

        private void check(BoundClass owner, String name, Bound memberType, boolean writerSide) {
            String member = relative(owner.raw().getName()) + "." + name;
            String where = owner.arguments().isEmpty() ? "" : " in " + owner.text();
            Set<Class<?>> leaves = leaves(memberType);
            if (leaves.stream().anyMatch(PrivacyArchitectureTest::isNumber)) {
                refuse(numberAllowances, member, "number: " + member + where);
            }
            if (writerSide && leaves.stream().anyMatch(TEXT_SLOT_TYPES::contains)) {
                refuse(textAllowances, member, "text slot: " + member + where);
            }
            for (Class<?> leaf : leaves) {
                boolean open = isOpen(leaf) && !JDK_COLLECTIONS.contains(leaf) && !isNumber(leaf);
                // The answer side admits, of the types outside the application, only the JDK value types on
                // ANSWER_VALUE_TYPES, the collections and Optional (self-attack, round 2: Object, JsonNode, ObjectNode,
                // Duration and Year can each write a number).
                boolean foreign = !writerSide
                        && !isApplicationType(leaf)
                        && !isNumber(leaf)
                        && !JDK_COLLECTIONS.contains(leaf)
                        && !ANSWER_VALUE_TYPES.contains(leaf);
                if (open || foreign) {
                    refuse(
                            openTypeAllowances,
                            "open type: " + member,
                            "open type: " + member + where + " (" + relative(leaf.getName()) + ")");
                }
            }
        }

        /**
         * The answer side's shape (code review round 2, B), for a reached type of a listed package: its kind, its public
         * instance methods across the whole hierarchy, and every Jackson annotation on it, its supertypes and their
         * members. Deny by default: what is not admitted here is refused unless reviewed.
         */
        private void checkShape(BoundClass bound, boolean serialised) {
            Class<?> type = bound.raw();
            String owner = relative(type.getName());
            // Kind.
            if (type.isInterface() || (Modifier.isAbstract(type.getModifiers()) && !type.isEnum())) {
                if (!type.isSealed()) {
                    // A public interface is a service API only where it is not a serialised value: Jackson writes the
                    // runtime class of a value, which the walk cannot see (before round 3, finding 1).
                    boolean apiInterface = type.isInterface() && Modifier.isPublic(type.getModifiers()) && !serialised;
                    if (!apiInterface) {
                        refuse(openTypeAllowances, "open type: " + owner, "open type: " + owner);
                    }
                } else {
                    for (Class<?> permitted : type.getPermittedSubclasses()) {
                        if (!closesHierarchy(permitted)) {
                            String name = relative(permitted.getName());
                            refuse(
                                    openTypeAllowances,
                                    "reopens: " + name,
                                    "open type: " + name + " (reopens " + owner + ")");
                        }
                    }
                }
            } else if (!type.isRecord() && !type.isEnum()) {
                boolean admitted = Modifier.isFinal(type.getModifiers())
                        && instanceFields(type).isEmpty()
                        && publicInstanceMethods(type).isEmpty();
                if (!admitted) {
                    refuse(openTypeAllowances, "class: " + owner, "class: " + owner + " (not a record or enum)");
                }
            } else if (type.isEnum()
                    && Arrays.stream(type.getEnumConstants()).anyMatch(constant -> constant.getClass() != type)) {
                // A constant with a class body is a subclass the hierarchy and the methods above do not see, and
                // Jackson can (before round 3, suggestion 4).
                refuse(
                        openTypeAllowances,
                        "enum body: " + owner,
                        "enum body: " + owner + " (a constant has a class body)");
            }
            // Methods: every public instance method of the type, declared or inherited, interfaces' defaults included.
            if (!type.isInterface()) {
                for (Method method : publicInstanceMethods(type)) {
                    String declaring = relative(method.getDeclaringClass().getName());
                    String text = "method: " + owner + "#" + method.getName()
                            + (method.getDeclaringClass() == type ? "" : " (from " + declaring + ")");
                    refuse(jacksonAllowances, "method: " + declaring + "#" + method.getName(), text);
                }
            }
            // Jackson annotations, on the type, every supertype, and every member of each.
            for (Class<?> current : hierarchy(type)) {
                String name = relative(current.getName());
                for (Annotation annotation : current.getDeclaredAnnotations()) {
                    if (isJackson(annotation)) {
                        String simple = annotation.annotationType().getSimpleName();
                        String full = annotation.annotationType().getName();
                        refuse(
                                jacksonAllowances,
                                "jackson: " + name + " as " + full,
                                "jackson: " + name + " (@" + simple + ")");
                    }
                }
                List<Member> members = new ArrayList<>();
                members.addAll(Arrays.asList(current.getDeclaredFields()));
                members.addAll(Arrays.asList(current.getDeclaredMethods()));
                members.addAll(Arrays.asList(current.getDeclaredConstructors()));
                for (Member member : members) {
                    List<Annotation> annotations =
                            new ArrayList<>(Arrays.asList(((AnnotatedElement) member).getDeclaredAnnotations()));
                    if (member instanceof Executable executable) {
                        for (Annotation[] parameter : executable.getParameterAnnotations()) {
                            annotations.addAll(Arrays.asList(parameter));
                        }
                    }
                    for (Annotation annotation : annotations) {
                        if (isJackson(annotation)) {
                            String simple = annotation.annotationType().getSimpleName();
                            String where = name + "."
                                    + (member instanceof java.lang.reflect.Constructor<?>
                                            ? "<init>"
                                            : member.getName());
                            refuse(
                                    jacksonAllowances,
                                    "jackson: " + where + " as "
                                            + annotation.annotationType().getName(),
                                    "jackson: " + where + " (@" + simple + ")");
                        }
                    }
                }
                if (current.isRecord()) {
                    for (RecordComponent component : current.getRecordComponents()) {
                        for (Annotation annotation : component.getDeclaredAnnotations()) {
                            if (isJackson(annotation)) {
                                String simple = annotation.annotationType().getSimpleName();
                                String where = name + "." + component.getName();
                                refuse(
                                        jacksonAllowances,
                                        "jackson: " + where + " as "
                                                + annotation.annotationType().getName(),
                                        "jackson: " + where + " (@" + simple + ")");
                            }
                        }
                    }
                }
            }
        }

        /** A refusal made while the roots are computed (a handler's response parameter). */
        void refuseWith(Map<String, String> allowances, String key, String problem) {
            refuse(allowances, key, problem);
        }

        /** Whether a reviewed entry admits {@code key}; marks it used. */
        boolean allowed(Map<String, String> allowances, String key) {
            if (allowances.containsKey(key)) {
                used.add(key);
                return true;
            }
            return false;
        }

        private void refuse(Map<String, String> allowances, String member, String problem) {
            if (allowances.containsKey(member)) {
                used.add(member);
            } else {
                problems.add(problem);
            }
        }

        private boolean inListedPackage(Class<?> type) {
            return packages.stream().anyMatch(prefix -> inPackage(type, prefix));
        }
    }

    /** Whether the type is in the package below the application's named by {@code prefix}, or a subpackage of it. */
    private static boolean inPackage(Class<?> type, String prefix) {
        String relative = relative(type.getPackageName());
        return relative.equals(prefix) || relative.startsWith(prefix + ".");
    }

    /**
     * Every public instance method of the type, declared or inherited (interfaces' default methods included), except
     * {@code Object}'s, {@code Record}'s and {@code Enum}'s own and a record's component accessors.
     */
    static List<Method> publicInstanceMethods(Class<?> type) {
        Set<String> accessors = new HashSet<>();
        if (type.isRecord()) {
            for (RecordComponent component : type.getRecordComponents()) {
                accessors.add(component.getAccessor().getName());
            }
        }
        List<Method> methods = new ArrayList<>();
        for (Method method : type.getMethods()) {
            Class<?> declaring = method.getDeclaringClass();
            if (Modifier.isStatic(method.getModifiers())
                    || method.isSynthetic()
                    || method.isBridge()
                    || declaring == Object.class
                    || declaring == Record.class
                    || declaring == Enum.class
                    || (declaring == type && method.getParameterCount() == 0 && accessors.contains(method.getName()))
                    || isObjectMethod(method)) {
                continue;
            }
            methods.add(method);
        }
        methods.sort(Comparator.comparing(Method::getName));
        return methods;
    }

    /** An override of {@code equals(Object)}, {@code hashCode()} or {@code toString()}, which Jackson does not write. */
    private static boolean isObjectMethod(Method method) {
        return switch (method.getName()) {
            case "equals" -> method.getParameterCount() == 1 && method.getParameterTypes()[0] == Object.class;
            case "hashCode", "toString" -> method.getParameterCount() == 0;
            default -> false;
        };
    }

    /** The instance fields of the type and its application superclasses. */
    private static List<Field> instanceFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> current = type;
                current != null && isApplicationType(current);
                current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    /** The type, its superclasses below {@code Object}, {@code Record} and {@code Enum}, and all its super-interfaces. */
    private static List<Class<?>> hierarchy(Class<?> type) {
        List<Class<?>> types = new ArrayList<>();
        Deque<Class<?>> queue = new ArrayDeque<>(List.of(type));
        Set<Class<?>> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Class<?> current = queue.pop();
            if (current == null
                    || current == Object.class
                    || current == Record.class
                    || current == Enum.class
                    || !seen.add(current)) {
                continue;
            }
            types.add(current);
            if (current.getSuperclass() != null) {
                queue.add(current.getSuperclass());
            }
            queue.addAll(Arrays.asList(current.getInterfaces()));
        }
        return types;
    }

    /**
     * A type with its type variables bound as far as the declarations allow (code review round 1), failing closed
     * where they do not (code review round 2, C): a class with its bound arguments, an array, an unresolved place (a
     * variable nothing binds, a raw generic, a wildcard without a usable upper bound), or a permitted type's own
     * variable while it is being matched to its sealed parent. Never a bound in place of a binding, so the walk cannot
     * recur through a recursive bound. Finite by construction.
     */
    sealed interface Bound permits BoundClass, BoundArray, BoundUnresolved, BoundVar {

        /** The bound type as text, with names below the application's package shortened. */
        String text();
    }

    record BoundClass(Class<?> raw, List<Bound> arguments) implements Bound {
        @Override
        public String text() {
            return relative(raw.getName())
                    + (arguments.isEmpty()
                            ? ""
                            : arguments.stream().map(Bound::text).collect(Collectors.joining(", ", "<", ">")));
        }
    }

    record BoundArray(Bound component) implements Bound {
        @Override
        public String text() {
            return component.text() + "[]";
        }
    }

    record BoundUnresolved(String what) implements Bound {
        @Override
        public String text() {
            return "unresolved " + what;
        }
    }

    /** A permitted type's own variable, used only while matching it to its sealed parent's arguments. */
    record BoundVar(TypeVariable<?> variable) implements Bound {
        @Override
        public String text() {
            return "variable " + variable.getName() + " of " + declarationName(variable.getGenericDeclaration());
        }
    }

    /** {@code type} with the variables in {@code bindings} replaced by their bound types; anything else unresolved. */
    static Bound bind(Type type, Map<TypeVariable<?>, Bound> bindings) {
        return switch (type) {
            case Class<?> plain when plain.isArray() -> new BoundArray(bind(plain.getComponentType(), bindings));
            case Class<?> plain -> {
                // A raw use of a generic class: nothing binds its parameters.
                List<Bound> arguments = new ArrayList<>();
                for (TypeVariable<?> parameter : plain.getTypeParameters()) {
                    arguments.add(
                            new BoundUnresolved("raw " + relative(plain.getName()) + " (" + parameter.getName() + ")"));
                }
                yield new BoundClass(plain, List.copyOf(arguments));
            }
            case ParameterizedType parameterized -> {
                List<Bound> arguments = new ArrayList<>();
                for (Type argument : parameterized.getActualTypeArguments()) {
                    arguments.add(bind(argument, bindings));
                }
                yield new BoundClass((Class<?>) parameterized.getRawType(), List.copyOf(arguments));
            }
            case GenericArrayType array -> new BoundArray(bind(array.getGenericComponentType(), bindings));
            case WildcardType wildcard -> {
                Type[] upper = wildcard.getUpperBounds();
                if (wildcard.getLowerBounds().length > 0 || upper.length != 1 || upper[0] == Object.class) {
                    yield new BoundUnresolved("wildcard " + wildcard.getTypeName());
                }
                yield bind(upper[0], bindings);
            }
            case TypeVariable<?> variable ->
                bindings.containsKey(variable)
                        ? bindings.get(variable)
                        : new BoundUnresolved("variable " + variable.getName() + " of "
                                + declarationName(variable.getGenericDeclaration()));
            default -> throw new IllegalStateException("A kind of type the walk does not know: " + type);
        };
    }

    /** A bound class's own variables, each to its bound argument (none for a non-generic class). */
    private static Map<TypeVariable<?>, Bound> bindingsOf(BoundClass bound) {
        TypeVariable<?>[] parameters = bound.raw().getTypeParameters();
        Map<TypeVariable<?>, Bound> bindings = new HashMap<>();
        if (parameters.length == bound.arguments().size()) {
            for (int index = 0; index < parameters.length; index++) {
                bindings.put(parameters[index], bound.arguments().get(index));
            }
        }
        return bindings;
    }

    /**
     * The supertype {@code target} of a bound class, bound through every {@code extends} and {@code implements} clause
     * between them, to any depth; null when {@code target} is not a supertype.
     */
    static BoundClass ancestor(BoundClass bound, Class<?> target) {
        Deque<BoundClass> queue = new ArrayDeque<>(List.of(bound));
        Set<Class<?>> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            BoundClass current = queue.pop();
            if (current.raw() == target) {
                return current;
            }
            if (!seen.add(current.raw())) {
                continue;
            }
            Map<TypeVariable<?>, Bound> bindings = bindingsOf(current);
            List<Type> supertypes = new ArrayList<>(Arrays.asList(current.raw().getGenericInterfaces()));
            if (current.raw().getGenericSuperclass() != null) {
                supertypes.add(current.raw().getGenericSuperclass());
            }
            for (Type supertype : supertypes) {
                if (bind(supertype, bindings) instanceof BoundClass next) {
                    queue.add(next);
                }
            }
        }
        return null;
    }

    /**
     * The bindings of {@code declaring}'s own variables as {@code bound} fixes them (code review round 2, finding 4): an
     * inherited method's types are bound through the environment of the interface or class that declares it. Empty when
     * the declaring type is not a supertype, so its variables stay unresolved.
     */
    static Map<TypeVariable<?>, Bound> environmentOf(BoundClass bound, Class<?> declaring) {
        BoundClass found = ancestor(bound, declaring);
        return found == null ? Map.of() : bindingsOf(found);
    }

    /**
     * A permitted type bound through its sealed parent's arguments (code review round 2, finding 5): its own variables
     * are matched against the parent's arguments through its {@code extends}/{@code implements} clause (to any depth);
     * a variable the clause does not map stays unresolved.
     */
    static BoundClass bindPermitted(BoundClass parent, Class<?> permitted) {
        List<Bound> own = new ArrayList<>();
        for (TypeVariable<?> variable : permitted.getTypeParameters()) {
            own.add(new BoundVar(variable));
        }
        BoundClass pattern = ancestor(new BoundClass(permitted, List.copyOf(own)), parent.raw());
        Map<TypeVariable<?>, Bound> matched = new HashMap<>();
        if (pattern != null) {
            match(pattern.arguments(), parent.arguments(), matched);
        }
        List<Bound> arguments = new ArrayList<>();
        for (TypeVariable<?> variable : permitted.getTypeParameters()) {
            arguments.add(matched.getOrDefault(
                    variable,
                    new BoundUnresolved("variable " + variable.getName() + " of " + relative(permitted.getName())
                            + ", not bound from " + relative(parent.raw().getName()))));
        }
        return new BoundClass(permitted, List.copyOf(arguments));
    }

    private static void match(List<Bound> pattern, List<Bound> actual, Map<TypeVariable<?>, Bound> matched) {
        for (int index = 0; index < Math.min(pattern.size(), actual.size()); index++) {
            Bound expected = pattern.get(index);
            Bound given = actual.get(index);
            if (expected instanceof BoundVar variable) {
                matched.putIfAbsent(variable.variable(), given);
            } else if (expected instanceof BoundClass expectedClass
                    && given instanceof BoundClass givenClass
                    && expectedClass.raw() == givenClass.raw()) {
                match(expectedClass.arguments(), givenClass.arguments(), matched);
            }
        }
    }

    /**
     * A bound type's record components, or its non-static fields and those of its application superclasses, each bound
     * through the class's own arguments and, for a superclass, the arguments the subclass gives it.
     */
    private static Map<String, Bound> members(BoundClass bound) {
        Map<String, Bound> members = new LinkedHashMap<>();
        if (bound.raw().isRecord()) {
            Map<TypeVariable<?>, Bound> bindings = bindingsOf(bound);
            for (RecordComponent component : bound.raw().getRecordComponents()) {
                members.put(component.getName(), bind(component.getGenericType(), bindings));
            }
            return members;
        }
        BoundClass current = bound;
        while (current != null && isApplicationType(current.raw())) {
            Map<TypeVariable<?>, Bound> bindings = bindingsOf(current);
            for (Field field : current.raw().getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    members.putIfAbsent(field.getName(), bind(field.getGenericType(), bindings));
                }
            }
            Type superclass = current.raw().getGenericSuperclass();
            current = superclass == null ? null : bind(superclass, bindings) instanceof BoundClass next ? next : null;
        }
        return members;
    }

    /** Every class a bound type mentions: itself, its arguments and array components. */
    static Set<Class<?>> leaves(Bound bound) {
        Set<Class<?>> classes = new HashSet<>();
        Deque<Bound> queue = new ArrayDeque<>(List.of(bound));
        while (!queue.isEmpty()) {
            switch (queue.pop()) {
                case BoundClass type -> {
                    classes.add(type.raw());
                    queue.addAll(type.arguments());
                }
                case BoundArray array -> queue.add(array.component());
                case BoundUnresolved unresolved -> {
                    // reported where it is met in the walk
                }
                case BoundVar variable -> {
                    // reported where it is met in the walk
                }
            }
        }
        return classes;
    }

    /** A class by its short name, a method as {@code <class>#<method>}. */
    private static String declarationName(GenericDeclaration declaration) {
        return switch (declaration) {
            case Class<?> type -> relative(type.getName());
            case Method method -> relative(method.getDeclaringClass().getName()) + "#" + method.getName();
            default -> declaration.toString();
        };
    }

    /**
     * The classes an answer is made of down to the first application type: through arrays and the arguments of types
     * outside the application, not into an application type's arguments (the walk reads those through its members).
     */
    static Set<Class<?>> answerLeaves(Bound bound) {
        Set<Class<?>> classes = new HashSet<>();
        Deque<Bound> queue = new ArrayDeque<>(List.of(bound));
        while (!queue.isEmpty()) {
            switch (queue.pop()) {
                case BoundClass type -> {
                    classes.add(type.raw());
                    if (!isApplicationType(type.raw())) {
                        queue.addAll(type.arguments());
                    }
                }
                case BoundArray array -> queue.add(array.component());
                case BoundUnresolved unresolved -> {
                    // reported where it is met in the walk
                }
                case BoundVar variable -> {
                    // reported where it is met in the walk
                }
            }
        }
        return classes;
    }

    /**
     * Application code: the main package, and for planted classes only, the test tree {@code labplatformtest} where planted
     * classes with Spring stereotypes live (outside the main package, so no context scans them, as
     * {@code WebArchitectureTest}'s fixtures). No main class is in that tree.
     */
    private static boolean isApplicationType(Class<?> type) {
        return type.getName().startsWith(APP + ".") || type.getName().startsWith(PLANTED_WEB_TREE + ".");
    }

    private static boolean isShownType(Class<?> type) {
        return NUMBER_ACCESSORS.containsKey(type.getName());
    }

    private static String relative(String name) {
        return name.startsWith(APP + ".") ? name.substring(APP.length() + 1) : name;
    }

    // ------------------------------------------------------------------ predicates and helpers

    private static DescribedPredicate<JavaAccess<?>> constructorOf(Set<String> owners) {
        return DescribedPredicate.describe(
                "a constructor of " + owners,
                access -> owners.contains(access.getTargetOwner().getFullName())
                        && access.getTarget().getName().equals(JavaConstructor.CONSTRUCTOR_NAME));
    }

    private static DescribedPredicate<JavaAccess<?>> numberAccessor() {
        return DescribedPredicate.describe(
                "a shown type's number accessor " + NUMBER_ACCESSORS,
                access -> NUMBER_ACCESSORS
                        .getOrDefault(access.getTargetOwner().getFullName(), Set.of())
                        .contains(access.getTarget().getName()));
    }

    private static DescribedPredicate<JavaAccess<?>> ownerIn(Set<String> owners) {
        return DescribedPredicate.describe(
                "a member of " + owners,
                access -> owners.contains(access.getTargetOwner().getFullName()));
    }

    private static DescribedPredicate<JavaClass> fullyQualifiedNameNotIn(Set<String> names) {
        return DescribedPredicate.describe("are not one of " + names, type -> !names.contains(type.getFullName()));
    }

    /**
     * The classes whose accesses violate a rule: the owner of each violation's origin, read from the failure report's
     * detail lines ({@code Method <owner.method(...)> calls method <...>}, {@code ... references method <...>}).
     */
    private static Set<String> violators(EvaluationResult result) {
        assertThat(result.hasViolation()).as("the rule is red").isTrue();
        Set<String> classes = new TreeSet<>();
        for (String line : result.getFailureReport().getDetails()) {
            int open = line.indexOf('<');
            int parenthesis = line.indexOf('(', open);
            assertThat(open).as("a detail line names its origin: %s", line).isNotNegative();
            String origin = line.substring(open + 1, parenthesis);
            classes.add(origin.substring(0, origin.lastIndexOf('.')));
        }
        return classes;
    }

    /** The classes that access a constructor of one of {@code owners}. */
    private static Set<String> constructorCallers(JavaClasses classes, Set<String> owners) {
        DescribedPredicate<JavaAccess<?>> constructor = constructorOf(owners);
        Set<String> callers = new TreeSet<>();
        for (JavaClass type : classes) {
            type.getAccessesFromSelf().stream()
                    .filter(constructor)
                    .forEach(access -> callers.add(access.getOriginOwner().getFullName()));
        }
        return callers;
    }
}
