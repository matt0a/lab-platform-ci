package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.BatchRow;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.NewBatch;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportLoadLookup.FoundLoad;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import java.lang.reflect.Constructor;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * No request names a load by a bare id (main-application plan 5c, step S5.10u; Erratum 7, E183 and E185, which answer
 * Codex's finding of 28 Dec 2026: a lookup that stands first in the instructions does not show that every path runs it).
 * The compiler carries the proof: {@link ImportLoadLookup} returns a {@link FoundLoad} that only it can make, and the
 * methods that read or change one load for a request take that value, so a path that skipped the lookup has nothing to
 * pass. This rule, read from the class files, holds what the compiler does not:
 *
 * <ol>
 *   <li><b>No other way to a load.</b> (a) Every method of {@link ImportBatchJdbc}, {@link ImportRowJdbc} and
 *       {@link SyntheticLoadsJdbc} that is not private takes a {@code FoundLoad} or is on {@link #WITHOUT_THE_LOOKUP} with
 *       its reason. (b) One that takes a {@code FoundLoad} and also an id is on that list too: the proof for one load
 *       must not read another. An id is a {@code UUID} anywhere in another parameter's type, its type arguments and a
 *       record's components included. (c) The list also holds every method of {@link ImportedResults} that a class of
 *       this package calls: the results module cannot take a type of this one. (d) No other class of this package holds
 *       SQL on the two tables: {@code DataAccessArchitectureTest}'s part.
 *   <li><b>A listed method that names a load by a bare id</b> has only the callers its entry names, each by class and
 *       method: {@code ImportService} uploads and will discard, so a class's name alone would let one use the other's
 *       entry. A call and a method reference count alike, and one made in a lambda counts for the method that holds it.
 *       The same holds for the department's list, which names no load by its id but hands out whole rows: a handler that
 *       listed a department and picked out one id would have gone round the lookup; and for the {@code SAME_FILE} read,
 *       which would tell any other caller whether a file was loaded.
 *   <li><b>The value is made by the lookup alone and kept by nobody:</b> its one constructor is private and called only
 *       in {@code ImportLoadLookup}, and no production class has a field whose type holds it.
 *   <li><b>The row inside it goes no further.</b> {@code FoundLoad.row()} hands out a plain {@link BatchRow}, which has
 *       the file's fingerprint and the uploader's id and none of the value's own check. So no production field but the
 *       value's own holds one, and no web handler returns one, nor a {@code FoundLoad}: directly, in a type argument, in
 *       an array or as a record's component. The same holds for {@link NewBatch}, the load the upload inserts, which has
 *       the same two; no field holds one at all.
 * </ol>
 *
 * <p><b>What it does not prove.</b> That the lookup asks for the right permissions, and that a handler answers nothing of
 * the load before its own permission check (each endpoint's cases do, {@code ImportLoadsIT}); what the list's one caller
 * does with the rows it gets (it is pinned, not read); a null passed as the value
 * (refused before any statement, step S5.10v's case); reflection; a statement whose table name is joined at run time from
 * pieces; an id handed on as text or as an {@code Object} (only {@code UUID} counts as an id: a rule on every
 * {@code String} would report codes); an id inside a class that is not a record; the value kept in a holder typed
 * {@code Object}, in a thread-local or a request attribute, or captured by a lambda run on another thread (rule 3 sees
 * declared types only; the value's own check, that the access context it was made in is the current one, answers these).
 * Rule 4 sees declared types only as well: not a row behind a return type of {@code Object}, a wildcard or a class that is
 * no record (a bean's getter), not one written to the response by hand, and not its fingerprint or uploader copied out
 * of it into another field or text (the answers' own cases look for both). <b>Held by review alone</b>, since a row, unlike
 * the value, has no check of its own: a row or a {@code NewBatch} in a holder typed {@code Object}, an untyped
 * thread-local, a request attribute or a cached method's result, or captured by a lambda that runs later; one kept
 * through a generic supertype (a class that extends {@code Holder<BatchRow>} or {@code ArrayList<BatchRow>}), since only a
 * field's declared type is read; one answered by a handler whose declared return type is an interface that a record holding
 * it implements; and its fingerprint or uploader's id written to a log line or an exception's text.
 */
class LoadByIdRuleTest {

    private static final String PACKAGE = ImportLoadLookup.class.getPackageName();
    private static final String LOOKUP = ImportLoadLookup.class.getName();
    private static final String BATCHES = ImportBatchJdbc.class.getName();
    private static final String ROWS = ImportRowJdbc.class.getName();
    private static final String SYNTHETIC = SyntheticLoadsJdbc.class.getName();
    private static final String RESULTS = ImportedResults.class.getName();
    private static final String VALUE = FoundLoad.class.getName();

    private static final String FIND = BATCHES + "#find(java.util.UUID,java.util.UUID)";
    private static final String MOVE = BATCHES + "#move(java.util.UUID,java.util.UUID," + BatchStatus.class.getName()
            + "$Move,int,java.time.Instant)";
    private static final String INSERT_ROWS = ROWS + "#insert(java.util.UUID,java.util.UUID,java.util.List)";
    private static final String LIST = BATCHES + "#list(java.util.UUID,java.time.Instant,java.util.UUID,int)";
    private static final String SAME_FILE =
            BATCHES + "#earlierLoadOfTheSameFile(java.util.UUID,java.lang.String,java.lang.String)";
    private static final String READ_ROWS = ROWS + "#rows(java.util.UUID,java.util.UUID)";

    /** The lookup's one private method that reads, and the upload's staging method: by full name, as ArchUnit gives it. */
    private static final String THE_LOOKUPS_READ = LOOKUP + ".find(java.util.UUID)";

    /** The list endpoint's service method. */
    private static final String THE_LIST =
            ImportLoadsService.class.getName() + ".list(java.lang.String, java.lang.String)";

    private static final String THE_UPLOADS_STAGING = ImportService.class.getName() + ".stage("
            + ImportService.class.getName() + "$Admitted, " + RowValidator.class.getName() + "$Candidates, [B)";

    /**
     * A method that names no {@code FoundLoad}, or names an id beside it.
     *
     * @param callers for a method that names a load by a bare id, and for one whose answer is not for every caller: the
     *     only production methods that may call it, by full name; null for any other
     */
    record Reviewed(String reason, Set<String> callers) {

        static Reviewed namesNoLoad(String reason) {
            return new Reviewed(reason, null);
        }

        static Reviewed bareId(String reason, String... callers) {
            return new Reviewed(reason, Set.of(callers));
        }

        static Reviewed pinned(String reason, String... callers) {
            return new Reviewed(reason, Set.of(callers));
        }
    }

    /** The closed list, by {@code owner#method(parameter types)}. A new entry is added here after review. */
    static final Map<String, Reviewed> WITHOUT_THE_LOOKUP = Map.ofEntries(
            // Naming a load by its id.
            Map.entry(FIND, Reviewed.bareId("it is the lookup's own read", THE_LOOKUPS_READ)),
            Map.entry(
                    MOVE,
                    Reviewed.bareId(
                            "the one transition statement, for work with no caller to look a load up for (E186);"
                                    + " no caller yet, and S5.10v closes it to every request")),
            Map.entry(
                    INSERT_ROWS,
                    Reviewed.bareId(
                            "the upload writes the rows of the load it has just created, which nobody can look up yet",
                            THE_UPLOADS_STAGING)),
            Map.entry(
                    READ_ROWS,
                    Reviewed.bareId(
                            "the accept job reads a load's rows (E186); no caller yet, and S5.10v closes it to"
                                    + " every request (a request's page of rows is S5.11b's own method, which takes the value)")),
            // Naming no single load.
            Map.entry(
                    BATCHES + "#insert(" + BATCHES + "$NewBatch)",
                    Reviewed.namesNoLoad("the upload creates its own load")),
            Map.entry(
                    BATCHES + "#nextBatchNo(java.util.UUID)",
                    Reviewed.namesNoLoad("the department's next number; its id is the department's")),
            Map.entry(
                    SAME_FILE,
                    Reviewed.pinned(
                            "the SAME_FILE read: a number, by department, test and fingerprint", THE_UPLOADS_STAGING)),
            Map.entry(
                    LIST,
                    Reviewed.pinned(
                            "the department's list (S5.10d), whole rows; its second id is a position, not a load to read",
                            THE_LIST)),
            Map.entry(
                    SYNTHETIC + "#deleteAll()",
                    Reviewed.namesNoLoad("the data generator's reset: it names no load, and refuses everything but the"
                            + " generator's own system scope, in a transaction, in the dev or ci profile")),
            Map.entry(
                    RESULTS + "#classify(java.util.UUID,java.lang.String,java.util.List)",
                    Reviewed.namesNoLoad("the upload compares the file's rows with the department's saved results")));

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    /** The three classes that hold SQL on the two tables. */
    private static final JavaClasses SQL =
            PRODUCTION.that(named(BATCHES).or(named(ROWS)).or(named(SYNTHETIC)));

    // ==== 1. No other way to a load ====

    @Test
    void everySqlMethodTakesTheLookupsValueAloneOrIsOnTheList() {
        assertThat(SQL).hasSize(3);
        assertThat(methodFindings(SQL)).isEmpty();
    }

    @Test
    void everyMethodOfTheResultsModuleThatTheImportCallsIsOnTheList() {
        JavaClasses imports = PRODUCTION.that(JavaClass.Predicates.resideInAPackage(PACKAGE + ".."));

        assertThat(calls(imports, Set.of(RESULTS)))
                .as("control: the scan sees the upload's call")
                .extracting(Call::method)
                .contains(RESULTS + "#classify(java.util.UUID,java.lang.String,java.util.List)");
        assertThat(resultsFindings(imports)).isEmpty();
    }

    @Test
    void everyListedMethodStillExistsAndHasAReason() {
        Set<String> existing = new TreeSet<>();
        SQL.forEach(owner -> owner.getMethods().forEach(method -> existing.add(key(method))));
        PRODUCTION.get(RESULTS).getMethods().forEach(method -> existing.add(key(method)));

        assertThat(existing).containsAll(WITHOUT_THE_LOOKUP.keySet());
        assertThat(WITHOUT_THE_LOOKUP.values())
                .allSatisfy(reviewed -> assertThat(reviewed.reason()).isNotBlank());
    }

    @Test
    void aNewSqlMethodThatNamesALoadByItsIdIsReportedAndOneThatTakesTheValueIsNot() {
        assertThat(methodFindings(planted(LoadByIdRuleFixtures.NamesALoadByItsId.class)))
                .singleElement()
                .asString()
                .contains("NamesALoadByItsId#byItsId(", "takes no FoundLoad");
    }

    @Test
    void anSqlMethodThatTakesTheValueAndAlsoAnIdIsReportedInEachForm() {
        List<String> findings = methodFindings(planted(LoadByIdRuleFixtures.TakesTheValueAndAnotherId.class));

        assertThat(findings).hasSize(3);
        for (String method : List.of("#andAnId(", "#andAListOfIds(", "#andARecordThatHoldsOne(")) {
            assertThat(findings)
                    .as(method)
                    .filteredOn(finding -> finding.contains(method))
                    .singleElement()
                    .asString()
                    .contains("also an id");
        }
    }

    @Test
    void aClassThatReachesALoadsResultsByItsIdIsReported() {
        assertThat(resultsFindings(planted(LoadByIdRuleFixtures.ReachesTheResultsOfALoad.class)))
                .singleElement()
                .asString()
                .contains("ReachesTheResultsOfALoad.planted(", RESULTS + "#deleteInserted(");
    }

    // ==== 2. The callers of the methods that name a load by a bare id ====

    @Test
    void aBareIdIsPassedOnlyByTheCallersTheListNames() {
        assertThat(callerFindings(PRODUCTION, WITHOUT_THE_LOOKUP)).isEmpty();
        assertThat(pinnedCalls(PRODUCTION))
                .as("control: the scan sees the two bare-id calls, the list's and the SAME_FILE read's, and no other")
                .containsExactlyInAnyOrder(
                        new Call(THE_LOOKUPS_READ, FIND),
                        new Call(THE_UPLOADS_STAGING, INSERT_ROWS),
                        new Call(THE_LIST, LIST),
                        new Call(THE_UPLOADS_STAGING, SAME_FILE));
    }

    /** Privacy review of unit S5-U4e, round 1, note 1: a second caller of the list, which picks one load out of it. */
    @Test
    void aHandlerThatPicksALoadOutOfTheListIsReported() {
        assertThat(callerFindings(planted(LoadByIdRuleFixtures.PicksALoadOutOfTheList.class), WITHOUT_THE_LOOKUP))
                .singleElement()
                .asString()
                .contains("PicksALoadOutOfTheList.planted(", LIST);
    }

    /** Privacy reading of the draft Erratum 10, note 6: a second caller of the SAME_FILE read. */
    @Test
    void aClassThatAsksWhetherAFileWasLoadedIsReported() {
        assertThat(callerFindings(planted(LoadByIdRuleFixtures.AsksWhetherAFileWasLoaded.class), WITHOUT_THE_LOOKUP))
                .singleElement()
                .asString()
                .contains("AsksWhetherAFileWasLoaded.planted(", SAME_FILE);
    }

    /** E138's fault. */
    @Test
    void aReadBeforeTheLookupIsReported() {
        assertThat(callerFindings(planted(LoadByIdRuleFixtures.ReadsBeforeTheLookup.class), WITHOUT_THE_LOOKUP))
                .singleElement()
                .asString()
                .contains("ReadsBeforeTheLookup.planted(", READ_ROWS);
    }

    /** Codex's fixture: {@code if (condition) lookup(id); read(id);}. */
    @Test
    void aLookupOnOneBranchOnlyIsReported() {
        assertThat(callerFindings(planted(LoadByIdRuleFixtures.LooksUpOnOneBranchOnly.class), WITHOUT_THE_LOOKUP))
                .singleElement()
                .asString()
                .contains("LooksUpOnOneBranchOnly.planted(", READ_ROWS);
    }

    @Test
    void aBareIdReadHandedOnAsAMethodReferenceIsReported() {
        assertThat(callerFindings(planted(LoadByIdRuleFixtures.HandsTheReadOn.class), WITHOUT_THE_LOOKUP))
                .singleElement()
                .asString()
                .contains("HandsTheReadOn.planted(", FIND);
    }

    /**
     * Callers are compared by method, not by class; and a call made in a lambda counts for the method that holds it, so
     * the method that is not listed is reported under its own name both times.
     */
    @Test
    void aMethodThatIsNotListedIsReportedBesideAListedOneOfItsClass() {
        String owner = LoadByIdRuleFixtures.OneMethodListedAndOneNot.class.getName();
        Map<String, Reviewed> list = new HashMap<>(WITHOUT_THE_LOOKUP);
        list.put(INSERT_ROWS, Reviewed.bareId("for this case", owner + ".listed(java.util.UUID, java.util.UUID)"));
        JavaClasses planted = planted(LoadByIdRuleFixtures.OneMethodListedAndOneNot.class);

        assertThat(pinnedCalls(planted)).as("control: three calls").hasSize(3);
        assertThat(callerFindings(planted, list))
                .hasSize(2)
                .allSatisfy(finding -> assertThat(finding)
                        .startsWith(owner + ".notListed(java.util.UUID, java.util.List) calls " + INSERT_ROWS));
    }

    // ==== 3. The value: made by the lookup alone, kept by nobody ====

    @Test
    void onlyTheLookupMakesTheValueAndNobodyKeepsIt() {
        Constructor<?>[] constructors = FoundLoad.class.getDeclaredConstructors();
        assertThat(constructors).hasSize(1);
        assertThat(Modifier.isPrivate(constructors[0].getModifiers()))
                .as("its one constructor is private")
                .isTrue();
        assertThat(makersOfTheValue(PRODUCTION)).containsExactly(LOOKUP);
        assertThat(fieldsHolding(PRODUCTION, FoundLoad.class)).isEmpty();
    }

    @Test
    void aFieldThatKeepsTheValueIsReported() {
        assertThat(fieldsHolding(planted(LoadByIdRuleFixtures.KeepsAFoundLoad.class), FoundLoad.class))
                .singleElement()
                .asString()
                .contains("KeepsAFoundLoad.kept");
    }

    // ==== 4. The row inside the value: kept by nobody, answered by no handler ====

    /** Privacy review of unit S5-U4e, round 1, note 2. */
    @Test
    void noOtherFieldHoldsALoadsRowAndNoHandlerAnswersOne() {
        assertThat(fieldsHolding(PRODUCTION, BatchRow.class)).containsExactly(VALUE + ".row");
        assertThat(fieldsHolding(PRODUCTION, NewBatch.class)).isEmpty();
        assertThat(handlers(PRODUCTION))
                .as("control: the scan sees the import's handlers")
                .extracting(JavaMethod::getFullName)
                .contains(
                        ImportController.class.getName() + ".getImport(java.lang.String)",
                        ImportController.class.getName() + ".listImports(java.lang.String, java.lang.String)");
        assertThat(handlersAnsweringARow(PRODUCTION)).isEmpty();
    }

    @Test
    void aFieldThatKeepsALoadsRowIsReported() {
        assertThat(fieldsHolding(planted(LoadByIdRuleFixtures.KeepsALoadsRow.class), BatchRow.class))
                .singleElement()
                .asString()
                .contains("KeepsALoadsRow.kept");
        assertThat(fieldsHolding(planted(LoadByIdRuleFixtures.KeepsALoadsRow.class), NewBatch.class))
                .singleElement()
                .asString()
                .contains("KeepsALoadsRow.toInsert");
    }

    @Test
    void aHandlerThatAnswersALoadsRowIsReportedInEachForm() {
        String owner = LoadByIdRuleFixtures.AnswersALoadsRow.class.getName();

        assertThat(handlersAnsweringARow(planted(LoadByIdRuleFixtures.AnswersALoadsRow.class)))
                .containsExactlyInAnyOrder(
                        owner + ".directly()",
                        owner + ".inATypeArgument()",
                        owner + ".inARecord()",
                        owner + ".theValueItself()",
                        owner + ".aLoadToInsert()");
    }

    // ==== The rules ====

    /** A call or a method reference of {@code method} ({@link #key}) in the code unit {@code caller} (its full name). */
    record Call(String caller, String method) {}

    /** Rule 1 (a) and (b), over the methods of {@code sql} that are not private. */
    private static List<String> methodFindings(JavaClasses sql) {
        List<String> findings = new ArrayList<>();
        for (JavaClass owner : sql) {
            for (JavaMethod method : owner.getMethods()) {
                if (method.getModifiers().contains(JavaModifier.PRIVATE)
                        || WITHOUT_THE_LOOKUP.containsKey(key(method))) {
                    continue;
                }
                if (!names(method.getRawParameterTypes()).contains(VALUE)) {
                    findings.add(key(method) + " takes no FoundLoad and is not on the list");
                } else if (takesAnIdBesideTheValue(method)) {
                    findings.add(key(method) + " takes a FoundLoad and also an id, and is not on the list");
                }
            }
        }
        return findings;
    }

    /** Read by reflection: ArchUnit's raw parameter types show neither a type argument nor a record's components. */
    private static boolean takesAnIdBesideTheValue(JavaMethod method) {
        return Arrays.stream(method.reflect().getGenericParameterTypes())
                .filter(type -> type != FoundLoad.class)
                .anyMatch(type -> holds(type, UUID.class, new HashSet<>()));
    }

    /** Whether {@code type} is {@code held}, or holds it in a type argument, an array or a record's component. */
    private static boolean holds(Type type, Class<?> held, Set<Type> seen) {
        if (!seen.add(type)) {
            return false;
        }
        return switch (type) {
            case Class<?> plain ->
                plain == held
                        || (plain.isArray() && holds(plain.getComponentType(), held, seen))
                        || (plain.isRecord()
                                && Arrays.stream(plain.getRecordComponents())
                                        .map(RecordComponent::getGenericType)
                                        .anyMatch(component -> holds(component, held, seen)));
            case ParameterizedType generic ->
                holds(generic.getRawType(), held, seen)
                        || Arrays.stream(generic.getActualTypeArguments())
                                .anyMatch(argument -> holds(argument, held, seen));
            case GenericArrayType array -> holds(array.getGenericComponentType(), held, seen);
            case WildcardType wildcard ->
                Arrays.stream(wildcard.getUpperBounds()).anyMatch(bound -> holds(bound, held, seen))
                        || Arrays.stream(wildcard.getLowerBounds()).anyMatch(bound -> holds(bound, held, seen));
            case TypeVariable<?> variable ->
                Arrays.stream(variable.getBounds()).anyMatch(bound -> holds(bound, held, seen));
            default -> true;
        };
    }

    /** Rule 1 (c): every call of the results module's import door from {@code imports} that is not on the list. */
    private static List<String> resultsFindings(JavaClasses imports) {
        return calls(imports, Set.of(RESULTS)).stream()
                .filter(call -> !WITHOUT_THE_LOOKUP.containsKey(call.method()))
                .map(call -> call.caller() + " calls " + call.method() + ", which is not on the list")
                .toList();
    }

    /** Rule 2: every call of a pinned method by a method its entry of {@code list} does not name. */
    private static List<String> callerFindings(JavaClasses classes, Map<String, Reviewed> list) {
        return pinnedCalls(classes).stream()
                .filter(call -> !list.get(call.method()).callers().contains(call.caller()))
                .map(call -> call.caller() + " calls " + call.method() + ", and the list does not name it")
                .toList();
    }

    /** Every call in {@code classes} of a listed method whose callers are named; the same call twice counts twice. */
    private static List<Call> pinnedCalls(JavaClasses classes) {
        return calls(classes, Set.of(BATCHES, ROWS, SYNTHETIC, RESULTS)).stream()
                .filter(call -> {
                    Reviewed reviewed = WITHOUT_THE_LOOKUP.get(call.method());
                    return reviewed != null && reviewed.callers() != null;
                })
                .toList();
    }

    /**
     * The calls and method references in {@code classes} of the methods of {@code owners}, also through a subtype. The
     * caller is the code unit ArchUnit gives: for a lambda's body, the method that holds the lambda.
     */
    private static List<Call> calls(JavaClasses classes, Set<String> owners) {
        List<Call> found = new ArrayList<>();
        for (JavaClass origin : classes) {
            List<JavaAccess<?>> accesses = new ArrayList<>(origin.getMethodCallsFromSelf());
            accesses.addAll(origin.getMethodReferencesFromSelf());
            for (JavaAccess<?> access : accesses) {
                for (String owner : owners) {
                    if (access.getTargetOwner().isAssignableTo(owner)
                            && access.getTarget() instanceof CodeUnitAccessTarget target) {
                        found.add(new Call(
                                access.getOrigin().getFullName(),
                                key(owner, target.getName(), names(target.getRawParameterTypes()))));
                    }
                }
            }
        }
        return found;
    }

    private static Set<String> makersOfTheValue(JavaClasses classes) {
        Set<String> makers = new TreeSet<>();
        for (JavaClass origin : classes) {
            List<JavaAccess<?>> accesses = new ArrayList<>(origin.getConstructorCallsFromSelf());
            accesses.addAll(origin.getConstructorReferencesFromSelf());
            for (JavaAccess<?> access : accesses) {
                if (access.getTargetOwner().getName().equals(VALUE)) {
                    makers.add(origin.getName());
                }
            }
        }
        return makers;
    }

    /** The fields, by full name, whose declared type, type arguments included, names {@code held}. */
    private static List<String> fieldsHolding(JavaClasses classes, Class<?> held) {
        List<String> found = new ArrayList<>();
        for (JavaClass owner : classes) {
            for (JavaField field : owner.getFields()) {
                if (field.getAllInvolvedRawTypes().stream()
                        .anyMatch(type -> type.getName().equals(held.getName()))) {
                    found.add(field.getFullName());
                }
            }
        }
        return found;
    }

    /** The web handlers: every method with a mapping annotation, and every method of a controller. */
    private static List<JavaMethod> handlers(JavaClasses classes) {
        return classes.stream()
                .flatMap(owner -> owner.getMethods().stream()
                        .filter(method -> method.isMetaAnnotatedWith(RequestMapping.class)
                                || owner.isMetaAnnotatedWith(Controller.class)))
                .toList();
    }

    /** Rule 4: the handlers, by full name, whose return type holds a load's row, a new load or the lookup's value. */
    private static List<String> handlersAnsweringARow(JavaClasses classes) {
        return handlers(classes).stream()
                .filter(method -> {
                    Type answered = method.reflect().getGenericReturnType();
                    return holds(answered, BatchRow.class, new HashSet<>())
                            || holds(answered, NewBatch.class, new HashSet<>())
                            || holds(answered, FoundLoad.class, new HashSet<>());
                })
                .map(JavaMethod::getFullName)
                .toList();
    }

    private static JavaClasses planted(Class<?> fixture) {
        return new ClassFileImporter().importClasses(fixture);
    }

    private static DescribedPredicate<JavaClass> named(String name) {
        return DescribedPredicate.describe(
                name, javaClass -> javaClass.getName().equals(name));
    }

    private static String key(JavaMethod method) {
        return key(method.getOwner().getName(), method.getName(), names(method.getRawParameterTypes()));
    }

    private static List<String> names(List<JavaClass> types) {
        return types.stream().map(JavaClass::getName).toList();
    }

    private static String key(String owner, String name, List<String> parameterTypes) {
        return owner + "#" + name + "(" + String.join(",", parameterTypes) + ")";
    }
}
