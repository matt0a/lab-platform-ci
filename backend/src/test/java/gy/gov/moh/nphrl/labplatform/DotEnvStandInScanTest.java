package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import gy.gov.moh.nphrl.labplatform.testsupport.JavaSourceLexer;
import gy.gov.moh.nphrl.labplatform.testsupport.JavaSourceLexer.Lexed;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

/**
 * Every test that starts the {@code dev} or {@code demo} profile does so through {@link ProfileFilesWithoutDotEnv}
 * (plan M1.8, C31; plan §2.1): {@code application-dev.yaml} and {@code application-demo.yaml} import the developer's
 * {@code .env}, which may hold real secrets, and the stand-in loads those files without that import.
 *
 * <p><strong>What it reads.</strong> Test <em>sources</em> only. It walks {@code src/test/java} and
 * {@code src/test/resources} with {@link Files#walk}, which lists every entry under those two roots and reads its
 * basic attributes (to tell a directory from a file); it never leaves the two roots. It opens only files whose
 * <em>name</em> matches: every {@code *.java} file under {@code src/test/java}, and under {@code src/test/resources}
 * only {@code application*.yaml}, {@code application*.yml} or {@code application*.properties}. An environment file
 * is listed by the walk like any other entry but never matches, so it is never opened, named or reported: the scan
 * checks how the tests are written, not what any environment holds.
 *
 * <p><strong>A start of dev or demo.</strong> Comments are ignored; string literals are read as written. In a Java
 * file, a start is any of these that names {@code dev} or {@code demo}:
 *
 * <ul>
 *   <li>a string literal that is a command-line or system-property profile argument ({@code --} or {@code -D} then
 *       {@code spring.profiles.active=}, {@code spring.profiles.include=}, {@code spring.profiles.default=} or
 *       {@code spring.profiles.group.<name>=}), or the {@code SPRING_PROFILES_ACTIVE}, {@code SPRING_PROFILES_INCLUDE},
 *       {@code SPRING_PROFILES_DEFAULT} or {@code SPRING_PROFILES_GROUP_<NAME>} environment variable of a child
 *       process;
 *   <li>a string literal that sets the property {@code spring.profiles.active}, {@code spring.profiles.include},
 *       {@code spring.profiles.default} or {@code spring.profiles.group.<name>} ({@code key=value}, {@code key: value},
 *       or the key followed by a value literal, as in {@code System.setProperty}), except in a statement that begins
 *       with {@code new ApplicationContextRunner}, {@code new WebApplicationContextRunner} or
 *       {@code new ReactiveWebApplicationContextRunner} in a file that never uses
 *       {@code ConfigDataApplicationContextInitializer}: a context runner loads no configuration files;
 *   <li>{@code @ActiveProfiles(...)}, {@code setAdditionalProfiles(...)} or a builder's {@code .profiles(...)};
 *   <li>{@code setActiveProfiles(...)}, {@code addActiveProfile(...)} or {@code setDefaultProfiles(...)} in a file
 *       that hands an environment to an application ({@code .setEnvironment(}), uses a
 *       {@code SpringApplicationBuilder} or uses {@code ConfigDataApplicationContextInitializer}. On its own it sets a
 *       profile on an environment that no Spring Boot startup loads files for (unit tests of profile rules).
 * </ul>
 *
 * A profile value counts as resolved only when its literal is consumed in place (Codex round 3): by itself it is a
 * whole argument of a sink ({@link #SINKS}: {@code run}, {@code profiles}, {@code setAdditionalProfiles},
 * {@code setActiveProfiles}, {@code properties}, {@code withPropertyValues}, {@code setProperty},
 * {@code setDefaultProperties}), a whole annotation attribute value or a whole element of an annotation's array value,
 * with nothing between it and that consumer. Nothing is followed through a variable, a constant, a collection or an
 * array: a literal in an initializer, in {@code List.of}, {@code Map.of}, {@code Arrays.asList}, an array or
 * {@code new ArrayList<>(...)}, as an argument of any other call ({@code add}, {@code put} and {@code String.join}
 * included, since what is done with the result is not seen), in parentheses, in a ternary, joined or called on, is
 * unresolved; so is a variable or anything but literals in a profile call ({@code @ActiveProfiles}, {@code .profiles},
 * {@code setAdditionalProfiles}, {@code setActiveProfiles} and the like). The one array exception (Codex round 4):
 * inside a profile call's own argument list the scan ignores {@code new String[]}, braces and commas, so an array
 * literal written there whose elements are all literals, such as {@code .profiles(new String[] {"ci"})}, counts as
 * those literals, like a varargs list; anything else in it, or an array that reaches the call through a variable or
 * another call, is unresolved. An unresolved start counts for its literal
 * profiles and also for every {@code dev} or {@code demo} the file names in any string literal (for example in
 * {@code @ValueSource}), shown as "from a variable", because the scan cannot follow the value; a reviewed unresolved
 * source of a real file is pinned in {@link #REVIEWED_UNRESOLVED} instead of being rewritten. A literal that holds, in any case, a fragment of a profile key ({@link #PROFILE_FRAGMENTS},
 * such as {@code spring.profiles}, {@code profiles.active} or {@code PROFILES_ACTIVE}) but is not a whole key or
 * key=value form the scan reads is a piece of an assembled key ({@code "--spring.profiles." + "active=" + profile},
 * {@code "SPRING_" + "PROFILES_ACTIVE"}): an unresolved start, "partial profile key", outside a context runner. Only
 * this scanner's own file is exempt from that ({@link #PARTIAL_KEYS_EXEMPT}, pinned). {@code include} is read like
 * {@code active} in every form.
 *
 * <p><strong>The rule.</strong> What keeps {@code .env} out is that Spring Boot loads no configuration files at all.
 * So the code (not a comment) must pass the configuration name as one complete argument that is exactly the literal
 * {@code "--spring.config.name="} joined ({@code +}) to {@code ProfileFilesWithoutDotEnv.NO_CONFIG_FILES} (a name no
 * file has) and nothing else, directly in the argument list of a {@code .run(...)} or {@code .add(...)} call that ends
 * its statement or expression: no further {@code +}, no method call on it, nothing in front of it, no surrounding
 * {@code String.format}, {@code concat}, {@code join} or the like. Each such argument is a compliant join. A file
 * passes when it has at least as many compliant joins as starts (counted per file, so one join does not excuse a
 * second start). If its code also calls {@code ProfileFilesWithoutDotEnv.apply(}, the stand-in adds the profile files
 * without their {@code .env} import, and the file is reported as a start "through the stand-in"; without it, the start
 * loads no configuration files at all ("no configuration files").
 *
 * <p><strong>Configuration literals.</strong> In every test Java file, with or without a start, a string literal that
 * names {@code spring.config.import}, {@code spring.config.location}, {@code spring.config.additional-location} or
 * {@code spring.config.name} (in any case, with dots, dashes or underscores, so the {@code SPRING_CONFIG_*}
 * environment variables too), or {@code spring-boot:run}, is a violation, except the compliant joins and the keys
 * {@link #CONFIG_LITERALS_ALLOWED} lists for that file, each with its reason: a location or an import loads files
 * whatever the configuration name, an import needs no profile, a second configuration name is joined to the first by
 * Spring Boot, and a Maven start loads the developer's configuration. In a test configuration file, a profile setting
 * ({@code active}, {@code include}, {@code default} or {@code group.*}) naming dev or demo, and any of those four
 * {@code spring.config} keys, is a violation, since no configuration name can be passed there.
 *
 * <p><strong>Limits.</strong> The counts cannot see which start a join belongs to, nor a join written inside a
 * condition: {@code EnvironmentAiKeyProbe} has one start and one join, and in its {@code dotenv} mode skips the join
 * on purpose (see the real-tree test). The receiver of {@code .add(...)} is not followed. A static import of
 * {@code NO_CONFIG_FILES} or {@code apply} is not recognised (write them qualified). A configuration key assembled from
 * pieces, or a value read from a constant in another file, is not followed. A profile key split so that no piece
 * contains any of the fragments is not seen: the scan guards against mistakes, not against deliberate evasion, and the
 * run-time check {@link ProfileFilesWithoutDotEnv#assertNothingFromDotEnv} in the five start files is the second line.
 * An unresolved profile source in a file that names neither {@code dev} nor {@code demo} (for example a profile
 * constant imported from another class) yields no start, so it is not seen today, except through the constants
 * {@link #PROFILE_CONSTANTS} lists by name ({@code DEMO_PROFILE}), which count as naming their profile.
 *
 * <p>The scan refuses a directory without {@code src/test/java} and {@code src/test/resources}, and it asserts how
 * much it read, so it cannot pass by scanning nothing. {@link #theScanFindsAPlantedStart} proves the same scanner
 * finds every form above. The scanner's own patterns are regular expressions (escaped dots, or beginning with
 * {@code ^}), its planted sources are text blocks, and a planted profile key it writes as a plain literal is assembled
 * from pieces, so this file does not count as a start; its configuration literals (the keys it looks for and its
 * planted cases) are allowed.
 */
class DotEnvStandInScanTest {

    static final String TEST_JAVA_ROOT = "src/test/java";
    static final String TEST_RESOURCES_ROOT = "src/test/resources";

    /** The profiles whose configuration file imports {@code .env}. */
    static final Set<String> DOT_ENV_PROFILES = Set.of("dev", "demo");

    /**
     * Constants that hold a profile this scan guards, by simple name, to the profile (code review of unit M4-C1a,
     * round 1, suggestion 6): {@code SyntheticSeedRunner.DEMO_PROFILE}, qualified or not. A file that names one names
     * its profile, as a literal would.
     */
    static final Map<String, String> PROFILE_CONSTANTS = Map.of("DEMO_PROFILE", "demo");

    static final String IMPORT = "spring.config.import";
    static final String LOCATION = "spring.config.location";
    static final String ADDITIONAL_LOCATION = "spring.config.additional-location";
    static final String NAME = "spring.config.name";
    static final String MAVEN_RUN = "spring-boot:run";

    /**
     * The test Java files that may hold configuration literals, and which keys each may hold. Every entry must be in
     * use: the real-tree test pins this map to what the scan saw.
     */
    static final Map<String, Set<String>> CONFIG_LITERALS_ALLOWED = Map.ofEntries(
            // Asserts that the stand-in drops exactly the configuration imports (the profile files' .env import and,
            // since plan M2.1, the base file's secrets directory; the expected key names).
            Map.entry("gy/gov/moh/nphrl/labplatform/ApiDocsExposureIT.java", Set.of(IMPORT)),
            // This scanner: the keys it looks for and its planted cases.
            Map.entry(
                    "gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java",
                    Set.of(IMPORT, LOCATION, ADDITIONAL_LOCATION, NAME, MAVEN_RUN)),
            // Asserts that dev and demo import .env, that the base file imports only the secrets directory (plan
            // M2.1: a config tree, no .env, no file: location), and that no packaged file sets a configuration
            // location.
            Map.entry(
                    "gy/gov/moh/nphrl/labplatform/ProfileConfigFilesTest.java",
                    Set.of(IMPORT, LOCATION, ADDITIONAL_LOCATION)),
            // The stand-in leaves the imports out of both files, and its run-time check reports every import except
            // the base file's secrets directory (plan M2.1, deferred item 22).
            Map.entry("gy/gov/moh/nphrl/labplatform/ProfileFilesWithoutDotEnv.java", Set.of(IMPORT)),
            // The run-time check's unit test plants property sources that set the import, allowed or not.
            Map.entry("gy/gov/moh/nphrl/labplatform/ProfileFilesWithoutDotEnvTest.java", Set.of(IMPORT)),
            // Asserts that the test profile's only import is the base file's secrets directory (plan M2.1).
            Map.entry("gy/gov/moh/nphrl/labplatform/TestProfileEnvironmentTests.java", Set.of(IMPORT)),
            // Plants a file named after the import in a temporary secrets directory, which the secrets-directory guard
            // must refuse before Spring Boot follows it (M2-U1 review, note N1; Codex round 2, finding 2); and passes
            // an additional location that is a temporary folder holding only a planted profile file, to prove that
            // profile's configuration is never read (no dev or demo profile, no .env).
            Map.entry(
                    "gy/gov/moh/nphrl/labplatform/shared/internal/SecretsDirectoryGuardTest.java",
                    Set.of(IMPORT, ADDITIONAL_LOCATION)),
            // Amendment 14, correction 2, case B: the second application of the child JVM is given the configuration
            // name of a synthetic YAML file in the test resources (one property, no profile), so that it loads YAML
            // while the first application's logging is live. The first application, started with the arguments of
            // SecondApplicationYamlIT, loads no configuration files (that file's compliant join).
            Map.entry("gy/gov/moh/nphrl/labplatformtest/yaml/SecondApplicationYamlProbe.java", Set.of(NAME)),
            // Amendment 22, step M2.6l: a bare start given a configuration name holding '*', which Spring Boot refuses
            // in StandardConfigDataLocationResolver's constructor before any location is resolved, so no file is
            // loaded (fact 10); the refusal quotes the name, which is the failure the step shows. No profile.
            Map.entry("gy/gov/moh/nphrl/labplatformtest/first/FailedConfigLoadProbe.java", Set.of(NAME)),
            // Amendment 22, step M2.6m: the packaged jar is given the same failing configuration name (a marker and
            // '*') through the environment variable, since a marker never goes on a child's command line; refused
            // before any location is resolved, so no file is loaded. No profile.
            Map.entry("gy/gov/moh/nphrl/labplatform/shared/logging/FirstConfigurationPackagedIT.java", Set.of(NAME)),
            // Main-application plan M4.33e: passes an additional location that is a temporary folder holding only a
            // planted file with the installation's setting, to prove that a mounted file is read beside the
            // environment's variables (no dev or demo profile, no .env).
            Map.entry(
                    "gy/gov/moh/nphrl/labplatform/shared/InstallationGuardStartTest.java",
                    Set.of(ADDITIONAL_LOCATION)));

    private static final String PROFILE_SETTING = "spring\\.profiles\\.(?:active|include|default|group\\.[^=:\\s]+)";
    private static final Pattern ARGUMENT = Pattern.compile("^(?:--|-D)" + PROFILE_SETTING + "=(.*)$", Pattern.DOTALL);
    private static final Pattern CHILD_VARIABLE =
            Pattern.compile("^SPRING_PROFILES_(?:ACTIVE|INCLUDE|DEFAULT|GROUP_[A-Z0-9_]+)(?:=(.*))?$", Pattern.DOTALL);
    private static final Pattern PROPERTY =
            Pattern.compile("^" + PROFILE_SETTING + "\\s*[=:]\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern PROPERTY_KEY = Pattern.compile("^" + PROFILE_SETTING + "$");
    private static final Pattern PROFILE_CALL =
            Pattern.compile("(@ActiveProfiles|\\bsetAdditionalProfiles|\\.profiles)\\s*\\(");
    private static final Pattern ENVIRONMENT_CALL =
            Pattern.compile("\\b(setActiveProfiles|addActiveProfile|setDefaultProfiles)\\s*\\(");
    private static final Pattern CONTEXT_RUNNER =
            Pattern.compile("^new\\s+(?:Reactive|Web)?(?:Web)?ApplicationContextRunner\\b");
    private static final Pattern PLACEHOLDER = Pattern.compile("\"#(\\d+)\"");
    private static final Pattern NEXT_LITERAL = Pattern.compile("^\\s*,\\s*\"#(\\d+)\"");
    /**
     * The calls that hand a literal argument straight to Spring, the only ones (besides annotations) whose direct
     * literal argument the scan counts as a resolved profile value ({@link #isCompleteLiteral}).
     */
    static final Set<String> SINKS = Set.of(
            "run",
            "profiles",
            "setAdditionalProfiles",
            "setActiveProfiles",
            "properties",
            "withPropertyValues",
            "setProperty",
            "setDefaultProperties");
    /**
     * Unresolved profile sources in a real test file, reviewed and pinned (Codex round 3): file to the sources, each as
     * "how (literal value)". Each listed source is consumed once and is then not a start; a new or changed unresolved
     * source in the file is a start as usual. The real-tree test pins that every entry is in use.
     */
    static final Map<String, List<String>> REVIEWED_UNRESOLVED = Map.of(
            // start() builds its ci arguments in new ArrayList<>(List.of(...)) to append the extras of each test; the
            // literal names ci only. The file names dev and demo for its refused-start test, which is the start.
            "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java",
            List.of("command-line profile argument (ci)"),
            // Code review of unit M4-C1a, round 1, suggestion 6: the demo-profile case sets the profile constant on a
            // MockEnvironment it hands to a SyntheticSeeder built by hand, never to an application; the file's only
            // application start (its builder) runs the ci profile. Counted as a start since the constant names demo.
            "gy/gov/moh/nphrl/labplatform/seed/internal/SeedResetAppendOnlyIT.java",
            List.of("setActiveProfiles on an environment an application loads ()"));

    /**
     * Fragments of a profile key, compared in lower case. A literal holding one that is not a whole key or key=value
     * form the scan reads is a piece of an assembled key: an unresolved start ({@link #PARTIAL_KEY}).
     */
    static final List<String> PROFILE_FRAGMENTS = List.of(
            "spring.profiles",
            "profiles.active",
            "profiles.default",
            "profiles.include",
            "profiles.group",
            "spring_profiles",
            "profiles_active",
            "profiles_default",
            "profiles_include",
            "profiles_group");

    static final String PARTIAL_KEY = "partial profile key";

    /**
     * The files whose partial profile keys are not starts, each with its reason; pinned in the real-tree test, so the
     * entry must be in use. This scanner holds the fragments in its own patterns, its fragment list and the planted
     * sources it writes into a temporary directory; none of them starts an application.
     */
    static final Set<String> PARTIAL_KEYS_EXEMPT = Set.of("gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java");

    private static final Pattern STAND_IN_APPLY =
            Pattern.compile("\\bProfileFilesWithoutDotEnv\\s*\\.\\s*apply\\s*\\(");
    /** Right after the {@code "--spring.config.name="} literal: the constant, then the end of the argument. */
    private static final Pattern JOINED_ALONE =
            Pattern.compile("^\\s*\\+\\s*ProfileFilesWithoutDotEnv\\s*\\.\\s*NO_CONFIG_FILES\\s*[,)]");
    /** Right before the argument list that holds a compliant join. */
    private static final Pattern RUN_OR_ADD = Pattern.compile("\\.\\s*(?:run|add)\\s*$");

    private static final String CONFIG_NAME_ARGUMENT = "--spring.config.name=";
    private static final Pattern HANDS_OVER_ENVIRONMENT = Pattern.compile(
            "\\.setEnvironment\\s*\\(|\\bSpringApplicationBuilder\\b|\\bConfigDataApplicationContextInitializer\\b");
    private static final Pattern CONFIG_DATA_INITIALIZER =
            Pattern.compile("\\bConfigDataApplicationContextInitializer\\b");
    private static final Pattern CONFIGURATION_PROFILE_PROPERTY =
            Pattern.compile("^spring\\.profiles\\.(?:active|include|default|group\\.)");
    private static final Pattern CONFIGURATION_FILE = Pattern.compile("^application[^/]*\\.(?:ya?ml|properties)$");

    @Test
    void everyTestThatStartsDevOrDemoUsesTheStandIn() {
        Scan scan = scan(NoAiServiceInMvpTest.moduleDirectory());

        // Not vacuous: it read the test tree and recognised the known starts through the stand-in.
        List<String> java = scan.visited().get(TEST_JAVA_ROOT);
        assertThat(java).as("test Java files scanned").hasSizeGreaterThanOrEqualTo(270);
        assertThat(java)
                .contains(
                        "gy/gov/moh/nphrl/labplatform/ProfileFilesWithoutDotEnv.java",
                        "gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java",
                        "gy/gov/moh/nphrl/labplatform/seed/internal/ClinicalSeedIT.java");
        // Every start of dev or demo in the tree, by kind: a new one is added here on purpose, after review.
        assertThat(scan.startsWithStandIn())
                .containsExactly(
                        "gy/gov/moh/nphrl/labplatform/ApiDocsExposureIT.java",
                        "gy/gov/moh/nphrl/labplatform/EnvironmentAiKeyProbe.java",
                        "gy/gov/moh/nphrl/labplatform/jobs/internal/PurgeSwitchStartupIT.java",
                        "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java");
        assertThat(scan.startsWithoutConfigFiles())
                .containsExactly(
                        "gy/gov/moh/nphrl/labplatform/LoggingPinsIT.java",
                        // Plan M2.6b: the wiring of the logging configuration, in every profile, as LoggingPinsIT does.
                        "gy/gov/moh/nphrl/labplatform/LoggingRedactionIT.java");
        // Starts and compliant joins per file (privacy note N3), so a second start in a known file fails. Each file has
        // one start of dev or demo and one join (PurgeSwitchStartupIT, Amendment 18: its refused dev and demo start,
        // one parameterized call; PurgeSwitchDeploymentStartupIT's four starts, refused with no profile, with ci,test
        // and with no profile under lazy initialisation, and allowed in exactly ci under lazy initialisation, are not
        // starts of dev or demo: that file names neither profile in any literal, so its blank profile arguments count
        // for no profile and it has no start). EnvironmentAiKeyProbe's join sits in a condition: in its dotenv mode the
        // one start runs outside the rule on purpose, reading the synthetic .env EnvironmentAiKeyIT writes in a
        // temporary directory (the D110 case that a key in a .env has no effect), and the probe's run-time check must
        // then see that file. No other file starts dev or demo outside the rule. Plan M2.6c: three bare starts in the
        // test profile only (CookieParserLoggingIT, ServletContainerLoggingIT, StartupFailureLoggingIT), no start of
        // dev or demo, each with the compliant join so that it loads no configuration files either. Plan M2.6f: the
        // child JVMs of LibraryDebugLiftIT (the probe's starts and the refused start without the test classes, two
        // joins) and of HibernateEntityDumpIT (one join, for its M2.6f cases and case A of Amendment 14, correction 2),
        // no start of dev or demo. Amendment 14, correction 2, case B: the child JVM of SecondApplicationYamlIT (one
        // join, for the probe's first application), no start of dev or demo. Amendment 22, step M2.6k: the child JVM of
        // LoggingWiringIT (one join, for the probe's bare application), no start of dev or demo. Step M2.6n: the probe
        // of FirstConfigurationLifecycleIT (one join, in the one method that makes every bare start's arguments;
        // step M2.6o), no start of dev or demo. Step M2.6p: JulRouteProbe of FirstConfigurationIT (one join, likewise),
        // no start of dev or demo.
        assertThat(scan.counts())
                .isEqualTo(Map.ofEntries(
                        Map.entry("gy/gov/moh/nphrl/labplatform/ApiDocsExposureIT.java", new Counts(1, 1)),
                        Map.entry("gy/gov/moh/nphrl/labplatform/CookieParserLoggingIT.java", new Counts(0, 1)),
                        Map.entry("gy/gov/moh/nphrl/labplatform/EnvironmentAiKeyProbe.java", new Counts(1, 1)),
                        Map.entry("gy/gov/moh/nphrl/labplatform/LoggingPinsIT.java", new Counts(1, 1)),
                        Map.entry("gy/gov/moh/nphrl/labplatform/LoggingRedactionIT.java", new Counts(1, 1)),
                        Map.entry("gy/gov/moh/nphrl/labplatform/ServletContainerLoggingIT.java", new Counts(0, 1)),
                        Map.entry("gy/gov/moh/nphrl/labplatform/StartupFailureLoggingIT.java", new Counts(0, 1)),
                        Map.entry(
                                "gy/gov/moh/nphrl/labplatform/jobs/internal/PurgeSwitchStartupIT.java",
                                new Counts(1, 1)),
                        Map.entry(
                                "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java", new Counts(1, 1)),
                        Map.entry(
                                "gy/gov/moh/nphrl/labplatform/shared/logging/HibernateEntityDumpIT.java",
                                new Counts(0, 1)),
                        Map.entry(
                                "gy/gov/moh/nphrl/labplatform/shared/logging/LibraryDebugLiftIT.java",
                                new Counts(0, 2)),
                        Map.entry("gy/gov/moh/nphrl/labplatform/shared/logging/LoggingWiringIT.java", new Counts(0, 1)),
                        Map.entry(
                                "gy/gov/moh/nphrl/labplatform/shared/logging/FirstConfigurationLifecycleProbe.java",
                                new Counts(0, 1)),
                        Map.entry("gy/gov/moh/nphrl/labplatformtest/first/JulRouteProbe.java", new Counts(0, 1)),
                        Map.entry(
                                "gy/gov/moh/nphrl/labplatform/shared/logging/SecondApplicationYamlIT.java",
                                new Counts(0, 1))));
        // Every allow-list entry is in use, with exactly its keys; the partial-key exemption likewise.
        assertThat(scan.allowedConfigLiterals()).isEqualTo(CONFIG_LITERALS_ALLOWED);
        assertThat(scan.partialKeysExempted()).isEqualTo(PARTIAL_KEYS_EXEMPT);
        // The reviewed unresolved sources, exactly (Codex round 3): QcBackfillStartupIT's ci arguments in List.of.
        assertThat(scan.reviewedUnresolved()).isEqualTo(REVIEWED_UNRESOLVED);
        assertThat(scan.visited().get(TEST_RESOURCES_ROOT)).containsExactly("application-test.yaml");

        assertThat(scan.violations())
                .as("test files that start dev or demo without ProfileFilesWithoutDotEnv, or hold a configuration"
                        + " location, import, name or Maven start (plan section 2.1, M1.8): pass"
                        + " \"--spring.config.name=\" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES alone, and"
                        + " ProfileFilesWithoutDotEnv.apply to load the profile files without their .env import")
                .isEmpty();
    }

    @Test
    void theScanFindsAPlantedStart(@TempDir Path module) throws IOException {
        plantJava(module, "CommandLineDev", """
                class CommandLineDev {
                    void start() { application.run("--spring.profiles.active=dev", "--server.port=0"); }
                }
                """);
        plantJava(module, "VariableProfile", """
                class VariableProfile {
                    @ValueSource(strings = {"ci", "demo"})
                    void start(String profile) { application.run("--spring.profiles.active=" + profile); }
                }
                """);
        plantJava(module, "SystemPropertyArgument", """
                class SystemPropertyArgument {
                    List<String> arguments = List.of("-Dspring.profiles.include=ci,dev");
                }
                """);
        plantJava(module, "ChildVariable", """
                class ChildVariable {
                    void start() { environment.put("SPRING_PROFILES_ACTIVE", "demo"); }
                }
                """);
        plantJava(module, "AnnotatedDemo", """
                @SpringBootTest
                @ActiveProfiles({"ci", "demo"})
                class AnnotatedDemo {}
                """);
        plantJava(module, "PropertyDev", """
                @SpringBootTest(properties = {"labplatform.seed.enabled=true", "spring.profiles.active=dev"})
                class PropertyDev {}
                """);
        plantJava(module, "SystemPropertyKey", """
                class SystemPropertyKey {
                    void start() { System.setProperty("spring.profiles.active", "demo"); }
                }
                """);
        plantJava(module, "AdditionalProfiles", """
                class AdditionalProfiles {
                    void start() { application.setAdditionalProfiles("dev"); }
                }
                """);
        plantJava(module, "BuilderProfiles", """
                class BuilderProfiles {
                    void start() { new SpringApplicationBuilder(Planted.class).profiles("demo").run(); }
                }
                """);
        plantJava(module, "EnvironmentHandedOver", """
                class EnvironmentHandedOver {
                    void start() {
                        StandardEnvironment environment = new StandardEnvironment();
                        environment.setActiveProfiles("dev");
                        application.setEnvironment(environment);
                    }
                }
                """);
        plantJava(module, "RunnerWithConfigData", """
                class RunnerWithConfigData {
                    void start() {
                        new ApplicationContextRunner()
                                .withInitializer(new ConfigDataApplicationContextInitializer())
                                .withPropertyValues("spring.profiles.active=demo");
                    }
                }
                """);
        plantJava(module, "StandInOnlyInAComment", """
                class StandInOnlyInAComment {
                    @ValueSource(strings = {"dev"})
                    void start(String profile) {
                        // ProfileFilesWithoutDotEnv.apply(application, profile); ProfileFilesWithoutDotEnv.NO_CONFIG_FILES
                        application.run("--spring.profiles.active=" + profile);
                    }
                }
                """);
        // The no-file name only through a variable, apply( without it, or another name: still violations.
        plantJava(module, "NoConfigFilesViaVariable", """
                class NoConfigFilesViaVariable {
                    @ValueSource(strings = {"demo"})
                    void start(String profile) {
                        String name = ProfileFilesWithoutDotEnv.NO_CONFIG_FILES;
                        application.run("--spring.profiles.active=" + profile, "--spring.config.name=" + name);
                    }
                }
                """);
        plantJava(module, "ApplyWithoutConfigName", """
                class ApplyWithoutConfigName {
                    @ValueSource(strings = {"dev"})
                    void start(String profile) {
                        ProfileFilesWithoutDotEnv.apply(application, profile);
                        application.run("--spring.profiles.active=" + profile);
                    }
                }
                """);
        plantJava(module, "OtherConfigName", """
                class OtherConfigName {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        application.run("--spring.profiles.active=" + profile, "--spring.config.name=no-files-at-all");
                    }
                }
                """);
        // Not starts of dev or demo, or starts that load no configuration files: none is reported.
        plantJava(module, "NoConfigFiles", """
                class NoConfigFiles {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        application.run("--spring.profiles.active=" + profile,
                                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
                    }
                }
                """);
        plantJava(module, "WithStandIn", """
                class WithStandIn {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        ProfileFilesWithoutDotEnv.apply(application, profile);
                        application.run("--spring.profiles.active=" + profile,
                                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
                    }
                }
                """);
        plantJava(module, "CiOnly", """
                @ActiveProfiles("ci")
                class CiOnly {
                    void start() { application.run("--spring.profiles.active=ci", "--spring.profiles.include=test"); }
                    String text = "development";
                }
                """);
        plantJava(module, "RunnerAndMockEnvironment", """
                class RunnerAndMockEnvironment {
                    void rule() {
                        new ApplicationContextRunner()
                                .withUserConfiguration(Planted.class)
                                .withPropertyValues("spring.profiles.active=dev");
                        MockEnvironment environment = new MockEnvironment();
                        environment.setActiveProfiles("demo");
                    }
                }
                """);
        plantJava(module, "CommentsAndTextBlocks", """
                /** Starts {@code "--spring.profiles.active=dev"} with @ActiveProfiles("dev"). */
                class CommentsAndTextBlocks {
                    // application.run("--spring.profiles.active=dev");
                    /* @ActiveProfiles("demo") setAdditionalProfiles("dev") */
                    String block = \"""
                            application.run("--spring.profiles.active=dev");
                            \""";
                    String url = "http://localhost/dev"; // a URL is not a comment
                }
                """);
        // Review round 1, Codex 1: the configuration name must be exactly the literal joined to the constant, alone.
        plantJava(module, "ConfigNameWithApplication", """
                class ConfigNameWithApplication {
                    @ValueSource(strings = {"dev"})
                    void start(String profile) {
                        application.run("--spring.profiles.active=" + profile,
                                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES + ",application");
                    }
                }
                """);
        plantJava(module, "ConfigNameConcatenated", """
                class ConfigNameConcatenated {
                    @ValueSource(strings = {"demo"})
                    void start(String profile) {
                        application.run("--spring.profiles.active=" + profile,
                                ("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES).concat(",application"));
                    }
                }
                """);
        plantJava(module, "ConfigNameAfterPrefix", """
                class ConfigNameAfterPrefix {
                    @ValueSource(strings = {"dev"})
                    void start(String profile) {
                        application.run("--spring.profiles.active=" + profile,
                                prefix() + "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
                    }
                }
                """);
        plantJava(module, "ConfigNameJoined", """
                class ConfigNameJoined {
                    @ValueSource(strings = {"demo"})
                    void start(String profile) {
                        application.run("--spring.profiles.active=" + profile,
                                String.join(",", "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES, "application"));
                    }
                }
                """);
        plantJava(module, "ConfigNameTwice", """
                class ConfigNameTwice {
                    @ValueSource(strings = {"dev"})
                    void start(String profile) {
                        application.run("--spring.profiles.active=" + profile,
                                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES,
                                "--spring.config.name=application");
                    }
                }
                """);
        // Privacy N3: one correct join does not excuse a second start in the same file.
        plantJava(module, "TwoStartsOneJoin", """
                class TwoStartsOneJoin {
                    @ValueSource(strings = {"dev"})
                    void first(String profile) {
                        application.run("--spring.profiles.active=" + profile,
                                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
                    }
                    void second() { other.run("--spring.profiles.active=demo"); }
                }
                """);
        // Review round 1, Codex 2: a literal profile beside an unresolved one still counts the file's dev and demo.
        plantJava(module, "MixedBuilderProfiles", """
                class MixedBuilderProfiles {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { new SpringApplicationBuilder(Planted.class).profiles("ci", profile).run(); }
                }
                """);
        plantJava(module, "MixedArgument", """
                class MixedArgument {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run("--spring.profiles.active=ci," + profile); }
                }
                """);
        plantJava(module, "MixedChildVariable", """
                class MixedChildVariable {
                    @ValueSource(strings = {"demo"})
                    void start(String profile) { environment.put("SPRING_PROFILES_ACTIVE", "ci," + profile); }
                }
                """);
        // Privacy N1: the default profile, and a group in the Java property form.
        plantJava(module, "DefaultArgument", """
                class DefaultArgument {
                    void start() { application.run("--spring.profiles.default=dev"); }
                }
                """);
        plantJava(module, "DefaultChildVariable", """
                class DefaultChildVariable {
                    void start() { environment.put("SPRING_PROFILES_DEFAULT", "demo"); }
                }
                """);
        plantJava(module, "DefaultProperty", """
                @SpringBootTest(properties = "spring.profiles.default=dev")
                class DefaultProperty {}
                """);
        plantJava(module, "GroupProperty", """
                class GroupProperty {
                    void start() { System.setProperty("spring.profiles.group.local", "demo"); }
                }
                """);
        // Codex round 2, finding 1: a value is resolved only when it is provably a complete literal.
        plantJava(module, "ConcatProfile", """
                class ConcatProfile {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run("--spring.profiles.active=ci,".concat(profile)); }
                }
                """);
        plantJava(module, "ParenthesizedLiteral", """
                class ParenthesizedLiteral {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run(("--spring.profiles.active=ci,") + profile); }
                }
                """);
        plantJava(module, "FormattedProfile", """
                class FormattedProfile {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run("--spring.profiles.active=ci,%s".formatted(profile)); }
                }
                """);
        plantJava(module, "JoinedArgument", """
                class JoinedArgument {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run(String.join(",", "--spring.profiles.active=ci", profile)); }
                }
                """);
        plantJava(module, "AppendedArgument", """
                class AppendedArgument {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        String argument = "--spring.profiles.active=ci";
                        argument += "," + profile;
                        application.run(argument);
                    }
                }
                """);
        plantJava(module, "TernaryArgument", """
                class TernaryArgument {
                    @ValueSource(strings = {"dev"})
                    void start(String profile, boolean fast) {
                        String assembled = "--spring.profiles." + "active=" + profile;
                        application.run(fast ? assembled : "--spring.profiles.active=ci");
                    }
                }
                """);
        plantJava(module, "BuilderPropertiesTransformed", """
                class BuilderPropertiesTransformed {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        new SpringApplicationBuilder(Planted.class).properties("spring.profiles.active=ci,".concat(profile)).run();
                    }
                }
                """);
        plantJava(module, "DefaultPropertiesTransformed", """
                class DefaultPropertiesTransformed {
                    @ValueSource(strings = {"demo"})
                    void start(String profile) {
                        application.setDefaultProperties(Map.of("spring.profiles.active", "ci,".concat(profile)));
                    }
                }
                """);
        plantJava(module, "ConstantPrefix", """
                class ConstantPrefix {
                    static final String PREFIX = "--spring.profiles.active=ci,";
                    @ValueSource(strings = {"dev"})
                    void start(String profile) { application.run(PREFIX + profile); }
                }
                """);
        // Follow-up to round 2, finding 1: a profile key assembled from pieces.
        plantJava(module, "SplitArgument", """
                class SplitArgument {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run("--spring.profiles." + "active=ci," + profile); }
                }
                """);
        plantJava(module, "SplitPrefix", """
                class SplitPrefix {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run("--spring." + "profiles.active=" + profile); }
                }
                """);
        plantJava(module, "SplitVariable", """
                class SplitVariable {
                    @ValueSource(strings = {"demo"})
                    void start(String profile) { environment.put("SPRING_" + "PROFILES_ACTIVE", profile); }
                }
                """);
        // include is read like active in every form (argument, property, child variable; the configuration file form
        // is application-planted.yaml below).
        plantJava(module, "IncludeForms", """
                class IncludeForms {
                    void start() {
                        application.run("--spring.profiles.include=dev");
                        System.setProperty("spring.profiles.include", "demo");
                        environment.put("SPRING_PROFILES_INCLUDE", "dev");
                    }
                }
                """);
        // Chosen strict: a profile setting or key piece in a message is reported in a file that names dev or demo
        // (reword the message); the real tree has none.
        plantJava(module, "ProfileSettingInMessage", """
                class ProfileSettingInMessage {
                    @ValueSource(strings = {"dev"})
                    void check(String profile) {
                        assertThat(profile).as("spring.profiles.active=ci is expected").isNotNull();
                        log.info("profiles.active was {}", profile);
                    }
                }
                """);
        // The exemption for partial keys is this scanner's path only, and only for partial keys.
        plantJavaAt(module, "gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java", """
                class DotEnvStandInScanTest {
                    String piece = "profiles.active=dev";
                    void start() { application.run("--spring.profiles.active=dev"); }
                }
                """);
        // Complete literals naming only ci, in a file that names dev: not reported (the rule does not over-report).
        // Since Codex round 3: direct sink arguments and annotation values only.
        plantJava(module, "CompleteCiLiterals", """
                @SpringBootTest(properties = {"labplatform.seed.enabled=true", "spring.profiles.default=ci"})
                @ActiveProfiles("ci")
                class CompleteCiLiterals {
                    @ValueSource(strings = {"dev"})
                    void start(String other) {
                        application.run("--spring.profiles.active=ci", "--server.port=0");
                        System.setProperty("spring.profiles.active", "ci");
                        new SpringApplicationBuilder(Planted.class).properties("spring.profiles.include=ci").profiles("ci").run();
                    }
                }
                """);
        // The former negative case's variable, ArrayList and Map.of members: through a container, so now reported.
        plantJava(module, "CiThroughContainers", """
                class CiThroughContainers {
                    static final String CI = "--spring.profiles.active=ci";
                    @ValueSource(strings = {"dev"})
                    void start(String other) {
                        application.run(CI);
                        List<String> arguments = new ArrayList<>(List.of("--spring.profiles.include=ci", "--server.port=0"));
                        application.setDefaultProperties(Map.of("spring.profiles.active", "ci"));
                    }
                }
                """);
        // Codex round 4, suggestion 1: an array literal of literals written directly in a profile call is consumed in
        // place (not reported); anything else in it, or an array through a variable or another call, is unresolved.
        plantJava(module, "ProfileArrayCi", """
                class ProfileArrayCi {
                    @ValueSource(strings = {"dev"})
                    void start(String other) { new SpringApplicationBuilder(Planted.class).profiles(new String[] {"ci"}).run(); }
                }
                """);
        plantJava(module, "ProfileArrayMixed", """
                class ProfileArrayMixed {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { new SpringApplicationBuilder(Planted.class).profiles(new String[] {"ci", profile}).run(); }
                }
                """);
        plantJava(module, "ProfileArrayJoined", """
                class ProfileArrayJoined {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { new SpringApplicationBuilder(Planted.class).profiles(new String[] {"ci," + profile}).run(); }
                }
                """);
        plantJava(module, "ProfileArrayThroughVariable", """
                class ProfileArrayThroughVariable {
                    @ValueSource(strings = {"dev"})
                    void start(String other) {
                        String[] names = new String[] {"ci"};
                        new SpringApplicationBuilder(Planted.class).profiles(names).run();
                    }
                }
                """);
        plantJava(module, "ProfileArrayThroughCall", """
                class ProfileArrayThroughCall {
                    @ValueSource(strings = {"dev"})
                    void start(String other) { new SpringApplicationBuilder(Planted.class).profiles(Arrays.copyOf(new String[] {"ci"}, 1)).run(); }
                }
                """);
        // Codex round 3, finding 1: a collection or array inside a transforming consumer.
        plantJava(module, "JoinedList", """
                class JoinedList {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run(String.join(",", List.of("--spring.profiles.active=ci", profile))); }
                }
                """);
        plantJava(module, "JoinedArray", """
                class JoinedArray {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) { application.run(String.join(",", new String[] {"--spring.profiles.active=ci", profile})); }
                }
                """);
        // Codex round 3, finding 2: a local alias mutated.
        plantJava(module, "AliasedArgument", """
                class AliasedArgument {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        String prefix = "--spring.profiles.active=ci,";
                        String argument = prefix;
                        argument += profile;
                        application.run(argument);
                    }
                }
                """);
        plantJava(module, "ListJoinedLater", """
                class ListJoinedLater {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        List<String> parts = new ArrayList<>();
                        parts.add("--spring.profiles.active=ci");
                        parts.add(profile);
                        application.run(String.join(",", parts));
                    }
                }
                """);
        plantJava(module, "MapThroughVariable", """
                class MapThroughVariable {
                    @ValueSource(strings = {"dev", "demo"})
                    void start(String profile) {
                        Map<String, Object> defaults = new HashMap<>(Map.of("spring.profiles.active", "ci"));
                        defaults.replaceAll((key, value) -> value + "," + profile);
                        application.setDefaultProperties(defaults);
                    }
                }
                """);
        // A reviewed unresolved source is excused once, at its own path only: a second one in that file is a start.
        plantJavaAt(module, "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java", """
                class QcBackfillStartupIT {
                    @ValueSource(strings = {"dev"})
                    void start(String profile) {
                        List<String> args = new ArrayList<>(List.of("--spring.profiles.active=ci"));
                        List<String> more = new ArrayList<>(List.of("--spring.profiles.active=ci"));
                    }
                }
                """);
        // Privacy N2: a configuration location, import or name, or a Maven start, in any test (no profile needed).
        plantJava(module, "ConfigLocationLiterals", """
                class ConfigLocationLiterals {
                    void start() {
                        application.run("--spring.config.import=optional:file:planted.properties");
                        application.run("--spring.config.location=file:planted/");
                        System.setProperty("spring.config.additional-location", "file:planted/");
                        environment.put("SPRING_CONFIG_IMPORT", "optional:file:planted.properties");
                        environment.put("SPRING_CONFIG_LOCATION", "file:planted/");
                        environment.put("SPRING_CONFIG_ADDITIONAL_LOCATION", "file:planted/");
                        new ProcessBuilder("mvnw", "spring-boot:run").start();
                        environment.put("SPRING_CONFIG_NAME", "application");
                    }
                }
                """);
        // An allow-listed file may hold only its listed key: the import passes here, the location does not.
        plantJavaAt(module, "gy/gov/moh/nphrl/labplatform/TestProfileEnvironmentTests.java", """
                class TestProfileEnvironmentTests {
                    void check() {
                        environment.getProperty("spring.config.import");
                        environment.getProperty("spring.config.location");
                    }
                }
                """);
        Path resources = module.resolve(TEST_RESOURCES_ROOT);
        Files.writeString(
                resources.resolve("application-planted.yaml"),
                "spring:\n  profiles:\n    include:\n      - ci\n      - demo\n",
                StandardCharsets.UTF_8);
        // The key is assembled, so this file does not itself set a group (the scan reads it too).
        Files.writeString(
                resources.resolve("application-grouped.properties"),
                String.join(".", "spring", "profiles", "group", "local") + "=dev,other\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                resources.resolve("application-fallback.yaml"),
                "spring:\n  profiles:\n    default: dev\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                resources.resolve("application-imported.yaml"),
                "spring:\n  config:\n    import: optional:file:planted.properties\n",
                StandardCharsets.UTF_8);
        Files.writeString(resources.resolve("application-clean.yaml"), "labplatform:\n  qc:\n    enabled: true\n");
        // Not a configuration file name: never read. (The key is assembled so this file plants no start in itself.)
        Files.writeString(
                resources.resolve("other.properties"), String.join(".", "spring", "profiles", "active") + "=dev\n");

        Scan scan = scan(module);

        String planted = "gy/gov/moh/nphrl/labplatform/planted/";
        String allowListed = "gy/gov/moh/nphrl/labplatform/TestProfileEnvironmentTests.java";
        assertThat(scan.violations())
                .containsOnlyKeys(
                        planted + "ProfileArrayMixed.java",
                        planted + "ProfileArrayJoined.java",
                        planted + "ProfileArrayThroughVariable.java",
                        planted + "ProfileArrayThroughCall.java",
                        planted + "CiThroughContainers.java",
                        planted + "JoinedList.java",
                        planted + "JoinedArray.java",
                        planted + "AliasedArgument.java",
                        planted + "ListJoinedLater.java",
                        planted + "MapThroughVariable.java",
                        "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java",
                        planted + "SplitArgument.java",
                        planted + "SplitPrefix.java",
                        planted + "SplitVariable.java",
                        planted + "IncludeForms.java",
                        planted + "ProfileSettingInMessage.java",
                        "gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java",
                        planted + "ConcatProfile.java",
                        planted + "ParenthesizedLiteral.java",
                        planted + "FormattedProfile.java",
                        planted + "JoinedArgument.java",
                        planted + "AppendedArgument.java",
                        planted + "TernaryArgument.java",
                        planted + "BuilderPropertiesTransformed.java",
                        planted + "DefaultPropertiesTransformed.java",
                        planted + "ConstantPrefix.java",
                        planted + "ConfigNameWithApplication.java",
                        planted + "ConfigNameConcatenated.java",
                        planted + "ConfigNameAfterPrefix.java",
                        planted + "ConfigNameJoined.java",
                        planted + "ConfigNameTwice.java",
                        planted + "TwoStartsOneJoin.java",
                        planted + "MixedBuilderProfiles.java",
                        planted + "MixedArgument.java",
                        planted + "MixedChildVariable.java",
                        planted + "DefaultArgument.java",
                        planted + "DefaultChildVariable.java",
                        planted + "DefaultProperty.java",
                        planted + "GroupProperty.java",
                        planted + "ConfigLocationLiterals.java",
                        allowListed,
                        "application-fallback.yaml",
                        "application-imported.yaml",
                        planted + "CommandLineDev.java",
                        planted + "VariableProfile.java",
                        planted + "SystemPropertyArgument.java",
                        planted + "ChildVariable.java",
                        planted + "AnnotatedDemo.java",
                        planted + "PropertyDev.java",
                        planted + "SystemPropertyKey.java",
                        planted + "AdditionalProfiles.java",
                        planted + "BuilderProfiles.java",
                        planted + "EnvironmentHandedOver.java",
                        planted + "RunnerWithConfigData.java",
                        planted + "StandInOnlyInAComment.java",
                        planted + "NoConfigFilesViaVariable.java",
                        planted + "ApplyWithoutConfigName.java",
                        planted + "OtherConfigName.java",
                        "application-planted.yaml",
                        "application-grouped.properties");
        assertThat(scan.violations().get(planted + "CommandLineDev.java"))
                .containsExactly("line 2: command-line profile argument (dev)");
        assertThat(scan.violations().get(planted + "VariableProfile.java"))
                .containsExactly("line 3: command-line profile argument (demo, from a variable)");
        // Since Codex round 3, a literal in List.of or in put(...) is not consumed in place: unresolved.
        assertThat(scan.violations().get(planted + "SystemPropertyArgument.java"))
                .containsExactly("line 2: command-line profile argument (dev, from a variable)");
        assertThat(scan.violations().get(planted + "ChildVariable.java"))
                .containsExactly("line 2: child process profile variable (demo, from a variable)");
        assertThat(scan.violations().get(planted + "AnnotatedDemo.java"))
                .containsExactly("line 2: @ActiveProfiles (demo)");
        assertThat(scan.violations().get(planted + "PropertyDev.java"))
                .containsExactly("line 1: profile property (dev)");
        assertThat(scan.violations().get(planted + "SystemPropertyKey.java"))
                .containsExactly("line 2: profile property (demo)");
        assertThat(scan.violations().get(planted + "AdditionalProfiles.java"))
                .containsExactly("line 2: setAdditionalProfiles (dev)");
        assertThat(scan.violations().get(planted + "BuilderProfiles.java")).containsExactly("line 2: .profiles (demo)");
        assertThat(scan.violations().get(planted + "EnvironmentHandedOver.java"))
                .containsExactly("line 4: setActiveProfiles on an environment an application loads (dev)");
        assertThat(scan.violations().get(planted + "RunnerWithConfigData.java"))
                .containsExactly("line 5: profile property (demo)");
        assertThat(scan.violations().get(planted + "StandInOnlyInAComment.java"))
                .containsExactly("line 5: command-line profile argument (dev, from a variable)");
        assertThat(scan.violations().get(planted + "NoConfigFilesViaVariable.java"))
                .containsExactly(
                        "line 5: command-line profile argument (demo, from a variable)",
                        "line 5: configuration literal (spring.config.name)");
        assertThat(scan.violations().get(planted + "ApplyWithoutConfigName.java"))
                .containsExactly("line 5: command-line profile argument (dev, from a variable)");
        assertThat(scan.violations().get(planted + "OtherConfigName.java"))
                .containsExactly(
                        "line 4: command-line profile argument (demo, dev, from a variable)",
                        "line 4: configuration literal (spring.config.name)");
        assertThat(scan.violations().get("application-planted.yaml"))
                .containsExactly("spring.profiles.include[1] (demo)");
        assertThat(scan.violations().get("application-grouped.properties"))
                .containsExactly("spring.profiles.group.local (dev)");

        // Codex 1: anything but the literal joined to the constant, alone as an argument of run( or add(.
        assertThat(scan.violations().get(planted + "ConfigNameWithApplication.java"))
                .containsExactly(
                        "line 4: command-line profile argument (dev, from a variable)",
                        "line 5: configuration literal (spring.config.name)");
        assertThat(scan.violations().get(planted + "ConfigNameConcatenated.java"))
                .containsExactly(
                        "line 4: command-line profile argument (demo, from a variable)",
                        "line 5: configuration literal (spring.config.name)");
        assertThat(scan.violations().get(planted + "ConfigNameAfterPrefix.java"))
                .containsExactly(
                        "line 4: command-line profile argument (dev, from a variable)",
                        "line 5: configuration literal (spring.config.name)");
        assertThat(scan.violations().get(planted + "ConfigNameJoined.java"))
                .containsExactly(
                        "line 4: command-line profile argument (demo, from a variable)",
                        "line 5: configuration literal (spring.config.name)");
        // A second configuration name is joined to the first by Spring Boot: flagged although the start has its join.
        assertThat(scan.violations().get(planted + "ConfigNameTwice.java"))
                .containsExactly("line 6: configuration literal (spring.config.name)");
        // N3: two starts, one join.
        assertThat(scan.violations().get(planted + "TwoStartsOneJoin.java"))
                .containsExactly(
                        "line 4: command-line profile argument (dev, from a variable)",
                        "line 7: command-line profile argument (demo)",
                        "2 starts of dev or demo, 1 with the stand-in's no-file configuration name");
        // Codex 2: a literal profile beside an unresolved part.
        assertThat(scan.violations().get(planted + "MixedBuilderProfiles.java"))
                .containsExactly("line 3: .profiles (demo, dev, from a variable)");
        assertThat(scan.violations().get(planted + "MixedArgument.java"))
                .containsExactly("line 3: command-line profile argument (demo, dev, from a variable)");
        assertThat(scan.violations().get(planted + "MixedChildVariable.java"))
                .containsExactly("line 3: child process profile variable (demo, from a variable)");
        // Codex round 2, finding 1: transformed, parenthesized, joined, mutated, ternary and constant-prefixed values.
        String both = " (demo, dev, from a variable)";
        assertThat(scan.violations().get(planted + "ConcatProfile.java"))
                .containsExactly("line 3: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "ParenthesizedLiteral.java"))
                .containsExactly("line 3: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "FormattedProfile.java"))
                .containsExactly("line 3: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "JoinedArgument.java"))
                .containsExactly("line 3: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "AppendedArgument.java"))
                .containsExactly("line 4: command-line profile argument" + both);
        // Since the follow-up, the assembled branch's key piece is a start of its own.
        assertThat(scan.violations().get(planted + "TernaryArgument.java"))
                .containsExactly(
                        "line 4: partial profile key (dev, from a variable)",
                        "line 5: command-line profile argument (dev, from a variable)");
        assertThat(scan.violations().get(planted + "BuilderPropertiesTransformed.java"))
                .containsExactly("line 4: profile property" + both);
        assertThat(scan.violations().get(planted + "DefaultPropertiesTransformed.java"))
                .containsExactly("line 4: profile property (demo, from a variable)");
        assertThat(scan.violations().get(planted + "ConstantPrefix.java"))
                .containsExactly("line 2: command-line profile argument (dev, from a variable)");
        // Follow-up to round 2, finding 1: assembled keys, include, messages, and the exemption's scope.
        assertThat(scan.violations().get(planted + "SplitArgument.java"))
                .containsExactly("line 3: partial profile key" + both);
        assertThat(scan.violations().get(planted + "SplitPrefix.java"))
                .containsExactly("line 3: partial profile key" + both);
        assertThat(scan.violations().get(planted + "SplitVariable.java"))
                .containsExactly("line 3: partial profile key (demo, from a variable)");
        assertThat(scan.violations().get(planted + "IncludeForms.java"))
                .containsExactly(
                        "line 3: command-line profile argument (dev)",
                        "line 4: profile property (demo)",
                        "line 5: child process profile variable (demo, dev, from a variable)");
        assertThat(scan.violations().get(planted + "ProfileSettingInMessage.java"))
                .containsExactly(
                        "line 4: profile property (dev, from a variable)",
                        "line 5: partial profile key (dev, from a variable)");
        assertThat(scan.violations().get("gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java"))
                .containsExactly("line 3: command-line profile argument (dev)");
        assertThat(scan.partialKeysExempted())
                .containsExactly("gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java");
        // N1: the default profile and a group.
        assertThat(scan.violations().get(planted + "DefaultArgument.java"))
                .containsExactly("line 2: command-line profile argument (dev)");
        assertThat(scan.violations().get(planted + "DefaultChildVariable.java"))
                .containsExactly("line 2: child process profile variable (demo, from a variable)");
        // Codex round 4: the array exception is as narrow as written (ProfileArrayCi is not reported).
        assertThat(scan.violations().get(planted + "ProfileArrayMixed.java"))
                .containsExactly("line 3: .profiles" + both);
        assertThat(scan.violations().get(planted + "ProfileArrayJoined.java"))
                .containsExactly("line 3: .profiles" + both);
        assertThat(scan.violations().get(planted + "ProfileArrayThroughVariable.java"))
                .containsExactly("line 5: .profiles (dev, from a variable)");
        assertThat(scan.violations().get(planted + "ProfileArrayThroughCall.java"))
                .containsExactly("line 3: .profiles (dev, from a variable)");
        // Codex round 3: nothing is followed through a variable, a collection or an array.
        assertThat(scan.violations().get(planted + "CiThroughContainers.java"))
                .containsExactly(
                        "line 2: command-line profile argument (dev, from a variable)",
                        "line 6: command-line profile argument (dev, from a variable)",
                        "line 7: profile property (dev, from a variable)");
        assertThat(scan.violations().get(planted + "JoinedList.java"))
                .containsExactly("line 3: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "JoinedArray.java"))
                .containsExactly("line 3: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "AliasedArgument.java"))
                .containsExactly("line 4: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "ListJoinedLater.java"))
                .containsExactly("line 5: command-line profile argument" + both);
        assertThat(scan.violations().get(planted + "MapThroughVariable.java"))
                .containsExactly("line 4: profile property" + both);
        String reviewed = "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java";
        assertThat(scan.violations().get(reviewed))
                .containsExactly("line 5: command-line profile argument (dev, from a variable)");
        assertThat(scan.reviewedUnresolved())
                .containsOnly(entry(reviewed, List.of("command-line profile argument (ci)")));
        assertThat(scan.violations().get(planted + "DefaultProperty.java"))
                .containsExactly("line 1: profile property (dev)");
        assertThat(scan.violations().get(planted + "GroupProperty.java"))
                .containsExactly("line 2: profile property (demo)");
        assertThat(scan.violations().get("application-fallback.yaml")).containsExactly("spring.profiles.default (dev)");
        // N2: locations, imports, names and Maven starts, with or without a profile; an allow-list entry is per key.
        assertThat(scan.violations().get(planted + "ConfigLocationLiterals.java"))
                .containsExactly(
                        "line 3: configuration literal (spring.config.import)",
                        "line 4: configuration literal (spring.config.location)",
                        "line 5: configuration literal (spring.config.additional-location)",
                        "line 6: configuration literal (spring.config.import)",
                        "line 7: configuration literal (spring.config.location)",
                        "line 8: configuration literal (spring.config.additional-location)",
                        "line 9: configuration literal (spring-boot:run)",
                        "line 10: configuration literal (spring.config.name)");
        assertThat(scan.violations().get(allowListed))
                .containsExactly("line 4: configuration literal (spring.config.location)");
        assertThat(scan.allowedConfigLiterals()).containsOnly(entry(allowListed, Set.of("spring.config.import")));
        assertThat(scan.violations().get("application-imported.yaml"))
                .containsExactly("spring.config.import (configuration key in a test configuration file)");

        assertThat(scan.startsWithStandIn()).containsExactly(planted + "WithStandIn.java");
        assertThat(scan.startsWithoutConfigFiles()).containsExactly(planted + "NoConfigFiles.java");
        // N3: starts and compliant joins per file (only files with either).
        assertThat(scan.counts())
                .containsOnlyKeys(
                        planted + "CommandLineDev.java",
                        planted + "VariableProfile.java",
                        planted + "SystemPropertyArgument.java",
                        planted + "ChildVariable.java",
                        planted + "AnnotatedDemo.java",
                        planted + "PropertyDev.java",
                        planted + "SystemPropertyKey.java",
                        planted + "AdditionalProfiles.java",
                        planted + "BuilderProfiles.java",
                        planted + "EnvironmentHandedOver.java",
                        planted + "RunnerWithConfigData.java",
                        planted + "StandInOnlyInAComment.java",
                        planted + "NoConfigFilesViaVariable.java",
                        planted + "ApplyWithoutConfigName.java",
                        planted + "OtherConfigName.java",
                        planted + "NoConfigFiles.java",
                        planted + "WithStandIn.java",
                        planted + "ConfigNameWithApplication.java",
                        planted + "ConfigNameConcatenated.java",
                        planted + "ConfigNameAfterPrefix.java",
                        planted + "ConfigNameJoined.java",
                        planted + "ConfigNameTwice.java",
                        planted + "TwoStartsOneJoin.java",
                        planted + "MixedBuilderProfiles.java",
                        planted + "MixedArgument.java",
                        planted + "MixedChildVariable.java",
                        planted + "DefaultArgument.java",
                        planted + "DefaultChildVariable.java",
                        planted + "DefaultProperty.java",
                        planted + "GroupProperty.java",
                        planted + "ConcatProfile.java",
                        planted + "ParenthesizedLiteral.java",
                        planted + "FormattedProfile.java",
                        planted + "JoinedArgument.java",
                        planted + "AppendedArgument.java",
                        planted + "TernaryArgument.java",
                        planted + "BuilderPropertiesTransformed.java",
                        planted + "DefaultPropertiesTransformed.java",
                        planted + "ConstantPrefix.java",
                        planted + "SplitArgument.java",
                        planted + "SplitPrefix.java",
                        planted + "SplitVariable.java",
                        planted + "IncludeForms.java",
                        planted + "ProfileSettingInMessage.java",
                        "gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java",
                        planted + "CiThroughContainers.java",
                        planted + "JoinedList.java",
                        planted + "JoinedArray.java",
                        planted + "AliasedArgument.java",
                        planted + "ListJoinedLater.java",
                        planted + "MapThroughVariable.java",
                        "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java",
                        planted + "ProfileArrayMixed.java",
                        planted + "ProfileArrayJoined.java",
                        planted + "ProfileArrayThroughVariable.java",
                        planted + "ProfileArrayThroughCall.java")
                .containsEntry(planted + "CiThroughContainers.java", new Counts(3, 0))
                .containsEntry("gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfillStartupIT.java", new Counts(1, 0))
                .containsEntry(planted + "ConcatProfile.java", new Counts(1, 0))
                .containsEntry(planted + "TernaryArgument.java", new Counts(2, 0))
                .containsEntry(planted + "IncludeForms.java", new Counts(3, 0))
                .containsEntry("gy/gov/moh/nphrl/labplatform/DotEnvStandInScanTest.java", new Counts(1, 0))
                .containsEntry(planted + "TwoStartsOneJoin.java", new Counts(2, 1))
                .containsEntry(planted + "ConfigNameTwice.java", new Counts(1, 1))
                .containsEntry(planted + "ConfigNameWithApplication.java", new Counts(1, 0))
                .containsEntry(planted + "WithStandIn.java", new Counts(1, 1))
                .containsEntry(planted + "NoConfigFiles.java", new Counts(1, 1));
        assertThat(scan.visited().get(TEST_JAVA_ROOT)).hasSize(63);
        assertThat(scan.visited().get(TEST_RESOURCES_ROOT))
                .containsExactly(
                        "application-clean.yaml",
                        "application-fallback.yaml",
                        "application-grouped.properties",
                        "application-imported.yaml",
                        "application-planted.yaml");
    }

    /** A directory without the two test roots is refused, never reported as clean. */
    @Test
    void theScanRefusesADirectoryWithoutItsRoots(@TempDir Path empty) throws IOException {
        assertThatThrownBy(() -> scan(empty)).isInstanceOf(IllegalStateException.class);

        Files.createDirectories(empty.resolve(TEST_JAVA_ROOT));
        assertThatThrownBy(() -> scan(empty)).as("no src/test/resources").isInstanceOf(IllegalStateException.class);
    }

    /**
     * The demo profile's constant counts as naming demo (code review of unit M4-C1a, round 1, suggestion 6): a real
     * start through {@code SyntheticSeedRunner.DEMO_PROFILE}, in a builder's {@code profiles(...)} or in a profile
     * argument, is a start of demo; the constant held in a variable with no start is none.
     */
    @Test
    void theScanFindsADemoStartThroughTheProfileConstant(@TempDir Path module) throws IOException {
        plantJava(module, "BuilderProfileConstant", """
                class BuilderProfileConstant {
                    void start() { new SpringApplicationBuilder(Planted.class).profiles(SyntheticSeedRunner.DEMO_PROFILE).run(); }
                }
                """);
        plantJava(module, "ArgumentProfileConstant", """
                class ArgumentProfileConstant {
                    void start() { application.run("--spring.profiles.active=" + SyntheticSeedRunner.DEMO_PROFILE); }
                }
                """);
        plantJava(module, "ConstantWithoutStart", """
                class ConstantWithoutStart {
                    String profile = SyntheticSeedRunner.DEMO_PROFILE;
                }
                """);

        Scan scan = scan(module);

        String planted = "gy/gov/moh/nphrl/labplatform/planted/";
        assertThat(scan.violations())
                .containsOnlyKeys(planted + "BuilderProfileConstant.java", planted + "ArgumentProfileConstant.java");
        assertThat(scan.violations().get(planted + "BuilderProfileConstant.java"))
                .containsExactly("line 2: .profiles (demo, from a variable)");
        assertThat(scan.violations().get(planted + "ArgumentProfileConstant.java"))
                .containsExactly("line 2: command-line profile argument (demo, from a variable)");
    }

    private static void plantJava(Path module, String name, String body) throws IOException {
        plantJavaAt(module, "gy/gov/moh/nphrl/labplatform/planted/" + name + ".java", body);
    }

    private static void plantJavaAt(Path module, String relative, String body) throws IOException {
        Path file = module.resolve(TEST_JAVA_ROOT).resolve(relative);
        Files.createDirectories(file.getParent());
        Files.createDirectories(module.resolve(TEST_RESOURCES_ROOT));
        Files.writeString(file, body, StandardCharsets.UTF_8);
    }

    /**
     * What one scan read (relative paths, per root); which files break the rule (relative path to what was found, as
     * "line N: how (profiles)" for a start, "line N: configuration literal (key)" for a literal, and a count line when
     * a file has fewer compliant joins than starts); which start dev or demo through the stand-in, or with no
     * configuration files at all; the starts and compliant joins per file (files with either); and which allow-listed
     * configuration keys each file was seen to hold.
     */
    record Scan(
            Map<String, List<String>> visited,
            Map<String, List<String>> violations,
            Set<String> startsWithStandIn,
            Set<String> startsWithoutConfigFiles,
            Map<String, Counts> counts,
            Map<String, Set<String>> allowedConfigLiterals,
            Set<String> partialKeysExempted,
            Map<String, List<String>> reviewedUnresolved) {}

    /** The starts of dev or demo in one file, and its compliant configuration-name joins. */
    record Counts(int starts, int joins) {}

    /** Something found at a position of the lexed code. */
    record Finding(int at, String text, String unresolvedSource) {

        Finding(int at, String text) {
            this(at, text, null);
        }
    }

    /** A profile value: its literal part (possibly empty), and whether any part of it is not a literal. */
    record Value(String literal, boolean unresolved) {}

    /** A configuration key a literal names, normalised (lower case, no dots, dashes or underscores). */
    private record ConfigKey(String normalised, String label) {}

    private static final List<ConfigKey> CONFIG_KEYS = List.of(
            new ConfigKey(normalise(IMPORT), IMPORT),
            new ConfigKey(normalise(LOCATION), LOCATION),
            new ConfigKey(normalise(ADDITIONAL_LOCATION), ADDITIONAL_LOCATION),
            new ConfigKey(normalise(NAME), NAME),
            new ConfigKey(normalise(MAVEN_RUN), MAVEN_RUN));

    /** The one scanner, used for this module and for the planted layout. */
    static Scan scan(Path module) {
        Path javaRoot = module.resolve(TEST_JAVA_ROOT);
        Path resourcesRoot = module.resolve(TEST_RESOURCES_ROOT);
        if (!Files.isDirectory(javaRoot) || !Files.isDirectory(resourcesRoot)) {
            throw new IllegalStateException(
                    "Not a module directory (needs src/test/java and src/test/resources): " + module);
        }
        Map<String, List<String>> visited = new LinkedHashMap<>();
        Map<String, List<String>> violations = new TreeMap<>();
        Set<String> startsWithStandIn = new TreeSet<>();
        Set<String> startsWithoutConfigFiles = new TreeSet<>();
        Map<String, Counts> counts = new TreeMap<>();
        Map<String, Set<String>> allowedConfigLiterals = new TreeMap<>();
        Set<String> partialKeysExempted = new TreeSet<>();
        Map<String, List<String>> reviewedUnresolved = new TreeMap<>();

        List<String> javaFiles = new ArrayList<>();
        for (Path file : files(javaRoot, name -> name.endsWith(".java"))) {
            String relative = relative(javaRoot, file);
            javaFiles.add(relative);
            Lexed lexed = JavaSourceLexer.lex(read(file));
            List<Finding> starts = new ArrayList<>(javaStarts(lexed));
            if (PARTIAL_KEYS_EXEMPT.contains(relative)
                    && starts.removeIf(start -> start.text().contains(": " + PARTIAL_KEY + " ("))) {
                partialKeysExempted.add(relative);
            }
            List<String> excuse = new ArrayList<>(REVIEWED_UNRESOLVED.getOrDefault(relative, List.of()));
            List<String> excused = new ArrayList<>();
            starts.removeIf(start -> start.unresolvedSource() != null
                    && excuse.remove(start.unresolvedSource())
                    && excused.add(start.unresolvedSource()));
            if (!excused.isEmpty()) {
                reviewedUnresolved.put(relative, excused);
            }
            Set<Integer> joins = noConfigFilesJoins(lexed);
            if (!starts.isEmpty() || !joins.isEmpty()) {
                counts.put(relative, new Counts(starts.size(), joins.size()));
            }

            List<Finding> problems = new ArrayList<>();
            Set<String> allowed = CONFIG_LITERALS_ALLOWED.getOrDefault(relative, Set.of());
            Set<String> allowedSeen = new TreeSet<>();
            for (Finding literal : configLiterals(lexed, joins)) {
                if (allowed.contains(literal.text())) {
                    allowedSeen.add(literal.text());
                } else {
                    problems.add(new Finding(
                            literal.at(),
                            "line " + line(lexed.code(), literal.at()) + ": configuration literal (" + literal.text()
                                    + ")"));
                }
            }
            if (!allowedSeen.isEmpty()) {
                allowedConfigLiterals.put(relative, allowedSeen);
            }
            boolean startsPass = starts.size() <= joins.size();
            if (!startsPass) {
                problems.addAll(starts);
            }
            List<String> texts = new ArrayList<>(problems.stream()
                    .sorted(Comparator.comparingInt(Finding::at))
                    .map(Finding::text)
                    .toList());
            if (!startsPass && !joins.isEmpty()) {
                texts.add(starts.size() + " starts of dev or demo, " + joins.size()
                        + " with the stand-in's no-file configuration name");
            }
            if (!texts.isEmpty()) {
                violations.put(relative, texts);
            } else if (!starts.isEmpty()) {
                (STAND_IN_APPLY.matcher(lexed.code()).find() ? startsWithStandIn : startsWithoutConfigFiles)
                        .add(relative);
            }
        }
        visited.put(TEST_JAVA_ROOT, javaFiles);

        List<String> resourceFiles = new ArrayList<>();
        for (Path file :
                files(resourcesRoot, name -> CONFIGURATION_FILE.matcher(name).matches())) {
            String relative = relative(resourcesRoot, file);
            resourceFiles.add(relative);
            List<String> starts = configurationStarts(file);
            if (!starts.isEmpty()) {
                violations.put(relative, starts);
            }
        }
        visited.put(TEST_RESOURCES_ROOT, resourceFiles);
        return new Scan(
                visited,
                violations,
                startsWithStandIn,
                startsWithoutConfigFiles,
                counts,
                allowedConfigLiterals,
                partialKeysExempted,
                reviewedUnresolved);
    }

    /**
     * The compliant joins in the code, as the indices of their {@code "--spring.config.name="} literals: the literal,
     * exactly, joined to {@code ProfileFilesWithoutDotEnv.NO_CONFIG_FILES} and nothing else, as one whole argument of a
     * {@code .run(...)} or {@code .add(...)} call that is followed by {@code ;} or {@code )} (so its result is not
     * transformed either).
     */
    static Set<Integer> noConfigFilesJoins(Lexed lexed) {
        String code = lexed.code();
        Set<Integer> joins = new TreeSet<>();
        Matcher placeholder = PLACEHOLDER.matcher(code);
        while (placeholder.find()) {
            int index = Integer.parseInt(placeholder.group(1));
            if (lexed.literals().get(index).equals(CONFIG_NAME_ARGUMENT)
                    && isWholeRunOrAddArgument(code, placeholder.start(), placeholder.end())) {
                joins.add(index);
            }
        }
        return joins;
    }

    private static boolean isWholeRunOrAddArgument(String code, int start, int end) {
        String before = code.substring(0, start).stripTrailing();
        if (before.isEmpty() || "(,".indexOf(before.charAt(before.length() - 1)) < 0) {
            return false;
        }
        if (!JOINED_ALONE.matcher(code.substring(end)).find()) {
            return false;
        }
        int open = opener(code, start);
        if (open < 0
                || code.charAt(open) != '('
                || !RUN_OR_ADD.matcher(code.substring(0, open)).find()) {
            return false;
        }
        int close = open + 1 + arguments(code, open + 1).length();
        String after = close < code.length() ? code.substring(close + 1).stripLeading() : "";
        return !after.isEmpty() && (after.charAt(0) == ';' || after.charAt(0) == ')');
    }

    /** The position of the innermost bracket still open at {@code at}, or -1. */
    private static int opener(String code, int at) {
        int depth = 0;
        for (int i = at - 1; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == ')' || c == ']' || c == '}') {
                depth++;
            } else if (c == '(' || c == '[' || c == '{') {
                if (depth == 0) {
                    return i;
                }
                depth--;
            }
        }
        return -1;
    }

    /**
     * The configuration keys named by string literals in the code, in source order, with the key's label as text; the
     * configuration name of a compliant join is left out.
     */
    static List<Finding> configLiterals(Lexed lexed, Set<Integer> joins) {
        List<Finding> found = new ArrayList<>();
        Matcher placeholder = PLACEHOLDER.matcher(lexed.code());
        while (placeholder.find()) {
            int index = Integer.parseInt(placeholder.group(1));
            String literal = normalise(lexed.literals().get(index));
            for (ConfigKey key : CONFIG_KEYS) {
                if (literal.contains(key.normalised()) && !(key.label().equals(NAME) && joins.contains(index))) {
                    found.add(new Finding(placeholder.start(), key.label()));
                }
            }
        }
        return found;
    }

    /** Whether a literal holds, in any case, a fragment of a profile key ({@link #PROFILE_FRAGMENTS}). */
    static boolean containsProfileFragment(String literal) {
        String lower = literal.toLowerCase(Locale.ROOT);
        return PROFILE_FRAGMENTS.stream().anyMatch(lower::contains);
    }

    /** Lower case without dots, dashes and underscores, so every spelling Spring Boot binds compares equal. */
    private static String normalise(String text) {
        return text.toLowerCase(Locale.ROOT).replace(".", "").replace("-", "").replace("_", "");
    }

    /** The starts of dev or demo in one lexed Java source, in source order, as "line N: how (profiles)". */
    static List<Finding> javaStarts(Lexed lexed) {
        String code = lexed.code();
        List<String> literals = lexed.literals();
        Set<String> named = new TreeSet<>();
        literals.forEach(literal -> named.addAll(dotEnvProfiles(literal)));
        // The demo profile's constant, by name (code review of unit M4-C1a, round 1, suggestion 6): a file that names
        // it names demo, so an unresolved profile source in it counts as a start of demo, as the literal would.
        PROFILE_CONSTANTS.forEach((constant, profile) -> {
            if (Pattern.compile("\\b" + constant + "\\b").matcher(code).find()) {
                named.add(profile);
            }
        });
        boolean configData = CONFIG_DATA_INITIALIZER.matcher(code).find();

        List<Finding> starts = new ArrayList<>();
        Matcher placeholder = PLACEHOLDER.matcher(code);
        while (placeholder.find()) {
            String literal = literals.get(Integer.parseInt(placeholder.group(1)));
            int at = placeholder.start();
            int end = placeholder.end();
            Matcher argument = ARGUMENT.matcher(literal);
            Matcher child = CHILD_VARIABLE.matcher(literal);
            Matcher property = PROPERTY.matcher(literal);
            if (argument.matches()) {
                addStart(
                        starts,
                        code,
                        at,
                        "command-line profile argument",
                        own(argument.group(1), code, at, end),
                        named);
            } else if (child.matches()) {
                addStart(
                        starts,
                        code,
                        at,
                        "child process profile variable",
                        child.group(1) != null ? own(child.group(1), code, at, end) : next(code, end, literals),
                        named);
            } else if (property.matches() && !inContextRunner(code, at, configData)) {
                addStart(starts, code, at, "profile property", own(property.group(1), code, at, end), named);
            } else if (PROPERTY_KEY.matcher(literal).matches() && !inContextRunner(code, at, configData)) {
                addStart(starts, code, at, "profile property", next(code, end, literals), named);
            } else if (!property.matches()
                    && !PROPERTY_KEY.matcher(literal).matches()
                    && containsProfileFragment(literal)
                    && !inContextRunner(code, at, configData)) {
                // A piece of a profile key the scan cannot read as a whole: unresolved, whatever follows it.
                int equals = literal.lastIndexOf('=');
                addStart(
                        starts,
                        code,
                        at,
                        PARTIAL_KEY,
                        new Value(equals < 0 ? "" : literal.substring(equals + 1), true),
                        named);
            }
        }
        Matcher call = PROFILE_CALL.matcher(code);
        while (call.find()) {
            String arguments = arguments(code, call.end());
            if (!arguments.isBlank()) {
                addStart(starts, code, call.start(), call.group(1), callValue(arguments, literals), named);
            }
        }
        if (HANDS_OVER_ENVIRONMENT.matcher(code).find()) {
            Matcher environment = ENVIRONMENT_CALL.matcher(code);
            while (environment.find()) {
                addStart(
                        starts,
                        code,
                        environment.start(),
                        environment.group(1) + " on an environment an application loads",
                        callValue(arguments(code, environment.end()), literals),
                        named);
            }
        }
        starts.sort(Comparator.comparingInt(Finding::at));
        return starts;
    }

    /**
     * Adds a start at {@code at} if the value names dev or demo; a value with an unresolved part also counts for every
     * dev or demo the file names.
     */
    private static void addStart(
            List<Finding> starts, String code, int at, String how, Value value, Set<String> named) {
        Set<String> profiles = new TreeSet<>(dotEnvProfiles(value.literal()));
        if (value.unresolved()) {
            profiles.addAll(named);
        }
        if (!profiles.isEmpty()) {
            starts.add(new Finding(
                    at,
                    "line " + line(code, at) + ": " + how + " (" + String.join(", ", profiles)
                            + (value.unresolved() ? ", from a variable" : "") + ")",
                    value.unresolved() ? how + " (" + value.literal() + ")" : null));
        }
    }

    /**
     * The value written in the literal at {@code start..end} itself; resolved only if it is not empty and the literal
     * is a complete value ({@link #isCompleteLiteral}).
     */
    private static Value own(String value, String code, int start, int end) {
        return new Value(value, value.isBlank() || !isCompleteLiteral(code, start, end));
    }

    /**
     * The value literal right after a key literal ({@code "key", "value"}); resolved only if that literal is a complete
     * value ({@link #isCompleteLiteral}). Anything else after the key (a variable, a call, a ternary) is unresolved.
     */
    private static Value next(String code, int end, List<String> literals) {
        Matcher next = NEXT_LITERAL.matcher(code.substring(end));
        if (!next.find()) {
            return new Value("", true);
        }
        int valueStart = end + next.start(1) - 2;
        int valueEnd = end + next.end();
        return new Value(literals.get(Integer.parseInt(next.group(1))), !isCompleteLiteral(code, valueStart, valueEnd));
    }

    /**
     * Whether the literal at {@code start..end} is consumed in place (Codex round 3): by itself it is a whole argument
     * of one of {@link #SINKS}, a whole annotation attribute value, or a whole element of an annotation's array value,
     * with nothing between it and that consumer. The token before it is {@code (} or {@code ,} (or, in an annotation,
     * {@code =} or an opening brace), the token after it {@code )} or {@code ,} (or, in an annotation's array, a
     * closing brace). Nothing is followed through a variable, a constant, a collection or an array, so a literal in an
     * initializer, in {@code List.of}, {@code Map.of}, {@code Arrays.asList}, an array or {@code new ArrayList<>(...)},
     * or as an argument of any other call ({@code add}, {@code put}, {@code String.join} included), in parentheses, a
     * ternary, joined or called on, is not resolved.
     */
    static boolean isCompleteLiteral(String code, int start, int end) {
        int before = previousToken(code, start);
        int after = nextToken(code, end);
        int open = opener(code, start);
        if (before < 0 || after < 0 || open < 0) {
            return false;
        }
        char token = code.charAt(before);
        char follow = code.charAt(after);
        char bracket = code.charAt(open);
        if (bracket == '(') {
            if (isAnnotation(code, open)) {
                return (token == '(' || token == ',' || isAttributeEquals(code, before))
                        && (follow == ')' || follow == ',');
            }
            return (token == '(' || token == ',')
                    && (follow == ')' || follow == ',')
                    && SINKS.contains(identifierBefore(code, open));
        }
        if (bracket == '{') {
            // Only an annotation's array value: { right after "attribute =" or after the annotation's ( or a comma.
            int beforeBrace = previousToken(code, open);
            int annotation = opener(code, open);
            return (token == '{' || token == ',')
                    && (follow == '}' || follow == ',')
                    && beforeBrace >= 0
                    && (code.charAt(beforeBrace) == '('
                            || code.charAt(beforeBrace) == ','
                            || isAttributeEquals(code, beforeBrace))
                    && annotation >= 0
                    && code.charAt(annotation) == '('
                    && isAnnotation(code, annotation);
        }
        return false;
    }

    /** Whether the {@code =} at {@code at} is a plain assignment sign (not {@code ==}, {@code +=}, {@code <=} ...). */
    private static boolean isAttributeEquals(String code, int at) {
        return code.charAt(at) == '='
                && (at == 0 || "=!<>+-*/%&|^".indexOf(code.charAt(at - 1)) < 0)
                && !identifierBefore(code, at).isEmpty();
    }

    /** Whether the parenthesis at {@code open} opens an annotation's attributes ({@code @Name(} or {@code @a.b.Name(}). */
    private static boolean isAnnotation(String code, int open) {
        int i = open - 1;
        while (i >= 0 && Character.isWhitespace(code.charAt(i))) {
            i--;
        }
        while (i >= 0 && (Character.isJavaIdentifierPart(code.charAt(i)) || code.charAt(i) == '.')) {
            i--;
        }
        return i >= 0 && code.charAt(i) == '@';
    }

    /** The identifier that ends right before position {@code at} (whitespace skipped), or empty. */
    private static String identifierBefore(String code, int at) {
        int end = at;
        while (end > 0 && Character.isWhitespace(code.charAt(end - 1))) {
            end--;
        }
        int begin = end;
        while (begin > 0 && Character.isJavaIdentifierPart(code.charAt(begin - 1))) {
            begin--;
        }
        return code.substring(begin, end);
    }

    /** The position of the last non-whitespace character before {@code at}, or -1. */
    private static int previousToken(String code, int at) {
        int i = at - 1;
        while (i >= 0 && Character.isWhitespace(code.charAt(i))) {
            i--;
        }
        return i;
    }

    /** The position of the first non-whitespace character at or after {@code at}, or -1. */
    private static int nextToken(String code, int at) {
        int i = at;
        while (i < code.length() && Character.isWhitespace(code.charAt(i))) {
            i++;
        }
        return i < code.length() ? i : -1;
    }

    /**
     * The literals of an argument list joined with commas; unresolved when anything else is left (a variable, a
     * method call, a {@code +}), apart from commas, braces, {@code new String[]} and the annotation attribute names
     * {@code value =} and {@code profiles =} (and {@code inheritProfiles = true|false}).
     */
    private static Value callValue(String arguments, List<String> literals) {
        List<String> found = new ArrayList<>();
        Matcher placeholder = PLACEHOLDER.matcher(arguments);
        while (placeholder.find()) {
            found.add(literals.get(Integer.parseInt(placeholder.group(1))));
        }
        String residue = PLACEHOLDER
                .matcher(arguments)
                .replaceAll("")
                .replaceAll("\\binheritProfiles\\s*=\\s*(?:true|false)", "")
                .replaceAll("\\bnew\\s+String\\s*\\[\\s*\\]", "")
                .replaceAll("\\b(?:value|profiles)\\s*=", "")
                .replaceAll("[\\s,{}]", "");
        return new Value(String.join(",", found), !residue.isEmpty());
    }

    /** Whether the statement holding position {@code at} begins with a context runner that loads no files. */
    private static boolean inContextRunner(String code, int at, boolean configData) {
        if (configData) {
            return false;
        }
        int start = at;
        while (start > 0 && ";{}".indexOf(code.charAt(start - 1)) < 0) {
            start--;
        }
        return CONTEXT_RUNNER.matcher(code.substring(start, at).strip()).find();
    }

    /** The text between the parenthesis opened just before {@code open} and its matching close. */
    private static String arguments(String code, int open) {
        int depth = 1;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return code.substring(open, i);
            }
        }
        return code.substring(open);
    }

    /** The dev and demo profiles a comma-separated value names, whole words only. */
    static Set<String> dotEnvProfiles(String value) {
        Set<String> profiles = new TreeSet<>();
        for (String part : value.split(",")) {
            if (DOT_ENV_PROFILES.contains(part.strip())) {
                profiles.add(part.strip());
            }
        }
        return profiles;
    }

    /**
     * In one test configuration file: profile settings naming dev or demo, as "property (profiles)", and configuration
     * location, import or name keys, as "property (configuration key in a test configuration file)". Values are
     * printed only as the dev and demo profile names they hold.
     */
    private static List<String> configurationStarts(Path file) {
        String name = file.getFileName().toString();
        PropertySourceLoader loader =
                name.endsWith(".properties") ? new PropertiesPropertySourceLoader() : new YamlPropertySourceLoader();
        List<PropertySource<?>> sources;
        try {
            sources = loader.load(name, new FileSystemResource(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<String> starts = new ArrayList<>();
        for (PropertySource<?> source : sources) {
            EnumerablePropertySource<?> enumerable = (EnumerablePropertySource<?>) source;
            for (String property : new TreeSet<>(List.of(enumerable.getPropertyNames()))) {
                if (CONFIGURATION_PROFILE_PROPERTY.matcher(property).find()) {
                    Set<String> profiles = dotEnvProfiles(String.valueOf(enumerable.getProperty(property)));
                    if (!profiles.isEmpty()) {
                        starts.add(property + " (" + String.join(", ", profiles) + ")");
                    }
                }
                String normalised = normalise(property);
                if (Stream.of(IMPORT, LOCATION, ADDITIONAL_LOCATION, NAME)
                        .anyMatch(key -> normalised.startsWith(normalise(key)))) {
                    starts.add(property + " (configuration key in a test configuration file)");
                }
            }
        }
        return starts;
    }

    private static int line(String code, int at) {
        int line = 1;
        for (int i = 0; i < at; i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static List<Path> files(Path root, Predicate<String> nameFilter) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> nameFilter.test(file.getFileName().toString()))
                    .filter(Files::isRegularFile)
                    .sorted()
                    .toList();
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
}
