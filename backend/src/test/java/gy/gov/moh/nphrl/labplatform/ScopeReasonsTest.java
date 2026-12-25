package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every scope reason passes the log's identifier scrubber unchanged (plan D204). A scope's reason is logged when the
 * scope opens ({@code System scope opened: …} at INFO, {@code Department task scope opened: …} at DEBUG); the scrubber
 * of Amendment 13 replaces anything of the patient-code shape ({@code P} in either case, a hyphen, six letters or
 * digits, no word boundary needed) or the accession-number shape. {@code rollup-update} printed as
 * {@code rollu[patient code]}, so the rollup reasons became {@code rollups-…}.
 *
 * <p><b>How the reasons are enumerated.</b> They are not declared in one place: each class that opens a scope holds
 * its reason in a {@code static final String} whose name is {@code SCOPE_REASON}, ends in {@code _REASON}, or is
 * {@code REASON_PREFIX} (the job runner's {@code job-}, followed by a job's kind). So two checks together cover them:
 *
 * <ol>
 *   <li>every such constant of the main classes passes {@link IdentifierScrubber#scrub} unchanged;
 *   <li>every place in the main sources that opens a scope ({@code openSystemScope}, {@code runInSystemScope},
 *       {@code callInSystemScope}, {@code openDepartmentTaskScope}, {@code runInDepartmentTask},
 *       {@code callInDepartmentTask}; comments left out) passes as its REASON argument (the first argument of the
 *       system-scope methods, the second of the department-task ones) exactly one reference to such a constant
 *       ({@code SCOPE_REASON}, {@code SeedJdbc.SCOPE_REASON}), and nothing else: a literal, a concatenation
 *       ({@code SCOPE_REASON + value}) or a call fails here. The exceptions are named, each with its file and its exact
 *       argument ({@link #KNOWN_EXCEPTIONS}): the job runner's {@code REASON_PREFIX + job.kind()}, and the rollup
 *       builds' {@code full ? REBUILD_REASON : INIT_REASON}, whose two values are both constants of check 1. (Correction
 *       5, B5:) the name must end in {@code _REASON}, so a bare {@code REASON}, which check 1 does not enumerate,
 *       fails here.
 *   <li>(Correction 5, B7:) a name does not say which declaration the compiler binds it to: a local variable, a
 *       parameter or an instance field can shadow a constant, an unqualified name inside a nested class can resolve to
 *       a field inherited from a class outside the main sources, a static import can bring an outside constant in, and a
 *       qualified {@code Owner.X_REASON} can name an imported outside class whose simple name equals an enumerated
 *       owner's. So the main sources are parsed and attributed with the JDK's own compiler ({@link #resolveReasons}:
 *       {@code javax.tools} and {@code com.sun.source}, {@code -proc:none}, the test's class path, {@code analyze()}
 *       only, no class file written), and the reason argument of every opening call is looked at as the compiler sees
 *       it. Check 2's form check comes first and is applied to the argument's source text. Then every name in an
 *       accepted argument that has the form of a reason constant (the single constant; {@code REASON_PREFIX},
 *       {@code REBUILD_REASON} and {@code INIT_REASON} in the two named exceptions; the condition {@code full} and the
 *       call {@code job.kind()} are the documented exclusions) must resolve to a field that is: (1) declared by a type
 *       whose source file is in the main source tree; (2) {@code static} and {@code final} (an interface's constant is
 *       so implicitly), of type {@code String}, with a compile-time constant value; (3) not an enum constant; (4) one
 *       that check 1 enumerates, identified by its declaring type's binary name and its field name, never by a simple
 *       name alone. The value tested against the scrubber is the compiler's constant value, and it must equal the value
 *       check 1 read from the class. Every failed requirement is named, with the file, the line and what the name
 *       resolved to (its kind and declaring type), never a value. The same method runs over planted trees with a second
 *       root that stands for code outside the main sources.
 * </ol>
 *
 * <p>Not covered: a job's kind, which the job runner appends to {@code job-}; kinds are data of the job table, and no
 * production job handler exists yet. A kind of the patient-code shape would print scrubbed, nothing more.
 */
class ScopeReasonsTest {

    private static final String APPLICATION_PACKAGE = "gy.gov.moh.nphrl.labplatform";

    /** The methods of {@code AccessContextHolder} that open a scope with a reason. */
    static final Pattern OPENING_CALL = Pattern.compile(
            "\\b(openSystemScope|runInSystemScope|callInSystemScope|openDepartmentTaskScope|runInDepartmentTask"
                    + "|callInDepartmentTask)\\s*\\(");

    /**
     * Exactly one reference to a reason constant, optionally qualified by a class name. The part before
     * {@code _REASON} is mandatory (correction 5, B5): a bare {@code REASON} or {@code Foo.REASON} is refused, so every
     * name accepted here ends in {@code _REASON}, the form {@link #declaredReasons()} enumerates.
     */
    static final Pattern ONE_CONSTANT = Pattern.compile("(?:[A-Z][A-Za-z0-9_]*\\.)?[A-Z][A-Z0-9_]*_REASON");

    /** The reason arguments that are not one constant, each named by its file and its exact text. */
    static final Map<String, String> KNOWN_EXCEPTIONS = Map.of(
            "gy/gov/moh/nphrl/labplatform/jobs/internal/JobRunner.java",
            "REASON_PREFIX + job.kind()",
            "gy/gov/moh/nphrl/labplatform/analytics/internal/RollupBuilds.java",
            "full ? REBUILD_REASON : INIT_REASON");

    /** One place that opens a scope: the method and its arguments up to the work's lambda, split at top level. */
    record Call(String method, List<String> arguments) {

        /** The reason: the first argument of a system-scope method, the second of a department-task one. */
        String reason() {
            int index = method.contains("System") ? 0 : 1;
            return index < arguments.size() ? arguments.get(index) : "";
        }
    }

    @Test
    void everyDeclaredScopeReasonPassesTheScrubberUnchanged() throws Exception {
        Map<String, String> reasons = declaredReasons();

        // Not vacuous: the known reasons are found.
        assertThat(reasons)
                .containsEntry("analytics.internal.RollupUpdateListener#SCOPE_REASON", "rollups-update")
                .containsEntry("analytics.internal.RollupBuilds#REBUILD_REASON", "rollups-rebuild")
                .containsEntry("analytics.internal.RollupBuilds#NIGHTLY_REASON", "rollups-nightly")
                .containsEntry("analytics.internal.RollupBuilds#INIT_REASON", "rollups-init")
                .containsEntry("config.internal.ConfigLoader#SCOPE_REASON", "config-load")
                .containsEntry("jobs.internal.JobRunner#REASON_PREFIX", "job-")
                .hasSizeGreaterThanOrEqualTo(12);
        reasons.forEach((where, reason) ->
                assertThat(IdentifierScrubber.scrub(reason)).as(where).isEqualTo(reason));
    }

    @Test
    void everyPlaceThatOpensAScopeNamesADeclaredReason() throws IOException {
        List<String> calls = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        sourceCheck(calls, problems);

        assertThat(calls).as("places that open a scope (not vacuous)").hasSizeGreaterThanOrEqualTo(10);
        // Not vacuous: both named exceptions are in use where they are named.
        assertThat(calls)
                .contains(
                        "gy/gov/moh/nphrl/labplatform/jobs/internal/JobRunner.java: REASON_PREFIX + job.kind()",
                        "gy/gov/moh/nphrl/labplatform/analytics/internal/RollupBuilds.java: full ? REBUILD_REASON :"
                                + " INIT_REASON");
        assertThat(problems).isEmpty();
    }

    /** The cause, so the rename is not vacuous: the old reasons ARE eaten by the scrubber, the new ones are not. */
    @Test
    void theOldRollupReasonsHadThePatientCodeShape() {
        for (String old : List.of("rollup-update", "rollup-rebuild", "rollup-nightly")) {
            assertThat(IdentifierScrubber.scrub(old)).as(old).contains(IdentifierScrubber.PATIENT_CODE);
        }
        for (String renamed : List.of("rollups-update", "rollups-rebuild", "rollups-nightly", "rollups-init")) {
            assertThat(IdentifierScrubber.scrub(renamed)).as(renamed).isSameAs(renamed);
        }
    }

    /**
     * The source check, on a planted source: a literal reason, a concatenation and a call are caught; one constant,
     * qualified or not, passes; a named exception passes only in its own file; comments and string contents are
     * ignored; a bare {@code REASON}, qualified or not, is caught (correction 5, B5).
     */
    @Test
    void theSourceCheckCatchesALiteralAConcatenationAndACall() {
        String planted = """
                /** Opens {@code AccessContextHolder.runInSystemScope("in-a-comment", ...)}. */
                class Planted {
                    void a() { AccessContextHolder.runInSystemScope("literal-reason", () -> work()); }
                    void b() { AccessContextHolder.callInDepartmentTask(id, SCOPE_REASON, perms, () -> work()); }
                    void c() { AccessContextHolder.runInSystemScope(SCOPE_REASON + value, () -> work()); }
                    void d() { AccessContextHolder.callInDepartmentTask(id, reasonFor(event), perms, () -> work()); }
                    void e() { AccessContextHolder.callInSystemScope(SeedJdbc.SCOPE_REASON, () -> 1); }
                    void f() { AccessContextHolder.callInDepartmentTask(id, REASON_PREFIX + job.kind(), p, () -> 1); }
                    // AccessContextHolder.callInSystemScope("also-a-comment", () -> 1);
                    void g() { String s = "runInSystemScope(\\"in-a-string\\")"; }
                    void h() { AccessContextHolder.runInSystemScope(REASON, () -> work()); }
                    void i() { AccessContextHolder.callInDepartmentTask(id, Foo.REASON, perms, () -> work()); }
                }
                """;
        List<Call> calls = openingCalls(planted);

        assertThat(calls)
                .extracting(Call::reason)
                .containsExactly(
                        "\"\"",
                        "SCOPE_REASON",
                        "SCOPE_REASON + value",
                        "reasonFor(event)",
                        "SeedJdbc.SCOPE_REASON",
                        "REASON_PREFIX + job.kind()",
                        "REASON",
                        "Foo.REASON");
        assertThat(problemsOf("Planted.java", calls.get(0))).isNotEmpty();
        assertThat(problemsOf("Planted.java", calls.get(1))).isEmpty();
        assertThat(problemsOf("Planted.java", calls.get(2)))
                .as("a concatenation")
                .isNotEmpty();
        assertThat(problemsOf("Planted.java", calls.get(3))).as("a call").isNotEmpty();
        assertThat(problemsOf("Planted.java", calls.get(4))).isEmpty();
        assertThat(problemsOf("Planted.java", calls.get(5)))
                .as("the job runner's form outside its file")
                .isNotEmpty();
        assertThat(problemsOf("gy/gov/moh/nphrl/labplatform/jobs/internal/JobRunner.java", calls.get(5)))
                .as("the job runner's form in its file")
                .isEmpty();
        // Correction 5, B5: a bare REASON is not a name declaredReasons() enumerates.
        assertThat(problemsOf("Planted.java", calls.get(6))).as("a bare REASON").isNotEmpty();
        assertThat(problemsOf("Planted.java", calls.get(7)))
                .as("a qualified bare REASON")
                .isNotEmpty();
    }

    // ---- check 3 (correction 5, B7): what the compiler binds each reason name to ----

    /**
     * The main sources as the compiler resolves them: no attribution error; exactly the calls the source check finds;
     * every name resolves to a constant check 1 enumerates, under its declaring type.
     */
    @Test
    void everyReasonResolvesToAnEnumeratedConstantOfTheMainSources() throws IOException {
        Resolution resolution = RealTree.RESOLUTION;

        assertThat(resolution.compileErrors())
                .as("the main sources attribute without errors")
                .isEmpty();
        List<String> sourceCalls = new ArrayList<>();
        sourceCheck(sourceCalls, new ArrayList<>());
        assertThat(resolution.calls().stream()
                        .map(call -> call.file() + ": " + call.reason())
                        .toList())
                .as("the compiler finds exactly the calls the source check finds")
                .containsExactlyInAnyOrderElementsOf(sourceCalls);
        assertThat(resolution.problems()).isEmpty();
        // Not vacuous: names resolved to their declaring types, the named exceptions' constants included.
        List<String> resolvedTo = resolution.calls().stream()
                .flatMap(call -> call.resolvedTo().stream())
                .toList();
        assertThat(resolvedTo)
                .contains(
                        "field " + APPLICATION_PACKAGE + ".analytics.internal.RollupBuilds#REBUILD_REASON",
                        "field " + APPLICATION_PACKAGE + ".analytics.internal.RollupBuilds#INIT_REASON",
                        "field " + APPLICATION_PACKAGE + ".analytics.internal.RollupBuilds#NIGHTLY_REASON",
                        "field " + APPLICATION_PACKAGE + ".config.internal.ConfigLoader#SCOPE_REASON",
                        "field " + APPLICATION_PACKAGE + ".jobs.internal.JobRunner#REASON_PREFIX");
        assertThat(resolvedTo)
                .as("one name or more per call")
                .hasSizeGreaterThanOrEqualTo(resolution.calls().size());
    }

    /** The planted tree attributes without errors, and every planted call is found. */
    @Test
    void thePlantedTreeIsResolved() {
        assertThat(planted.compileErrors())
                .as("the planted sources attribute without errors")
                .isEmpty();
        assertThat(planted.calls())
                .extracting(ResolvedCall::file)
                .containsExactlyInAnyOrder(
                        "planted/ShadowLocal.java",
                        "planted/ShadowParameter.java",
                        "planted/InstanceField.java",
                        "planted/UsesEnum.java",
                        "planted/OuterWithSafe.java",
                        "planted/StaticImport.java",
                        "planted/other/ConflictingOwner.java",
                        "planted/UsesInterface.java",
                        "planted/NestedConstants.java",
                        "planted/NestedConstants.java");
        // Every refused case passes the form check: only the resolution refuses it.
        for (String file : REFUSED) {
            ResolvedCall call = plantedCall(file);
            assertThat(formProblems(file, call.method(), call.reason()))
                    .as("%s passes the form check", file)
                    .isEmpty();
        }
    }

    @Test
    void aShadowingLocalVariableIsRefused() {
        assertRefused(
                "planted/ShadowLocal.java", "SCOPE_REASON resolves to local variable SCOPE_REASON", "not a field");
    }

    @Test
    void aShadowingParameterIsRefused() {
        assertRefused("planted/ShadowParameter.java", "SCOPE_REASON resolves to parameter SCOPE_REASON", "not a field");
    }

    @Test
    void aShadowingInstanceFieldIsRefused() {
        assertRefused(
                "planted/InstanceField.java",
                "SCOPE_REASON resolves to field planted.InstanceField$Inner#SCOPE_REASON",
                "not static and final",
                "not enumerated by check 1 (planted.InstanceField$Inner#SCOPE_REASON)");
    }

    @Test
    void anEnumConstantIsRefused() {
        assertRefused(
                "planted/UsesEnum.java",
                "X_REASON resolves to enum constant planted.EnumReasons#X_REASON",
                "an enum constant");
    }

    /** A nested class that extends an outside base: the unqualified name binds to the INHERITED field. */
    @Test
    void anInheritedOutsideConstantIsRefusedThoughTheOuterClassDeclaresASafeOne() {
        assertRefused(
                "planted/OuterWithSafe.java",
                "SCOPE_REASON resolves to field outside.Base#SCOPE_REASON",
                "declared outside the main sources",
                "not enumerated by check 1 (outside.Base#SCOPE_REASON)");
    }

    @Test
    void aStaticallyImportedOutsideConstantIsRefused() {
        assertRefused(
                "planted/StaticImport.java",
                "SCOPE_REASON resolves to field outside.Constants#SCOPE_REASON",
                "declared outside the main sources",
                "not enumerated by check 1 (outside.Constants#SCOPE_REASON)");
    }

    /**
     * {@code Owner.SCOPE_REASON} where {@code Owner} is an imported outside class, and the main sources' own
     * {@code planted.Owner} has an enumerated {@code SCOPE_REASON}: the declaring type is compared by its binary name.
     */
    @Test
    void aQualifiedNameWhoseOwnerIsAnOutsideClassOfTheSameSimpleNameIsRefused() {
        assertThat(PLANTED_ENUMERATION).containsKey("planted.Owner#SCOPE_REASON");
        assertRefused(
                "planted/other/ConflictingOwner.java",
                "SCOPE_REASON resolves to field outside.Owner#SCOPE_REASON",
                "declared outside the main sources",
                "not enumerated by check 1 (outside.Owner#SCOPE_REASON)");
    }

    /** Control: an interface's {@code String} constant is implicitly static and final, and enumerated. */
    @Test
    void anInterfaceConstantIsAccepted() {
        ResolvedCall call = plantedCall("planted/UsesInterface.java");
        assertThat(call.problems()).isEmpty();
        assertThat(call.resolvedTo()).containsExactly("field planted.Reasons#INTERFACE_REASON");
    }

    /** Control: a nested class's constant beside its outer class's constant of the same name, each its own. */
    @Test
    void aNestedClassesConstantBesideItsOuterClassesIsAcceptedEachUnderItsOwnType() {
        List<ResolvedCall> calls = planted.calls().stream()
                .filter(call -> call.file().equals("planted/NestedConstants.java"))
                .toList();
        assertThat(calls)
                .hasSize(2)
                .allSatisfy(call -> assertThat(call.problems()).isEmpty());
        assertThat(calls.stream().flatMap(call -> call.resolvedTo().stream()).toList())
                .containsExactlyInAnyOrder(
                        "field planted.NestedConstants#SCOPE_REASON",
                        "field planted.NestedConstants$Inner#SCOPE_REASON");
    }

    private static void assertRefused(String file, String... parts) {
        ResolvedCall call = plantedCall(file);
        assertThat(call.problems()).as("%s is refused", file).hasSize(1);
        String problem = call.problems().getFirst();
        assertThat(problem).startsWith(file + ":");
        for (String part : parts) {
            assertThat(problem).as("%s names: %s", file, part).contains(part);
        }
    }

    private static ResolvedCall plantedCall(String file) {
        List<ResolvedCall> calls = planted.calls().stream()
                .filter(call -> call.file().equals(file))
                .toList();
        assertThat(calls).as("the call in %s", file).hasSize(1);
        return calls.getFirst();
    }

    /** The planted cases the resolution must refuse (each passes the form check). */
    static final List<String> REFUSED = List.of(
            "planted/ShadowLocal.java",
            "planted/ShadowParameter.java",
            "planted/InstanceField.java",
            "planted/UsesEnum.java",
            "planted/OuterWithSafe.java",
            "planted/StaticImport.java",
            "planted/other/ConflictingOwner.java");

    /**
     * The planted tree. {@code main/} stands for the main sources, {@code outside/} for code outside them (a library on
     * the class path). The six opening methods are the planted tree's own stand-ins ({@code planted.AccessContextHolder},
     * found by name as check 2 finds them), so the planted cases do not depend on the real methods' signatures; their
     * reason parameter is an {@code Object}, so that an enum constant can be planted where the real {@code String}
     * parameter would not compile. The rule never looks at the parameter's type. No value here has an identifier's
     * shape.
     */
    static final Map<String, String> PLANTED_SOURCES = Map.ofEntries(
            Map.entry("main/planted/AccessContextHolder.java", """
                    package planted;

                    import java.util.function.Supplier;

                    public final class AccessContextHolder {
                        public static AutoCloseable openSystemScope(Object reason) { return () -> {}; }
                        public static void runInSystemScope(Object reason, Runnable work) {}
                        public static <T> T callInSystemScope(Object reason, Supplier<T> work) { return null; }
                        public static AutoCloseable openDepartmentTaskScope(Object department, Object reason,
                                Object permissions) { return () -> {}; }
                        public static void runInDepartmentTask(Object department, Object reason, Object permissions,
                                Runnable work) {}
                        public static <T> T callInDepartmentTask(Object department, Object reason, Object permissions,
                                Supplier<T> work) { return null; }
                    }
                    """),
            Map.entry("main/planted/ShadowLocal.java", """
                    package planted;

                    class ShadowLocal {
                        static final String SCOPE_REASON = "safe-local";

                        void open() {
                            String SCOPE_REASON = "shadowing-local";
                            AccessContextHolder.runInSystemScope(SCOPE_REASON, () -> {});
                        }
                    }
                    """),
            Map.entry("main/planted/ShadowParameter.java", """
                    package planted;

                    class ShadowParameter {
                        static final String SCOPE_REASON = "safe-parameter";

                        void open(String SCOPE_REASON) {
                            AccessContextHolder.callInSystemScope(SCOPE_REASON, () -> 1);
                        }
                    }
                    """),
            Map.entry("main/planted/InstanceField.java", """
                    package planted;

                    class InstanceField {
                        static final String SCOPE_REASON = "safe-instance";

                        class Inner {
                            final String SCOPE_REASON = "instance-field";

                            void open() {
                                AccessContextHolder.runInDepartmentTask(null, SCOPE_REASON, null, () -> {});
                            }
                        }
                    }
                    """),
            Map.entry("main/planted/EnumReasons.java", """
                    package planted;

                    enum EnumReasons {
                        X_REASON
                    }
                    """),
            Map.entry("main/planted/UsesEnum.java", """
                    package planted;

                    class UsesEnum {
                        void open() throws Exception {
                            try (AutoCloseable scope = AccessContextHolder.openSystemScope(EnumReasons.X_REASON)) {
                                scope.hashCode();
                            }
                        }
                    }
                    """),
            Map.entry("main/planted/OuterWithSafe.java", """
                    package planted;

                    class OuterWithSafe {
                        static final String SCOPE_REASON = "outer-safe";

                        static class Nested extends outside.Base {
                            void open() {
                                AccessContextHolder.runInSystemScope(SCOPE_REASON, () -> {});
                            }
                        }
                    }
                    """),
            Map.entry("main/planted/StaticImport.java", """
                    package planted;

                    import static outside.Constants.SCOPE_REASON;

                    class StaticImport {
                        void open() {
                            AccessContextHolder.callInDepartmentTask(null, SCOPE_REASON, null, () -> 1);
                        }
                    }
                    """),
            Map.entry("main/planted/Owner.java", """
                    package planted;

                    public final class Owner {
                        public static final String SCOPE_REASON = "planted-owner";
                    }
                    """),
            Map.entry("main/planted/other/ConflictingOwner.java", """
                    package planted.other;

                    import outside.Owner;
                    import planted.AccessContextHolder;

                    class ConflictingOwner {
                        void open() {
                            AccessContextHolder.runInSystemScope(Owner.SCOPE_REASON, () -> {});
                        }
                    }
                    """),
            Map.entry("main/planted/Reasons.java", """
                    package planted;

                    interface Reasons {
                        String INTERFACE_REASON = "interface-reason";
                    }
                    """),
            Map.entry("main/planted/UsesInterface.java", """
                    package planted;

                    class UsesInterface {
                        void open() {
                            AccessContextHolder.callInSystemScope(Reasons.INTERFACE_REASON, () -> 1);
                        }
                    }
                    """),
            Map.entry("main/planted/NestedConstants.java", """
                    package planted;

                    class NestedConstants {
                        static final String SCOPE_REASON = "outer-reason";

                        void open() {
                            AccessContextHolder.runInSystemScope(SCOPE_REASON, () -> {});
                        }

                        static class Inner {
                            static final String SCOPE_REASON = "inner-reason";

                            void open() {
                                AccessContextHolder.runInSystemScope(SCOPE_REASON, () -> {});
                            }
                        }
                    }
                    """),
            Map.entry("outside/outside/Base.java", """
                    package outside;

                    public class Base {
                        public static final String SCOPE_REASON = "outside-base";
                    }
                    """),
            Map.entry("outside/outside/Constants.java", """
                    package outside;

                    public final class Constants {
                        public static final String SCOPE_REASON = "outside-static";
                    }
                    """),
            Map.entry("outside/outside/Owner.java", """
                    package outside;

                    public final class Owner {
                        public static final String SCOPE_REASON = "outside-owner";
                    }
                    """));

    /**
     * What check 1's rule ({@code static final String}, named {@code …_REASON} or {@code REASON_PREFIX}, declared by
     * a class of the main sources, keyed by the class's binary name) enumerates in the planted {@code main/} tree,
     * written out: the planted classes are not compiled into class files that check 1's reflection could read. The
     * enum constant is not a {@code String}, the instance field is not static, and nothing of {@code outside/} is a main
     * class, so none of them is here.
     */
    static final Map<String, String> PLANTED_ENUMERATION = Map.of(
            "planted.ShadowLocal#SCOPE_REASON", "safe-local",
            "planted.ShadowParameter#SCOPE_REASON", "safe-parameter",
            "planted.InstanceField#SCOPE_REASON", "safe-instance",
            "planted.OuterWithSafe#SCOPE_REASON", "outer-safe",
            "planted.Owner#SCOPE_REASON", "planted-owner",
            "planted.Reasons#INTERFACE_REASON", "interface-reason",
            "planted.NestedConstants#SCOPE_REASON", "outer-reason",
            "planted.NestedConstants$Inner#SCOPE_REASON", "inner-reason");

    @TempDir
    static Path plantedRoot;

    private static Resolution planted;

    /** Writes the planted tree once for the class and resolves it with the same method as the main sources. */
    @BeforeAll
    static void resolveThePlantedTree() throws IOException {
        for (Map.Entry<String, String> source : PLANTED_SOURCES.entrySet()) {
            Path file = plantedRoot.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue(), StandardCharsets.UTF_8);
        }
        Path output = Files.createDirectories(plantedRoot.resolve("no-class-files"));
        planted = resolveReasons(
                plantedRoot.resolve("main"),
                List.of(plantedRoot.resolve("outside")),
                System.getProperty("java.class.path"),
                output,
                PLANTED_ENUMERATION);
    }

    /**
     * Every {@code static final String} reason constant of the main classes, by {@code class#field} with the class's
     * binary name relative to the application's package.
     */
    static Map<String, String> declaredReasons() throws IllegalAccessException {
        Map<String, String> relative = new TreeMap<>();
        enumeratedReasons()
                .forEach((key, value) -> relative.put(key.substring(APPLICATION_PACKAGE.length() + 1), value));
        return relative;
    }

    /**
     * Check 1's enumeration: every {@code static final String} reason constant of the main classes, by its declaring
     * type's binary name ({@code Class.getName()}, so a nested class is {@code Outer$Inner}), {@code #}, and its field
     * name. Each class is enumerated with its own declared fields, so an interface's constants and a nested class's are
     * enumerated under their own declaring type (correction 5, B7, compares the compiler's resolution against these
     * keys).
     */
    static Map<String, String> enumeratedReasons() throws IllegalAccessException {
        Map<String, String> reasons = new TreeMap<>();
        for (JavaClass javaClass : new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(APPLICATION_PACKAGE)) {
            if (javaClass.getSimpleName().equals("package-info")) {
                continue;
            }
            Class<?> type = javaClass.reflect();
            for (Field field : type.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                String name = field.getName();
                if (Modifier.isStatic(modifiers)
                        && Modifier.isFinal(modifiers)
                        && field.getType() == String.class
                        && (name.endsWith("_REASON") || name.equals("REASON_PREFIX"))) {
                    field.setAccessible(true);
                    reasons.put(type.getName() + "#" + name, (String) field.get(null));
                }
            }
        }
        return reasons;
    }

    /** Check 2 over the main sources: each opening call as {@code file: reason}, and the form problems found. */
    static void sourceCheck(List<String> calls, List<String> problems) throws IOException {
        Path java = NoAiServiceInMvpTest.moduleDirectory().resolve("src/main/java");
        List<Path> sources;
        try (Stream<Path> files = Files.walk(java)) {
            sources = files.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.getFileName().toString().equals("AccessContextHolder.java"))
                    .toList();
        }
        for (Path source : sources) {
            String where = java.relativize(source).toString().replace('\\', '/');
            for (Call call : openingCalls(Files.readString(source, StandardCharsets.UTF_8))) {
                calls.add(where + ": " + call.reason());
                problems.addAll(problemsOf(where, call));
            }
        }
    }

    /**
     * Each call that opens a scope in {@code source} (comments removed, the content of literals removed and their
     * quotes kept): its method and its arguments up to the work's lambda ({@code ->}) or the end of the statement,
     * split at the commas outside parentheses, each with its whitespace collapsed.
     */
    static List<Call> openingCalls(String source) {
        String code = withoutComments(source);
        List<Call> calls = new ArrayList<>();
        Matcher call = OPENING_CALL.matcher(code);
        while (call.find()) {
            int from = call.end();
            int lambda = code.indexOf("->", from);
            int statement = code.indexOf(';', from);
            int to = lambda < 0 ? statement : statement < 0 ? lambda : Math.min(lambda, statement);
            calls.add(new Call(call.group(1), split(code.substring(from, to < 0 ? code.length() : to))));
        }
        return calls;
    }

    /** {@code text} split at the commas that stand outside parentheses, brackets and braces. */
    private static List<String> split(String text) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(text.substring(start, i).strip().replaceAll("\\s+", " "));
                start = i + 1;
            }
        }
        parts.add(text.substring(start).strip().replaceAll("\\s+", " "));
        return parts;
    }

    /** Empty when the call's reason is one constant, or the exception named for {@code where}. */
    static List<String> problemsOf(String where, Call call) {
        return formProblems(where, call.method(), call.reason());
    }

    /**
     * Check 2's form check on one reason's text (comments and literal contents removed, whitespace collapsed): empty
     * when it is one constant, or the exception named for {@code where}. Used by the source check and, as its first
     * check, by the compiler's resolution (correction 5, B7).
     */
    static List<String> formProblems(String where, String method, String reason) {
        if (ONE_CONSTANT.matcher(reason).matches()) {
            return List.of();
        }
        String exception = KNOWN_EXCEPTIONS.entrySet().stream()
                .filter(entry -> where.endsWith(entry.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
        if (reason.equals(exception)) {
            return List.of();
        }
        return List.of(where + ": " + method + " opened with a reason that is not exactly one ...REASON" + " constant: "
                + reason);
    }

    /**
     * {@code source} without its comments and without the content of its string and character literals and text
     * blocks (their quotes stay), so that neither a comment nor a literal's text is taken for a call.
     */
    static String withoutComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (source.startsWith("//", i)) {
                while (i < n && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                out.append(' ');
            } else if (source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                out.append('"');
                i = end < 0 ? n : end + 3;
                out.append('"');
            } else if (c == '"' || c == '\'') {
                out.append(c);
                i++;
                while (i < n && source.charAt(i) != c) {
                    i += source.charAt(i) == '\\' ? 2 : 1;
                }
                out.append(c);
                i++;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    // ---- the resolution (correction 5, B7) ----

    /** The six opening methods, by name, as {@link #OPENING_CALL} finds them. */
    static final Set<String> OPENING_METHODS = Set.of(
            "openSystemScope",
            "runInSystemScope",
            "callInSystemScope",
            "openDepartmentTaskScope",
            "runInDepartmentTask",
            "callInDepartmentTask");

    /** A name of the reason-constant form: what check 1 enumerates by name. */
    static final Pattern CONSTANT_NAME = Pattern.compile("[A-Z][A-Z0-9_]*_REASON|REASON_PREFIX");

    /**
     * One opening call as the compiler sees it: its file (relative to the main root), line, method, the reason's
     * source text (as check 2 normalises it), what each reason-constant name in it resolved to, and the problems.
     */
    record ResolvedCall(
            String file, long line, String method, String reason, List<String> resolvedTo, List<String> problems) {}

    /** The attribution errors of a resolution, and its calls. */
    record Resolution(List<String> compileErrors, List<ResolvedCall> calls) {

        List<String> problems() {
            return calls.stream().flatMap(call -> call.problems().stream()).toList();
        }
    }

    /** The main sources, resolved once for this class (about 420 files: a few seconds). */
    private static final class RealTree {

        static final Resolution RESOLUTION = resolveRealTree();

        private static Resolution resolveRealTree() {
            try {
                Path output = Files.createTempDirectory("scope-reasons-no-class-files");
                try {
                    return resolveReasons(
                            NoAiServiceInMvpTest.moduleDirectory().resolve("src/main/java"),
                            List.of(),
                            System.getProperty("java.class.path"),
                            output,
                            enumeratedReasons());
                } finally {
                    try (Stream<Path> left = Files.walk(output)) {
                        for (Path path : left.sorted(Comparator.reverseOrder()).toList()) {
                            Files.deleteIfExists(path);
                        }
                    }
                }
            } catch (IOException | IllegalAccessException e) {
                throw new IllegalStateException("the main sources could not be resolved", e);
            }
        }
    }

    /**
     * Parses and attributes every {@code .java} file under {@code mainRoot} and {@code otherRoots} with the JDK's
     * compiler ({@code -proc:none}, {@code classPath}, {@code analyze()} only; {@code classOutput} is named so that
     * nothing could ever be written beside the sources, and nothing is written), then looks at every call of the six
     * opening methods in the files under {@code mainRoot} other than {@code AccessContextHolder.java} (check 2's
     * exclusion). For each: check 2's form check on the reason's source text first; then every reason-constant name in
     * it is resolved to its declaration and must meet B7's four requirements against {@code enumerated} (check 1's keys:
     * binary name of the declaring type, {@code #}, field name).
     */
    static Resolution resolveReasons(
            Path mainRoot, List<Path> otherRoots, String classPath, Path classOutput, Map<String, String> enumerated)
            throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("the JDK's compiler (the tests run on a JDK)").isNotNull();
        Path main = mainRoot.toAbsolutePath().normalize();
        List<Path> files = new ArrayList<>(javaFiles(main));
        for (Path other : otherRoots) {
            files.addAll(javaFiles(other.toAbsolutePath().normalize()));
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        List<String> options = List.of(
                "-proc:none",
                "-encoding",
                "UTF-8",
                "-nowarn",
                "-Xlint:none",
                "-classpath",
                classPath,
                "-d",
                classOutput.toAbsolutePath().toString());
        try (StandardJavaFileManager fileManager =
                compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(
                    new StringWriter(),
                    fileManager,
                    diagnostics,
                    options,
                    null,
                    fileManager.getJavaFileObjectsFromPaths(files));
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();
            List<String> errors = diagnostics.getDiagnostics().stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)
                    .map(diagnostic -> (diagnostic.getSource() == null
                                    ? "?"
                                    : diagnostic.getSource().getName()) + ":" + diagnostic.getLineNumber() + ": "
                            + diagnostic.getMessage(Locale.ROOT))
                    .toList();
            ReasonResolver resolver =
                    new ReasonResolver(main, Trees.instance(task), task.getElements(), task.getTypes(), enumerated);
            List<ResolvedCall> calls = new ArrayList<>();
            for (CompilationUnitTree unit : units) {
                Path file =
                        Path.of(unit.getSourceFile().toUri()).toAbsolutePath().normalize();
                if (!file.startsWith(main) || file.getFileName().toString().equals("AccessContextHolder.java")) {
                    continue;
                }
                calls.addAll(
                        resolver.callsIn(unit, main.relativize(file).toString().replace('\\', '/')));
            }
            return new Resolution(errors, calls);
        }
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(path -> path.toString().endsWith(".java")).toList();
        }
    }

    /** Resolves the reason arguments of one compilation's opening calls. */
    private static final class ReasonResolver {

        private final Path mainRoot;
        private final Trees trees;
        private final Elements elements;
        private final Types types;
        private final Map<String, String> enumerated;
        private final TypeMirror string;

        ReasonResolver(Path mainRoot, Trees trees, Elements elements, Types types, Map<String, String> enumerated) {
            this.mainRoot = mainRoot;
            this.trees = trees;
            this.elements = elements;
            this.types = types;
            this.enumerated = enumerated;
            this.string = elements.getTypeElement("java.lang.String").asType();
        }

        List<ResolvedCall> callsIn(CompilationUnitTree unit, String where) throws IOException {
            CharSequence source = unit.getSourceFile().getCharContent(true);
            List<ResolvedCall> calls = new ArrayList<>();
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                    String method = methodName(node.getMethodSelect());
                    if (method != null && OPENING_METHODS.contains(method)) {
                        calls.add(resolve(unit, where, source, getCurrentPath(), node, method));
                    }
                    return super.visitMethodInvocation(node, unused);
                }
            }.scan(new TreePath(unit), null);
            return calls;
        }

        private static String methodName(ExpressionTree select) {
            if (select instanceof IdentifierTree identifier) {
                return identifier.getName().toString();
            }
            if (select instanceof MemberSelectTree member) {
                return member.getIdentifier().toString();
            }
            return null;
        }

        private ResolvedCall resolve(
                CompilationUnitTree unit,
                String where,
                CharSequence source,
                TreePath callPath,
                MethodInvocationTree node,
                String method) {
            SourcePositions positions = trees.getSourcePositions();
            long line = unit.getLineMap().getLineNumber(positions.getStartPosition(unit, node));
            int index = method.contains("System") ? 0 : 1;
            List<? extends ExpressionTree> arguments = node.getArguments();
            if (index >= arguments.size()) {
                return new ResolvedCall(
                        where,
                        line,
                        method,
                        "",
                        List.of(),
                        List.of(where + ":" + line + ": " + method + " has no reason argument"));
            }
            ExpressionTree argument = arguments.get(index);
            String reason = withoutComments(source.subSequence((int) positions.getStartPosition(unit, argument), (int)
                                    positions.getEndPosition(unit, argument))
                            .toString())
                    .strip()
                    .replaceAll("\\s+", " ");
            // B5's form check stays the first check.
            List<String> form = formProblems(where, method, reason);
            if (!form.isEmpty()) {
                return new ResolvedCall(where, line, method, reason, List.of(), form);
            }
            String at = where + ":" + line + ": " + method + "'s reason " + reason + ": ";
            List<String> resolvedTo = new ArrayList<>();
            List<String> problems = new ArrayList<>();
            new TreePathScanner<Void, Void>() {
                @Override
                public Void visitIdentifier(IdentifierTree identifier, Void unused) {
                    check(identifier.getName().toString());
                    return null;
                }

                @Override
                public Void visitMemberSelect(MemberSelectTree member, Void unused) {
                    if (CONSTANT_NAME.matcher(member.getIdentifier().toString()).matches()) {
                        check(member.getIdentifier().toString()); // the qualifier is the owner, not a reason
                        return null;
                    }
                    return super.visitMemberSelect(member, unused);
                }

                @Override
                public Void visitMethodInvocation(MethodInvocationTree invocation, Void unused) {
                    // job.kind() in the job runner's named exception: the documented exclusion. Only its arguments
                    // (none today) are looked at, never the method it calls.
                    return scan(invocation.getArguments(), unused);
                }

                /** The condition {@code full} and every other name not of the constant form are not reasons. */
                private void check(String name) {
                    if (!CONSTANT_NAME.matcher(name).matches()) {
                        return;
                    }
                    Element element = trees.getElement(getCurrentPath());
                    String resolved = describe(element);
                    resolvedTo.add(resolved);
                    List<String> failures = failures(element);
                    if (!failures.isEmpty()) {
                        problems.add(at + name + " resolves to " + resolved + ": " + String.join("; ", failures));
                    }
                }
            }.scan(new TreePath(callPath, argument), null);
            if (resolvedTo.isEmpty()) {
                problems.add(at + "no name of a reason constant in it");
            }
            return new ResolvedCall(where, line, method, reason, resolvedTo, problems);
        }

        /** Kind and declaring type, never a value: {@code field a.b.Owner$Inner#X_REASON}, {@code parameter X}. */
        private String describe(Element element) {
            if (element == null) {
                return "nothing the compiler resolved";
            }
            String name = element.getSimpleName().toString();
            return switch (element.getKind()) {
                case FIELD -> "field " + key(element);
                case ENUM_CONSTANT -> "enum constant " + key(element);
                case LOCAL_VARIABLE -> "local variable " + name;
                case PARAMETER -> "parameter " + name;
                default -> element.getKind().toString().toLowerCase(Locale.ROOT).replace('_', ' ') + " " + name;
            };
        }

        /** Check 1's key for a field: its declaring type's binary name, {@code #}, its name. */
        private String key(Element field) {
            return elements.getBinaryName((TypeElement) field.getEnclosingElement()) + "#" + field.getSimpleName();
        }

        /** B7's four requirements; every one that fails is named. */
        private List<String> failures(Element element) {
            if (element == null) {
                return List.of("not resolved");
            }
            if (element.getKind() == ElementKind.ENUM_CONSTANT) {
                return List.of("an enum constant, not a String constant");
            }
            if (element.getKind() != ElementKind.FIELD) {
                return List.of("not a field");
            }
            VariableElement field = (VariableElement) element;
            List<String> failures = new ArrayList<>();
            if (!declaredInTheMainSources((TypeElement) field.getEnclosingElement())) {
                failures.add("declared outside the main sources");
            }
            if (!field.getModifiers()
                    .containsAll(Set.of(
                            javax.lang.model.element.Modifier.STATIC, javax.lang.model.element.Modifier.FINAL))) {
                failures.add("not static and final");
            }
            if (!types.isSameType(field.asType(), string)) {
                failures.add("not of type String");
            }
            String value = field.getConstantValue() instanceof String text ? text : null;
            if (value == null) {
                failures.add("not a compile-time constant");
            }
            String key = key(field);
            String read = enumerated.get(key);
            if (read == null) {
                failures.add("not enumerated by check 1 (" + key + ")");
            } else if (value != null && !value.equals(read)) {
                failures.add("its value is not the one check 1 read from the class");
            }
            if (value != null && !IdentifierScrubber.scrub(value).equals(value)) {
                failures.add("its value is changed by the identifier scrubber");
            }
            return failures;
        }

        /** True if the type's source file, as this compilation read it, is under the main root. */
        private boolean declaredInTheMainSources(TypeElement type) {
            TreePath path = trees.getPath(type);
            if (path == null) {
                return false; // from the class path: no source in this compilation
            }
            Path file = Path.of(path.getCompilationUnit().getSourceFile().toUri())
                    .toAbsolutePath()
                    .normalize();
            return file.startsWith(mainRoot);
        }
    }
}
