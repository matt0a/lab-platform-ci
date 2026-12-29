package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Group;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import gy.gov.moh.nphrl.labplatform.testsupport.JavaSourceLexer;
import gy.gov.moh.nphrl.labplatform.testsupport.JavaSourceLexer.Lexed;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The marker guard (Amendment 14, correction 2, step M2.6g), over {@link SyntheticMarkers} and the test tree.
 *
 * <p><b>Purpose (as Amendment 14, correction 2, states it).</b> It stops ACCIDENTS in test code that we write: the
 * accidents that produced a false-green absence on 14 December 2026, a marker whose letters happen to match an
 * identifier's shape, a marker that reaches a child's command line, a marker lengthened at its point of use. It is
 * NOT a defence against someone who wants to get round it: reflection, a text built from numbers ({@code (char) 90}),
 * a value carried through a field or a local and composed later, a helper method of one's own that composes. That is
 * a matter for code review. The second line is at run time, at every use: {@link SyntheticMarkers.Marker#boundaryText()}
 * checks the group contract, every helper of {@link MarkerAssertions} checks it first, and
 * {@code Marker.toString()} throws. The tests of this class are to be judged by that purpose: each rule is an aid that
 * catches an accident early, and its fixtures show the accidents it catches and the uses it allows. Since round 2 of
 * the code review of M2-U2a, L3 is an allow-list, so a use that nobody has listed is refused rather than missed.
 *
 * <ol>
 *   <li><b>Check 1, by reflection:</b> every registry constant meets its group contract; no two share a text; every
 *       plain and command-line text starts with {@value SyntheticMarkers#MARKER_PREFIX}.
 *   <li><b>Check 2, the registry's own source:</b> every constant's initialiser is one factory call with one complete
 *       string literal, or {@code sentence(…)} over constants; no {@code +}, no other call, no text block.
 *   <li><b>Check 3, the lexical rules</b> over every file under {@code src/test/java} (and, for L1, every text file
 *       under {@code src/test/resources}): L1 a literal holding {@value SyntheticMarkers#MARKER_PREFIX} outside the
 *       registry, decoded as Java decodes it (Unicode escapes with any number of {@code u}, octal and the other escape
 *       sequences, a text block's line continuation), or literals joined by {@code +} that do (Java folds them into one
 *       constant), and since round 2 the string literals of one statement joined whatever stands between them
 *       (parentheses, a cast, a conditional), a char literal that is an operand of {@code +} standing for any
 *       character, or a resource token of that prefix that is not a registry text; L2 {@code boundaryText()} outside
 *       the registry, this test and classes marked {@link MarkerBoundary}; L3, an ALLOW-LIST since round 2
 *       ({@link #accessorShape}): {@code boundaryText()} anywhere but as a whole argument of a listed call
 *       ({@link #SINKS}, in {@code ChildJvm} and {@code DataPathSeams} also their own short lists, or a carrier
 *       whose result is only thrown, assigned as an exception, returned or given on),
 *       a whole return value of a named method, or the receiver of a call whose result is not text, and the accessor
 *       as a method reference (the registry and this guard, the mechanism itself, are exempt as for L2); L4 a
 *       registry constant next to {@code +}, inside a composing call, followed by {@code .toString()}, also through
 *       parentheses and casts; L5 a Unicode escape outside a literal, or one inside a literal that ends or changes a
 *       token; L6 the fixture factory outside this test.
 *   <li><b>Check 4, the command line:</b> {@link ChildJvm} refuses a plain string holding a marker that is not a
 *       command-line one, and a marker of another group given as a command-line marker.
 * </ol>
 *
 * Fixture texts below are assembled at run time from pieces that contain neither the marker prefix nor the accessor's
 * name, so that this file passes the rules it tests.
 *
 * <p><b>What the lexical rules cannot see</b> (code review of M2-U2a, round 1, finding 3), and what still catches it.
 * The rules read tokens, not values, so a text built at run time escapes them: a {@code char[]} or a character
 * literal joined at run time ({@code new String(new char[] {'Z', 'Z', '-'})}; in a {@code +} chain a char literal
 * counts as any character, since round 2), {@code String.join}, {@code formatted} or a {@code StringBuilder} over literals that
 * do not each hold the prefix, or a constant split across two named constants. Such a text is not a registry marker,
 * so no helper takes it, and an absence written with it is plain AssertJ that a reviewer sees. Where a registry
 * marker itself is turned into text, the run-time line holds: {@code Marker.toString()} throws, so {@code +},
 * {@code String.valueOf(Object)}, {@code append(Object)}, {@code formatted} and {@code format} with a marker fail when
 * run; every helper checks the contract first, at the moment of use, also for an empty output. What neither line
 * catches is a text obtained through the accessor in a {@link MarkerBoundary} class and then changed by ordinary
 * string code: the helpers' absences search for the marker's own text, so a lengthened copy cannot hide the marker
 * from them, and a prefix that completes an identifier's shape with the marker's first letters makes the control's
 * survival check in {@link MarkerAssertions#holds} fail.
 */
class SyntheticMarkersTest {

    static final Path MODULE = Path.of("");
    static final String TEST_JAVA_ROOT = "src/test/java";
    static final String TEST_RESOURCES_ROOT = "src/test/resources";
    static final String REGISTRY_FILE = "gy/gov/moh/nphrl/labplatform/shared/logging/SyntheticMarkers.java";
    static final String GUARD_FILE = "gy/gov/moh/nphrl/labplatform/shared/logging/SyntheticMarkersTest.java";
    /**
     * The files with lists of their own (L3, {@link #FILE_SINKS} and {@link #FILE_CARRIERS}), by their full path from
     * the Java root, compared whole, not by their name (code review of M2-U2b).
     */
    static final String CHILD_JVM_FILE = "gy/gov/moh/nphrl/labplatform/shared/logging/ChildJvm.java";

    static final String DATA_PATH_SEAMS_FILE = "gy/gov/moh/nphrl/labplatform/DataPathSeams.java";

    static final String FIRST_LOGGING_CONFIGURATOR_TEST_FILE =
            "gy/gov/moh/nphrl/labplatform/shared/logging/FirstLoggingConfiguratorTest.java";

    static final String FAILED_CONFIG_LOAD_PROBE_FILE =
            "gy/gov/moh/nphrl/labplatformtest/first/FailedConfigLoadProbe.java";

    static final String MALFORMED_YAML_FILE = "gy/gov/moh/nphrl/labplatform/shared/logging/MalformedYaml.java";

    /** The accessor's name, assembled so that this file's own code does not hold it where L2 and L3 look. */
    static final String ACCESSOR = "boundary" + "Text";

    static final String FIXTURE_FACTORY = "forGuard" + "SelfTest";

    /** The calls through which a marker's text would be lengthened (L3). */
    static final Set<String> COMPOSING_CALLS = Set.of(
            "format",
            "formatted",
            "concat",
            "append",
            "insert",
            "join",
            "replace",
            "replaceAll",
            "replaceFirst",
            "repeat",
            "valueOf",
            "toString");

    /** The calls that would turn a registry constant into text (L4; {@code MessageFormat.format} is {@code format}). */
    static final Set<String> TEXT_CALLS =
            Set.of("valueOf", "toString", "format", "formatted", "concat", "append", "join");

    // ==== Check 1 ====

    @Test
    void everyRegistryConstantMeetsItsContractAndNoTwoShareAText() {
        Map<String, Marker> registered = SyntheticMarkers.registered();
        assertThat(registered.size()).as("the registry is read").isGreaterThan(40);
        assertThat(contractFindings(registered)).isEmpty();
    }

    /**
     * The registry's constants do not depend on which of its classes a JVM touches first. Each nested holder
     * ({@code IdentifierShaped}, {@code CommandLine}) is initialised first in a fresh class loader, and every constant
     * there must have the same text as here. Seen at M2.6g's gate: a holder touched first started the outer class's
     * initialisation, which read the holder's constants while they were still {@code null}, so a sentence held the
     * word "null" in place of a patient code and a control lost its value. No text is shown: only names.
     */
    @Test
    void theRegistryIsTheSameWhicheverHolderIsInitialisedFirst() throws Exception {
        Map<String, Marker> here = SyntheticMarkers.registered();
        URL[] roots = {
            SyntheticMarkers.class.getProtectionDomain().getCodeSource().getLocation(),
            IdentifierScrubber.class.getProtectionDomain().getCodeSource().getLocation()
        };
        for (Class<?> holder : List.of(SyntheticMarkers.IdentifierShaped.class, SyntheticMarkers.CommandLine.class)) {
            try (URLClassLoader fresh = new URLClassLoader(roots, ClassLoader.getPlatformClassLoader())) {
                Class.forName(holder.getName(), true, fresh);
                Class<?> registry = Class.forName(SyntheticMarkers.class.getName(), true, fresh);
                Map<?, ?> there = (Map<?, ?>) registry.getMethod("registered").invoke(null);
                assertThat(there.keySet())
                        .as("the names, %s first", holder.getSimpleName())
                        .isEqualTo(here.keySet());
                Method text =
                        Class.forName(Marker.class.getName(), false, fresh).getMethod(ACCESSOR);
                List<String> differing = new ArrayList<>();
                for (Map.Entry<String, Marker> entry : here.entrySet()) {
                    Object other = there.get(entry.getKey());
                    if (other == null || !SyntheticMarkers.matches(entry.getValue(), (String) text.invoke(other))) {
                        differing.add(entry.getKey());
                    }
                }
                assertThat(differing)
                        .as("constants whose text differs when %s is initialised first", holder.getSimpleName())
                        .isEmpty();
            }
        }
    }

    /**
     * Code review of M2-U2a, round 1, finding 2: every helper checks the marker FIRST, so an unsafe marker is refused
     * also when the output is empty (a check inside a stream's predicate never ran for an empty output). An unsafe plain
     * marker (it holds a patient code's shape) and an unsafe composed one (a fixed text completes a patient code with
     * the marker's first letters) through each helper.
     */
    @Test
    void everyHelperRefusesAnUnsafeMarkerAlsoForAnEmptyOutput() {
        Marker plain = SyntheticMarkers.forGuardSelfTest(Group.PLAIN, SyntheticMarkers.MARKER_PREFIX + "deep-marker");
        Marker composed = SyntheticMarkers.compose("P-1234", SyntheticMarkers.ENCODER_NOTE);
        for (Marker unsafe : List.of(plain, composed)) {
            List<ThrowingCallable> uses = List.of(
                    () -> MarkerAssertions.holds("", unsafe),
                    () -> MarkerAssertions.holdsReplaced("", unsafe),
                    () -> MarkerAssertions.lacks("", unsafe),
                    () -> MarkerAssertions.lacksFragments("", unsafe, 4),
                    () -> MarkerAssertions.linesWith("", unsafe),
                    () -> ChildJvm.tail("", 5, List.of(unsafe)));
            for (ThrowingCallable use : uses) {
                assertThatThrownBy(use).isInstanceOf(IllegalStateException.class);
            }
        }
        // The command-line factories read the marker's text without the accessor: they check the contract first too.
        Marker unsafeCommandLine =
                SyntheticMarkers.forGuardSelfTest(Group.COMMAND_LINE, SyntheticMarkers.MARKER_PREFIX + "deep-marker");
        assertThatThrownBy(() -> SyntheticMarkers.systemPropertyOption("zz.settings.probe", unsafeCommandLine))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SyntheticMarkers.commandLineArgument("zz.settings.argument", unsafeCommandLine))
                .isInstanceOf(IllegalStateException.class);
    }

    static List<String> contractFindings(Map<String, Marker> markers) {
        List<String> findings = new ArrayList<>();
        Set<String> texts = new HashSet<>();
        for (Map.Entry<String, Marker> entry : markers.entrySet()) {
            Marker marker = entry.getValue();
            try {
                if (!texts.add(marker.boundaryText())) {
                    findings.add(entry.getKey() + ": shares its text with another constant");
                }
                boolean prefixed = marker.boundaryText().startsWith(SyntheticMarkers.MARKER_PREFIX);
                if ((marker.group() == Group.PLAIN || marker.group() == Group.COMMAND_LINE) && !prefixed) {
                    findings.add(entry.getKey() + ": does not start with the marker prefix");
                }
            } catch (IllegalStateException contract) {
                findings.add(entry.getKey() + ": does not meet its group contract");
            }
        }
        return findings;
    }

    // ==== Check 2 ====

    private static final Pattern CONSTANT =
            Pattern.compile("public\\s+static\\s+final\\s+Marker\\s+(\\w+)\\s*=\\s*([^;]*);");
    private static final Pattern FACTORY_CALL =
            Pattern.compile("(?:plain|commandLine|identifierShaped)\\(\\s*\"#\\d+\"\\s*\\)");
    private static final Pattern SENTENCE_CALL =
            Pattern.compile("sentence\\(\\s*[A-Za-z_][\\w.]*(?:\\s*,\\s*[A-Za-z_][\\w.]*)*\\s*\\)");

    @Test
    void theRegistrysConstantsAreMadeFromOneCompleteLiteralOrASentence() {
        String source = read(MODULE.resolve(TEST_JAVA_ROOT).resolve(REGISTRY_FILE));
        assertThat(registryFindings(source)).isEmpty();
        Set<String> declared = declaredConstants(source);
        Set<String> registered = SyntheticMarkers.registered().keySet().stream()
                .map(name -> name.substring(name.lastIndexOf('.') + 1))
                .collect(Collectors.toSet());
        assertThat(declared).as("every registry constant is read by check 2").isEqualTo(registered);
    }

    static List<String> registryFindings(String source) {
        List<String> findings = new ArrayList<>();
        if (source.contains("\"\"\"")) {
            findings.add("the registry holds a text block");
        }
        Lexed lexed = JavaSourceLexer.lex(source);
        Matcher constant = CONSTANT.matcher(lexed.code());
        while (constant.find()) {
            String initialiser = constant.group(2).strip();
            if (!FACTORY_CALL.matcher(initialiser).matches()
                    && !SENTENCE_CALL.matcher(initialiser).matches()) {
                findings.add("line " + lineOf(lexed.code(), constant.start()) + ": " + constant.group(1)
                        + " is not one factory call with one complete literal, nor sentence(…) over constants");
            }
        }
        return findings;
    }

    static Set<String> declaredConstants(String source) {
        Set<String> names = new HashSet<>();
        Matcher constant = CONSTANT.matcher(JavaSourceLexer.lex(source).code());
        while (constant.find()) {
            names.add(constant.group(1));
        }
        return names;
    }

    // ==== Check 3 ====

    @Test
    void theTestTreeMeetsTheLexicalRules() {
        Path javaRoot = MODULE.resolve(TEST_JAVA_ROOT);
        Path resourcesRoot = MODULE.resolve(TEST_RESOURCES_ROOT);
        assertThat(javaRoot).as("the test sources").isDirectory();
        assertThat(resourcesRoot).as("the test resources").isDirectory();
        List<String> findings = new ArrayList<>();
        int javaFiles = 0;
        for (Path file : files(javaRoot)) {
            String relative = relative(javaRoot, file);
            if (relative.endsWith(".java")) {
                javaFiles++;
                findings.addAll(javaFindings(relative, read(file)));
            }
        }
        for (Path file : files(resourcesRoot)) {
            String text = readText(file);
            if (text != null) {
                findings.addAll(resourceFindings(relative(resourcesRoot, file), text));
            }
        }
        assertThat(javaFiles).as("the scan read the test sources").isGreaterThan(300);
        assertThat(findings).isEmpty();
    }

    /** The findings of rules L1 to L6 in one Java source of the test tree. */
    static List<String> javaFindings(String relative, String source) {
        List<String> findings = new ArrayList<>();
        boolean registry = relative.equals(REGISTRY_FILE);
        boolean guard = relative.equals(GUARD_FILE);
        for (String escape : JavaSourceLexer.unicodeEscapeFindings(source)) {
            findings.add(relative + " L5 " + escape);
        }
        Lexed lexed = JavaSourceLexer.lex(source);
        String code = lexed.code();
        if (!registry) {
            for (int i = 0; i < lexed.literals().size(); i++) {
                String decoded =
                        JavaSourceLexer.decodeJavaEscapes(lexed.literals().get(i));
                if (decoded.contains(SyntheticMarkers.MARKER_PREFIX)) {
                    int at = code.indexOf("\"#" + i + "\"");
                    findings.add(relative + " L1 line " + lineOf(code, Math.max(at, 0))
                            + ": a literal holding the marker prefix outside the registry");
                }
            }
            // Within one statement, the contents of consecutive literals are joined WHATEVER stands between them
            // (round 2 of the code review of M2-U2a, finding 2): Java folds "Z" + "Z-…" into one constant, also through
            // parentheses, a cast or a conditional, and a char literal (whose content the lexer does not keep) stands
            // for any one character. Unrelated literals of one statement are joined too, which may refuse a statement
            // that composes nothing; a statement is split at ';', '{' and '}'.
            int statementStart = 0;
            for (int end = 0; end <= code.length(); end++) {
                if (end < code.length() && ";{}".indexOf(code.charAt(end)) < 0) {
                    continue;
                }
                String statement = code.substring(statementStart, end);
                int from = statementStart;
                statementStart = end + 1;
                StringBuilder joined = new StringBuilder();
                Matcher literal = LITERAL_PLACEHOLDER.matcher(statement);
                int count = 0;
                while (literal.find()) {
                    if (literal.group(1) == null) {
                        // A char literal counts only as an operand of + (a char elsewhere, as in replace('.', '_'),
                        // composes no text).
                        if (besidePlus(statement, literal.start(), literal.end())) {
                            joined.append(ANY_CHARACTER);
                            count++;
                        }
                        continue;
                    }
                    count++;
                    joined.append(JavaSourceLexer.decodeJavaEscapes(
                            lexed.literals().get(Integer.parseInt(literal.group(1)))));
                }
                if (count > 1 && holdsThePrefix(joined)) {
                    findings.add(relative + " L1 line " + lineOf(code, from)
                            + ": literals of one statement that, joined, hold the marker prefix outside the registry");
                }
            }
        }
        if (!registry) {
            Matcher reference = Pattern.compile("::\\s*" + ACCESSOR + "\\b").matcher(code);
            while (reference.find()) {
                findings.add(relative + " L3 line " + lineOf(code, reference.start())
                        + ": the accessor as a method reference (its text leaves the point of use unchecked)");
            }
        }
        Matcher accessor = Pattern.compile("\\b" + ACCESSOR + "\\s*\\(\\s*\\)").matcher(code);
        while (accessor.find()) {
            int line = lineOf(code, accessor.start());
            if (!registry && !guard && !isBoundaryClass(relative, code)) {
                findings.add(relative + " L2 line " + line + ": the accessor outside a class marked @MarkerBoundary");
            }
            // The registry and this guard are the mechanism itself (as for L2); every other file is held to L3.
            String shape = registry || guard ? null : accessorShape(code, accessor.start(), accessor.end(), relative);
            if (shape != null) {
                findings.add(relative + " L3 line " + line + ": the accessor " + shape);
            }
        }
        for (int[] reference : constantReferences(code)) {
            String composing = composingUse(code, reference[0], reference[1], TEXT_CALLS, false);
            if (composing != null) {
                findings.add(
                        relative + " L4 line " + lineOf(code, reference[0]) + ": a registry constant " + composing);
            }
        }
        if (!registry && !guard) {
            Matcher factory = Pattern.compile("\\b" + FIXTURE_FACTORY + "\\b").matcher(code);
            while (factory.find()) {
                findings.add(relative + " L6 line " + lineOf(code, factory.start()) + ": the fixture factory");
            }
        }
        return findings;
    }

    /** One literal placeholder: a string's or text block's index captured, or a char literal (no group). */
    private static final Pattern LITERAL_PLACEHOLDER = Pattern.compile("\"#(\\d+)\"|'c'");

    /** What a char literal stands for in a folded chain: any one character. */
    private static final char ANY_CHARACTER = '\0';

    /** Whether a {@code +} stands right before or right after {@code [start, end)}, parentheses and spaces aside. */
    private static boolean besidePlus(String code, int start, int end) {
        int before = start - 1;
        while (before >= 0 && (Character.isWhitespace(code.charAt(before)) || code.charAt(before) == '(')) {
            before--;
        }
        int after = end;
        while (after < code.length() && (Character.isWhitespace(code.charAt(after)) || code.charAt(after) == ')')) {
            after++;
        }
        return (before >= 0 && code.charAt(before) == '+') || (after < code.length() && code.charAt(after) == '+');
    }

    /**
     * Whether {@code text} holds the marker prefix, {@link #ANY_CHARACTER} (a char literal) matching any character,
     * with at least one character of the match from a string literal: chars alone add up to a number, not a text
     * ({@code 'a' + 'b' + 'c'} is an {@code int}).
     */
    static boolean holdsThePrefix(CharSequence text) {
        String prefix = SyntheticMarkers.MARKER_PREFIX;
        for (int i = 0; i + prefix.length() <= text.length(); i++) {
            boolean match = true;
            boolean fromAString = false;
            for (int j = 0; j < prefix.length() && match; j++) {
                char c = text.charAt(i + j);
                match = c == ANY_CHARACTER || c == prefix.charAt(j);
                fromAString |= c != ANY_CHARACTER;
            }
            if (match && fromAString) {
                return true;
            }
        }
        return false;
    }

    /** A token of the marker prefix in a resource (written {@code Z{2}-} so that this file holds no prefix literal). */
    private static final Pattern RESOURCE_TOKEN = Pattern.compile("Z{2}-[A-Za-z0-9-]*");

    /** Rule L1 in a resource: a token of the marker prefix that is not the text of a registry constant. */
    static List<String> resourceFindings(String relative, String text) {
        Set<String> registered = new HashSet<>();
        for (Marker marker : SyntheticMarkers.registered().values()) {
            registered.add(marker.boundaryText());
        }
        List<String> findings = new ArrayList<>();
        Matcher token = RESOURCE_TOKEN.matcher(text);
        while (token.find()) {
            if (!registered.contains(token.group())) {
                findings.add(relative + " L1 line " + lineOf(text, token.start())
                        + ": a token of the marker prefix that is not a registry text");
            }
        }
        return findings;
    }

    /** Whether the file's top-level class carries {@code @MarkerBoundary} before its declaration. */
    static boolean isBoundaryClass(String relative, String code) {
        String simpleName = relative.substring(relative.lastIndexOf('/') + 1, relative.length() - ".java".length());
        Matcher declaration = Pattern.compile(
                        "\\b(?:class|interface|enum|record)\\s+" + Pattern.quote(simpleName) + "\\b")
                .matcher(code);
        Matcher annotation =
                Pattern.compile("@(?:[\\w.]+\\.)?MarkerBoundary\\b").matcher(code);
        return declaration.find() && annotation.find() && annotation.start() < declaration.start();
    }

    /**
     * Calls on the accessor's text whose result is not text (a number or a truth value): the accessor may be their
     * receiver wherever it stands (L3). Nothing that hands characters on ({@code toCharArray}, {@code charAt}).
     */
    static final Set<String> NON_TEXT_CALLS =
            Set.of("length", "isEmpty", "isBlank", "equals", "contains", "startsWith", "endsWith", "indexOf");

    /**
     * Calls that may take the accessor's text as a whole argument and whose result carries no text back (L3): the log
     * methods of SLF4J and {@code java.util.logging}, {@code println}, {@code contains}, and the dump probe's
     * {@code persist}. Taken from the test tree's real uses (round 2 of the code review of M2-U2a); a new callee is a
     * deliberate line here, with its reason.
     */
    static final Set<String> SINKS =
            Set.of("trace", "debug", "info", "warn", "error", "log", "fine", "finer", "println", "contains", "persist");

    /**
     * Calls that may take the accessor's text as a whole argument but whose result CARRIES it (L3): a list or a map
     * ({@code of}), a reflective constructor ({@code newInstance}), the dump probe's record and the status of the
     * configurator's test. Exception constructors ({@code new …Exception(…)}, {@code new …Error(…)}) are carriers too.
     * A carrier's result may only be thrown (an exception), assigned to a local (an exception), returned from a named
     * method, or given whole to a sink or another carrier; never used further.
     */
    static final Set<String> CARRIERS = Set.of("of", "newInstance", "DumpProbeRecord", "InfoStatus");

    /**
     * {@code DataPathSeams} (plan M2.6e1, Amendment 13 with its correction 6, review unit M2-U2b) binds the values as a
     * statement's parameter by design: the data path's cases and control sections show what the driver, Hibernate and
     * {@code JdbcClient} write about BOUND values (rows B1 to B4 and R1), so the text has to reach the statement. Each
     * call is a sink in that file only; its result is the statement, which sends the value to the database and hands
     * back nothing of it but the query's own result.
     */
    static final Set<String> DATA_PATH_SEAMS_SINKS = Set.of(
            // Hibernate's native query: the values bound as :v (rows B1, B2, B4 and R1).
            "setParameter",
            // JdbcClient's statement specification: the values bound as :v (rows B1 and B3).
            "param");

    /**
     * Sinks allowed in one file only, each for its reason (L3):
     *
     * <ul>
     *   <li>{@link ChildJvm} builds a child's command line from markers by design (Check 4): its list's {@code add};
     *   <li>{@code FirstLoggingConfiguratorTest} (step M2.6h) records, in the status manager of a context of its own,
     *       a status whose message and cause are markers, to show that a failed first configuration clears it: the
     *       status manager's {@code add}. The status is read back only through {@link MarkerAssertions}.
     *   <li>{@code FailedConfigLoadProbe} (step M2.6l) gives a bare {@code SpringApplication} a configuration name that
     *       holds a marker, so that Spring Boot's own refusal of the name quotes it: {@code run}. The argument is a
     *       composed registry marker (checked against the scrubber at that use); the start fails before any file is
     *       loaded, and only the child's output is searched, through {@link MarkerAssertions}.
     *   <li>{@link MalformedYaml} (step M2.6q) writes a malformed configuration file, composed from registry markers, into
     *       a test's own folder (a {@code @TempDir}, or a child's working directory): {@code Files.writeString}. No such
     *       file is kept in the repository, because {@code CommittedSecretsScanTest} must be able to read every
     *       configuration file there. The file is read back only by SnakeYAML or by a child's configuration loader,
     *       and what they print or throw is searched through {@link MarkerAssertions}.
     *   <li>{@code DataPathSeams} binds values as a statement's parameters: {@link #DATA_PATH_SEAMS_SINKS}.
     * </ul>
     *
     * Keyed by the file's full path from the Java root and compared whole, so that a file of the same name elsewhere
     * gets nothing.
     */
    static final Map<String, Set<String>> FILE_SINKS = Map.of(
            CHILD_JVM_FILE, Set.of("add"),
            FIRST_LOGGING_CONFIGURATOR_TEST_FILE, Set.of("add"),
            FAILED_CONFIG_LOAD_PROBE_FILE, Set.of("run"),
            MALFORMED_YAML_FILE, Set.of("writeString"),
            DATA_PATH_SEAMS_FILE, DATA_PATH_SEAMS_SINKS);

    /**
     * Carriers allowed in one file only, keyed as {@link #FILE_SINKS}: {@link ChildJvm}'s {@code quoted}, which quotes a
     * command-line argument.
     */
    static final Map<String, Set<String>> FILE_CARRIERS = Map.of(CHILD_JVM_FILE, Set.of("quoted"));

    /** A call on an expression: {@code .name(}, the name captured. */
    private static final Pattern CALL_ON = Pattern.compile("\\.\\s*(\\w+)\\s*\\(");

    /**
     * L3, an ALLOW-LIST (rounds 1 and 2 of the code review of M2-U2a, finding 3 and finding 2): the accessor is allowed
     * in these shapes only, and refused in every other. The finding's text, or null for an allowed use.
     *
     * <ol>
     *   <li>its complete expression (the receiver with its whole chain of calls, array accesses and type arguments,
     *       {@link #expressionStart}) is a WHOLE argument of a call on {@link #SINKS}, or of a carrier
     *       ({@link #CARRIERS}, an exception constructor) whose own result is then used only as {@link #carrierResult}
     *       allows;
     *   <li>it is a WHOLE return value of a NAMED method: not inside a lambda's body, not inside an anonymous class;
     *   <li>it is the receiver of a call whose result is not text ({@link #NON_TEXT_CALLS}), wherever it stands.
     * </ol>
     *
     * A {@code substring(…)} right after the accessor is part of the expression (a cut piece, for a test that splits
     * a value), and the same shapes then apply to the cut piece. A method DECLARED with the accessor's name (the
     * registry's own) is not a use. Everything else is refused: an operand of any operator, an assignment, a
     * conditional's branch, a cast, grouping parentheses, a lambda's body, a switch's result, an array initializer,
     * the receiver of any other call, an argument of any call not on the lists.
     */
    static String accessorShape(String code, int nameStart, int callEnd, String relative) {
        int next = skipSpaces(code, callEnd);
        if (next < code.length() && (code.charAt(next) == '{' || code.startsWith("throws", next))) {
            return null; // a declaration, not a use
        }
        int dot = skipSpacesBack(code, nameStart - 1);
        if (dot < 0 || code.charAt(dot) != '.') {
            return "without a receiver";
        }
        int start = expressionStart(code, dot);
        int end = callEnd;
        Matcher call = CALL_ON.matcher(code).region(skipSpaces(code, end), code.length());
        if (call.lookingAt()) {
            String name = call.group(1);
            if (NON_TEXT_CALLS.contains(name)) {
                return null;
            }
            if (!name.equals("substring")) {
                return "as the receiver of " + name + "(…)";
            }
            int close = matchingClose(code, call.end() - 1);
            if (close < 0) {
                return "as the receiver of substring(…)";
            }
            end = close + 1;
            Matcher then = CALL_ON.matcher(code).region(skipSpaces(code, end), code.length());
            if (then.lookingAt()) {
                return NON_TEXT_CALLS.contains(then.group(1)) ? null : "as the receiver of " + then.group(1) + "(…)";
            }
        }
        return wholeUse(code, start, end, relative, 0, "the accessor's text");
    }

    /**
     * How the expression {@code [start, end)} (the accessor's text, or a carrier holding it) is used: a whole return
     * value of a named method, or a whole argument of a listed call. The finding's text, or null.
     */
    private static String wholeUse(String code, int start, int end, String relative, int depth, String what) {
        int after = skipSpaces(code, end);
        int before = skipSpacesBack(code, start - 1);
        char following = after < code.length() ? code.charAt(after) : ' ';
        char preceding = before >= 0 ? code.charAt(before) : ' ';
        if (following == ';' && isWordBefore(code, before, "return")) {
            return inNamedMethod(code, before) ? null : "returned from a lambda's body or an anonymous class";
        }
        if (!((following == ',' || following == ')') && (preceding == '(' || preceding == ','))) {
            return "outside the allowed shapes (a whole argument of a listed call, a whole return value of a named"
                    + " method, or the receiver of a call whose result is not text)";
        }
        int open = preceding == '(' ? before : enclosingOpen(code, before);
        if (open < 0 || code.charAt(open) != '(') {
            return "in a list that is not a call's arguments";
        }
        if (isGrouping(code, open)) {
            return "inside grouping parentheses";
        }
        String callee = calleeName(code, open);
        if (callee == null) {
            return "as an argument of something that is not a named call";
        }
        if (SINKS.contains(callee) || allowedInFile(FILE_SINKS, relative, callee)) {
            return null;
        }
        boolean exception = isConstructor(code, open) && (callee.endsWith("Exception") || callee.endsWith("Error"));
        if (exception || CARRIERS.contains(callee) || allowedInFile(FILE_CARRIERS, relative, callee)) {
            return depth > 4 ? "nested too deeply" : carrierResult(code, open, callee, exception, relative, depth);
        }
        return "as an argument of " + callee + "(…), which is not on the lists (" + what + ")";
    }

    /** Whether {@code callee} is allowed in the file {@code relative} by one of {@code allowances}' entries. */
    private static boolean allowedInFile(Map<String, Set<String>> allowances, String relative, String callee) {
        return allowances.getOrDefault(relative, Set.of()).contains(callee);
    }

    /**
     * How a carrier's result is used: thrown (an exception), assigned to a local (an exception, whose text is reached
     * only through its message), or used as {@link #wholeUse} allows. Never the receiver of a further call, a field
     * access or an array access.
     */
    private static String carrierResult(
            String code, int open, String callee, boolean exception, String relative, int depth) {
        int close = matchingClose(code, open);
        if (close < 0) {
            return "as an argument of " + callee + "(…), whose end is not found";
        }
        int after = skipSpaces(code, close + 1);
        if (after < code.length() && (code.charAt(after) == '.' || code.charAt(after) == '[')) {
            return "as an argument of " + callee + "(…), whose result is used further";
        }
        int start = callStart(code, open);
        int before = skipSpacesBack(code, start - 1);
        if (exception && isWordBefore(code, before, "throw")) {
            return null;
        }
        if (exception
                && after < code.length()
                && code.charAt(after) == ';'
                && before > 0
                && code.charAt(before) == '='
                && "=!<>+-*/%&|^".indexOf(code.charAt(before - 1)) < 0) {
            return null;
        }
        String use = wholeUse(code, start, close + 1, relative, depth + 1, "a " + callee + " holding it");
        return use == null ? null : "as an argument of " + callee + "(…), whose result is " + use;
    }

    /** Whether the argument list at {@code open} is a constructor's ({@code new Name(…)}, type arguments allowed). */
    private static boolean isConstructor(String code, int open) {
        int start = callStart(code, open);
        return start < open && code.startsWith("new", start) && !Character.isJavaIdentifierPart(code.charAt(start + 3));
    }

    /**
     * The start of the call whose argument list opens at {@code open}: its receiver chain, or {@code new} and the
     * qualified type name for a constructor.
     */
    private static int callStart(String code, int open) {
        int nameEnd = skipSpacesBack(code, open - 1);
        if (nameEnd < 0) {
            return open;
        }
        int callStart = code.charAt(nameEnd) == '>' ? Math.max(matchingAngle(code, nameEnd), 0) : nameEnd;
        while (callStart > 0 && Character.isJavaIdentifierPart(code.charAt(callStart - 1))) {
            callStart--;
        }
        int dot = skipSpacesBack(code, callStart - 1);
        if (dot >= 0 && code.charAt(dot) == '.') {
            callStart = expressionStart(code, dot);
        }
        int word = skipSpacesBack(code, callStart - 1);
        if (isWordBefore(code, word, "new")) {
            callStart = word - 2;
        }
        return callStart;
    }

    /**
     * Whether the position lies in the body of a named method: no enclosing brace is a lambda's body ({@code -> {}) or
     * an anonymous class's ({@code new Name(…) {}).
     */
    static boolean inNamedMethod(String code, int position) {
        int index = position;
        while (true) {
            int open = enclosingBrace(code, index);
            if (open < 0) {
                return true;
            }
            int before = skipSpacesBack(code, open - 1);
            if (before >= 1 && code.charAt(before) == '>' && code.charAt(before - 1) == '-') {
                return false;
            }
            if (before >= 0 && code.charAt(before) == ')' && isConstructor(code, matchingOpen(code, before))) {
                return false;
            }
            index = open;
        }
    }

    /** The unmatched {@code {} before {@code index}, or -1. */
    private static int enclosingBrace(String code, int index) {
        int depth = 0;
        for (int i = index - 1; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == '}') {
                depth++;
            } else if (c == '{') {
                if (depth == 0) {
                    return i;
                }
                depth--;
            }
        }
        return -1;
    }

    /**
     * The start of the complete expression whose last part is the call after the {@code .} at {@code dot}: names
     * joined by dots, each possibly followed by a call's arguments or an array access, type arguments before a name
     * ({@code List.<String>of(…)}), {@code new} before a constructor, and a parenthesised expression at its head.
     */
    static int expressionStart(String code, int dot) {
        int start = dot;
        int i = skipSpacesBack(code, dot - 1);
        while (i >= 0) {
            char c = code.charAt(i);
            if (c == ')' || c == ']') {
                int open = matchingOpen(code, i);
                start = open;
                i = skipSpacesBack(code, open - 1);
                if (c == ')' && (i < 0 || !(Character.isJavaIdentifierPart(code.charAt(i)) || code.charAt(i) == '>'))) {
                    return start; // a parenthesised expression at the head
                }
                if (c == ')'
                        && Character.isJavaIdentifierPart(code.charAt(i))
                        && KEYWORDS_BEFORE_GROUPING.contains(wordEndingAt(code, i))) {
                    return start; // return (…), throw (…): a parenthesised expression at the head
                }
                if (c == ']'
                        && (i < 0
                                || !(Character.isJavaIdentifierPart(code.charAt(i))
                                        || code.charAt(i) == ')'
                                        || code.charAt(i) == ']'))) {
                    return start;
                }
                continue;
            }
            if (c == '>') {
                int open = matchingAngle(code, i);
                if (open < 0) {
                    return start;
                }
                start = open;
                i = skipSpacesBack(code, open - 1);
                continue;
            }
            if (!Character.isJavaIdentifierPart(c)) {
                return start;
            }
            int wordStart = i;
            while (wordStart >= 0 && Character.isJavaIdentifierPart(code.charAt(wordStart))) {
                wordStart--;
            }
            start = wordStart + 1;
            i = skipSpacesBack(code, wordStart);
            if (i >= 0 && code.charAt(i) == '>') {
                int open = matchingAngle(code, i);
                int beforeAngle = open < 0 ? -1 : skipSpacesBack(code, open - 1);
                if (beforeAngle >= 0 && code.charAt(beforeAngle) == '.') {
                    start = open;
                    i = beforeAngle;
                }
            }
            if (i >= 0 && code.charAt(i) == '.') {
                i = skipSpacesBack(code, i - 1);
                continue;
            }
            if (isWordBefore(code, i, "new")) {
                start = i - 2;
            }
            return start;
        }
        return Math.max(start, 0);
    }

    /** The identifier that ends at {@code end} (inclusive). */
    private static String wordEndingAt(String code, int end) {
        int begin = end;
        while (begin >= 0 && Character.isJavaIdentifierPart(code.charAt(begin))) {
            begin--;
        }
        return code.substring(begin + 1, end + 1);
    }

    /** Whether the word that ends at {@code end} (inclusive) is {@code word}, as a whole word. */
    private static boolean isWordBefore(String code, int end, String word) {
        int begin = end - word.length() + 1;
        return begin >= 0
                && code.startsWith(word, begin)
                && (begin == 0 || !Character.isJavaIdentifierPart(code.charAt(begin - 1)));
    }

    /** The unmatched opening bracket ({@code (}, {@code [} or {@code {}) before {@code index}, or -1 at a statement's end. */
    private static int enclosingOpen(String code, int index) {
        int depth = 0;
        for (int i = index - 1; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == ')' || c == ']' || c == '}') {
                depth++;
            } else if (c == '(' || c == '[' || c == '{') {
                if (depth == 0) {
                    return i;
                }
                depth--;
            } else if (c == ';' && depth == 0) {
                return -1;
            }
        }
        return -1;
    }

    /** The name of the call or constructor whose argument list opens at {@code open}, type arguments skipped. */
    private static String calleeName(String code, int open) {
        int end = skipSpacesBack(code, open - 1);
        if (end >= 0 && code.charAt(end) == '>') {
            int angle = matchingAngle(code, end);
            if (angle < 0) {
                return null;
            }
            end = skipSpacesBack(code, angle - 1);
        }
        int begin = end;
        while (begin >= 0 && Character.isJavaIdentifierPart(code.charAt(begin))) {
            begin--;
        }
        return end > begin ? code.substring(begin + 1, end + 1) : null;
    }

    /** The {@code <} that matches the {@code >} at {@code close}, or -1. */
    private static int matchingAngle(String code, int close) {
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == '>') {
                depth++;
            } else if (c == '<') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            } else if (c == ';' || c == '{' || c == '}') {
                return -1;
            }
        }
        return -1;
    }

    /** The {@code )} that matches the {@code (} at {@code open}, or -1. */
    private static int matchingClose(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * How an expression spanning {@code [expressionStart, expressionEnd)} is used to compose text, or null, after
     * widening it through grouping parentheses and casts ({@link #widened}): as an operand of {@code +} (including
     * {@code +=}), an argument of one of {@code calls}, or the receiver of one; and, when {@code refuseAssignment} (L3's
     * accessor, whose result is text; a registry constant is a {@code Marker} and may be assigned or chosen), also
     * assigned, or an operand of a conditional.
     */
    static String composingUse(
            String code, int expressionStart, int expressionEnd, Set<String> calls, boolean refuseAssignment) {
        int[] widened = widened(code, expressionStart, expressionEnd);
        int start = widened[0];
        int end = widened[1];
        int after = skipSpaces(code, end);
        // L3 only (the accessor's text, never a Marker object): an operand of a conditional, whose result is text.
        if (refuseAssignment) {
            if (after < code.length() && code.charAt(after) == ':' && !code.startsWith("::", after)) {
                return "as an operand of ?:";
            }
            int beforeTernary = skipSpacesBack(code, start - 1);
            if (beforeTernary >= 0
                    && code.charAt(beforeTernary) == '?'
                    && (beforeTernary == 0 || code.charAt(beforeTernary - 1) != '<')) {
                return "as an operand of ?:";
            }
            if (beforeTernary > 0
                    && code.charAt(beforeTernary) == ':'
                    && code.charAt(beforeTernary - 1) != ':'
                    && !isEnhancedForColon(code, beforeTernary)) {
                return "as an operand of ?:";
            }
        }
        if (after < code.length() && code.charAt(after) == '+') {
            return "as an operand of +";
        }
        if (after < code.length() && code.charAt(after) == '.') {
            // A call on the expression: only a composing call is refused; what surrounds the chain is the chain's.
            Matcher call = Pattern.compile("\\.\\s*(\\w+)\\s*\\(").matcher(code).region(after, code.length());
            if (call.lookingAt() && calls.contains(call.group(1))) {
                return "as the receiver of " + call.group(1) + "(…)";
            }
            return null;
        }
        int before = skipSpacesBack(code, start - 1);
        if (before >= 0) {
            char c = code.charAt(before);
            if (c == '+') {
                return "as an operand of +";
            }
            if (c == '=' && before > 0 && code.charAt(before - 1) == '+') {
                return "as an operand of +=";
            }
            if (refuseAssignment && c == '=' && (before == 0 || "=!<>".indexOf(code.charAt(before - 1)) < 0)) {
                return "assigned";
            }
        }
        String call = enclosingCall(code, start);
        if (call != null && calls.contains(call)) {
            return "as an argument of " + call + "(…)";
        }
        return null;
    }

    /** Whether the colon at {@code colon} is the one of an enhanced {@code for} header ({@code for (X x : …)}). */
    private static boolean isEnhancedForColon(String code, int colon) {
        int depth = 0;
        for (int i = colon - 1; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == ')') {
                depth++;
            } else if (c == '(') {
                if (depth == 0) {
                    int word = skipSpacesBack(code, i - 1);
                    return word >= 2 && code.startsWith("for", word - 2);
                }
                depth--;
            } else if ((c == ';' || c == '{' || c == '}') && depth == 0) {
                return false;
            }
        }
        return false;
    }

    /** Keywords that may stand right before a grouping parenthesis (so it is not a call's argument list). */
    private static final Set<String> KEYWORDS_BEFORE_GROUPING =
            Set.of("return", "throw", "yield", "case", "else", "assert", "do");

    /**
     * {@code [start, end)} widened through grouping parentheses and casts around it, as often as they nest (code review
     * of M2-U2a, round 1, finding 3: {@code (X.accessor()) + "…"} hid the operand). A parenthesis is grouping when
     * what stands before it is not a name (a call's or a constructor's) or is one of {@link #KEYWORDS_BEFORE_GROUPING};
     * a parenthesised name right before the expression, with no operator between, is a cast.
     */
    static int[] widened(String code, int start, int end) {
        int from = start;
        int to = end;
        while (true) {
            int before = skipSpacesBack(code, from - 1);
            if (before >= 0 && code.charAt(before) == ')') {
                int open = matchingOpen(code, before);
                String inside = code.substring(open + 1, before).strip();
                if (!inside.isEmpty() && CAST_TYPE.matcher(inside).matches()) {
                    from = open;
                    continue;
                }
            }
            int after = skipSpaces(code, to);
            if (before >= 0
                    && after < code.length()
                    && code.charAt(before) == '('
                    && code.charAt(after) == ')'
                    && isGrouping(code, before)) {
                from = before;
                to = after + 1;
                continue;
            }
            return new int[] {from, to};
        }
    }

    /** A cast's type: a name, possibly qualified, with type arguments or array brackets. */
    private static final Pattern CAST_TYPE = Pattern.compile("[A-Za-z_$][\\w$.]*(?:<[\\w$.<>?, \\[\\]]*>)?(?:\\[\\])*");

    /** Whether the parenthesis at {@code open} groups (rather than opening a call's or a constructor's argument list). */
    private static boolean isGrouping(String code, int open) {
        int before = skipSpacesBack(code, open - 1);
        if (before < 0) {
            return true;
        }
        char c = code.charAt(before);
        if (c == ']' || c == '>') {
            return false;
        }
        if (!Character.isJavaIdentifierPart(c)) {
            return true;
        }
        int wordStart = before;
        while (wordStart >= 0 && Character.isJavaIdentifierPart(code.charAt(wordStart))) {
            wordStart--;
        }
        return KEYWORDS_BEFORE_GROUPING.contains(code.substring(wordStart + 1, before + 1));
    }

    /** The name of the innermost call whose argument list encloses {@code index}, or null. */
    static String enclosingCall(String code, int index) {
        int depth = 0;
        for (int i = index - 1; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == ')' || c == ']' || c == '}') {
                depth++;
            } else if (c == '(' || c == '[' || c == '{') {
                if (depth == 0) {
                    if (c != '(') {
                        return null;
                    }
                    int nameEnd = skipSpacesBack(code, i - 1);
                    int nameStart = nameEnd;
                    while (nameStart >= 0 && Character.isJavaIdentifierPart(code.charAt(nameStart))) {
                        nameStart--;
                    }
                    return nameEnd > nameStart ? code.substring(nameStart + 1, nameEnd + 1) : null;
                }
                depth--;
            } else if (c == ';' && depth == 0) {
                return null;
            }
        }
        return null;
    }

    /**
     * The spans of the references to registry constants in {@code code}: qualified ({@code SyntheticMarkers.X},
     * {@code SyntheticMarkers.CommandLine.X}, {@code SyntheticMarkers.IdentifierShaped.X}), and, in a file that
     * imports from the registry statically, also {@code CommandLine.X}, {@code IdentifierShaped.X} and the bare names.
     */
    static List<int[]> constantReferences(String code) {
        Set<String> names = SyntheticMarkers.registered().keySet().stream()
                .map(name -> name.substring(name.lastIndexOf('.') + 1))
                .collect(Collectors.toSet());
        List<int[]> spans = new ArrayList<>();
        Matcher qualified = Pattern.compile(
                        "\\bSyntheticMarkers\\s*\\.\\s*(?:(?:CommandLine|IdentifierShaped)\\s*\\.\\s*)?([A-Z][A-Z0-9_]*)\\b")
                .matcher(code);
        while (qualified.find()) {
            if (names.contains(qualified.group(1))) {
                spans.add(new int[] {qualified.start(), qualified.end()});
            }
        }
        if (Pattern.compile("import\\s+static\\s+[\\w.]*SyntheticMarkers\\b")
                .matcher(code)
                .find()) {
            Matcher bare = Pattern.compile(
                            "(?<![\\w.])((?:CommandLine|IdentifierShaped)\\s*\\.\\s*)?([A-Z][A-Z0-9_]*)\\b")
                    .matcher(code);
            while (bare.find()) {
                if (names.contains(bare.group(2)) && !isInImport(code, bare.start())) {
                    spans.add(new int[] {bare.start(), bare.end()});
                }
            }
        }
        return spans;
    }

    private static boolean isInImport(String code, int index) {
        int lineStart = code.lastIndexOf('\n', index) + 1;
        return code.startsWith("import", skipSpaces(code, lineStart));
    }

    private static int matchingOpen(String code, int close) {
        char closing = code.charAt(close);
        char opening = closing == ')' ? '(' : '[';
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == closing) {
                depth++;
            } else if (c == opening) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static int skipSpaces(String code, int index) {
        int i = index;
        while (i < code.length() && Character.isWhitespace(code.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipSpacesBack(String code, int index) {
        int i = index;
        while (i >= 0 && Character.isWhitespace(code.charAt(i))) {
            i--;
        }
        return i;
    }

    static int lineOf(String text, int index) {
        int line = 1;
        for (int i = 0; i < index && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    // ==== Check 4 ====

    @Test
    void theChildsCommandLineRefusesAMarkerThatIsNotACommandLineOne(@TempDir Path directory) {
        assertThatThrownBy(() -> ChildJvm.refuseMarkersIn(List.of(SyntheticMarkers.LIFT_HIDDEN.boundaryText())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LIFT_HIDDEN");
        assertThatCode(() -> ChildJvm.refuseMarkersIn(List.of(SyntheticMarkers.CommandLine.ARGUMENT.boundaryText())))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> ChildJvm.run(
                        directory,
                        "",
                        List.of(),
                        List.of(SyntheticMarkers.LIFT_HIDDEN),
                        Map.of(),
                        "none.Main",
                        List.of(),
                        List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LIFT_HIDDEN");
    }

    // ==== Positive tests ====

    /** The control's line in the shape of M2.6d's (Amendment 13, correction 6): the reporter's text, then the cause. */
    private static String controlLines(Marker sentence) {
        List<String> lines = List.of(
                "ERROR [main] org.springframework.transaction.support.TransactionTemplate - Application exception"
                        + " overridden by rollback exception",
                SyntheticMarkers.compose("java.sql.SQLException: ", sentence).boundaryText());
        return String.join("\n", lines);
    }

    @Test
    void theCompleteThreeValueSentenceIsMadeAndUsed() {
        Marker sentence = SyntheticMarkers.REPORTER_VALUES;
        assertThat(sentence.group()).isEqualTo(Group.COMPOSED);
        // By name: a marker is not text, so AssertJ is never handed one to print.
        assertThat(sentence.parts().stream().map(Marker::name).toList())
                .containsExactly("IdentifierShaped.PATIENT", "IdentifierShaped.ACCESSION", "REPORTER_NOTE");
        assertThatCode(() -> Objects.requireNonNull(sentence.boundaryText())).doesNotThrowAnyException();

        String control = controlLines(sentence);
        MarkerAssertions.holds(control, sentence);
        MarkerAssertions.holdsReplaced(IdentifierScrubber.scrub(control), sentence);
        MarkerAssertions.lacks(
                "ERROR [main] org.springframework.transaction.support.TransactionTemplate - Application exception"
                        + " overridden by rollback exception\njava.sql.SQLException: [message withheld; SQLSTATE 40001]",
                sentence);
    }

    @Test
    void aMarkerIsNotText() {
        Marker fixture =
                SyntheticMarkers.forGuardSelfTest(Group.PLAIN, SyntheticMarkers.MARKER_PREFIX + "fixture-note");
        assertThatThrownBy(() -> consume("x " + fixture)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> consume(String.valueOf(fixture))).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> consume(Objects.toString(fixture))).isInstanceOf(UnsupportedOperationException.class);
    }

    private static void consume(String text) {
        Objects.requireNonNull(text);
    }

    // ==== Negative fixtures (the accident-shaped paths only) ====

    /**
     * A shape that crosses in beside a marker: on a control-shaped line where {@code P-1234} stands directly before
     * the marker, the scrubber reads {@code P-1234} and the marker's first two letters as a patient code, so
     * {@code holds} fails there, although the marker alone is safe; with a space between, it passes. For a
     * command-line marker (round 4's finding), a plain one, and a composed one holding a command-line part.
     */
    @Test
    void aShapeThatCrossesInBesideAMarkerFailsHolds() {
        String commandLineText = SyntheticMarkers.MARKER_PREFIX + "settings-note";
        String plainText = SyntheticMarkers.MARKER_PREFIX + "plain-note";
        Marker commandLine = SyntheticMarkers.forGuardSelfTest(Group.COMMAND_LINE, commandLineText);
        Marker plain = SyntheticMarkers.forGuardSelfTest(Group.PLAIN, plainText);
        Marker composed = SyntheticMarkers.compose(commandLine, " and more");

        assertThatThrownBy(() -> MarkerAssertions.holds("x=P-1234" + commandLineText, commandLine))
                .isInstanceOf(AssertionError.class);
        assertThatCode(() -> MarkerAssertions.holds("x=P-1234 " + commandLineText, commandLine))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> MarkerAssertions.holds("note: P-1234" + plainText, plain))
                .isInstanceOf(AssertionError.class);
        assertThatCode(() -> MarkerAssertions.holds("note: P-1234 " + plainText, plain))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> MarkerAssertions.holds("x=P-1234" + commandLineText + " and more", composed))
                .isInstanceOf(AssertionError.class);
        assertThatCode(() -> MarkerAssertions.holds("x=P-1234 " + commandLineText + " and more", composed))
                .doesNotThrowAnyException();
    }

    @Test
    void aMarkerOfAnIdentifiersShapeIsRefused() {
        Marker unsafe = SyntheticMarkers.forGuardSelfTest(Group.PLAIN, SyntheticMarkers.MARKER_PREFIX + "deep-marker");
        assertThatThrownBy(() -> Objects.requireNonNull(unsafe.boundaryText()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(contractFindings(Map.of("PLANTED", unsafe)))
                .singleElement()
                .asString()
                .contains("PLANTED");
    }

    @Test
    void aMarkerLengthenedAtItsPointOfUseIsRefused() {
        String staticImport =
                "package gy.test;\nimport static gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers."
                        + "REDACTION_NOTE;\nclass Fixture {\n    Object marker() {\n        return REDACTION_NOTE + \"p-marker\";\n"
                        + "    }\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", staticImport)).anyMatch(finding -> finding.contains(" L4 "));

        String accessorPlus = "package gy.test;\n@MarkerBoundary\nclass Fixture {\n    String marker() {\n"
                + "        return SyntheticMarkers.REDACTION_NOTE." + ACCESSOR + "() + \"p-marker\";\n    }\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", accessorPlus)).anyMatch(finding -> finding.contains(" L3 "));

        String format = "package gy.test;\n@MarkerBoundary\nclass Fixture {\n    String marker() {\n"
                + "        return String.format(\"%sp-marker\", SyntheticMarkers.REDACTION_NOTE." + ACCESSOR + "());\n"
                + "    }\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", format)).anyMatch(finding -> finding.contains(" L3 "));

        String concatenatedInRegistry = "public static final Marker PLANTED = plain(\"" + SyntheticMarkers.MARKER_PREFIX
                + "\" + \"lift-deep-marker\");\n";
        assertThat(registryFindings(concatenatedInRegistry)).isNotEmpty();
    }

    @Test
    void aMarkerUsedOutsideTheBoundaryIsRefused() {
        String bypass = "package gy.test;\nclass FixtureIT {\n    void check(String output) {\n"
                + "        org.assertj.core.api.Assertions.assertThat(output).doesNotContain(SyntheticMarkers.REDACTION_NOTE."
                + ACCESSOR + "());\n    }\n}\n";
        assertThat(javaFindings("gy/test/FixtureIT.java", bypass)).anyMatch(finding -> finding.contains(" L2 "));
    }

    @Test
    void aMarkerDefinedOutsideTheRegistryIsRefused() {
        String other = "package gy.test;\nclass OtherIT {\n    static final String NOTE = \""
                + SyntheticMarkers.MARKER_PREFIX + "other-note\";\n}\n";
        assertThat(javaFindings("gy/test/OtherIT.java", other)).anyMatch(finding -> finding.contains(" L1 "));
        assertThat(javaFindings("gy/gov/moh/nphrl/labplatformtest/fixture/NewProbe.java", other))
                .anyMatch(finding -> finding.contains(" L1 "));
        assertThat(resourceFindings(
                        "db/fixture.sql",
                        "INSERT INTO t VALUES ('" + SyntheticMarkers.MARKER_PREFIX + "not-registered');"))
                .isNotEmpty();
        assertThat(resourceFindings(
                        "db/fixture.sql",
                        SyntheticMarkers.compose("INSERT INTO t VALUES ('", SyntheticMarkers.FLYWAY_SELECT, "');")
                                .boundaryText()))
                .as("a registry text in a resource is allowed")
                .isEmpty();
    }

    @Test
    void escapesAreRefusedOrDecoded() {
        String escapedLiteral = "package gy.test;\nclass Fixture {\n    String note = \"\\u005A\\u005A-escaped\";\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", escapedLiteral)).anyMatch(finding -> finding.contains(" L1 "));

        String escapedAccessor = "package gy.test;\n@MarkerBoundary\nclass Fixture {\n    String marker() {\n"
                + "        return SyntheticMarkers.REDACTION_NOTE.boundary\\u0054ext();\n    }\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", escapedAccessor)).anyMatch(finding -> finding.contains(" L5 "));

        String quoteInLiteral = "package gy.test;\nclass Fixture {\n    String text = \"a\\u0022;\";\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", quoteInLiteral)).anyMatch(finding -> finding.contains(" L5 "));

        String ordinaryEscape = "package gy.test;\nclass Fixture {\n    String dash = \"\\u2013\";\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", ordinaryEscape)).isEmpty();
    }

    /**
     * Code review of M2-U2a, round 1, finding 3: grouping parentheses, casts, both branches of a conditional and a method
     * reference do not hide a composition; every form of Java escape is decoded before L1, and literals joined by
     * {@code +} are read as the one constant Java makes of them. Each fixture below must give the named finding.
     */
    @Test
    void groupingCastsConditionalsReferencesAndEscapesDoNotHideAMarker() {
        String note = "SyntheticMarkers.REDACTION_NOTE";
        String accessor = note + "." + ACCESSOR + "()";
        Map<String, String> l3 = new LinkedHashMap<>();
        l3.put("parenthesised operand", "return (" + accessor + ") + \"p-marker\";");
        l3.put("nested parentheses", "return ((" + accessor + ")) + \"p-marker\";");
        l3.put("parenthesised formatting argument", "return String.format(\"%sp-marker\", (" + accessor + "));");
        l3.put("parenthesised assignment", "String text = (" + accessor + "); return text;");
        l3.put("a cast in front, assigned", "Object text = (Object) " + accessor + "; return \"\";");
        l3.put("a cast in front, an operand", "return \"p-\" + (CharSequence) " + accessor + ";");
        l3.put("the true branch of a conditional", "return flag ? " + accessor + " : \"\";");
        l3.put("the false branch of a conditional", "return flag ? \"\" : " + accessor + ";");
        l3.put(
                "a method reference",
                "java.util.function.Supplier<String> text = " + note + "::" + ACCESSOR + "; return text.get();");
        // Round 2, finding 2: a factory call as the receiver, in grouping parentheses, and the shapes around it.
        String factory = "SyntheticMarkers.compose(SyntheticMarkers.ENCODER_NOTE)." + ACCESSOR + "()";
        l3.put("a factory receiver in grouping parentheses, an operand", "return (" + factory + ") + \"p-marker\";");
        l3.put(
                "a factory receiver, a parenthesised formatting argument",
                "return String.format(\"%sp-marker\", (" + factory + "));");
        l3.put("a factory receiver, an operand", "return " + factory + " + \"p-marker\";");
        l3.put(
                "a factory receiver over lines, assigned",
                "String text = SyntheticMarkers.compose(\n            SyntheticMarkers.ENCODER_NOTE)\n            ."
                        + ACCESSOR + "(); return text;");
        l3.put(
                "a generic call's receiver, an operand",
                "return SyntheticMarkers.<Object>compose(" + note + ")." + ACCESSOR + "() + \"p\";");
        l3.put("an array element's receiver, an operand", "return markers[0]." + ACCESSOR + "() + \"p\";");
        l3.put(
                "a constructor's result as the receiver, an operand",
                "return new Holder(x)." + ACCESSOR + "() + \"p\";");
        l3.put(
                "a lambda's body",
                "java.util.function.Supplier<String> text = () -> " + accessor + "; return text.get();");
        l3.put("a switch's result", "return switch (flag ? 1 : 0) { case 1 -> " + accessor + "; default -> \"\"; };");
        l3.put("a builder's argument", "return new StringBuilder(" + accessor + ").append(\"p\").toString();");
        l3.put("the receiver of concat", "return " + accessor + ".concat(\"p\");");
        l3.put("a cut piece as the receiver of concat", "return " + accessor + ".substring(1).concat(\"p\");");
        l3.put("an argument of valueOf", "return String.valueOf(" + accessor + ");");
        l3.put("an array initializer", "String[] parts = {" + accessor + ", \"p\"}; return String.join(\"\", parts);");
        l3.put(
                "a conditional inside an argument",
                "return java.util.Objects.requireNonNull(flag ? " + accessor + " : \"\");");
        l3.put(
                "an argument of a call whose result is an operand",
                "return java.util.List.of(" + accessor + ").get(0) + \"p\";");
        l3.put(
                "an operand before a call that takes it",
                "return \"p\" + java.util.Objects.requireNonNull(" + accessor + ");");
        l3.put(
                "an argument of a call whose result, in parentheses, is an operand",
                "return \"p\" + (java.util.List.of(" + accessor + ").get(0));");
        l3.put(
                "an argument of a call whose result is concatenated",
                "return java.util.Objects.requireNonNull(" + accessor + ").concat(\"p\");");
        // Round 2, the second reader's list: composition one step further, each refused.
        l3.put("a char array rebuilt", "return \"p-marker\" + new String(" + accessor + ".toCharArray());");
        l3.put(
                "a return in a block lambda",
                "java.util.function.Supplier<String> s = () -> {\n            return " + accessor
                        + ";\n        };\n        return s.get();");
        l3.put(
                "a return in an anonymous class",
                "java.util.function.Supplier<String> s ="
                        + " new java.util.function.Supplier<String>() {\n            public String get() {\n                return "
                        + accessor + ";\n            }\n        };\n        return s.get();");
        l3.put(
                "a list's element formatted",
                "return String.format(\"%sp-marker\", java.util.List.of(" + accessor + ").get(0));");
        l3.put(
                "a concat of a checked text",
                "return \"p\".concat(java.util.Objects.requireNonNull(" + accessor + "));");
        l3.put(
                "a builder of a checked text",
                "return new StringBuilder(java.util.Objects.requireNonNull(" + accessor + ")).toString();");
        l3.put(
                "a list's element in a conditional",
                "return \"p-marker\" + (flag ? java.util.List.of(" + accessor + ").get(0) : \"\");");
        l3.put("a holder's field", "return new Holder(" + accessor + ").text + \"p-marker\";");
        l3.put(
                "an optional mapped",
                "return java.util.Optional.of(" + accessor + ").map(s -> s + \"p-marker\").get();");
        l3.put(
                "a stream joined",
                "return java.util.stream.Stream.of(" + accessor
                        + ", \"p\").collect(java.util.stream.Collectors.joining());");
        l3.put(
                "an exception's message composed",
                "return new IllegalStateException(" + accessor + ").getMessage() + \"p\";");
        l3.put("a list on its own", "java.util.List.of(" + accessor + "); return \"\";");
        l3.put(
                "a list's add outside the two files allowed it",
                "java.util.List<String> parts = new java.util.ArrayList<>(); parts.add(" + accessor
                        + "); return \"\";");
        l3.put(
                "a parenthesised receiver (refused by the allow-list, harmless here)",
                "int n = (" + accessor + ").length(); return \"\";");
        for (Map.Entry<String, String> fixture : l3.entrySet()) {
            String source = "package gy.test;\n@MarkerBoundary\nclass Fixture {\n    String marker(boolean flag) {\n"
                    + "        " + fixture.getValue() + "\n    }\n}\n";
            assertThat(javaFindings("gy/test/Fixture.java", source))
                    .as(fixture.getKey())
                    .anyMatch(finding -> finding.contains(" L3 "));
        }
        String constantInParentheses = "package gy.test;\nclass Fixture {\n    Object marker() {\n" + "        return ("
                + note + ") + \"p-marker\";\n    }\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", constantInParentheses))
                .as("a registry constant in parentheses, an operand")
                .anyMatch(finding -> finding.contains(" L4 "));

        Map<String, String> l1 = new LinkedHashMap<>();
        l1.put("octal escapes", "String text = \"\\132\\132-hidden\";");
        l1.put("an octal hyphen", "String text = \"ZZ\\55hidden\";");
        l1.put("Unicode escapes with several u", "String text = \"\\uuu005A\\u005A-hidden\";");
        l1.put(
                "a text block's line continuation",
                "String text = \"\"\"\n        Z\\\n        Z-hidden\n        \"\"\";");
        l1.put("literals joined by +", "String text = \"Z\" + \"Z-hidden\";");
        l1.put("literals joined by + over lines", "String text = \"Z\"\n            + \"Z-\" + \"hidden\";");
        // Round 2, finding 2: parenthesised literals are one constant too, nested and repeated; a char literal (whose
        // content the lexer does not keep) stands for any character.
        l1.put("a parenthesised literal", "String text = \"Z\" + (\"Z-hidden\");");
        l1.put("nested parentheses", "String text = (\"Z\" + (\"Z\")) + \"-hidden\";");
        l1.put("repeated parentheses", "String text = ((\"Z\")) + ((\"Z-hidden\"));");
        l1.put("a char literal first", "String text = 'Z' + \"Z-hidden\";");
        l1.put("a char literal between", "String text = \"Z\" + 'Z' + \"-hidden\";");
        l1.put("a cast between", "String text = \"Z\" + (String) \"Z-hidden\";");
        l1.put("a conditional between", "String text = \"Z\" + (true ? \"Z-hidden\" : \"\");");
        for (Map.Entry<String, String> fixture : l1.entrySet()) {
            String source = "package gy.test;\nclass Fixture {\n    void marker() {\n        " + fixture.getValue()
                    + "\n    }\n}\n";
            assertThat(javaFindings("gy/test/Fixture.java", source))
                    .as(fixture.getKey())
                    .anyMatch(finding -> finding.contains(" L1 "));
        }
        String ordinaryParentheses =
                "package gy.test;\nclass Fixture {\n    String text = \"a\" + (\"b-c\") + 'd';\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", ordinaryParentheses))
                .as("parenthesised literals that make no prefix")
                .isEmpty();
        String ordinaryEscapes =
                "package gy.test;\nclass Fixture {\n    String text = \"a\\tb\\n\\\\\\\"c\\101\";\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", ordinaryEscapes))
                .as("escapes that make no prefix")
                .isEmpty();
        // The allowed shapes (L3, round 2): a whole argument of a sink or of a carrier whose result is thrown, assigned
        // (an exception), returned from a named method or given to a sink; a whole return value of a named method;
        // the receiver of a call whose result is not text; with a factory receiver over lines too; and a declaration.
        String allowed = "package gy.test;\n@MarkerBoundary\nclass Fixture {\n"
                + "    Object marker(String line, org.slf4j.Logger logger, boolean flag) {\n"
                + "        line.contains(" + accessor + ");\n"
                + "        line.contains(" + accessor + ".substring(0, 2));\n"
                + "        logger.info(\"{}\", " + accessor + ");\n"
                + "        logger.error(\"x\", new IllegalStateException(" + factory + "));\n"
                + "        IllegalStateException failure = new IllegalStateException(" + accessor + ");\n"
                + "        System.out.println(" + accessor + ");\n"
                + "        int n = " + accessor + ".length();\n"
                + "        if (flag) {\n            throw new IllegalArgumentException(" + accessor + ");\n        }\n"
                + "        return SyntheticMarkers.compose(\"a \", SyntheticMarkers.ENCODER_NOTE)\n                ."
                + ACCESSOR + "();\n    }\n"
                + "    Object list() {\n        return java.util.List.of(\"a\", " + accessor + ");\n    }\n"
                + "    public String " + ACCESSOR + "() {\n        return \"\";\n    }\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", allowed))
                .as("the allowed shapes")
                .isEmpty();
    }

    /**
     * The per-file allowances are keyed by the full path from the Java root and compared whole (code review of M2-U2b;
     * second reader of M2-U2c, finding 5): the same call is allowed in {@link #CHILD_JVM_FILE} and is an L3 finding in
     * a file of the same name in another package. A comparison by name ({@code endsWith}) would fail the second case.
     */
    @Test
    void aPerFileAllowanceHoldsForItsFullPathOnly() {
        String call = "        options.add(SyntheticMarkers.REDACTION_NOTE." + ACCESSOR + "());\n";
        String listed = "package gy.gov.moh.nphrl.labplatform.shared.logging;\n@MarkerBoundary\nclass ChildJvm {\n"
                + "    void m(java.util.List<String> options) {\n" + call + "    }\n}\n";
        String elsewhere = "package gy.other;\nimport gy.gov.moh.nphrl.labplatform.shared.logging.*;\n@MarkerBoundary\n"
                + "class ChildJvm {\n    void m(java.util.List<String> options) {\n" + call + "    }\n}\n";
        assertThat(javaFindings(CHILD_JVM_FILE, listed))
                .as("the listed file's own allowance")
                .isEmpty();
        assertThat(javaFindings("gy/other/ChildJvm.java", elsewhere))
                .as("a file of the same name elsewhere gets nothing")
                .anyMatch(finding -> finding.contains(" L3 "));
    }

    @Test
    void theFixtureFactoryStaysInThisTest() {
        String elsewhere = "package gy.test;\nclass Fixture {\n    Object m = SyntheticMarkers." + FIXTURE_FACTORY
                + "(null, null);\n}\n";
        assertThat(javaFindings("gy/test/Fixture.java", elsewhere)).anyMatch(finding -> finding.contains(" L6 "));
    }

    // ==== Files ====

    private static List<Path> files(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A resource's text, or null for a binary file (one holding a NUL byte). */
    private static String readText(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            for (byte b : bytes) {
                if (b == 0) {
                    return null;
                }
            }
            return new String(bytes, StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
