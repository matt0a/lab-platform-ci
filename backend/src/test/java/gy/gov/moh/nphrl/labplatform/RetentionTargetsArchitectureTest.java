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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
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
 *   <li><b>How a deletion text is read.</b> Case is ignored. {@code delete}, {@code truncate}, {@code merge},
 *       {@code cascade} and {@code drop} as words each start a deletion text. A {@code delete} is read only as
 *       {@code DELETE FROM} and its table, a {@code truncate} as {@code TRUNCATE [TABLE]} and its list. A table may
 *       carry a schema, which must be {@code public}, and either part may be in double quotes; {@code ONLY} and a
 *       trailing {@code *} are read. Every table of a {@code TRUNCATE a, b} list is read. A text this reading cannot
 *       follow to the end of its table names (a placeholder such as {@code %s}, a name of three parts, a text that
 *       stops after {@code FROM}, a comment between {@code DELETE} and {@code FROM}, an HQL
 *       {@code delete Sample where}) is a finding: the rule fails closed; one such finding per text. The words count
 *       wherever they stand as words in a text constant, also in a message or in a kebab-case name such as
 *       {@code staged-truncate}.
 *   <li><b>Forms it reads only to refuse</b> (step M4.16c and its review). A {@code merge} is always a finding:
 *       PostgreSQL's {@code MERGE ... WHEN MATCHED THEN DELETE} deletes and holds no {@code delete from}. A
 *       {@code drop} ({@code DROP TABLE}, {@code DROP SCHEMA ... CASCADE}) is always a finding. A {@code TRUNCATE}
 *       list followed by {@code CASCADE} (with or without {@code RESTART IDENTITY}) is a finding: it also empties
 *       every table with a foreign key to its tables, whatever the key's delete action; and {@code cascade} as a word
 *       anywhere is refusal-only as well, so a comment between a list and its {@code CASCADE} hides nothing (review
 *       round 2). And the recipe of every string joined at run time (the text bootstrap arguments of an
 *       {@code invokedynamic}, which Java 21 keeps for {@code "DELETE FROM " + table} instead of a text constant,
 *       with a placeholder where each run-time part goes) is read too: a recipe holding any of the five words is
 *       always a finding, even when the run-time part is only a value in its {@code WHERE}: a run-time value goes into
 *       a parameter, not into the text.
 * </ul>
 *
 * <p><b>The refused tables</b> are: the audit tables ({@link AppendOnlyTables#CLASS_A}); the derived tables
 * ({@link AppendOnlyTables#NEITHER_A_NOR_B}: rebuilt, never purged by age); every class B table
 * ({@link AppendOnlyTables#CLASS_B}: domain history, append-only, so refused from the step that registers it, such as
 * stage 5's {@code import_write}); and the records (g) keeps, as they stand in the migrations: patients, samples,
 * results and their parts, the accession counter, QC records and corrective actions, alerts and notifications, the
 * reference tables (departments, tests, forms, facilities, antibiotics), the accounts and roles, the record of each
 * file import ({@code import_batch}: section 5d, "Retention of staged content", keeps the load's own record without an
 * end date), the stored reference releases ({@code reference_release}: section 5e (a), every release of every
 * reference list is stored once and never changed, so what a list said on any day can be read back; append-only, class
 * B, so refused through {@code CLASS_B} as well), and the write manifest of loads ({@code import_write}: section 5c
 * (l), which results each load inserted and each reverse deleted, kept without an end date; append-only, class B, so
 * refused through {@code CLASS_B} as well), and the reference tables the stored releases are projected onto from step
 * M6.4: {@code organism_group}, {@code organism} and {@code resistance_marker} (stable rows, one per code, never
 * deleted; retired instead) and {@code resistance_marker_group} (one complete set per markers release, never updated or
 * deleted); and, from steps M6.6 and M6.7, {@code screen_test}, {@code expert_phenotype}, {@code expert_confidence} and
 * {@code ast_card} (stable rows, one per code, never deleted; retired instead) and {@code ast_card_group},
 * {@code ast_card_entry} and {@code ast_card_exclusion} (one complete set per cards release, never updated or
 * deleted); from step M6.8, {@code reference_code_map} (one complete set of maps per code-maps release, written only
 * by the loader when the release is first stored and never updated or deleted; a later release writes its own set, so
 * what a release mapped can always be read back); and, from step M7.1, {@code interpretation_setting} (the guideline a
 * department's susceptibility results were read with, as stated: every susceptibility test points at one, so a setting
 * lives as long as the results that cite it; written once on its unique key, never updated or deleted, and append-only
 * by grants from step M7.7a); and, from step M7.2, {@code ast_test} and {@code ast_result} (the susceptibility tests of
 * culture isolates and their results: results' parts, kept with the results as the old letters table is; written once,
 * never changed, append-only by grants from step M7.7a). A test checks that each is a table the migrations create. The
 * created tables are read from every {@code CREATE TABLE} of the migration folder and its subfolders (Flyway scans them
 * all), in the raw text: a plain
 * {@code CREATE TABLE name} inside a comment, a literal or a body that never runs counts as created too (it fails
 * closed: the name must be classified), so this reading and the reading of the forms below do not see the same text.
 * The reading does not follow a rename or a drop, so a migration that renames a table ({@code ALTER TABLE ... RENAME
 * TO}) or drops one ({@code DROP TABLE}) is a finding of its own, as is one that creates a table in a form the reading
 * does not take (unlogged or temporary, a quoted or schema-qualified name, {@code SELECT ... INTO}): each stays red
 * until the reading is taught that form, so a renamed or dropped table cannot leave a stale name behind unseen; so is
 * a migration that drops a schema or what a role owns ({@code DROP SCHEMA}, {@code DROP OWNED}), and one that holds a
 * nested block comment (PostgreSQL nests {@code /* ... *}{@code /}; this reading ends a comment at its first end, so a
 * {@code /*} inside one is a finding to read by hand). These forms are looked for outside SQL comments (a {@code --}
 * comment ends at a line feed or a carriage return) and string literals (single-quoted, read with
 * {@code standard_conforming_strings} on, and {@code E'...'} with its backslash escapes), so a form only named in a
 * comment or a literal is no finding, and a {@code --} or {@code /*} inside a literal hides nothing after it; a
 * double-quoted identifier is read as one name, so a quote, a comment marker or a dollar sign inside it starts
 * nothing, and a quoted table name is still the form above. A dollar-quoted body ({@code DO $$ ... $$}, which runs
 * during the migration, or a function's body) is read as SQL of its own, its comments, literals and identifiers read
 * the same way and a body nested in it read in turn, so a form inside a body is a finding (register item 159). That
 * fails closed in three ways, each a false red to read by hand: a dollar-quoted string used as plain text (a
 * {@code COMMENT ... IS $$...$$}) is read as SQL; a function body that is defined and never run is read as if it ran
 * (a {@code CREATE TEMP TABLE} or {@code DROP TABLE IF EXISTS} of a scratch table in it is a finding); and a PL/pgSQL
 * {@code SELECT ... INTO} a variable is the form {@code SELECT ... INTO}. The staged rows of a load
 * ({@code import_row}) are not refused: they are copies of what a file held, and stage 5's {@code import-staging}
 * target ({@code ImportStagingRetention}, not built yet) removes them after their keeping time.
 *
 * <p><b>Refused is not protected.</b> Refused means only that no listed purge's text may name the table; nothing in the
 * database refuses deleting a kept row (register item 128), and a deletion outside the listed classes or the forms read
 * here is held by review alone.
 *
 * <p><b>Every table the migrations create is classified</b> (step M4.16c): it is refused, or in some entry's tables, or
 * on {@link #NOT_PURGED_YET} with the reason it is not purged yet and the target that will purge it; in exactly one of
 * the three. A created table in none of them is red, so a unit that adds a table classifies it in the same change (a
 * kept table in {@code KEPT_RECORDS} or through {@code CLASS_B}; a table a planned target will purge on
 * {@code NOT_PURGED_YET}), and a table leaves {@code NOT_PURGED_YET} in the step that adds its entry. A name on
 * {@code NOT_PURGED_YET}, or in an entry's tables, that the migrations do not create is red too (a typo, an entity
 * name, the old name of a renamed table). Only the real-list test reads the real tables and maps: the planted cases of
 * the classification use small maps of their own, so one unclassified real table turns one test red, not several.
 * Step M4.17's reviewed {@code FUNCTION} kind (Erratum 4 to section 5d, J40 (ii)) also makes this classification take
 * that entry's refused {@code audit_event} as refused, not as a second classification.
 *
 * <p><b>A target of a later module</b> (stage 5's {@code import-staging}, M4.16's sessions and saves) turns
 * {@link #everyRetentionPurgeIsOnTheReviewedMap()} red until its entry is added in review, with its tables; an entry
 * naming a refused table is red; a target whose SQL deletes from a table outside its entry's set is red.
 *
 * <p><b>It covers only purges that record a {@link RetentionPurged}.</b> Other deletions, such as the dev and ci reset
 * of synthetic loads in {@code imports.internal.SyntheticLoadsJdbc} (which deletes from {@code import_batch}), are held
 * by {@code DataAccessArchitectureTest}'s lists and their own scope and profile checks, not by this rule.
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
 *   <li>a deletion done by a database function or procedure the text calls is not read;
 *   <li>text in a nested, inner or anonymous class of a listed class is not read (it is a class file of its own);
 *   <li>a deletion cascaded by a foreign key ({@code ON DELETE CASCADE}) from a table the entry names is not seen
 *       (none exists today; review of the migration that adds one);
 *   <li>an {@code UPDATE}, or any statement other than {@code DELETE}, {@code TRUNCATE}, {@code MERGE} and
 *       {@code DROP}, that overwrites rows of a kept table (blanking a result, say) is not seen;
 *   <li>a table classified wrongly (put on {@link #NOT_PURGED_YET} or in an entry's tables when the plan keeps it) is
 *       held by review only;
 *   <li>in the migrations: a table renamed or dropped by SQL that a {@code DO} block or a function body runs with
 *       {@code EXECUTE} of a single-quoted literal or of a text joined at run time ({@code EXECUTE format('...')}: the
 *       literal is blanked, inside a body as outside), or a table created that way other than by a plain
 *       {@code CREATE TABLE name} in the literal (which the created-table reading, on the raw text, does see), is not
 *       read; {@code EXECUTE} of a dollar-quoted string is read like any body. Nor is a table created, renamed or
 *       dropped by a Java migration, or moved by {@code ALTER TABLE ... SET SCHEMA};
 *   <li>in the migrations, texts that fail open and none of which exists today (review of the migration that adds one
 *       holds them): a plain literal written with a backslash-escaped quote after
 *       {@code SET standard_conforming_strings = off}, and an {@code e'...'} escape string directly after an identifier
 *       ending in {@code $} (Java's word boundary does not take {@code $} as part of a word, so it is read as an escape
 *       string where PostgreSQL reads the {@code e} as part of the name);
 *   <li>deletion words split across separate constants ({@code .append("DELETE ").append("FROM sample")},
 *       {@code String.join(" ", "DELETE", "FROM", table)}), text read from another class's static field that is not a
 *       compile-time constant, and text loaded from a resource file are not read; a part that is a constant of its own
 *       holding a whole word, such as {@code "DELETE FROM "} handed to a builder, is read, and is a finding, and a
 *       {@code "DELETE FROM %s".formatted(table)} template is a constant, read, and a finding;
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
            "resistance_marker_group",
            "screen_test",
            "expert_phenotype",
            "expert_confidence",
            "ast_card",
            "ast_card_group",
            "ast_card_entry",
            "ast_card_exclusion",
            "reference_code_map",
            "interpretation_setting",
            "ast_test",
            "ast_result");

    /** No retention purge deletes from one of these. */
    static final Set<String> REFUSED_TABLES = refusedTables(AppendOnlyTables.CLASS_B);

    /**
     * The tables the migrations create that a planned target will purge but that no entry names yet, each with its
     * reason and that target (step M4.16c). A table leaves this map in the step that adds its entry.
     */
    static final Map<String, String> NOT_PURGED_YET = Map.of(
            "idempotency_record",
            "the stored responses of create requests, which can hold copies of a saved record, patient-level content"
                    + " (the accession number and the patient code) among them; M4.16's saves target (Erratum 4 to"
                    + " section 5d, J41)",
            "operation",
            "the server-issued keys of creates and their outcomes; M4.16's saves target (Erratum 4 to section 5d, J41)",
            "operation_lease",
            "the leases of those keys; M4.16's saves target, with operation (Erratum 4 to section 5d, J41)",
            "event_publication",
            "the event publication registry's completed rows; M4.16b's event-publications target (Erratum 4 to"
                    + " section 5d, J42)",
            "import_row",
            "a load's staged rows, copies of what a file held (patient-level content among them); stage 5's"
                    + " import-staging target, S5.15 (Erratum 4 to section 5d, J43)",
            "user_session",
            "ended sessions' rows (M3.10), kept for labplatform.session.ended-retention and deleted today by the"
                    + " session service's own reaper, which records no RetentionPurged; M4.16's ended-sessions target"
                    + " takes that deletion over once sign-in is built (Erratum 4 to section 5d, J41)");

    /** How a classification finding says what to do. */
    private static final String CLASSIFY = " (classify every created table once: a kept table in KEPT_RECORDS, or in"
            + " AppendOnlyTables.CLASS_B for a class B table; a purged table in its RETENTION_TARGETS entry's tables; a"
            + " table a planned target will purge on NOT_PURGED_YET with its reason; plan section 5d, (g), and step"
            + " M4.16c)";

    /** What a "more than once" finding adds. */
    private static final String LEAVE_NOT_PURGED_YET =
            "; a table leaves NOT_PURGED_YET in the step that adds its entry";

    /** How a migration finding says what to do. */
    private static final String READ_BY_HAND = " (read that migration by hand, classify the tables it touches, and"
            + " teach createdTables the form; plan section 5d, (g), and step M4.16c)";

    /** One name: a plain identifier or a double-quoted one; possessive, so a name is never read short. */
    private static final String NAME = "(?:\"[^\"]++\"|[a-z_][a-z0-9_$]*+)";

    /** A table: an optional schema and its name; never followed by a further dot (a third part, or a run-time part). */
    private static final String TABLE = "(?:" + NAME + "\\s*+\\.\\s*+)?" + NAME + "(?!\\s*\\.)";

    /** One table of a list, with {@code ONLY} before it or {@code *} after it. */
    private static final String LIST_ITEM = "(?:only\\s+)?" + TABLE + "(?:\\s*\\*)?";

    /**
     * Where a deletion text starts: {@code delete}, {@code truncate}, {@code merge}, {@code drop} or {@code cascade} as
     * words (a {@code merge}, a {@code drop} or a {@code cascade} is never read to its tables: it is always a finding).
     */
    private static final Pattern DELETION_START = Pattern.compile("(?i)\\b(?:delete|truncate|merge|drop|cascade)\\b");

    /** The placeholder a run-time joining's recipe holds for each run-time part. */
    private static final String RECIPE_ARGUMENT = String.valueOf((char) 1);

    /** The placeholder a run-time joining's recipe holds for each constant passed beside it. */
    private static final String RECIPE_CONSTANT = String.valueOf((char) 2);

    /** {@code DELETE FROM} and its one table, read from where {@link #DELETION_START} found it. */
    private static final Pattern DELETE_FROM = Pattern.compile("(?i)delete\\s+from\\s+(" + LIST_ITEM + ")");

    /** {@code TRUNCATE} and every table of its list; a comma left after the list means a table it could not read. */
    private static final Pattern TRUNCATE = Pattern.compile(
            "(?i)truncate(?:\\s+table)?\\s+(" + LIST_ITEM + "(?:\\s*,\\s*" + LIST_ITEM + ")*+)(?!\\s*,)");

    /** A {@code TRUNCATE} list followed by {@code CASCADE}, with or without an identity clause before it. */
    private static final Pattern TRUNCATE_CASCADE =
            Pattern.compile(TRUNCATE.pattern() + "\\s*+(?:(?:restart|continue)\\s+identity\\s*+)?cascade\\b");

    /** One table of a read list. */
    private static final Pattern LISTED_TABLE = Pattern.compile("(?i)(?:only\\s+)?(" + TABLE + ")");

    /** A read table, split into its schema (or none) and its name. */
    private static final Pattern QUALIFIED =
            Pattern.compile("(?i)(?:(?<schema>" + NAME + ")\\s*\\.\\s*)?(?<name>" + NAME + ")");

    /** A plain {@code CREATE TABLE} and its name; a name followed by a dot (a schema) is not taken for a table. */
    private static final Pattern CREATE_TABLE =
            Pattern.compile("(?i)\\bcreate\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?([a-z_][a-z0-9_]*+)(?!\\s*\\.)");

    /**
     * What {@link #statementsOf} puts where a block comment holding a further {@code /*} stood: a control character no
     * migration text holds, so only that replacement can match the form "holds a nested block comment". Declared
     * before {@link #UNREAD_MIGRATION_FORMS}, which reads it while the class is initialised.
     */
    private static final String NESTED_BLOCK_COMMENT = String.valueOf((char) 3);

    /**
     * The migration forms {@link #createdTables} does not follow, each a finding of its own (step M4.16c's review):
     * what the form does, then how it is found. {@code RENAME COLUMN}, {@code RENAME CONSTRAINT} and a column renamed
     * without the word {@code COLUMN} are not table renames, and none matches.
     */
    private static final Map<String, Pattern> UNREAD_MIGRATION_FORMS = unreadMigrationForms();

    /** What {@link #statementsOf} puts where a double-quoted identifier stood: still a quoted name, holding nothing. */
    private static final String QUOTED_IDENTIFIER = "\"q\"";

    /**
     * What {@link #statementsOf} takes apart, found in one pass from left to right, so whichever starts first wins (a
     * {@code --} inside a string literal is text, an apostrophe inside a comment is comment): an SQL comment
     * ({@code --} to the end of its line, ended by a line feed or a carriage return, or {@code /* ... *}{@code /}, to
     * its first end; group {@code block}), an escape string literal ({@code E'...'}, with backslash escapes and
     * {@code ''} inside it; register item 159), a single-quoted string literal (read with
     * {@code standard_conforming_strings} on, so a backslash is an ordinary character), a double-quoted identifier
     * (with {@code ""} inside it; group {@code identifier}), and a dollar-quoted body ({@code $$ ... $$} or
     * {@code $tag$ ... $tag$}; group {@code body}). Review round 2, finding 3; register item 159's review round 1.
     */
    private static final Pattern SQL_COMMENT_OR_TEXT = Pattern.compile("--[^\\r\\n]*+"
            + "|(?<block>/\\*(?s:.*?)\\*/)"
            + "|\\b[eE]'(?:[^'\\\\]|(?s:\\\\.)|'')*+'"
            + "|'(?:[^']|'')*+'"
            + "|(?<identifier>\"(?:[^\"]|\"\")*+\")"
            + "|\\$(?<tag>[A-Za-z_][A-Za-z0-9_]*+|)\\$(?<body>(?s:.*?))\\$\\k<tag>\\$");

    private static Map<String, Pattern> unreadMigrationForms() {
        Map<String, Pattern> forms = new LinkedHashMap<>();
        forms.put(
                "renames a table (ALTER TABLE ... RENAME TO)",
                Pattern.compile("(?i)\\balter\\s+table\\b[^;]*?\\brename\\s+to\\b"));
        forms.put("drops a table (DROP TABLE)", Pattern.compile("(?i)\\bdrop\\s+table\\b"));
        forms.put(
                "drops a schema or what a role owns (DROP SCHEMA, DROP OWNED)",
                Pattern.compile("(?i)\\bdrop\\s+(?:schema|owned)\\b"));
        forms.put(
                "creates an unlogged or temporary table",
                Pattern.compile("(?i)\\bcreate\\s+(?:(?:global|local)\\s+)?(?:unlogged|temp|temporary)\\s+table\\b"));
        forms.put(
                "creates a table with a quoted or schema-qualified name",
                Pattern.compile(
                        "(?i)\\bcreate\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?(?:\"|[a-z_][a-z0-9_]*+\\s*\\.)"));
        forms.put(
                "may create a table by SELECT ... INTO",
                Pattern.compile("(?i)\\bselect\\b(?:(?!\\binsert\\b)[^;])*?\\binto\\b"));
        forms.put(
                "holds a nested block comment (a /* inside a /* ... */ comment), which PostgreSQL nests and this"
                        + " reading does not follow",
                Pattern.compile(Pattern.quote(NESTED_BLOCK_COMMENT)));
        return Collections.unmodifiableMap(forms);
    }

    /** The small maps of the classification's planted cases: three created tables, each classified once. */
    private static final Set<String> SMALL_CREATED = Set.of("small_kept", "small_purged", "small_later");

    private static final Set<String> SMALL_REFUSED = Set.of("small_kept");

    private static final Map<String, Entry> SMALL_TARGETS =
            Map.of("planted-small", new Entry("planted.SmallTarget", Kind.TARGET, Set.of("small_purged"), "planted"));

    private static final Map<String, String> SMALL_NOT_PURGED_YET = Map.of("small_later", "planted");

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
    void theRefusedTablesAreTablesOfTheMigrationsAndTodaysEntriesAreNotAmongThem() {
        Set<String> created = createdTables();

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
        // Stage 6 (unit M6-U2b, merged with main-app/design at 62c30cc0): the screening test, expert vocabulary and
        // card reference tables are kept.
        assertThat(REFUSED_TABLES)
                .contains(
                        "screen_test",
                        "expert_phenotype",
                        "expert_confidence",
                        "ast_card",
                        "ast_card_group",
                        "ast_card_entry",
                        "ast_card_exclusion");
        // Stage 6 (unit M6-U3, step M6.8, classified at its merge with unit M6-U2b at 88dcae5f; Erratum 3 to 5e, E65):
        // the code maps, one complete set per code-maps release, are kept.
        assertThat(REFUSED_TABLES).contains("reference_code_map");
        // Stage 7 (unit M7-U1, step M7.1): the interpretation settings the susceptibility tests cite are kept.
        assertThat(REFUSED_TABLES).contains("interpretation_setting");
        // Stage 7 (unit M7-U1, step M7.2): the susceptibility tests and their results are kept with the results.
        assertThat(REFUSED_TABLES).contains("ast_test", "ast_result");
    }

    /** Step M4.16c, part 5 and part 4: every created table is classified once; every class B table is refused. */
    @Test
    void everyCreatedTableIsClassifiedAndEveryClassBTableIsRefused() {
        MigrationReading reading = readMigrations(migrationTexts());
        Set<String> created = reading.created();

        assertThat(reading.findings())
                .as("migration forms the reading does not follow")
                .isEmpty();
        assertThat(classificationFindings(created, REFUSED_TABLES, RETENTION_TARGETS, NOT_PURGED_YET))
                .isEmpty();
        assertThat(REFUSED_TABLES)
                .containsAll(AppendOnlyTables.CLASS_B.stream()
                        .map(AppendOnlyTables.ClassB::table)
                        .toList());
        // Not vacuous: the migrations were read, and each map's reasons are written.
        assertThat(created).contains("patient", "projection_ack", "job", "import_row");
        assertThat(NOT_PURGED_YET.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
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

    /**
     * Step M4.16c, part 1: a deletion text joined at run time is read from its recipe, and is a finding. The class file
     * is checked too: its text is a recipe, not {@code "DELETE FROM "} as a constant (which the reading of constants
     * would report without part 1).
     */
    @Test
    void aDeletionTextJoinedAtRunTimeIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(JoinedTarget.class);
        String type = JoinedTarget.class.getName();
        Map<String, Entry> map = Map.of(JoinedTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("joined at run time")
                .contains("cannot read in full");
        assertThat(joinRecipes(type)).as("the recipe").anyMatch(recipe -> recipe.startsWith("DELETE FROM "));
        assertThat(textConstants(type))
                .as("no deletion text as a constant of its own")
                .noneMatch(text -> text.toLowerCase(Locale.ROOT).contains("delete"));
    }

    /** Step M4.16c, part 2: a {@code MERGE} that deletes holds no {@code delete from}, and is a finding. */
    @Test
    void aMergeTextIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(MergeTarget.class);
        String type = MergeTarget.class.getName();
        Map<String, Entry> map = Map.of(MergeTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("cannot read in full")
                .contains("MERGE INTO");
    }

    /**
     * Step M4.16c, part 4: the refused tables take every class B table they are given, whatever the tree holds. Compared
     * with the refused tables given no class B table, never with {@link #REFUSED_TABLES}, which holds the tree's own
     * class B tables (review round 1, finding 1).
     */
    @Test
    void theRefusedTablesTakeEveryClassBTableGiven() {
        String planted = "planted_class_b_history";

        assertThat(refusedTables(List.of(new AppendOnlyTables.ClassB(planted, false))))
                .contains(planted)
                .containsAll(refusedTables(List.of()));
        assertThat(refusedTables(List.of())).doesNotContain(planted).contains("audit_event", "patient");
    }

    /** Review round 1, finding 4: a recipe is refused even when its run-time part is only a value in its WHERE. */
    @Test
    void aDeletionTextJoinedWithARunTimeValueIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(JoinedValueTarget.class);
        String type = JoinedValueTarget.class.getName();
        Map<String, Entry> map = Map.of(JoinedValueTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("joined at run time");
        assertThat(joinRecipes(type)).as("the recipe").anyMatch(recipe -> recipe.startsWith("DELETE FROM job WHERE"));
    }

    /** Review round 1, finding 2: a comment between DELETE and FROM is a text the rule cannot read, so a finding. */
    @Test
    void aDeletionTextWithACommentBetweenItsWordsIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(CommentedDeleteTarget.class);
        String type = CommentedDeleteTarget.class.getName();
        Map<String, Entry> map =
                Map.of(CommentedDeleteTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("cannot read in full");
    }

    /** Review round 1, finding 2: a TRUNCATE ... CASCADE empties the tables that refer to its own, so a finding. */
    @Test
    void aTruncateWithCascadeIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(CascadingTarget.class);
        String type = CascadingTarget.class.getName();
        Map<String, Entry> map = Map.of(CascadingTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("TRUNCATE ... CASCADE");
    }

    /** Review round 2, finding 1: a comment between a TRUNCATE list and its CASCADE hides nothing. */
    @Test
    void aCascadeAfterACommentIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(CommentedCascadeTarget.class);
        String type = CommentedCascadeTarget.class.getName();
        Map<String, Entry> map =
                Map.of(CommentedCascadeTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("holds a CASCADE");
    }

    /** Review round 2, finding 1: the same in a text block, with a {@code --} line before the CASCADE. */
    @Test
    void aCascadeAfterACommentLineInATextBlockIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(TextBlockCascadeTarget.class);
        String type = TextBlockCascadeTarget.class.getName();
        Map<String, Entry> map =
                Map.of(TextBlockCascadeTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("holds a CASCADE");
    }

    /** Review round 1, finding 2: a DROP removes kept rows with no DELETE, so it is always a finding. */
    @Test
    void aDropTextIsFlagged() {
        JavaClasses planted = new ClassFileImporter().importClasses(DropTarget.class);
        String type = DropTarget.class.getName();
        Map<String, Entry> map = Map.of(DropTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"));

        assertThat(findings(planted, map))
                .singleElement()
                .asString()
                .contains(type)
                .contains("cannot read in full")
                .contains("DROP TABLE");
    }

    /** Review round 1, finding 3: a migration that renames a table is a finding; a column or constraint rename is not. */
    @Test
    void aMigrationRenamingATableIsFlagged() {
        MigrationReading reading =
                readMigrations(Map.of("V900__planted_rename.sql", "ALTER TABLE IF EXISTS sample RENAME TO specimen;"));

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("V900__planted_rename.sql")
                .contains("renames a table")
                .doesNotContain("specimen");
        assertThat(readMigrations(Map.of(
                                "V901__planted_column.sql",
                                "ALTER TABLE sample RENAME COLUMN received_at TO arrived_at;\n"
                                        + "ALTER TABLE sample RENAME CONSTRAINT sample_pk TO sample_key;\n"
                                        + "ALTER TABLE sample RENAME arrived_at TO received_at;"))
                        .findings())
                .as("column and constraint renames")
                .isEmpty();
    }

    /** Review round 1, finding 3: a migration that drops a table is a finding. */
    @Test
    void aMigrationDroppingATableIsFlagged() {
        MigrationReading reading = readMigrations(Map.of("V900__planted_drop.sql", "DROP TABLE IF EXISTS sample;"));

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("V900__planted_drop.sql")
                .contains("drops a table");
    }

    /** Review round 2, finding 2: a migration that drops a schema or what a role owns is a finding. */
    @Test
    void aMigrationDroppingASchemaOrWhatARoleOwnsIsFlagged() {
        for (String text : List.of("DROP SCHEMA public CASCADE;", "DROP OWNED BY planted_role;")) {
            assertThat(readMigrations(Map.of("V900__planted_schema.sql", text)).findings())
                    .as(text)
                    .singleElement()
                    .asString()
                    .contains("V900__planted_schema.sql")
                    .contains("drops a schema or what a role owns");
        }
    }

    /**
     * Review round 2, finding 3: a {@code --} or {@code /*} inside a string literal is text, not a comment, so it hides
     * no form written after it.
     */
    @Test
    void aFormAfterACommentMarkerInsideALiteralIsFlagged() {
        assertThat(readMigrations(Map.of(
                                "V900__planted_dashes.sql", "COMMENT ON TABLE sample IS 'a--b'; DROP TABLE planted_x;"))
                        .findings())
                .singleElement()
                .asString()
                .contains("drops a table");
        assertThat(readMigrations(Map.of(
                                "V900__planted_slash_star.sql",
                                "ALTER TABLE sample ADD CONSTRAINT planted_c CHECK (code ~ '/*');\n"
                                        + "ALTER TABLE sample RENAME TO planted_y;\n"
                                        + "COMMENT ON TABLE planted_y IS 'ends */';"))
                        .findings())
                .singleElement()
                .asString()
                .contains("renames a table");
    }

    /**
     * Review round 2, finding 3, and register item 159 (a): a form written only inside a string literal is not looked
     * at; a form inside a dollar-quoted body (a {@code DO} block runs during the migration) is a finding.
     */
    @Test
    void aFormInsideALiteralIsNotSeenButOneInsideADollarQuotedBodyIs() {
        assertThat(readMigrations(Map.of(
                                "V900__planted_literal.sql",
                                "COMMENT ON TABLE sample IS 'it''s never a DROP TABLE sample';"))
                        .findings())
                .as("a form inside a literal")
                .isEmpty();
        assertThat(readMigrations(Map.of(
                                "V901__planted_bodies.sql",
                                "DO $$ BEGIN DROP TABLE planted_z; END $$;\n"
                                        + "DO $body$ BEGIN ALTER TABLE sample RENAME TO planted_w; END $body$;"))
                        .findings())
                .as("a form inside each DO block")
                .hasSize(2)
                .allSatisfy(finding -> assertThat(finding).contains("V901__planted_bodies.sql"))
                .anySatisfy(finding -> assertThat(finding).contains("drops a table"))
                .anySatisfy(finding -> assertThat(finding).contains("renames a table"));
    }

    /**
     * Register item 159 (a): a dollar-quoted body is read as SQL of its own, with its comments and literals blanked
     * and a body nested in it read in turn; a function's body is read too.
     */
    @Test
    void aDollarQuotedBodyIsReadWithItsCommentsAndLiteralsBlanked() {
        assertThat(readMigrations(Map.of(
                                "V900__planted_quiet_body.sql",
                                "DO $$ BEGIN -- DROP TABLE planted_a\n"
                                        + "RAISE NOTICE 'DROP TABLE planted_b';\n"
                                        + "/* ALTER TABLE sample RENAME TO planted_c; */ END $$;"))
                        .findings())
                .as("forms only in a body's comments and literal")
                .isEmpty();
        assertThat(readMigrations(Map.of(
                                "V901__planted_nested.sql",
                                "DO $outer$ BEGIN EXECUTE $inner$ DROP TABLE planted_d $inner$; END $outer$;"))
                        .findings())
                .as("a body nested in a body")
                .singleElement()
                .asString()
                .contains("V901__planted_nested.sql")
                .contains("drops a table");
        assertThat(readMigrations(Map.of(
                                "V901__planted_quiet_nested.sql",
                                "DO $o$ BEGIN EXECUTE $i$ SELECT 1 -- it's DROP TABLE planted_q\n"
                                        + "$i$; EXECUTE $i$ SELECT 'DROP TABLE planted_p' $i$; END $o$;"))
                        .findings())
                .as("forms only in a nested body's comment and literal")
                .isEmpty();
        assertThat(readMigrations(Map.of(
                                "V902__planted_function.sql",
                                "CREATE FUNCTION planted_f() RETURNS void LANGUAGE sql AS $$ DROP TABLE planted_e $$;"))
                        .findings())
                .as("a function's body")
                .singleElement()
                .asString()
                .contains("drops a table");
        assertThat(readMigrations(Map.of(
                                "V903__planted_apostrophe.sql",
                                "DO $$ BEGIN -- the block's own text\n" + "DROP TABLE planted_g; END $$;"))
                        .findings())
                .as("an apostrophe inside a comment of a body")
                .singleElement()
                .asString()
                .contains("drops a table");
    }

    /**
     * Register item 159 (b): an {@code E'...'} literal with a backslash-escaped quote is one literal, so it neither
     * shows a form it holds nor hides a statement after it.
     */
    @Test
    void anEscapeStringLiteralIsReadAsOneLiteral() {
        assertThat(readMigrations(Map.of(
                                "V900__planted_escape.sql", "COMMENT ON TABLE sample IS E'it\\'s never a DROP TABLE';"))
                        .findings())
                .as("a form inside an escape string")
                .isEmpty();
        assertThat(readMigrations(Map.of(
                                "V901__planted_escape_then_drop.sql",
                                "COMMENT ON TABLE sample IS E'it\\'s';\n"
                                        + "DROP TABLE planted_x;\n"
                                        + "COMMENT ON TABLE sample IS 'x';"))
                        .findings())
                .as("a statement after an escape string")
                .singleElement()
                .asString()
                .contains("drops a table");
        assertOneFinding(
                "a lower-case e",
                "COMMENT ON TABLE sample IS e'it\\'s';\nDROP TABLE planted_y;\nCOMMENT ON TABLE sample IS 'b';",
                "drops a table");
        assertOneFinding(
                "an escaped backslash at the end of an escape string",
                "COMMENT ON TABLE sample IS e'a\\\\';\nDROP TABLE planted_w;\nCOMMENT ON TABLE sample IS 'b';",
                "drops a table");
        assertOneFinding(
                "a doubled quote and an escaped quote in one escape string",
                "COMMENT ON TABLE sample IS E'a''b\\'c';\nDROP TABLE planted_u;\nSELECT 'd';",
                "drops a table");
        // An e right after a word character starts no escape string: date'a\' is a plain literal ending at its
        // backslash, so the DROP after it is seen.
        assertOneFinding(
                "an e at the end of a word", "SELECT date'a\\'; DROP TABLE planted_v; SELECT 'b';", "drops a table");
    }

    /**
     * Register item 159's review round 1: a double-quoted identifier is read as one name, so a quote, a comment marker
     * or a dollar sign inside it starts nothing; a quoted table name is still the form "creates a table with a quoted
     * name".
     */
    @Test
    void aDoubleQuotedIdentifierIsReadAsOneName() {
        assertOneFinding("a -- inside an identifier", "ALTER TABLE \"a--b\" RENAME TO planted_c;", "renames a table");
        assertOneFinding(
                "a /* inside an identifier",
                "COMMENT ON COLUMN sample.\"x/*y\" IS 'z'; DROP TABLE planted_s; /* end */",
                "drops a table");
        assertOneFinding(
                "an apostrophe inside an identifier",
                "ALTER TABLE \"it's\" RENAME TO planted_t; COMMENT ON TABLE planted_t IS 'x';",
                "renames a table");
        assertOneFinding(
                "a dollar tag inside an identifier",
                "COMMENT ON COLUMN sample.\"a$q$b\" IS 'x $q$ y'; DROP TABLE planted_z; SELECT 'w';",
                "drops a table");
        assertOneFinding(
                "a doubled double quote inside an identifier",
                "ALTER TABLE \"a\"\"--\" RENAME TO planted_d;",
                "renames a table");
        for (String text : List.of(
                "CREATE TABLE \"planted_c\" (id uuid);",
                "CREATE TABLE IF NOT EXISTS \"it's\" (id uuid);",
                "CREATE TABLE \"planted_s\".planted_h (id uuid);")) {
            assertOneFinding(text, text, "creates a table with a quoted or schema-qualified name");
        }
    }

    /**
     * Register item 159's review round 1: a {@code --} comment ends at a carriage return as well as a line feed, as in
     * PostgreSQL.
     */
    @Test
    void aLineCommentEndsAtACarriageReturn() {
        assertOneFinding("a comment ended by a carriage return", "-- note\rDROP TABLE planted_r;", "drops a table");
        assertThat(readMigrations(Map.of("V901__planted_crlf.sql", "-- DROP TABLE planted_a\r\nSELECT 1;"))
                        .findings())
                .as("a form only in a comment ended by a carriage return and a line feed")
                .isEmpty();
    }

    /**
     * Register item 159's review round 1: PostgreSQL nests block comments and this reading ends one at its first end,
     * so a block comment holding a further {@code /*} is a finding to read by hand (it fails closed); an ordinary one
     * is quiet.
     */
    @Test
    void aNestedBlockCommentIsFlagged() {
        assertOneFinding(
                "a nested block comment",
                "/* a /* b */ it's */ DROP TABLE planted_x; SELECT 'y';",
                "holds a nested block comment");
        assertThat(readMigrations(Map.of(
                                "V901__planted_plain_comments.sql",
                                "/* an ordinary comment, it's fine; DROP TABLE named only here */ SELECT 1; /**/\n"
                                        + "/* one */ SELECT 2; /* two, after a slash: / */"))
                        .findings())
                .as("ordinary block comments")
                .isEmpty();
    }

    /** One migration of {@code text} gives exactly one finding, of {@code form}. */
    private static void assertOneFinding(String what, String text, String form) {
        assertThat(readMigrations(Map.of("V900__planted.sql", text)).findings())
                .as(what)
                .singleElement()
                .asString()
                .contains("V900__planted.sql")
                .contains(form);
    }

    /** Review round 1, finding 3: each created-table form the reading does not take is one finding, naming it. */
    @Test
    void aMigrationCreatingATableInAFormTheReadingDoesNotTakeIsFlagged() {
        Map<String, String> forms = Map.of(
                "CREATE UNLOGGED TABLE planted_a (id uuid);", "creates an unlogged or temporary table",
                "CREATE TEMPORARY TABLE planted_b (id uuid);", "creates an unlogged or temporary table",
                "CREATE TABLE \"planted_c\" (id uuid);", "creates a table with a quoted or schema-qualified name",
                "CREATE TABLE IF NOT EXISTS public.planted_d (id uuid);",
                        "creates a table with a quoted or schema-qualified name",
                "SELECT id INTO planted_e FROM sample;", "may create a table by SELECT ... INTO");

        forms.forEach((text, form) -> {
            MigrationReading reading = readMigrations(Map.of("V900__planted_form.sql", text));
            assertThat(reading.findings())
                    .as(text)
                    .singleElement()
                    .asString()
                    .contains("V900__planted_form.sql")
                    .contains(form);
            assertThat(reading.created()).as(text).doesNotContain("public");
        });
        assertThat(readMigrations(Map.of(
                                "V901__planted_plain.sql",
                                "CREATE TABLE IF NOT EXISTS planted_f (id uuid);\n"
                                        + "INSERT INTO planted_f SELECT id FROM sample;\n"
                                        + "-- the runtime role holds SELECT only, and moves nothing\n"
                                        + "-- into READ; nor does it DROP TABLE anything\n"
                                        + "/* ALTER TABLE planted_f RENAME TO planted_g; */"))
                        .findings())
                .as("a plain create, an INSERT ... SELECT, and forms named in comments only")
                .isEmpty();
    }

    /**
     * Step M4.16c, part 5: a created table in no classification is a finding, naming it. On the small maps (review
     * round 1, finding 8), which classify their three tables once each.
     */
    @Test
    void aCreatedTableClassifiedNowhereIsFlagged() {
        assertThat(classificationFindings(SMALL_CREATED, SMALL_REFUSED, SMALL_TARGETS, SMALL_NOT_PURGED_YET))
                .as("the small maps as they are")
                .isEmpty();
        Set<String> created = new TreeSet<>(SMALL_CREATED);
        created.add("planted_unclassified");

        assertThat(classificationFindings(created, SMALL_REFUSED, SMALL_TARGETS, SMALL_NOT_PURGED_YET))
                .singleElement()
                .asString()
                .contains("table planted_unclassified ")
                .contains("classified nowhere")
                .contains("KEPT_RECORDS")
                .contains("NOT_PURGED_YET");
    }

    /** Step M4.16c, part 5: a table on {@link #NOT_PURGED_YET} that is also refused is a finding, naming it. */
    @Test
    void aTableOnNotPurgedYetThatIsAlsoRefusedIsFlagged() {
        Map<String, String> notPurgedYet = new HashMap<>(SMALL_NOT_PURGED_YET);
        notPurgedYet.put("small_kept", "planted");

        assertThat(classificationFindings(SMALL_CREATED, SMALL_REFUSED, SMALL_TARGETS, notPurgedYet))
                .singleElement()
                .asString()
                .contains("table small_kept ")
                .contains("more than once (the refused tables");
    }

    /**
     * Review round 1, finding 5: a table in an entry and still on {@link #NOT_PURGED_YET} is a finding (the slip most
     * likely when a step adds its entry). On the small maps, not the real one: the real map loses its tables as their
     * entries are added, and a case built on one of them would turn red when that step is right.
     */
    @Test
    void aTableInAnEntryAndOnNotPurgedYetIsFlagged() {
        Map<String, Entry> targets = new HashMap<>(SMALL_TARGETS);
        targets.put("planted-later", new Entry("planted.LaterTarget", Kind.TARGET, Set.of("small_later"), "planted"));

        assertThat(classificationFindings(SMALL_CREATED, SMALL_REFUSED, targets, SMALL_NOT_PURGED_YET))
                .singleElement()
                .asString()
                .contains("table small_later is classified more than once (an entry of RETENTION_TARGETS,"
                        + " NOT_PURGED_YET)")
                .contains("leaves NOT_PURGED_YET in the step that adds its entry");
    }

    /** Step M4.16c, part 5: a name on {@link #NOT_PURGED_YET} that the migrations do not create is a finding. */
    @Test
    void aNameOnNotPurgedYetTheMigrationsDoNotCreateIsFlagged() {
        Map<String, String> notPurgedYet = new HashMap<>(SMALL_NOT_PURGED_YET);
        notPurgedYet.put("planted_not_created", "planted");

        assertThat(classificationFindings(SMALL_CREATED, SMALL_REFUSED, SMALL_TARGETS, notPurgedYet))
                .singleElement()
                .asString()
                .contains("NOT_PURGED_YET names planted_not_created, which the migrations do not create");
    }

    /** Review round 1, finding 6: an entry naming a table the migrations do not create is a finding. */
    @Test
    void anEntryNamingATableTheMigrationsDoNotCreateIsFlagged() {
        Map<String, Entry> targets = new HashMap<>(SMALL_TARGETS);
        targets.put(
                "planted-typo",
                new Entry("planted.TypoTarget", Kind.TARGET, Set.of("planted_entry_not_created"), "planted"));

        assertThat(classificationFindings(SMALL_CREATED, SMALL_REFUSED, targets, SMALL_NOT_PURGED_YET))
                .singleElement()
                .asString()
                .contains("planted-typo names planted_entry_not_created, which the migrations do not create");
    }

    // ==== The rule ====

    /**
     * The refused tables with {@code classB} as the class B list: the audit tables, the derived tables, the kept records
     * and every class B table (step M4.16c, part 4).
     */
    static Set<String> refusedTables(List<AppendOnlyTables.ClassB> classB) {
        return Stream.of(
                        AppendOnlyTables.CLASS_A.stream(),
                        AppendOnlyTables.NEITHER_A_NOR_B.keySet().stream(),
                        KEPT_RECORDS.stream(),
                        classB.stream().map(AppendOnlyTables.ClassB::table))
                .flatMap(tables -> tables)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** What the migrations create, and every migration form the reading does not follow (one finding each). */
    record MigrationReading(Set<String> created, List<String> findings) {}

    /** The tables the migrations create (see {@link #readMigrations}). */
    static Set<String> createdTables() {
        return readMigrations(migrationTexts()).created();
    }

    /**
     * Every {@code .sql} file of the migration folder and its subfolders (Flyway scans them all), by its path in the
     * folder, in path order.
     */
    static Map<String, String> migrationTexts() {
        Path migrations = NoAiServiceInMvpTest.moduleDirectory().resolve("src/main/resources/db/migration");
        Map<String, String> texts = new TreeMap<>();
        try (Stream<Path> files = Files.walk(migrations)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".sql"))
                    .toList()) {
                texts.put(migrations.relativize(file).toString().replace('\\', '/'), Files.readString(file));
            }
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        return texts;
    }

    /**
     * Every table a plain {@code CREATE TABLE} of {@code texts} (a migration's path to its text) names, in lower case,
     * read with {@link #CREATE_TABLE}; and a finding for every migration holding a form of
     * {@link #UNREAD_MIGRATION_FORMS}, naming the form and the migration's file only, never its text.
     */
    static MigrationReading readMigrations(Map<String, String> texts) {
        Set<String> created = new TreeSet<>();
        List<String> findings = new ArrayList<>();
        for (Map.Entry<String, String> migration : new TreeMap<>(texts).entrySet()) {
            Matcher matcher = CREATE_TABLE.matcher(migration.getValue());
            while (matcher.find()) {
                created.add(matcher.group(1).toLowerCase(Locale.ROOT));
            }
            // The forms are looked for outside SQL comments, string literals and quoted identifiers, and inside
            // dollar-quoted bodies: prose in a comment ("holds SELECT only ... into READ") is not a statement, a "--"
            // inside a literal or an identifier hides nothing, and a DO block's body runs during the migration.
            String statements = statementsOf(migration.getValue());
            UNREAD_MIGRATION_FORMS.forEach((form, pattern) -> {
                if (pattern.matcher(statements).find()) {
                    findings.add("migration " + migration.getKey() + " " + form
                            + ", which the reading of created tables does not follow" + READ_BY_HAND);
                }
            });
        }
        return new MigrationReading(created, findings);
    }

    /**
     * The statements of {@code sql} as the migration forms are looked for in them (register item 159 and its review):
     * every comment and string literal of {@link #SQL_COMMENT_OR_TEXT} becomes a space; a block comment that holds a
     * further {@code /*} becomes {@link #NESTED_BLOCK_COMMENT}, a finding to read by hand, since PostgreSQL nests block
     * comments and this reading ends one at its first end; a double-quoted identifier becomes
     * {@link #QUOTED_IDENTIFIER}, so the form "creates a table with a quoted name" still sees it, but a quote, a
     * comment marker or a dollar sign inside it starts nothing; and every dollar-quoted body is replaced by its own
     * statements, read the same way, so a body nested in a body is read too.
     */
    static String statementsOf(String sql) {
        Matcher matcher = SQL_COMMENT_OR_TEXT.matcher(sql);
        StringBuilder statements = new StringBuilder(sql.length());
        int from = 0;
        while (matcher.find()) {
            statements.append(sql, from, matcher.start());
            String block = matcher.group("block");
            String body = matcher.group("body");
            if (matcher.group("identifier") != null) {
                statements.append(QUOTED_IDENTIFIER);
            } else if (block != null && block.substring(2).contains("/*")) {
                statements.append(' ').append(NESTED_BLOCK_COMMENT).append(' ');
            } else if (body != null) {
                statements.append(' ').append(statementsOf(body)).append(' ');
            } else {
                statements.append(' ');
            }
            from = matcher.end();
        }
        return statements.append(sql, from, sql.length()).toString();
    }

    /**
     * What breaks the classification (step M4.16c, part 5): a created table in none of the three classifications (the
     * refused tables, the entries' tables, {@code notPurgedYet}); a created table in more than one; a name on
     * {@code notPurgedYet}, or in an entry's tables, that the migrations do not create.
     */
    static List<String> classificationFindings(
            Set<String> created, Set<String> refused, Map<String, Entry> targets, Map<String, String> notPurgedYet) {
        Set<String> inEntries = targets.values().stream()
                .flatMap(entry -> entry.tables().stream())
                .collect(Collectors.toSet());
        List<String> findings = new ArrayList<>();
        for (String table : new TreeSet<>(created)) {
            List<String> where = new ArrayList<>();
            if (refused.contains(table)) {
                where.add("the refused tables: KEPT_RECORDS, CLASS_A, CLASS_B or NEITHER_A_NOR_B");
            }
            if (inEntries.contains(table)) {
                where.add("an entry of RETENTION_TARGETS");
            }
            if (notPurgedYet.containsKey(table)) {
                where.add("NOT_PURGED_YET");
            }
            if (where.isEmpty()) {
                findings.add("table " + table + " is created by the migrations and classified nowhere" + CLASSIFY);
            } else if (where.size() > 1) {
                findings.add("table " + table + " is classified more than once (" + String.join(", ", where) + ")"
                        + LEAVE_NOT_PURGED_YET + CLASSIFY);
            }
        }
        for (String table : new TreeSet<>(notPurgedYet.keySet())) {
            if (!created.contains(table)) {
                findings.add("NOT_PURGED_YET names " + table + ", which the migrations do not create" + CLASSIFY);
            }
        }
        for (Map.Entry<String, Entry> listed : new TreeMap<>(targets).entrySet()) {
            for (String table : new TreeSet<>(listed.getValue().tables())) {
                if (!created.contains(table)) {
                    findings.add(
                            listed.getKey() + " names " + table + ", which the migrations do not create" + CLASSIFY);
                }
            }
        }
        return findings;
    }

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
                    // One such finding per text: the rest of a text read this far is not to be trusted either.
                    findings.add(className
                            + (truncatesInCascade(text, start.start())
                                    ? " holds a TRUNCATE ... CASCADE, which also empties every table that refers to"
                                            + " its tables: "
                                    : text.regionMatches(true, start.start(), "cascade", 0, "cascade".length())
                                            ? " holds a CASCADE, which can also empty or delete from every table that"
                                                    + " refers to the ones named: "
                                            : " holds a deletion text the rule cannot read in full: ")
                            + text.strip());
                    break;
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
        // Step M4.16c, part 1: a recipe's tables are known only at run time, so any deletion words in it are a finding.
        for (String recipe : new TreeSet<>(joinRecipes(className))) {
            if (DELETION_START.matcher(recipe).find()) {
                findings.add(
                        className + " holds a deletion text joined at run time, which the rule cannot read in full: "
                                + recipe.replace(RECIPE_ARGUMENT, "<run-time part>")
                                        .replace(RECIPE_CONSTANT, "<constant>")
                                        .strip());
            }
        }
        return findings;
    }

    /**
     * The tables (schema or null, then name, unquoted and in lower case) of the deletion text starting at {@code from},
     * or empty when it cannot be read to the end of its table names; always empty for a {@code merge}, a {@code drop}
     * and a {@code TRUNCATE ... CASCADE}.
     */
    private static Optional<List<String[]>> tablesAt(String text, int from) {
        boolean truncate = text.regionMatches(true, from, "truncate", 0, "truncate".length());
        if (!truncate && !text.regionMatches(true, from, "delete", 0, "delete".length())) {
            return Optional.empty();
        }
        if (truncatesInCascade(text, from)) {
            return Optional.empty();
        }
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

    /** Whether the deletion text starting at {@code from} is a {@code TRUNCATE} list followed by {@code CASCADE}. */
    private static boolean truncatesInCascade(String text, int from) {
        return TRUNCATE_CASCADE.matcher(text).region(from, text.length()).lookingAt();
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

    /**
     * The text bootstrap arguments of every {@code invokedynamic} of the class's methods (step M4.16c, part 1): for a
     * string joined at run time, its recipe, with a placeholder for each run-time part, and any constant passed beside
     * it. {@link #constantName}'s own visitor of these instructions serves the {@code name()} check only.
     */
    private static Set<String> joinRecipes(String className) {
        Set<String> recipes = new HashSet<>();
        read(className, new ClassVisitor(SpringAsmInfo.ASM_VERSION) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(SpringAsmInfo.ASM_VERSION) {
                    @Override
                    public void visitInvokeDynamicInsn(
                            String name,
                            String descriptor,
                            org.springframework.asm.Handle bootstrap,
                            Object... arguments) {
                        for (Object argument : arguments) {
                            if (argument instanceof String text) {
                                recipes.add(text);
                            }
                        }
                    }
                };
            }
        });
        return recipes;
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

    /** A target whose deletion text is joined at run time from constant parts and a table name that is not a constant. */
    static final class JoinedTarget implements RetentionTarget {

        static final String NAME = "planted-joined";

        /** Set in the constructor, so the compiler cannot fold the joining below into one constant. */
        private final String table;

        JoinedTarget(String table) {
            this.table = table;
        }

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            String purge = "DELETE FROM " + table + " WHERE created_at < :cutoff";
            return purge.length();
        }
    }

    /** A target whose text deletes through a {@code MERGE}, with no {@code delete from} or {@code truncate}. */
    static final class MergeTarget implements RetentionTarget {

        /** Not {@code planted-merge}: that word, in a name too, starts a deletion text to read. */
        static final String NAME = "planted-matched";

        static final String PURGE = "MERGE INTO sample AS s USING job AS j ON s.id = j.id WHEN MATCHED THEN DELETE";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target whose deletion text names its table as a constant and joins only a value of its WHERE at run time. */
    static final class JoinedValueTarget implements RetentionTarget {

        static final String NAME = "planted-joined-value";

        /** Set in the constructor, so the compiler cannot fold the joining below into one constant. */
        private final String status;

        JoinedValueTarget(String status) {
            this.status = status;
        }

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            String purge = "DELETE FROM job WHERE status = '" + status + "'";
            return purge.length();
        }
    }

    /** A target whose deletion text has a comment between {@code DELETE} and {@code FROM}. */
    static final class CommentedDeleteTarget implements RetentionTarget {

        static final String NAME = "planted-commented";

        static final String PURGE = "DELETE /* planted */ FROM sample WHERE received_at < :cutoff";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target whose {@code TRUNCATE} names an allowed table and cascades to the tables that refer to it. */
    static final class CascadingTarget implements RetentionTarget {

        static final String NAME = "planted-cascading";

        static final String PURGE = "TRUNCATE TABLE job RESTART IDENTITY CASCADE";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target whose {@code TRUNCATE} has a comment between its list and its {@code CASCADE}. */
    static final class CommentedCascadeTarget implements RetentionTarget {

        static final String NAME = "planted-commented-list";

        static final String PURGE = "TRUNCATE job /* all of it */ CASCADE";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** The same in a text block, with a {@code --} line between the list and the {@code CASCADE}. */
    static final class TextBlockCascadeTarget implements RetentionTarget {

        static final String NAME = "planted-text-block";

        static final String PURGE = """
                TRUNCATE job
                -- clear fully
                CASCADE
                """;

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target whose text drops a kept table. */
    static final class DropTarget implements RetentionTarget {

        /** Not a name holding the word itself: that word, in a name too, starts a deletion text to read. */
        static final String NAME = "planted-removal";

        static final String PURGE = "DROP TABLE sample";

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
