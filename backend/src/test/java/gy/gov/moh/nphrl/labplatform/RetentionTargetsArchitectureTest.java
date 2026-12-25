package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import gy.gov.moh.nphrl.labplatform.shared.AppendOnlyTables;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.RetentionSource;
import gy.gov.moh.nphrl.labplatform.shared.RetentionTarget;
import gy.gov.moh.nphrl.labplatform.testsupport.MainOutput;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.FieldVisitor;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;
import org.springframework.asm.SpringAsmInfo;

/**
 * The reviewed list of what the retention purges delete (main-application plan, section 5d, part (g); step M4.16a;
 * the privacy review of unit M4-C1c, note 1). The daily job runs every {@link RetentionTarget} bean of the context,
 * whichever module declares it, and the start check only asks that its name have a setting: a class in any module
 * named {@code import-staging} (bound, with a default) would run with no change inside {@code retention}, and a target
 * that deletes through JPA needs no native-SQL allow-list entry. So every purge that records a {@link RetentionPurged}
 * is on {@link #RETENTION_TARGETS}, by its name, with its class, the tables it deletes from and the reason, the way
 * {@code AuditActorRuleTest.SYSTEM_EVENT_TYPES} lists system events.
 *
 * <ul>
 *   <li><b>Targets.</b> Every main class implementing {@link RetentionTarget} (not abstract) has a {@code name()} that
 *       returns one constant (its bytecode is exactly that constant and a return), and that name is on the map as a
 *       {@link Kind#TARGET} of that class.
 *   <li><b>Publishers.</b> Every main class that constructs a {@link RetentionPurged}, other than the job itself
 *       ({@link #RETENTION_JOB}, which publishes for the targets above), is on the map as a {@link Kind#PUBLISHER} with
 *       every target name it publishes; each such name is one of the class's own text constants. Today:
 *       {@code JobMaintenance} for {@code jobs-done} and {@code jobs-failed} (they are not {@code RetentionTarget}
 *       beans: the finished-jobs purge keeps its own schedule and guard). {@code PublishedEventsArchitectureTest} pins
 *       the number of publications per file beside this.
 *   <li><b>Tables.</b> Each entry names a set of one or more tables (M4.16's saves target deletes from three in one
 *       transaction); none is a table of {@link #REFUSED_TABLES}. Every table that a {@code DELETE FROM} or
 *       {@code TRUNCATE} written as text in a listed class names is in its entry's set (for a publisher, in the sets of
 *       its entries). The job itself holds no deletion text at all: it runs the targets, and deletes nothing itself.
 *   <li><b>How a deletion text is read.</b> Case is ignored. A table may carry a schema, which must be {@code public},
 *       and either part may be in double quotes; {@code ONLY} and a trailing {@code *} are read. Every table of a
 *       {@code TRUNCATE a, b} list is read. A text holding {@code delete from} or {@code truncate} as words that this
 *       reading cannot follow to the end of its table names (a placeholder such as {@code %s}, a name of three parts,
 *       a text that stops after {@code FROM}) is a finding: the rule fails closed. The words count wherever they stand
 *       as words in a text constant, also in a message or in a kebab-case name such as {@code staged-truncate}.
 * </ul>
 *
 * <p><b>The refused tables</b> are: the audit tables ({@link AppendOnlyTables#CLASS_A}); the derived tables
 * ({@link AppendOnlyTables#NEITHER_A_NOR_B}: rebuilt, never purged by age); and the records (g) keeps, as they stand in
 * the migrations: patients, samples, results and their parts, the accession counter, QC records and corrective
 * actions, alerts and notifications, the reference tables (departments, tests, forms, facilities, antibiotics), the
 * accounts and roles, the record of each file import ({@code import_batch}: section 5d, "Retention of staged
 * content", keeps the load's own record without an end date), the stored reference releases
 * ({@code reference_release}: section 5e (a), every release of every reference list is stored once and never changed,
 * so what a list said on any day can be read back; append-only, class B), the write manifest of loads
 * ({@code import_write}: section 5c (l), which results each load inserted and each reverse deleted, kept without an end
 * date; append-only, class B), and the reference tables the stored releases are projected onto from step M6.4:
 * {@code organism_group}, {@code organism} and {@code resistance_marker} (stable rows, one per code, never deleted;
 * retired instead) and {@code resistance_marker_group} (one complete set per markers release, never updated or
 * deleted). A test checks that each is a table the
 * migrations create, so a renamed table cannot leave a stale name behind. The staged rows of a load ({@code import_row})
 * are not refused: they are copies of what a file held, and stage 5's {@code import-staging} target
 * ({@code ImportStagingRetention}, not built yet) removes them after their keeping time.
 *
 * <p><b>A target of a later module</b> (stage 5's {@code import-staging}, M4.16's sessions and saves) turns
 * {@link #everyRetentionPurgeIsOnTheReviewedMap()} red until its entry is added in review, with its tables; an entry
 * naming a refused table is red; a target whose SQL deletes from a table outside its entry's set is red.
 *
 * <p><b>The audit tables are refused today on purpose.</b> Step M4.17's two audit targets ({@code audit-reads},
 * {@code audit-other}) purge {@code audit_event} only through the database function {@code labplatform_audit_purge},
 * and will need a reviewed kind of their own (for example {@code FUNCTION}) added to this rule by that step; until then
 * such a target is red here by design.
 *
 * <p><b>What it cannot see:</b>
 *
 * <ul>
 *   <li>a deletion through JPA or a repository has no text, so its tables are the entry's word, held by review;
 *   <li>a deletion in another class the target calls is not read;
 *   <li>a new table of a later module is not refused unless it is added to {@link #REFUSED_TABLES};
 *   <li>SQL built at run time from parts that are not constants (Java keeps such a joining as a recipe for the run, not
 *       as one text constant), or loaded from a resource file, is not read; a part that is a constant of its own, such
 *       as {@code "DELETE FROM "} handed to a builder, is read, and is a finding;
 *   <li>a listed publisher is checked only for holding its listed names as constants: a name it publishes that is not
 *       on the map is not seen.
 * </ul>
 */
class RetentionTargetsArchitectureTest {

    /** How a retention purge records itself. */
    enum Kind {
        /** A {@link RetentionTarget} bean, run and recorded by the daily job. */
        TARGET,
        /** A class that runs its own purge and publishes {@link RetentionPurged} itself. */
        PUBLISHER
    }

    /** One reviewed purge: its class, how it is recorded, the tables it deletes from (one or more), and why it may. */
    record Entry(String className, Kind kind, Set<String> tables, String reason) {}

    private static final String PROJECTION_ACK_RETENTION =
            "gy.gov.moh.nphrl.labplatform.analytics.internal.ProjectionAckRetention";

    private static final String JOB_MAINTENANCE = "gy.gov.moh.nphrl.labplatform.jobs.internal.JobMaintenance";

    /** The daily job: it constructs a {@link RetentionPurged} for every {@link Kind#TARGET}, so it is no publisher. */
    static final String RETENTION_JOB = "gy.gov.moh.nphrl.labplatform.retention.internal.RetentionJob";

    /** Every retention purge, by the target name its {@code RETENTION_PURGED} row carries. */
    static final Map<String, Entry> RETENTION_TARGETS = Map.of(
            "projection-acks",
            new Entry(
                    PROJECTION_ACK_RETENTION,
                    Kind.TARGET,
                    Set.of("projection_ack"),
                    "completed \"is my save in the figures yet\" confirmations; a pending one is never deleted (M4.16a)"),
            "jobs-done",
            new Entry(
                    JOB_MAINTENANCE,
                    Kind.PUBLISHER,
                    Set.of("job"),
                    "background jobs done longer ago than labplatform.jobs.purge-done-after (Amendment 18, D214)"),
            "jobs-failed",
            new Entry(
                    JOB_MAINTENANCE,
                    Kind.PUBLISHER,
                    Set.of("job"),
                    "background jobs given up longer ago than labplatform.jobs.purge-failed-after (Amendment 18)"));

    /** The records (g) keeps, as named in the migrations (see the class note). */
    private static final Set<String> KEPT_RECORDS = Set.of(
            "patient",
            "sample",
            "result",
            "result_component",
            "result_isolate",
            "result_isolate_susceptibility",
            "accession_counter",
            "qc_lot",
            "qc_run",
            "qc_measurement",
            "qc_corrective_action",
            "alert_event",
            "notification",
            "department",
            "test_definition",
            "form_schema",
            "facility",
            "antibiotic",
            "app_user",
            "role",
            "permission",
            "role_permission",
            "user_department_role",
            "import_batch",
            "reference_release",
            "import_write",
            "organism_group",
            "organism",
            "resistance_marker",
            "resistance_marker_group");

    /** No retention purge deletes from one of these. */
    static final Set<String> REFUSED_TABLES = Stream.of(
                    AppendOnlyTables.CLASS_A.stream(),
                    AppendOnlyTables.NEITHER_A_NOR_B.keySet().stream(),
                    KEPT_RECORDS.stream())
            .flatMap(tables -> tables)
            .collect(Collectors.toUnmodifiableSet());

    /** One name: a plain identifier or a double-quoted one; possessive, so a name is never read short. */
    private static final String NAME = "(?:\"[^\"]++\"|[a-z_][a-z0-9_$]*+)";

    /** A table: an optional schema and its name; never followed by a further dot (a third part, or a run-time part). */
    private static final String TABLE = "(?:" + NAME + "\\s*+\\.\\s*+)?" + NAME + "(?!\\s*\\.)";

    /** One table of a list, with {@code ONLY} before it or {@code *} after it. */
    private static final String LIST_ITEM = "(?:only\\s+)?" + TABLE + "(?:\\s*\\*)?";

    /** Where a deletion text starts: {@code delete from} or {@code truncate} as words. */
    private static final Pattern DELETION_START = Pattern.compile("(?i)\\b(?:delete\\s+from|truncate)\\b");

    /** {@code DELETE FROM} and its one table, read from where {@link #DELETION_START} found it. */
    private static final Pattern DELETE_FROM = Pattern.compile("(?i)delete\\s+from\\s+(" + LIST_ITEM + ")");

    /** {@code TRUNCATE} and every table of its list; a comma left after the list means a table it could not read. */
    private static final Pattern TRUNCATE = Pattern.compile(
            "(?i)truncate(?:\\s+table)?\\s+(" + LIST_ITEM + "(?:\\s*,\\s*" + LIST_ITEM + ")*+)(?!\\s*,)");

    /** One table of a read list. */
    private static final Pattern LISTED_TABLE = Pattern.compile("(?i)(?:only\\s+)?(" + TABLE + ")");

    /** A read table, split into its schema (or none) and its name. */
    private static final Pattern QUALIFIED =
            Pattern.compile("(?i)(?:(?<schema>" + NAME + ")\\s*\\.\\s*)?(?<name>" + NAME + ")");

    private static final Pattern CREATE_TABLE =
            Pattern.compile("(?i)\\bcreate\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?([a-z_][a-z0-9_]*)");

    // ==== The rule on main code ====

    @Test
    void everyRetentionPurgeIsOnTheReviewedMap() {
        JavaClasses main = MainOutput.importAll();

        assertThat(findings(main, RETENTION_TARGETS)).isEmpty();
        // Not vacuous: each entry's class is in the main output, as its kind, and every name was found.
        assertThat(foundNames(main)).containsExactlyInAnyOrderElementsOf(RETENTION_TARGETS.keySet());
        assertThat(RETENTION_TARGETS.values())
                .allSatisfy(entry -> assertThat(entry.reason()).isNotBlank());
        assertThat(main.contain(RETENTION_JOB)).isTrue();
        assertThat(constructsRetentionPurged(main.get(RETENTION_JOB)))
                .as("the job publishes for the targets")
                .isTrue();
    }

    @Test
    void theRefusedTablesAreTablesOfTheMigrationsAndTodaysEntriesAreNotAmongThem() throws IOException {
        Path migrations = NoAiServiceInMvpTest.moduleDirectory().resolve("src/main/resources/db/migration");
        Set<String> created = new TreeSet<>();
        try (Stream<Path> files = Files.list(migrations)) {
            for (Path file :
                    files.filter(path -> path.toString().endsWith(".sql")).toList()) {
                Matcher matcher = CREATE_TABLE.matcher(Files.readString(file));
                while (matcher.find()) {
                    created.add(matcher.group(1).toLowerCase(Locale.ROOT));
                }
            }
        }

        assertThat(created).as("tables the migrations create").containsAll(REFUSED_TABLES);
        assertThat(REFUSED_TABLES).contains("audit_event", "patient", "sample", "result", "qc_measurement");
        assertThat(REFUSED_TABLES).doesNotContain("projection_ack", "job");
        // Stage 5 (merged from main-app/design at 098fa88e): a load's record is kept; its staged rows are a target's.
        assertThat(REFUSED_TABLES).contains("import_batch").doesNotContain("import_row");
        // Stage 6 (unit M6-U1b, merged with main-app/design at 591107c4): every stored reference release is kept.
        assertThat(REFUSED_TABLES).contains("reference_release", "antibiotic", "facility");
        // Stage 5 (unit S5-U3, merged with main-app/design at 4fffd575): the write manifest of loads is kept.
        assertThat(REFUSED_TABLES).contains("import_write");
        // Stage 6 (unit M6-U2a, merged with main-app/design at 20f833c7; Erratum 4 to section 5d's interim rule): the
        // organism and marker reference tables are kept.
        assertThat(REFUSED_TABLES)
                .contains("organism_group", "organism", "resistance_marker", "resistance_marker_group");
    }

    // ==== Planted cases ====

    @Test
    void aTargetNotOnTheMapIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(UnlistedTarget.class);

        assertThat(findings(planted, RETENTION_TARGETS))
                .singleElement()
                .asString()
                .contains(UnlistedTarget.class.getName())
                .contains("not on RETENTION_TARGETS");
    }

    @Test
    void anEntryNamingARefusedTableIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(SampleTarget.class);
        Map<String, Entry> map = Map.of(
                SampleTarget.NAME, new Entry(SampleTarget.class.getName(), Kind.TARGET, Set.of("sample"), "planted"));

        assertThat(findings(planted, map)).singleElement().asString().contains("refused table sample");
    }

    @Test
    void aTargetWhoseTextDeletesFromAnotherTableThanItsEntryIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(SampleTarget.class);
        Map<String, Entry> map = Map.of(
                SampleTarget.NAME, new Entry(SampleTarget.class.getName(), Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains("deletes from sample, not its entry's table job");
    }

    /** Code review round 2, finding 1: an entry holds a set of tables, and every table its texts name must be in it. */
    @Test
    void aTargetDeletingFromSeveralTablesNeedsEveryOneInItsEntry() {
        JavaClasses planted = new ClassFileImporter().importClasses(SeveralTablesTarget.class);
        String name = SeveralTablesTarget.NAME;
        String type = SeveralTablesTarget.class.getName();

        assertThat(findings(
                        planted,
                        Map.of(name, new Entry(type, Kind.TARGET, Set.of("job", "projection_ack"), "planted"))))
                .as("both tables in the set")
                .isEmpty();
        assertThat(findings(planted, Map.of(name, new Entry(type, Kind.TARGET, Set.of("job"), "planted"))))
                .singleElement()
                .asString()
                .contains("deletes from projection_ack, not its entry's table job");
    }

    /** Code review round 2, finding 2: a quoted table name is read (the first reading did not match it at all). */
    @Test
    void aQuotedRefusedTableInATargetsTextIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(QuotedSampleTarget.class);
        Map<String, Entry> map = Map.of(
                QuotedSampleTarget.NAME,
                new Entry(QuotedSampleTarget.class.getName(), Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains("deletes from sample, not its entry's table job");
    }

    /** Code review round 2, finding 2: every table of a {@code TRUNCATE} list is read, a schema-qualified one too. */
    @Test
    void aTruncateListWhoseSecondTableIsRefusedIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(TruncateListTarget.class);
        Map<String, Entry> map = Map.of(
                TruncateListTarget.NAME,
                new Entry(TruncateListTarget.class.getName(), Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains("deletes from sample, not its entry's table job");
    }

    /** Privacy review round 2, note 1: a deletion text the reading cannot follow is a finding (fail closed). */
    @Test
    void aDeletionTextTheRuleCannotReadIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(UnreadableTarget.class);
        Map<String, Entry> map = Map.of(
                UnreadableTarget.NAME,
                new Entry(UnreadableTarget.class.getName(), Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map)).singleElement().asString().contains("cannot read in full");
    }

    /**
     * Code review round 2, finding 2: the job itself is checked, with no table allowed. The stand-in constructs a
     * {@link RetentionPurged} as the job does; named as the job, it is not taken for an unlisted publisher, so the one
     * finding is its deletion text.
     */
    @Test
    void aDeletionTextInTheJobIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(JobStandIn.class);

        assertThat(findings(planted, RETENTION_TARGETS, JobStandIn.class.getName()))
                .singleElement()
                .asString()
                .contains(JobStandIn.class.getName())
                .contains("deletes from projection_ack; the job itself deletes from no table");
    }

    @Test
    void aTargetWhoseNameIsNotOneConstantIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(ComputedNameTarget.class);

        assertThat(findings(planted, RETENTION_TARGETS))
                .singleElement()
                .asString()
                .contains("name() does not return one constant");
    }

    @Test
    void aPublisherNotOnTheMapIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(UnlistedPublisher.class);

        assertThat(findings(planted, RETENTION_TARGETS))
                .singleElement()
                .asString()
                .contains(UnlistedPublisher.class.getName())
                .contains("publishes RetentionPurged");
    }

    // ==== The rule ====

    /** What breaks the rule in {@code classes}, against {@code map}, with the real job. */
    static List<String> findings(JavaClasses classes, Map<String, Entry> map) {
        return findings(classes, map, RETENTION_JOB);
    }

    /** What breaks the rule in {@code classes}, against {@code map}, with {@code job} as the job (a stand-in in tests). */
    static List<String> findings(JavaClasses classes, Map<String, Entry> map, String job) {
        List<String> findings = new ArrayList<>();
        for (Map.Entry<String, Entry> listed : map.entrySet()) {
            if (listed.getValue().tables().isEmpty()) {
                findings.add(listed.getKey() + " names no table");
            }
            for (String table : new TreeSet<>(listed.getValue().tables())) {
                if (REFUSED_TABLES.contains(table)) {
                    findings.add(listed.getKey() + " names the refused table " + table);
                }
            }
        }
        for (JavaClass type : classes) {
            if (type.getName().equals(job)) {
                // The job runs the targets and deletes nothing itself.
                findings.addAll(deletionFindings(type.getName(), Set.of()));
            } else if (isTarget(type)) {
                Optional<String> name = constantName(type.getName());
                if (name.isEmpty()) {
                    findings.add(type.getName() + ": name() does not return one constant");
                    continue;
                }
                Entry entry = map.get(name.get());
                if (entry == null
                        || entry.kind() != Kind.TARGET
                        || !entry.className().equals(type.getName())) {
                    findings.add(type.getName() + " (target " + name.get() + ") is not on RETENTION_TARGETS");
                    continue;
                }
                findings.addAll(deletionFindings(type.getName(), entry.tables()));
            } else if (constructsRetentionPurged(type)) {
                Map<String, Entry> published = map.entrySet().stream()
                        .filter(listed -> listed.getValue().kind() == Kind.PUBLISHER
                                && listed.getValue().className().equals(type.getName()))
                        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
                if (published.isEmpty()) {
                    findings.add(type.getName() + " publishes RetentionPurged and is not on RETENTION_TARGETS");
                    continue;
                }
                Set<String> constants = textConstants(type.getName());
                for (String name : published.keySet()) {
                    if (!constants.contains(name)) {
                        findings.add(type.getName() + " has no text constant " + name);
                    }
                }
                findings.addAll(deletionFindings(
                        type.getName(),
                        published.values().stream()
                                .flatMap(entry -> entry.tables().stream())
                                .collect(Collectors.toSet())));
            }
        }
        return findings;
    }

    /** The names the main output holds: each target's constant, and each listed publisher's names. */
    private static Set<String> foundNames(JavaClasses main) {
        Set<String> names = new HashSet<>();
        for (JavaClass type : main) {
            if (isTarget(type)) {
                constantName(type.getName()).ifPresent(names::add);
            } else if (!type.getName().equals(RETENTION_JOB) && constructsRetentionPurged(type)) {
                RETENTION_TARGETS.forEach((name, entry) -> {
                    if (entry.className().equals(type.getName())) {
                        names.add(name);
                    }
                });
            }
        }
        return names;
    }

    private static boolean isTarget(JavaClass type) {
        return !type.isInterface()
                && !type.getModifiers().contains(JavaModifier.ABSTRACT)
                && type.isAssignableTo(RetentionTarget.class);
    }

    private static boolean constructsRetentionPurged(JavaClass type) {
        return type.getConstructorCallsFromSelf().stream()
                .anyMatch(call -> call.getTargetOwner().isEquivalentTo(RetentionPurged.class));
    }

    /**
     * Every table a {@code DELETE FROM} or {@code TRUNCATE} text of the class names that is not one of {@code allowed}
     * (none is allowed for the job), every such table in a schema other than {@code public}, and every deletion text the
     * reading cannot follow (see the class note).
     */
    private static List<String> deletionFindings(String className, Set<String> allowed) {
        List<String> findings = new ArrayList<>();
        for (String text : new TreeSet<>(textConstants(className))) {
            Matcher start = DELETION_START.matcher(text);
            while (start.find()) {
                Optional<List<String[]>> tables = tablesAt(text, start.start());
                if (tables.isEmpty()) {
                    findings.add(className + " holds a deletion text the rule cannot read in full: " + text.strip());
                    continue;
                }
                for (String[] schemaAndName : tables.get()) {
                    String schema = schemaAndName[0];
                    String table = schemaAndName[1];
                    if (schema != null && !schema.equals("public")) {
                        findings.add(className + " deletes from " + table + " in schema " + schema + ", not public");
                    } else if (allowed.isEmpty()) {
                        findings.add(className + " deletes from " + table + "; the job itself deletes from no table");
                    } else if (!allowed.contains(table)) {
                        findings.add(className + " deletes from " + table + ", not "
                                + (allowed.size() == 1 ? "its entry's table " : "one of its entry's tables ")
                                + String.join(", ", new TreeSet<>(allowed)));
                    }
                }
            }
        }
        return findings;
    }

    /**
     * The tables (schema or null, then name, unquoted and in lower case) of the deletion text starting at {@code from},
     * or empty when it cannot be read to the end of its table names.
     */
    private static Optional<List<String[]>> tablesAt(String text, int from) {
        boolean truncate = text.regionMatches(true, from, "truncate", 0, "truncate".length());
        Matcher statement = (truncate ? TRUNCATE : DELETE_FROM).matcher(text).region(from, text.length());
        if (!statement.lookingAt()) {
            return Optional.empty();
        }
        List<String[]> tables = new ArrayList<>();
        Matcher item = LISTED_TABLE.matcher(statement.group(1));
        while (item.find()) {
            Matcher parts = QUALIFIED.matcher(item.group(1));
            if (!parts.matches()) {
                return Optional.empty();
            }
            tables.add(new String[] {unquoted(parts.group("schema")), unquoted(parts.group("name"))});
        }
        return tables.isEmpty() ? Optional.empty() : Optional.of(tables);
    }

    /** A name without its double quotes, in lower case; null stays null. */
    private static String unquoted(String name) {
        if (name == null) {
            return null;
        }
        String bare = name.startsWith("\"") ? name.substring(1, name.length() - 1) : name;
        return bare.toLowerCase(Locale.ROOT);
    }

    /** The text constants of the class's bytecode: every string loaded by a method and every string field's value. */
    private static Set<String> textConstants(String className) {
        Set<String> constants = new HashSet<>();
        read(className, new ClassVisitor(SpringAsmInfo.ASM_VERSION) {
            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if (value instanceof String text) {
                    constants.add(text);
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(SpringAsmInfo.ASM_VERSION) {
                    @Override
                    public void visitLdcInsn(Object value) {
                        if (value instanceof String text) {
                            constants.add(text);
                        }
                    }
                };
            }
        });
        return constants;
    }

    /** The one constant {@code name()} returns, or empty when its bytecode is anything but that constant and a return. */
    private static Optional<String> constantName(String className) {
        List<Object> instructions = new ArrayList<>();
        boolean[] found = {false};
        read(className, new ClassVisitor(SpringAsmInfo.ASM_VERSION) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!name.equals("name") || !descriptor.equals("()Ljava/lang/String;")) {
                    return null;
                }
                found[0] = true;
                return new MethodVisitor(SpringAsmInfo.ASM_VERSION) {
                    @Override
                    public void visitLdcInsn(Object value) {
                        instructions.add(value);
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        instructions.add(opcode);
                    }

                    @Override
                    public void visitVarInsn(int opcode, int variable) {
                        instructions.add("var");
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                        instructions.add("field");
                    }

                    @Override
                    public void visitMethodInsn(
                            int opcode, String owner, String name, String descriptor, boolean isInterface) {
                        instructions.add("method");
                    }

                    @Override
                    public void visitInvokeDynamicInsn(
                            String name,
                            String descriptor,
                            org.springframework.asm.Handle bootstrap,
                            Object... arguments) {
                        instructions.add("indy");
                    }
                };
            }
        });
        if (found[0]
                && instructions.size() == 2
                && instructions.get(0) instanceof String constant
                && Integer.valueOf(Opcodes.ARETURN).equals(instructions.get(1))) {
            return Optional.of(constant);
        }
        return Optional.empty();
    }

    private static void read(String className, ClassVisitor visitor) {
        String resource = className.replace('.', '/') + ".class";
        try (InputStream bytes =
                RetentionTargetsArchitectureTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(bytes).as("the class file of " + className).isNotNull();
            new ClassReader(bytes).accept(visitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    // ==== Planted classes (test sources only; no bean, no stereotype) ====

    /** A target on no list. */
    static final class UnlistedTarget implements RetentionTarget {

        @Override
        public String name() {
            return "planted-unlisted";
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return 0;
        }
    }

    /** A target whose text deletes from {@code sample}. */
    static final class SampleTarget implements RetentionTarget {

        static final String NAME = "planted-sample";

        static final String PURGE = "DELETE FROM sample WHERE received_at < :cutoff";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target whose name is computed, so the map cannot hold it as reviewed. */
    static final class ComputedNameTarget implements RetentionTarget {

        /** Set in the constructor, so not a constant the compiler could fold into the name (a constant one would be). */
        private final String suffix;

        ComputedNameTarget(String suffix) {
            this.suffix = suffix;
        }

        @Override
        public String name() {
            return "planted-" + suffix;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return 0;
        }
    }

    /** A target whose texts delete from two tables, as M4.16's saves target will from three. */
    static final class SeveralTablesTarget implements RetentionTarget {

        static final String NAME = "planted-several";

        static final String PURGE_JOBS = "DELETE FROM job WHERE finished_at < :cutoff";

        static final String PURGE_ACKS = "DELETE FROM projection_ack WHERE completed_at < :cutoff";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE_JOBS.length() + PURGE_ACKS.length();
        }
    }

    /** A target whose text deletes from {@code sample}, its name in double quotes. */
    static final class QuotedSampleTarget implements RetentionTarget {

        static final String NAME = "planted-quoted";

        static final String PURGE = "DELETE FROM \"sample\" WHERE received_at < :cutoff";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target whose {@code TRUNCATE} names an allowed table first and {@code public.sample} second. */
    static final class TruncateListTarget implements RetentionTarget {

        /** Not {@code planted-truncate}: that word, in a name too, starts a deletion text to read. */
        static final String NAME = "planted-list";

        static final String PURGE = "TRUNCATE TABLE job, public.sample";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target whose deletion text holds a placeholder for its table, filled at run time. */
    static final class UnreadableTarget implements RetentionTarget {

        static final String NAME = "planted-unreadable";

        static final String PURGE = "DELETE FROM %s WHERE created_at < :cutoff";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A stand-in for the job: it publishes the record, and holds a deletion text the job must not hold. */
    static final class JobStandIn {

        static final String PURGE = "DELETE FROM projection_ack WHERE completed_at < :cutoff";

        RetentionPurged publish() {
            return new RetentionPurged(
                    UUID.randomUUID(),
                    Instant.EPOCH,
                    "planted-job",
                    Instant.EPOCH,
                    PURGE.length(),
                    RetentionSource.JOBS);
        }
    }

    /** A class that publishes a purge record of its own. */
    static final class UnlistedPublisher {

        RetentionPurged publish() {
            return new RetentionPurged(
                    UUID.randomUUID(), Instant.EPOCH, "planted-published", Instant.EPOCH, 0L, RetentionSource.JOBS);
        }
    }
}
