package gy.gov.moh.nphrl.labplatform.shared.logging;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The registry of the test sources' synthetic markers (Amendment 14, correction 2, step M2.6g). Every {@code ZZ-} text
 * of the test tree is a constant here, and so are the identifier-shaped values that are composed with one; every
 * other test file uses these constants through {@link MarkerAssertions} or, in a class marked {@link MarkerBoundary},
 * through {@link Marker#boundaryText()}. {@code SyntheticMarkersTest} is the guard.
 *
 * <p><b>Purpose.</b> The registry and its guard exist to stop the accidents that produced a false-green absence on 14
 * December 2026: a marker whose letters happen to match an identifier's shape; a marker that reaches a child's command
 * line; a marker lengthened at its point of use. They do not try to stop an author who sets out to build a marker's
 * text by other means; that is a matter for code review. Nothing here claims exclusive access to a marker's text.
 *
 * <p><b>The group contracts.</b> Each marker carries its expected scrubbed form, computed when it is made, and
 * {@link Marker#boundaryText()} checks the text against it at EVERY use:
 *
 * <ul>
 *   <li>{@link Group#PLAIN} and {@link Group#COMMAND_LINE}: the text itself; {@link IdentifierScrubber#scrub} must
 *       return it unchanged.
 *   <li>{@link Group#IDENTIFIER_SHAPED}: {@code scrub(text)}, which must differ from the text and keep neither the
 *       text nor any run of six or more of its characters.
 *   <li>{@link Group#COMPOSED} (made by {@link #sentence} or {@link #compose}): the pieces' expected forms joined in
 *       order (a fixed text's own scrubbed form, a marker's expected form). {@code scrub(the joined text)} must equal
 *       it: so every plain part is unchanged, every identifier-shaped part is replaced exactly as when it stands alone,
 *       and no joint creates a new shape.
 * </ul>
 *
 * A marker is MADE without a check, so that one bad constant fails where it is used and in the guard's check 1, not in
 * every test that loads this class.
 */
public final class SyntheticMarkers {

    /** What every plain and command-line marker starts with. */
    public static final String MARKER_PREFIX = "ZZ-";

    /** The separator of {@link #sentence}. */
    static final String SEPARATOR = " ";

    private SyntheticMarkers() {}

    /** The kinds of marker, each with its contract (see the class's documentation). */
    public enum Group {
        PLAIN,
        COMMAND_LINE,
        IDENTIFIER_SHAPED,
        COMPOSED
    }

    /**
     * A synthetic marker. Its text is reached only through {@link #boundaryText()}, which checks the group contract
     * first; {@link #toString()} throws, so a marker composed with {@code +}, {@code String.valueOf}, {@code format},
     * {@code formatted}, {@code append(Object)} or {@code MessageFormat} fails when run instead of yielding a
     * lengthened text. Equality is identity.
     */
    public static final class Marker {

        private final Group group;
        private final String text;
        private final List<Marker> parts;
        private final String expected;

        private Marker(Group group, String text, List<Marker> parts, String expected) {
            this.group = Objects.requireNonNull(group, "group");
            this.text = Objects.requireNonNull(text, "text");
            this.parts = List.copyOf(parts);
            this.expected = Objects.requireNonNull(expected, "expected");
        }

        public Group group() {
            return group;
        }

        /** The single markers it is made of: itself for a single marker, in order for a composed one. */
        public List<Marker> parts() {
            return parts.isEmpty() ? List.of(this) : parts;
        }

        /**
         * The marker's text, after the group contract has been checked at this moment; throws an
         * {@link IllegalStateException} naming the constant (never the text) when it does not hold.
         */
        public String boundaryText() {
            check();
            return text;
        }

        /** The expected scrubbed form, after the same check. */
        String expectedScrubbed() {
            check();
            return expected;
        }

        /** The registry's name of this marker, or a fixed text for one that is not a registry constant. */
        public String name() {
            return SyntheticMarkers.nameOf(this);
        }

        private void check() {
            for (Marker part : parts) {
                part.check();
            }
            String scrubbed = IdentifierScrubber.scrub(text);
            boolean holds = switch (group) {
                case IDENTIFIER_SHAPED ->
                    !scrubbed.equals(text) && scrubbed.equals(expected) && !keepsRunOfSix(text, scrubbed);
                case PLAIN, COMMAND_LINE -> scrubbed.equals(text) && expected.equals(text);
                case COMPOSED -> scrubbed.equals(expected);
            };
            if (!holds) {
                throw new IllegalStateException("The synthetic marker " + name() + " (" + group
                        + ") does not meet its contract: the identifier scrubber "
                        + (group == Group.IDENTIFIER_SHAPED ? "does not replace it as expected" : "would change it")
                        + " (its text is not shown; see SyntheticMarkers).");
            }
        }

        /**
         * A single marker of {@code group}. It lives here, not in the outer class, so that {@link IdentifierShaped} and
         * {@link CommandLine} make their constants without starting the outer class's initialisation: the outer class
         * reads their constants in its own initialisers, and a holder touched first would otherwise see them still
         * {@code null} on the same thread (a class-initialisation cycle; seen at M2.6g's gate as a sentence holding
         * "null" in place of a patient code).
         */
        private static Marker single(Group group, String text) {
            if (group == Group.COMPOSED) {
                throw new IllegalArgumentException("a composed marker is made by sentence or compose");
            }
            return new Marker(
                    group, text, List.of(), group == Group.IDENTIFIER_SHAPED ? IdentifierScrubber.scrub(text) : text);
        }

        /** Never text: a marker composed through {@code toString()} must fail, not lengthen (rule L4's accident). */
        @Override
        public String toString() {
            throw new UnsupportedOperationException("a marker is not text; use the marker helpers ("
                    + "MarkerAssertions, or Marker.boundaryText() in a class marked @MarkerBoundary)");
        }
    }

    // ---- Factories (the registry's own; check 2 of the guard pins their use in the constants below) ----

    private static Marker plain(String text) {
        return single(Group.PLAIN, text);
    }

    private static Marker single(Group group, String text) {
        return Marker.single(group, text);
    }

    /** {@code parts} joined by {@value #SEPARATOR}, as one composed marker. */
    public static Marker sentence(Marker... parts) {
        List<Object> pieces = new ArrayList<>();
        for (Marker part : parts) {
            if (!pieces.isEmpty()) {
                pieces.add(SEPARATOR);
            }
            pieces.add(part);
        }
        return compose(pieces.toArray());
    }

    /**
     * Markers and fixed texts joined in order, as one composed marker: for a test whose input must hold a marker at a
     * set place among fixed words (a rule's near-miss, a message of a set shape). A fixed text is any other object, as
     * {@code String.valueOf} writes it. The composed marker keeps the group-aware contract: its expected form is each
     * fixed text's own scrubbed form and each marker's expected form, in order, and {@code scrub} of the joined text
     * must equal it at every use.
     */
    public static Marker compose(Object... pieces) {
        StringBuilder text = new StringBuilder();
        StringBuilder expected = new StringBuilder();
        List<Marker> parts = new ArrayList<>();
        for (Object piece : pieces) {
            if (piece instanceof Marker marker) {
                text.append(marker.text);
                expected.append(marker.expected);
                parts.addAll(marker.parts());
            } else {
                String fixed = String.valueOf(piece);
                text.append(fixed);
                expected.append(IdentifierScrubber.scrub(fixed));
            }
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("a composed marker holds at least one marker");
        }
        return new Marker(Group.COMPOSED, text.toString(), parts, expected.toString());
    }

    /** {@code -Dkey=<the marker>}, for a child's JVM options; only a {@link Group#COMMAND_LINE} marker is taken. */
    public static Marker systemPropertyOption(String key, Marker marker) {
        requireCommandLine(marker);
        marker.expectedScrubbed(); // the contract, checked here too: the text below is read without the accessor
        return new Marker(
                Group.COMMAND_LINE,
                "-D" + requireKey(key) + "=" + marker.text,
                List.of(),
                "-D" + key + "=" + marker.text);
    }

    /** {@code --key=<the marker>}, for a child's program arguments; only a {@link Group#COMMAND_LINE} marker is taken. */
    public static Marker commandLineArgument(String key, Marker marker) {
        requireCommandLine(marker);
        marker.expectedScrubbed(); // the contract, checked here too: the text below is read without the accessor
        return new Marker(
                Group.COMMAND_LINE,
                "--" + requireKey(key) + "=" + marker.text,
                List.of(),
                "--" + key + "=" + marker.text);
    }

    /** Whether {@code value} is exactly the marker's text (checked first); never returns the text. */
    public static boolean matches(Marker marker, String value) {
        return marker.boundaryText().equals(value);
    }

    private static void requireCommandLine(Marker marker) {
        if (marker.group() != Group.COMMAND_LINE) {
            throw new IllegalArgumentException(
                    "only a command-line marker goes on a command line: " + marker.name() + " is " + marker.group());
        }
    }

    private static String requireKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("a command-line key is letters, digits, dots, hyphens, underscores");
        }
        return key;
    }

    /** A fixture marker for the guard's own tests only (rule L6 refuses this factory anywhere else). */
    static Marker forGuardSelfTest(Group group, String text) {
        return single(group, text);
    }

    private static boolean keepsRunOfSix(String text, String scrubbed) {
        for (int i = 0; i + 6 <= text.length(); i++) {
            if (scrubbed.contains(text.substring(i, i + 6))) {
                return true;
            }
        }
        return false;
    }

    // ---- The registry's names, by reflection ----

    /** Every registry constant by its name ({@code NAME}, {@code CommandLine.NAME}, {@code IdentifierShaped.NAME}). */
    public static Map<String, Marker> registered() {
        return Registered.ALL;
    }

    static String nameOf(Marker marker) {
        for (Map.Entry<String, Marker> entry : registered().entrySet()) {
            if (entry.getValue() == marker) {
                return entry.getKey();
            }
        }
        return "(a marker that is not a registry constant)";
    }

    private static final class Registered {

        static final Map<String, Marker> ALL = read();

        private static Map<String, Marker> read() {
            Map<String, Marker> all = new LinkedHashMap<>();
            read(SyntheticMarkers.class, "", all);
            read(CommandLine.class, "CommandLine.", all);
            read(IdentifierShaped.class, "IdentifierShaped.", all);
            return Collections.unmodifiableMap(all);
        }

        private static void read(Class<?> holder, String prefix, Map<String, Marker> all) {
            for (Field field : holder.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                if (field.getType() == Marker.class
                        && Modifier.isPublic(modifiers)
                        && Modifier.isStatic(modifiers)
                        && Modifier.isFinal(modifiers)) {
                    try {
                        all.put(prefix + field.getName(), (Marker) field.get(null));
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        }
    }

    // ==== The constants ====

    /** Values meant to look like a patient code or an accession number: the scrubber is what is under test. */
    public static final class IdentifierShaped {

        private IdentifierShaped() {}

        /** This holder's own factory: it must not call the outer class (see {@code Marker.single}). */
        private static Marker identifierShaped(String text) {
            return Marker.single(Group.IDENTIFIER_SHAPED, text);
        }

        public static final Marker PATIENT = identifierShaped("P-7F3K9Q");
        public static final Marker ACCESSION = identifierShaped("NPHRL-261208-0012");
        /** The second accession number, of the redaction harness and {@code SafeTextTest}. */
        public static final Marker ACCESSION_2 = identifierShaped("NPHRL-260101-0042");
        /** A patient code with its hyphen percent-encoded ({@code %2D}), which the scrubber recognises. */
        public static final Marker PATIENT_ENCODED = identifierShaped("P%2D7F3K9Q");
        /** A patient code with a terminal colour sequence inside it, which the scrubber sees through. */
        public static final Marker PATIENT_COLOURED = identifierShaped("P-7F3\u001B[31mK9Q");
        /**
         * A patient code with a non-breaking hyphen (U+2011) in its hyphen's place, which the scrubber recognises since
         * plan M2.6t (Amendment 25). For the first configuration's case of M2.6u.
         */
        public static final Marker PATIENT_LOOK_ALIKE = identifierShaped("P\u20117F3K9Q");
        /**
         * A patient code whose last letters begin an accession number: one merged run, replaced as one (code review of
         * M2-U2a, round 1, finding 1: two adjacent arguments that each hold part of it must not be scrubbed alone).
         */
        public static final Marker OVERLAPPING = identifierShaped("P-7FNPHRL-261208-0012");
    }

    /** Markers that a test puts on a child's command line ON PURPOSE (case A of Amendment 14, correction 2). */
    public static final class CommandLine {

        private CommandLine() {}

        /** This holder's own factory: it must not call the outer class (see {@code Marker.single}). */
        private static Marker commandLine(String text) {
            return Marker.single(Group.COMMAND_LINE, text);
        }

        /** A system property of the child, {@code -Dzz.settings.probe=…}. */
        public static final Marker SYSTEM_PROPERTY = commandLine("ZZ-settings-property-note");
        /** A program argument of the child, {@code --zz.settings.argument=…}. */
        public static final Marker ARGUMENT = commandLine("ZZ-settings-argument-note");
        /** The value of a typed setting refused at binding, on {@code RefusedSettingIT}'s child (plan M2.6w). */
        public static final Marker REFUSED_SETTING = commandLine("ZZ-refused-setting-argument");
    }

    // ---- LibraryDebugLiftProbe and LibraryDebugLiftIT (plan M2.6f, Amendment 14 with correction 1) ----

    public static final Marker LIFT_PROBE_DONE = plain("ZZ-lift-probe-done");
    public static final Marker LIFT_DEBUG_SQL = plain("ZZ-lift-debug-sql");
    public static final Marker LIFT_TRACE_SQL = plain("ZZ-lift-trace-sql");
    public static final Marker LIFT_DEBUG_CHAIN = plain("ZZ-lift-debug-chain");
    public static final Marker LIFT_TRACE_CHAIN = plain("ZZ-lift-trace-chain");
    public static final Marker LIFT_DEBUG_INVENTED = plain("ZZ-lift-debug-invented");
    public static final Marker LIFT_TRACE_INVENTED = plain("ZZ-lift-trace-invented");
    public static final Marker LIFT_DENIED_CORE = plain("ZZ-lift-denied-core");
    public static final Marker LIFT_DENIED_REGISTRY = plain("ZZ-lift-denied-registry");
    public static final Marker LIFT_DENIED_DRIVER = plain("ZZ-lift-denied-driver");
    public static final Marker LIFT_DENIED_BODY = plain("ZZ-lift-denied-body");
    public static final Marker LIFT_DENIED_ENTITY = plain("ZZ-lift-denied-entity");
    public static final Marker LIFT_DENIED_PART = plain("ZZ-lift-denied-part");
    public static final Marker LIFT_JUL_REQUEST = plain("ZZ-lift-jul-request");
    public static final Marker LIFT_JUL_PARAMETERS = plain("ZZ-lift-jul-parameters");
    public static final Marker LIFT_JUL_CONTAINER = plain("ZZ-lift-jul-container");
    public static final Marker LIFT_JUL_INPUT_BUFFER = plain("ZZ-lift-jul-input-buffer");
    public static final Marker LIFT_JUL_COOKIE = plain("ZZ-lift-jul-cookie");
    public static final Marker LIFT_JUL_ADAPTER = plain("ZZ-lift-jul-adapter");
    public static final Marker LIFT_JUL_INVENTED_FINE = plain("ZZ-lift-jul-invented-fine");
    public static final Marker LIFT_JUL_INVENTED_FINER = plain("ZZ-lift-jul-invented-finer");
    public static final Marker LIFT_JUL_ANGUS_FINE = plain("ZZ-lift-jul-angus-fine");
    public static final Marker LIFT_JUL_ANGUS_FINER = plain("ZZ-lift-jul-angus-finer");
    public static final Marker LIFT_JUL_ASPECTJ_FINE = plain("ZZ-lift-jul-aspectj-fine");
    public static final Marker LIFT_JUL_ASPECTJ_FINER = plain("ZZ-lift-jul-aspectj-finer");
    public static final Marker LIFT_JUL_DSIG_FINE = plain("ZZ-lift-jul-dsig-fine");
    public static final Marker LIFT_JUL_DSIG_FINER = plain("ZZ-lift-jul-dsig-finer");
    public static final Marker LIFT_JUL_HTTP_FINE = plain("ZZ-lift-jul-http-fine");
    public static final Marker LIFT_JUL_HTTP_FINER = plain("ZZ-lift-jul-http-finer");
    public static final Marker LIFT_IDENTIFIERS = plain("ZZ-lift-identifiers");
    public static final Marker LIFT_THROWABLE = plain("ZZ-lift-throwable");
    /** In the throwable's message only: it must not be printed. */
    public static final Marker LIFT_HIDDEN = plain("ZZ-lift-hidden");
    /** In the text of a JdbcTemplate-shaped SQL-warning line: the accepted exposure, printed. */
    public static final Marker LIFT_EXPOSED = plain("ZZ-lift-exposed");

    public static final Marker LIFT_APPLICATION_DEBUG = plain("ZZ-lift-application-debug");
    public static final Marker LIFT_HIDDEN_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, LIFT_HIDDEN);
    public static final Marker LIFT_EXPOSED_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, LIFT_EXPOSED);

    // ---- HibernateEntityDumpProbe and HibernateEntityDumpIT (M2.6f; case A of correction 2) ----

    /** The synthetic free-text note of the saved entity. */
    public static final Marker DUMP_ENTITY_NOTE = plain("ZZ-entity-state-note");

    public static final Marker DUMP_PROBE_DONE = plain("ZZ-dump-probe-done");

    // ---- SecondApplicationYamlProbe and SecondApplicationYamlIT (case B of correction 2) ----

    /** The value of the synthetic YAML file's one property ({@code zz-yaml-probe.yaml} at the test resources' root). */
    public static final Marker YAML_DOCUMENT = plain("ZZ-yaml-document-note");
    /** Printed by the probe when the second application read the property back (never the value itself). */
    public static final Marker YAML_PROBE_LOADED = plain("ZZ-yaml-probe-loaded");
    /** A DEBUG line on an invented library logger: the lift works. */
    public static final Marker YAML_PROBE_LIFT = plain("ZZ-yaml-probe-lift");

    public static final Marker YAML_PROBE_DONE = plain("ZZ-yaml-probe-done");

    // ---- In-JVM tests of M2.6a to M2.6c ----

    /** In {@code db/flyway-output-probe}'s two scripts (test resources). */
    public static final Marker FLYWAY_SELECT = plain("ZZ-flyway-select");

    public static final Marker FLYWAY_RETURNING = plain("ZZ-flyway-returning");

    public static final Marker REDACTION_NOTE = plain("ZZ-redaction-marker");
    public static final Marker REDACTION_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, REDACTION_NOTE);
    public static final Marker JUL_FINEST_NOTE = plain("ZZ-jul-finest");
    public static final Marker JUL_FINEST_VALUES = sentence(JUL_FINEST_NOTE, IdentifierShaped.PATIENT);
    public static final Marker JUL_SEVERE_NOTE = plain("ZZ-jul-severe");
    public static final Marker JUL_SEVERE_VALUES = sentence(JUL_SEVERE_NOTE, IdentifierShaped.PATIENT);

    public static final Marker SERVLET_NOTE = plain("ZZ-servlet-marker");
    public static final Marker SERVLET_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, SERVLET_NOTE);

    public static final Marker STARTUP_NOTE = plain("ZZ-start-failure-note");
    public static final Marker STARTUP_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, STARTUP_NOTE);

    public static final Marker UNCAUGHT_NOTE = plain("ZZ-uncaught-marker");
    public static final Marker UNCAUGHT_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, UNCAUGHT_NOTE);

    public static final Marker COMMITTED_NOTE = plain("ZZ-committed-marker");
    public static final Marker COMMITTED_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, COMMITTED_NOTE);

    public static final Marker ANALYSER_NOTE = plain("ZZ-analyser-marker");
    public static final Marker ANALYSER_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, ANALYSER_NOTE);

    public static final Marker RULES_NOTE = plain("ZZ-rules-marker");
    public static final Marker RULES_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, RULES_NOTE);

    /** The redaction harness's and {@code SafeTextTest}'s free text. */
    public static final Marker LEAK_NOTE = plain("ZZ-leak-marker");

    public static final Marker LEAK_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION_2, LEAK_NOTE);

    public static final Marker ENCODER_NOTE = plain("ZZ-encoder-marker");
    public static final Marker ENCODER_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, ENCODER_NOTE);

    // ---- FirstLoggingConfiguratorTest (Amendment 22, step M2.6h) ----

    /** The message of the exception logged at ERROR through the first configuration. */
    public static final Marker FIRST_CONFIG_THROWABLE = plain("ZZ-first-config-throwable");
    /** The free text of a message that also holds a patient code. */
    public static final Marker FIRST_CONFIG_NOTE = plain("ZZ-first-config-note");

    public static final Marker FIRST_CONFIG_VALUES = sentence(FIRST_CONFIG_NOTE, IdentifierShaped.PATIENT);
    /** A library's DEBUG line, which the floor refuses. */
    public static final Marker FIRST_CONFIG_LIBRARY_DEBUG = plain("ZZ-first-config-library-debug");
    /** The message of a status a failing construction records before it fails. */
    public static final Marker FIRST_CONFIG_STATUS = plain("ZZ-first-config-status");
    /** The message of the throwable attached to that status. */
    public static final Marker FIRST_CONFIG_STATUS_CAUSE = plain("ZZ-first-config-cause");

    // ---- FirstConfigurationIT and its probes (Amendment 22, step M2.6l) ----

    /** The free text of the exception logged as the probe's first line; beside a patient code. */
    public static final Marker FIRST_LINE_NOTE = plain("ZZ-first-line-note");

    public static final Marker FIRST_LINE_VALUES = sentence(FIRST_LINE_NOTE, IdentifierShaped.PATIENT);

    /** Printed by {@code FirstLineProbe} when it has written its lines. */
    public static final Marker FIRST_LINE_DONE = plain("ZZ-first-line-done");

    /** The free text of a configuration name that fails to load ({@code '*'} is refused in a name, fact 10). */
    public static final Marker FIRST_LOAD_NAME_NOTE = plain("ZZ-first-load-name");

    /** Printed by {@code FailedConfigLoadProbe} after the start has failed as expected. */
    public static final Marker FIRST_LOAD_DONE = plain("ZZ-first-load-done");

    /** The free text of the exception logged across the parent/child boundary (a demonstration, change (g)). */
    public static final Marker BOUNDARY_NOTE = plain("ZZ-boundary-note");

    public static final Marker BOUNDARY_VALUES = sentence(BOUNDARY_NOTE, IdentifierShaped.PATIENT);

    /** Printed when the child-first loader has defined the configurator and sees its service descriptor. */
    public static final Marker BOUNDARY_LOADED = plain("ZZ-boundary-loaded");

    // ---- FirstConfigurationLifecycleIT and its probe (Amendment 22, step M2.6n) ----

    /** The free text of the exceptions logged after a hand-over; beside a patient code. */
    public static final Marker LIFECYCLE_NOTE = plain("ZZ-lifecycle-note");

    public static final Marker LIFECYCLE_VALUES = sentence(LIFECYCLE_NOTE, IdentifierShaped.PATIENT);

    /** The message of the java.util.logging record written after a first configuration that cannot be built. */
    public static final Marker LIFECYCLE_JUL_NOTE = plain("ZZ-lifecycle-jul-note");

    /** Printed by the probe when it has written its facts (a hand-over) or seen the start refused (cannot be built). */
    public static final Marker LIFECYCLE_DONE = plain("ZZ-lifecycle-done");

    /** A line written after Spring Boot's logging shutdown (step M2.6o): lost, never printed. */
    public static final Marker LIFECYCLE_SHUTDOWN_NOTE = plain("ZZ-lifecycle-shutdown-note");

    // ---- FirstConfigurationIT's java.util.logging cases and JulRouteProbe (Amendment 22, step M2.6p) ----

    /** A thrown exception's message, in a JUL record written before the first SLF4J use: printed raw (a boundary). */
    public static final Marker JUL_BEFORE_NOTE = plain("ZZ-jul-before-note");

    /** A thrown exception's message, in a JUL record written after the first SLF4J use: withheld. */
    public static final Marker JUL_AFTER_NOTE = plain("ZZ-jul-after-note");

    /** The free text of a JUL record at INFO written after the first SLF4J use, beside a patient code. */
    public static final Marker JUL_INFO_NOTE = plain("ZZ-jul-info-note");

    public static final Marker JUL_INFO_VALUES = sentence(JUL_INFO_NOTE, IdentifierShaped.PATIENT);

    /** A thrown exception's message, in a JUL record printed by a handler of the probe's own (a boundary). */
    public static final Marker JUL_CUSTOM_NOTE = plain("ZZ-jul-custom-note");

    /** A thrown exception's message, logged under {@code LoggingSystem=none} through SLF4J and JUL: withheld. */
    public static final Marker NONE_NOTE = plain("ZZ-none-note");

    /** A thrown exception's message, in the JUL record under {@code LoggingSystem=none}: withheld (its own marker). */
    public static final Marker NONE_JUL_NOTE = plain("ZZ-none-jul-note");

    /** A library's DEBUG line under {@code LoggingSystem=none}: refused by the floor. */
    public static final Marker NONE_DEBUG_NOTE = plain("ZZ-none-debug-note");

    /** Printed by {@code JulRouteProbe} when it has written its records. */
    public static final Marker JUL_ROUTE_DONE = plain("ZZ-jul-route-done");

    // ---- The analyzers of a failed configuration load (Amendment 22, steps M2.6q and M2.6r) ----

    /** On the failing line of each malformed YAML file {@code MalformedYaml} writes (none is kept in the repository). */
    public static final Marker YAML_FAILURE_NOTE = plain("ZZ-yaml-failure-note");

    /** The failing line's two markers, as the YAML files hold them. */
    public static final Marker YAML_FAILURE_VALUES = sentence(YAML_FAILURE_NOTE, IdentifierShaped.PATIENT);

    /** The name of a file put in a secrets directory, which the directory's check refuses (disclosed as metadata). */
    public static final Marker SECRETS_FILE_NOTE = plain("ZZ-secrets-file-note");

    /** Printed by {@code ConfigLoadProbe} after its start has failed as expected. */
    public static final Marker CONFIG_LOAD_DONE = plain("ZZ-config-load-done");

    // ---- M2.6d's FailingDataSource (Amendment 13, correction 6); here for the positive sentence test ----

    public static final Marker REPORTER_NOTE = plain("ZZ-reporter-marker");
    /** The complete three-value sentence of M2.6d's {@code FailingDataSource}. */
    public static final Marker REPORTER_VALUES =
            sentence(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, REPORTER_NOTE);

    /**
     * The harness event of every reporter window and every control section ({@code FloorProbe}; Amendment 13,
     * correction 6, rule (v)): one DEBUG event through SLF4J and one FINE record through {@code java.util.logging}, on
     * invented library loggers.
     */
    public static final Marker FLOOR_PROBE = plain("ZZ-floor-probe");

    // ---- The report of a refused setting (Amendment 26, step M2.6w) ----

    /** A value a typed setting refuses while it is bound ({@code RefusedSettingFailureAnalyzerTest}, cases (a), (d)). */
    public static final Marker REFUSED_SETTING_NOTE = plain("ZZ-refused-setting-note");

    /** A refusal's reason: a constructor's message (case (b)) and an exception's reason (case (d)). */
    public static final Marker REFUSED_REASON_NOTE = plain("ZZ-refused-reason-note");
}
