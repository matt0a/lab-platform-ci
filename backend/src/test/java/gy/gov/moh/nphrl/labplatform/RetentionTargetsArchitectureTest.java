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
 * is on {@link #RETENTION_TARGETS}, by its name, with its class, the table it deletes from and the reason, the way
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
 *   <li><b>Tables.</b> No entry names a table of {@link #REFUSED_TABLES}; and every {@code DELETE FROM} or
 *       {@code TRUNCATE} written as text in a listed class names the entry's table and no other.
 * </ul>
 *
 * <p><b>The refused tables</b> are: the audit tables ({@link AppendOnlyTables#CLASS_A}); the derived tables
 * ({@link AppendOnlyTables#NEITHER_A_NOR_B}: rebuilt, never purged by age); and the records (g) keeps, as they stand in
 * the migrations: patients, samples, results and their parts, the accession counter, QC records and corrective
 * actions, alerts and notifications, the reference tables (departments, tests, forms, facilities, antibiotics) and the
 * accounts and roles. A test checks that each is a table the migrations create, so a renamed table cannot leave a stale
 * name behind.
 *
 * <p><b>A target of a later module</b> (stage 5's {@code import-staging}, M4.16's sessions and saves) turns
 * {@link #everyRetentionPurgeIsOnTheReviewedMap()} red until its entry is added in review, with its table; an entry
 * naming a refused table is red; a target whose SQL deletes from another table than its entry's is red. <b>What it cannot
 * see:</b> a deletion through JPA or a repository has no text, so its table is the entry's word, held by review; a
 * deletion in another class the target calls is not read; a new table of a later module is not refused unless it is
 * added to {@link #REFUSED_TABLES}.
 */
class RetentionTargetsArchitectureTest {

    /** How a retention purge records itself. */
    enum Kind {
        /** A {@link RetentionTarget} bean, run and recorded by the daily job. */
        TARGET,
        /** A class that runs its own purge and publishes {@link RetentionPurged} itself. */
        PUBLISHER
    }

    /** One reviewed purge: its class, how it is recorded, the one table it deletes from, and why it may. */
    record Entry(String className, Kind kind, String table, String reason) {}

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
                    "projection_ack",
                    "completed \"is my save in the figures yet\" confirmations; a pending one is never deleted (M4.16a)"),
            "jobs-done",
            new Entry(
                    JOB_MAINTENANCE,
                    Kind.PUBLISHER,
                    "job",
                    "background jobs done longer ago than labplatform.jobs.purge-done-after (Amendment 18, D214)"),
            "jobs-failed",
            new Entry(
                    JOB_MAINTENANCE,
                    Kind.PUBLISHER,
                    "job",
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
            "user_department_role");

    /** No retention purge deletes from one of these. */
    static final Set<String> REFUSED_TABLES = Stream.of(
                    AppendOnlyTables.CLASS_A.stream(),
                    AppendOnlyTables.NEITHER_A_NOR_B.keySet().stream(),
                    KEPT_RECORDS.stream())
            .flatMap(tables -> tables)
            .collect(Collectors.toUnmodifiableSet());

    private static final Pattern DELETION =
            Pattern.compile("(?i)\\b(?:delete\\s+from|truncate(?:\\s+table)?)\\s+(?:only\\s+)?([a-z_][a-z0-9_]*)");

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
        Map<String, Entry> map =
                Map.of(SampleTarget.NAME, new Entry(SampleTarget.class.getName(), Kind.TARGET, "sample", "planted"));

        assertThat(findings(planted, map)).singleElement().asString().contains("refused table sample");
    }

    @Test
    void aTargetWhoseTextDeletesFromAnotherTableThanItsEntryIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(SampleTarget.class);
        Map<String, Entry> map =
                Map.of(SampleTarget.NAME, new Entry(SampleTarget.class.getName(), Kind.TARGET, "job", "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains("deletes from sample, not its entry's table job");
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

    /** What breaks the rule in {@code classes}, against {@code map}. */
    static List<String> findings(JavaClasses classes, Map<String, Entry> map) {
        List<String> findings = new ArrayList<>();
        for (Map.Entry<String, Entry> listed : map.entrySet()) {
            if (REFUSED_TABLES.contains(listed.getValue().table())) {
                findings.add(listed.getKey() + " names the refused table "
                        + listed.getValue().table());
            }
        }
        for (JavaClass type : classes) {
            if (isTarget(type)) {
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
                findings.addAll(deletionFindings(type.getName(), Set.of(entry.table())));
            } else if (!type.getName().equals(RETENTION_JOB) && constructsRetentionPurged(type)) {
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
                        published.values().stream().map(Entry::table).collect(Collectors.toSet())));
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

    /** Every table a {@code DELETE FROM} or {@code TRUNCATE} text of the class names, when it is not one of {@code allowed}. */
    private static List<String> deletionFindings(String className, Set<String> allowed) {
        List<String> findings = new ArrayList<>();
        for (String text : textConstants(className)) {
            Matcher matcher = DELETION.matcher(text);
            while (matcher.find()) {
                String table = matcher.group(1).toLowerCase(Locale.ROOT);
                if (!allowed.contains(table)) {
                    findings.add(className + " deletes from " + table + ", not its entry's table "
                            + String.join(" or ", new TreeSet<>(allowed)));
                }
            }
        }
        return findings;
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

    /** A class that publishes a purge record of its own. */
    static final class UnlistedPublisher {

        RetentionPurged publish() {
            return new RetentionPurged(
                    UUID.randomUUID(), Instant.EPOCH, "planted-published", Instant.EPOCH, 0L, RetentionSource.JOBS);
        }
    }
}
