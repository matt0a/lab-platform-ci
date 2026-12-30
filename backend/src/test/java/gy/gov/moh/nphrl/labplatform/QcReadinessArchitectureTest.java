package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcReadinessRuleFixtures;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.ResolvableType;
import org.springframework.data.repository.Repository;

/**
 * The QC readiness contract (plan S2.5, after the S2.3b reviews): every class that reads stored QC evaluations
 * ({@code qc_run}, {@code qc_measurement}; the JPA entities {@code QcRun}, {@code QcMeasurement}) outside the QC
 * module's write path depends on {@link QcReadiness}, so it can answer "QC results are being prepared" instead of
 * showing an unevaluated run as a pass.
 *
 * <p>A class reads QC evaluations ({@link Path}) if
 *
 * <ul>
 *   <li>{@link Path#SQL}: a string constant or text block in its class file (kept verbatim in the constant pool;
 *       comments are not) names {@code qc_run} or {@code qc_measurement} as a table after FROM, JOIN, UPDATE, INTO,
 *       TABLE, ONLY or a comma, plain, schema-qualified or quoted ({@code public.qc_run}, {@code "qc_run"});
 *   <li>{@link Path#JPQL}: a string constant names the entity {@code QcRun} or {@code QcMeasurement} (plain or fully
 *       qualified) after FROM, JOIN or UPDATE (JPQL and HQL);
 *   <li>{@link Path#CRITERIA}: it uses {@code QcRun} or {@code QcMeasurement} together with the entity manager, a
 *       Hibernate session or the Criteria API (Criteria queries, {@code find} by id);
 *   <li>{@link Path#REPOSITORY}: it calls a method other than a save, delete or flush on a QC repository: any Spring
 *       Data repository whose domain type is {@code QcRun} or {@code QcMeasurement}, whatever its name (found by its
 *       generic type), or any repository whose own query text reads them (SQL or JPQL above).
 * </ul>
 *
 * <p>The QC repositories themselves are left out: they only declare queries, and their callers are checked. The bare
 * word {@code qc_run} is not a read: since S2.6a it is also an operation kind (an API code). The write path is listed
 * with the reason for each entry, and so is a class that names a table but reads no evaluation
 * ({@link #READS_NO_EVALUATION}); every other reader must depend on {@code QcReadiness}. Every path is also run against
 * deliberately unguarded and guarded test-only readers ({@link QcReadinessRuleFixtures}) to prove the rule can fail and
 * pass.
 */
class QcReadinessArchitectureTest {

    /** How a class reads QC evaluations. */
    enum Path {
        SQL,
        JPQL,
        CRITERIA,
        REPOSITORY
    }

    private static final String READINESS = QcReadiness.class.getName();

    private static final Set<String> QC_ENTITIES = Set.of(
            "gy.gov.moh.nphrl.labplatform.qc.internal.QcRun", "gy.gov.moh.nphrl.labplatform.qc.internal.QcMeasurement");

    /** The JPA query entry points: entity manager, Hibernate session and the Criteria API. */
    private static final Set<String> JPA_QUERY_TYPES = Set.of(
            "jakarta.persistence.EntityManager",
            "jakarta.persistence.criteria.CriteriaBuilder",
            "jakarta.persistence.criteria.CriteriaQuery",
            "jakarta.persistence.criteria.Root",
            "org.hibernate.Session",
            "org.hibernate.SharedSessionContract");

    /** A repository call that writes and reads nothing. */
    private static final Pattern WRITE_METHOD = Pattern.compile("save.*|delete.*|flush");

    /**
     * SQL naming an evaluation table: after a table keyword or a comma, optionally schema-qualified, optionally quoted,
     * and not a longer identifier ({@code qc_run_id}). The bare word is not enough: {@code qc_run} is also an operation
     * kind (S2.6a).
     */
    private static final Pattern QC_SQL = Pattern.compile("(?i)(?:\\b(?:from|join|update|into|table|only)|,)\\s+"
            + "(?:\"?[a-z_][a-z0-9_$]*\"?\\s*\\.\\s*)?\"?qc_(?:run|measurement)\"?(?![a-z0-9_$])");

    /** JPQL/HQL naming an evaluation entity as a query source; entity names are case-sensitive, keywords are not. */
    private static final Pattern QC_JPQL = Pattern.compile(
            "(?i:\\b(?:from|join|update))\\s+(?:[A-Za-z_$][\\w$]*\\.)*(?:QcRun|QcMeasurement)(?![\\w$])");

    /**
     * The QC module's write path, which evaluates or writes the readings and so does not read finished evaluations
     * (class to reason). Additions are reviewed changes.
     */
    static final Map<String, String> WRITE_PATH = Map.of(
            "gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService",
            "evaluates under the per-test lock and writes the evaluation it read (S2.3a)",
            "gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc",
            "dev-only synthetic seed: writes and resets raw readings, which the backfill then evaluates (S1.10, S2.3b)");

    private static final String ALERT_JDBC = "gy.gov.moh.nphrl.labplatform.alerts.internal.AlertJdbc";

    /**
     * Classes whose SQL names an evaluation table but reads no evaluation of it (class to reason; main-application plan
     * 5d, M4.33c). An entry needs a review, and a case of its own that pins the class's only text naming the table and the
     * columns it reads ({@link #alertJdbcReadsOnlyTheRunsIdDepartmentAndSyntheticFlag}): the exemption is of those
     * columns, not of the class. The reviewer checks that none of them says how the run or a reading was evaluated (a
     * status, a finding, a review state, an evaluated time), and that nothing read is shown as a run's outcome.
     */
    static final Map<String, String> READS_NO_EVALUATION = Map.of(
            ALERT_JDBC,
            "an alert's insert selects its run by id and department and copies its is_synthetic; what the alert says comes"
                    + " from the event, and its reader gets the run's findings through QcRunSubjectsAdapter");

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    private static final JavaClasses FIXTURES =
            new ClassFileImporter().importClasses(QcReadinessRuleFixtures.class.getDeclaredClasses());

    // ---- production ----

    @Test
    void everyReaderOfQcEvaluationsOutsideTheWritePathDependsOnQcReadiness() {
        assertThat(violations(PRODUCTION)).isEmpty();
    }

    /** The known readers are seen, through the path they use. */
    @Test
    void theKnownReadersAreDetected() {
        Map<String, Set<Path>> readers = readers(PRODUCTION);

        assertThat(readers)
                .as("the QC metrics SQL (S2.5)")
                .containsEntry("gy.gov.moh.nphrl.labplatform.analytics.internal.QcMetricsJdbc", EnumSet.of(Path.SQL));
        assertThat(readers.get("gy.gov.moh.nphrl.labplatform.qc.internal.QcEntryService"))
                .as("the QC runs and lots API service (S2.6a), through its repository reads")
                .contains(Path.REPOSITORY);
        assertThat(readers.get("gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService"))
                .as("the write path is seen too, and exempted only by the list")
                .contains(Path.REPOSITORY);
        assertThat(readers).containsKey("gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc");
    }

    /**
     * Every production class goes through the rule; these are all the readers it finds today. A new reader shows up
     * here first, and must depend on {@code QcReadiness} (or be a reviewed write-path entry). S2.6b added the
     * Levey-Jennings and corrective-action reads ({@code QcReviewService}) and the shared snapshot guard
     * ({@code QcSnapshotGuard}); both depend on {@code QcReadiness}. S3.3 added the alert subjects
     * ({@code QcRunSubjectsAdapter}), which reads stored findings only when {@code QcReadiness} says they are ready.
     * M4.33c added the alerts' writer ({@code AlertJdbc}), which copies a run's synthetic flag and reads no evaluation
     * ({@link #READS_NO_EVALUATION}).
     */
    @Test
    void theProductionReadersAreExactlyThese() {
        assertThat(readers(PRODUCTION))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        ALERT_JDBC,
                        EnumSet.of(Path.SQL),
                        "gy.gov.moh.nphrl.labplatform.analytics.internal.QcMetricsJdbc",
                        EnumSet.of(Path.SQL),
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcEntryService",
                        EnumSet.of(Path.CRITERIA, Path.REPOSITORY),
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService",
                        EnumSet.of(Path.REPOSITORY),
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcReviewService",
                        EnumSet.of(Path.REPOSITORY),
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcSnapshotGuard",
                        EnumSet.of(Path.REPOSITORY),
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcRunSubjectsAdapter",
                        EnumSet.of(Path.REPOSITORY),
                        "gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc",
                        EnumSet.of(Path.SQL)));
    }

    /**
     * What {@link #READS_NO_EVALUATION} allows, and no more. {@code AlertJdbc}'s string constants are read from its class
     * file, comments and SQL literals taken out ({@code 'QC_RUN'} is a value, not a table). Exactly one of them names an
     * evaluation table, once: {@code qc_run}, as {@code r}. From that text's SELECT up to its ON CONFLICT, the columns are
     * the {@code r.column} references; once those and the named parameters are taken out, only the words of
     * {@code SELECT ... FROM qc_run r WHERE ... AND ... = ANY(...)} may be left. So a second statement, a {@code *}, the
     * whole row, another column, or one named without {@code r.}, is seen.
     */
    @Test
    void alertJdbcReadsOnlyTheRunsIdDepartmentAndSyntheticFlag() {
        assertThat(READS_NO_EVALUATION)
                .as("each entry has a case that pins what it reads")
                .containsOnlyKeys(ALERT_JDBC);
        Pattern table = Pattern.compile("(?i)\\bqc_(?:run|measurement)\\b");

        List<String> texts = ClassFileStrings.literals(
                        PRODUCTION.get(ALERT_JDBC).reflect())
                .stream()
                .map(text -> text.replaceAll("(?s)/\\*.*?\\*/|--[^\\n]*|'[^']*'", " "))
                .filter(text -> table.matcher(text).find())
                .toList();

        assertThat(texts).as("the texts that name an evaluation table").hasSize(1);
        String text = texts.getFirst();
        assertThat(table.matcher(text).results()).as("the times it names one").hasSize(1);
        String select = text.substring(text.indexOf("SELECT"), text.indexOf("ON CONFLICT"));
        Pattern column = Pattern.compile("\\br\\.(\\w+)");
        assertThat(column.matcher(select).results().map(match -> match.group(1)).collect(Collectors.toSet()))
                .as("the columns read of the run")
                .containsExactlyInAnyOrder("id", "department_id", "is_synthetic");
        String rest = select.replaceAll(column.pattern(), " ").replaceAll(":\\w+", " ");
        assertThat(Pattern.compile("\\w+|\\*").matcher(rest).results().map(MatchResult::group))
                .as("what is left beside the columns and the parameters")
                .containsExactly("SELECT", "FROM", "qc_run", "r", "WHERE", "AND", "AND", "ANY");
    }

    @Test
    void theWritePathListNamesOnlyRealReaders() {
        assertThat(readers(PRODUCTION)).containsKeys(WRITE_PATH.keySet().toArray(String[]::new));
    }

    /** The QC repositories are found by their domain type or their own query text, not by a list of names. */
    @Test
    void theQcRepositoriesAreFoundByWhatTheyRead() {
        assertThat(qcRepositories(PRODUCTION))
                .contains(
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRepository",
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcMeasurementRepository",
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcBackfillProgressRepository")
                .doesNotContain("gy.gov.moh.nphrl.labplatform.qc.internal.QcLotRepository");
        assertThat(qcRepositories(FIXTURES))
                .containsExactlyInAnyOrder(fixture("RunArchive"), fixture("MeasurementStore"), fixture("LotQueries"));
    }

    /** The operation kind {@code qc_run} (S2.6a) is an API code, not SQL: it does not make a class a reader. */
    @Test
    void theQcRunOperationKindIsNotTakenForSql() {
        assertThat(readers(PRODUCTION))
                .doesNotContainKeys(
                        "gy.gov.moh.nphrl.labplatform.identity.OperationKind",
                        "gy.gov.moh.nphrl.labplatform.identity.internal.IssueOperationRequest",
                        "gy.gov.moh.nphrl.labplatform.identity.internal.OperationController",
                        "gy.gov.moh.nphrl.labplatform.identity.internal.OperationView",
                        "gy.gov.moh.nphrl.labplatform.qc.internal.QcController");
    }

    // ---- fixtures: each path can fail and pass ----

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "UnguardedPlainSql:SQL",
                "UnguardedQualifiedSqlTextBlock:SQL",
                "UnguardedQuotedSqlTextBlock:SQL",
                "UnguardedQuotedQualifiedSqlAfterComma:SQL",
                "UnguardedJpql:JPQL",
                "UnguardedQualifiedJpqlJoin:JPQL",
                "UnguardedCriteria:CRITERIA",
                "UnguardedEntityManagerFind:CRITERIA",
                "UnguardedRepositoryReader:REPOSITORY",
                "UnguardedCrudRepositoryReader:REPOSITORY",
                "UnguardedQueryRepositoryReader:REPOSITORY"
            })
    void anUnguardedReaderIsCaught(String fixtureAndPath) {
        String name = fixture(fixtureAndPath.split(":")[0]);
        Path path = Path.valueOf(fixtureAndPath.split(":")[1]);

        assertThat(readers(FIXTURES).get(name)).as(name).contains(path);
        assertThat(violations(FIXTURES)).as(name).contains(name);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "GuardedNativeSqlTextBlock:SQL",
                "GuardedJpql:JPQL",
                "GuardedCriteria:CRITERIA",
                "GuardedRepositoryReader:REPOSITORY"
            })
    void aGuardedReaderIsAccepted(String fixtureAndPath) {
        String name = fixture(fixtureAndPath.split(":")[0]);
        Path path = Path.valueOf(fixtureAndPath.split(":")[1]);

        assertThat(readers(FIXTURES).get(name)).as("%s is a reader", name).contains(path);
        assertThat(violations(FIXTURES)).as(name).doesNotContain(name);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "RepositoryWriterOnly",
                "OtherEntityReader",
                "OperationKindLike",
                "EntityNamesWithoutQueries",
                "RunArchive",
                "MeasurementStore",
                "LotArchive",
                "LotQueries"
            })
    void aClassThatReadsNoQcEvaluationIsNotAReader(String fixture) {
        assertThat(readers(FIXTURES)).doesNotContainKey(fixture(fixture));
    }

    @Test
    void theFixturesCaughtAreExactlyTheUnguardedOnes() {
        assertThat(violations(FIXTURES))
                .allSatisfy(name -> assertThat(name).contains("$Unguarded"))
                .hasSize(11);
    }

    // ---- the rule ----

    private static Set<String> violations(JavaClasses classes) {
        return readers(classes).keySet().stream()
                .filter(reader -> !WRITE_PATH.containsKey(reader))
                .filter(reader -> !READS_NO_EVALUATION.containsKey(reader))
                .filter(reader -> !dependsOn(classes.get(reader), Set.of(READINESS)))
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    /** Every reader of QC evaluations among {@code classes}, with the paths it reads through. */
    static Map<String, Set<Path>> readers(JavaClasses classes) {
        Set<String> repositories = qcRepositories(classes);
        Map<String, Set<Path>> readers = new TreeMap<>();
        for (JavaClass javaClass : classes) {
            if (repositories.contains(javaClass.getName())) {
                continue;
            }
            Set<Path> paths = EnumSet.noneOf(Path.class);
            String constants = constantPool(javaClass);
            if (QC_SQL.matcher(constants).find()) {
                paths.add(Path.SQL);
            }
            if (QC_JPQL.matcher(constants).find()) {
                paths.add(Path.JPQL);
            }
            if (dependsOn(javaClass, QC_ENTITIES) && dependsOn(javaClass, JPA_QUERY_TYPES)) {
                paths.add(Path.CRITERIA);
            }
            if (readsRepository(javaClass, repositories)) {
                paths.add(Path.REPOSITORY);
            }
            if (!paths.isEmpty()) {
                readers.put(javaClass.getName(), paths);
            }
        }
        return readers;
    }

    /**
     * The QC repositories: Spring Data repositories whose domain type is a QC evaluation entity (by their generic
     * type), and repositories whose own query text reads one. Names of repositories in other modules count too.
     */
    static Set<String> qcRepositories(JavaClasses classes) {
        Set<String> repositories = new java.util.TreeSet<>();
        for (JavaClass javaClass : classes) {
            if (!javaClass.isInterface() || !javaClass.isAssignableTo(Repository.class)) {
                continue;
            }
            Class<?> domain = ResolvableType.forClass(javaClass.reflect())
                    .as(Repository.class)
                    .getGeneric(0)
                    .resolve();
            String constants = constantPool(javaClass);
            boolean qcDomain = domain != null && QC_ENTITIES.contains(domain.getName());
            if (qcDomain
                    || QC_SQL.matcher(constants).find()
                    || QC_JPQL.matcher(constants).find()) {
                repositories.add(javaClass.getName());
            }
        }
        return repositories;
    }

    private static boolean readsRepository(JavaClass javaClass, Set<String> repositories) {
        for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
            if (!WRITE_METHOD.matcher(call.getName()).matches()
                    && repositories.stream().anyMatch(call.getTargetOwner()::isAssignableTo)) {
                return true;
            }
        }
        return false;
    }

    private static boolean dependsOn(JavaClass javaClass, Set<String> names) {
        for (Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
            if (names.contains(dependency.getTargetClass().getName())) {
                return true;
            }
        }
        return javaClass.getReferencedClassObjects().stream()
                .anyMatch(reference -> names.contains(reference.getRawType().getName()));
    }

    /**
     * The class file as text: its constant pool holds every string constant and text block verbatim as modified UTF-8,
     * which is ASCII for ASCII text, so ISO-8859-1 keeps every SQL byte as one character.
     */
    private static String constantPool(JavaClass javaClass) {
        String resource = "/" + javaClass.getName().replace('.', '/') + ".class";
        try (InputStream in = javaClass.reflect().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("class file not found: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new IllegalStateException("could not read " + resource, e);
        }
    }

    private static String fixture(String simpleName) {
        return QcReadinessRuleFixtures.class.getName() + "$" + simpleName;
    }
}
