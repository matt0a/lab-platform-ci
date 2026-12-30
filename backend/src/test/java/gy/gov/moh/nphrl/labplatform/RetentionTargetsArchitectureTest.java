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
import java.math.BigInteger;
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
import java.util.Objects;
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
 *       stops after {@code FROM}, a comment between {@code DELETE} and {@code FROM} or between two tables of a
 *       {@code TRUNCATE} list, an HQL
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
 * all), in the raw text and again with comments and literals left out: a plain {@code CREATE TABLE name} inside a
 * comment, a literal or a body that never runs counts as created too (it fails closed: the name must be classified), and
 * a comment between {@code CREATE}, {@code TABLE} and the name hides no table.
 * The reading does not follow a rename, so a migration that renames a table ({@code ALTER TABLE ... RENAME TO}) is a
 * finding of its own, as is one that drops a table in any form but the one read below ({@code DROP TABLE}), and one
 * that creates a table in a form the reading does not take (unlogged or temporary, a quoted or schema-qualified name, a
 * name not made of the letters a to z, digits and underscores alone up to white space or a parenthesis,
 * {@code SELECT ... INTO}, a foreign table, an imported foreign schema, a materialized view), and one that creates a
 * partitioned table or a partition, or attaches one, or makes a table inherit from another: each stays red until the
 * reading is taught that form, so a renamed or dropped table cannot leave a stale name behind unseen; so is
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
 * <p><b>One form of drop is read, and only through a reviewed map</b> (main-application plan, Erratum 1 to section 5f,
 * Y19: step M7.6b). A plain {@code DROP TABLE name;} (one unquoted, unqualified name; no {@code IF EXISTS}, no
 * {@code CASCADE}, nothing else before the semicolon) that stands at a migration's top level (it is looked for in the
 * migration's text with every dollar-quoted body blanked, so a drop inside a {@code DO} block or a function body is
 * never it), in a migration whose version is higher than that of a migration whose {@code CREATE TABLE} created the
 * name, is accepted only when the name is on {@link #DROPPED_TABLES}; whether the name is refused today is not asked,
 * so a kept table cannot be dropped by first taking it off {@code KEPT_RECORDS}. A version is parsed from the file's
 * name ({@code V<version>__<description>.sql}) and compared as numbers, part by part, never by the files' path order
 * (in which {@code V100__} comes before {@code V33__}); a drop in a file whose name gives no version is a finding. An
 * accepted drop takes the name out of the created tables, and a name leaves them only through it, never through the
 * map: an entry with no such drop of its table behind it is a finding. Every other drop stays the finding "drops a
 * table", and {@code DROP SCHEMA} and {@code DROP OWNED} stay findings. An entry is one of two kinds: moved (the tables
 * that now hold the rows, each still refused, and the proofs that every row reached them) or never kept (why the table
 * never held records that must be kept; a name on a refused list cannot be one). A dropped name stands on no refused
 * list and not on {@code NOT_PURGED_YET}, and a refused name that the migrations do not create and the map does not
 * hold is a finding. No migration of the tree drops a table before the old letters table's removal (stage 7's step
 * M7.7b), which gives the map its first entry.
 *
 * <p><b>What a statement on a parent does to its descendants, partitions and children by inheritance, is not
 * followed.</b> PostgreSQL drops every partition with its parent, without {@code CASCADE} and without a word, while an
 * accepted drop takes only the table it names out of the created tables; so a kept partition would go with a mapped
 * parent and still count as created (Codex's review of unit M7-U2b, 29 Dec 2026). And a {@code DELETE FROM} of a parent
 * without {@code ONLY}, in a purge's text as in a migration, deletes the rows of its partitions and of its children too,
 * while this class reads the parent's name alone: a plain {@code DROP TABLE} of a parent by inheritance is refused, but
 * its delete is not (both run on PostgreSQL 17.12, 29 Dec 2026). That is why {@code CREATE TABLE ... PARTITION BY},
 * {@code CREATE TABLE ... PARTITION OF}, {@code ALTER TABLE ... ATTACH PARTITION}, {@code CREATE TABLE ... INHERITS} and
 * {@code ALTER TABLE ... INHERIT}, {@code NO INHERIT} too, are findings, until the reading accounts for descendants. The
 * last is read closed: any {@code ALTER TABLE} with the word {@code INHERIT} outside quotes is one, so a table named
 * {@code no} hides nothing (Codex, 30 Dec 2026), and an {@code ALTER TABLE} that names a column {@code inherit}, or adds a
 * constraint with {@code NO INHERIT}, is a false red to read by hand; a column named {@code no} is none.
 *
 * <p><b>The map's checks and tripwires</b> (Erratum 1 to section 5f, Y19: step M7.6c). Each entry is tied to its one
 * drop: the drop accepted for a mapped name must stand in the migration the entry names, and that description must be of
 * one migration of the folder only, so an entry accepts that drop and no other. Each proof of a moved entry is a class
 * literal (it fails to compile once the class is gone) or a migration's description, which must name a migration of the
 * folder. {@link #PINNED_KEPT_COUNT} pins the number of
 * distinct names on {@code KEPT_RECORDS}, {@code CLASS_A} and {@code CLASS_B} together, plus the moved entries, so a
 * kept name taken off a list without a moved entry shows as a lower count; {@code NEITHER_A_NOR_B} is left out, since a
 * derived table may honestly be dropped as never kept. A never-kept entry is a finding when the table's creating
 * statement (its {@code CREATE TABLE}, as the reading of created tables takes it) has an {@code is_synthetic} column, a
 * {@code department_id} column, or a {@code REFERENCES} to {@code patient}, {@code sample}, {@code result},
 * {@code result_isolate} or {@code audit_event}: patient-level and department-owned tables are never "never kept".
 * <b>A never-kept entry for a table that was ever kept is review's to refuse.</b> The review duty, for every unit of
 * every stage: any change that removes a name from {@code KEPT_RECORDS}, {@code CLASS_A}, {@code CLASS_B} or
 * {@code NEITHER_A_NOR_B}, lowers {@code PINNED_KEPT_COUNT}, or adds an entry to {@code DROPPED_TABLES} is named in
 * that unit's privacy brief, and the privacy reviewer confirms in words that a moved table's rows reached its
 * successors, or that a never-kept table never held records. What still rests on review after these checks: whether a
 * moved table's rows really reached its successors (the proofs are checked to exist, not to be right); whether a
 * lowered count is right; whether one kept name was swapped for another (one leaves with a never-kept drop while a new
 * kept table comes in: the count stays the same); a never-kept entry for a table whose creating statement has none of
 * the three marks, a column added later by an {@code ALTER TABLE} included (only the creating statement is read); and
 * {@code NEITHER_A_NOR_B}, which the count leaves out on purpose. This class reads the migrations' text and today's
 * lists; it cannot know what a table held before, and it does not read the repository's history.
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
 *   <li>in the migrations: rows removed and columns dropped. {@code DELETE FROM}, {@code TRUNCATE}, {@code MERGE},
 *       {@code ALTER TABLE ... DROP COLUMN} and {@code DETACH PARTITION} are not read there (only in the purges' own
 *       texts), so a migration can empty a kept table or drop its columns and this class stays green: review of the
 *       migration holds it (register item 205). Two migrations delete rows today, both reviewed: the one that makes the
 *       Admin read-only takes rows out of {@code role_permission}, and the one that makes the audit log append-only
 *       defines the purge function that deletes audit rows;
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

    /** How a dropped table's rows are accounted for (Erratum 1 to section 5f, Y19, step M7.6b). */
    enum DropKind {
        /** Its rows moved to other tables, each still refused; the entry names them and the proofs that they did. */
        MOVED,
        /** It never held records that must be kept (a scratch or purgeable table); the entry says why. */
        NEVER_KEPT
    }

    /**
     * What shows that a moved table's rows reached their successors: a class (a test, say), named by its class literal,
     * so that the entry fails to compile once the class is gone; or a migration (a check that refuses to run while a
     * row is missing), named by its description.
     */
    sealed interface Proof permits ClassProof, MigrationProof {}

    /** A proof that is a class, by its literal. */
    record ClassProof(Class<?> type) implements Proof {

        ClassProof {
            Objects.requireNonNull(type, "type");
        }
    }

    /** A proof that is a migration, by its description: the part of its file name after {@code V<version>__}. */
    record MigrationProof(String description) implements Proof {

        MigrationProof {
            Objects.requireNonNull(description, "description");
        }
    }

    /**
     * One reviewed drop (step M7.6b): the description of the migration that drops the table, the entry's kind, and for
     * a moved table its successors and proofs, for a table never kept the reason. Built through {@link #moved} or
     * {@link #neverKept}, each of which refuses an entry with nothing to review.
     */
    record Dropped(String migration, DropKind kind, Set<String> successors, List<Proof> proofs, String reason) {

        Dropped {
            Objects.requireNonNull(migration, "migration");
            Objects.requireNonNull(kind, "kind");
            successors = Set.copyOf(successors);
            proofs = List.copyOf(proofs);
            Objects.requireNonNull(reason, "reason");
        }

        /** A table whose rows moved to {@code successors}, as {@code proofs} show; dropped by {@code migration}. */
        static Dropped moved(String migration, Set<String> successors, Proof... proofs) {
            if (successors.isEmpty() || proofs.length == 0) {
                throw new IllegalArgumentException("a moved table names its successors and at least one proof");
            }
            return new Dropped(migration, DropKind.MOVED, successors, List.of(proofs), "");
        }

        /** A table that never held records that must be kept, for {@code reason}; dropped by {@code migration}. */
        static Dropped neverKept(String migration, String reason) {
            if (reason.isBlank()) {
                throw new IllegalArgumentException("a table never kept says why");
            }
            return new Dropped(migration, DropKind.NEVER_KEPT, Set.of(), List.of(), reason);
        }
    }

    /**
     * Every table a migration drops, by name, with its reviewed entry (Erratum 1 to section 5f, Y19, step M7.6b; see
     * the class note): not "after move", since an entry is of either {@link DropKind}. Empty until step M7.7b gives it
     * its one entry, the old letters table's.
     */
    static final Map<String, Dropped> DROPPED_TABLES = Map.of();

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

    /**
     * What may stand between two words of a deletion text and mean nothing: white space, a {@code --} comment to the end
     * of its line, or a block comment. A block comment that holds a further {@code /*} is not taken (PostgreSQL nests
     * them), so a text with one after a list is a text the rule cannot read.
     */
    private static final String BLANK = "(?:\\s|--[^\\r\\n]*+|/\\*(?s:(?!/\\*|\\*/).)*+\\*/)*+";

    /**
     * A table: an optional schema and its name; never followed by a further dot (a third part, or a run-time part), a
     * comment before that dot included, nor by a block comment that holds a further one, behind which a dot could stand
     * (Codex's re-check of units M4-C1c and M4-C1d, 28 Dec 2026).
     */
    private static final String TABLE = "(?:" + NAME + "\\s*+\\.\\s*+)?" + NAME + "(?!" + BLANK + "(?:\\.|/\\*))";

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

    /**
     * {@code DELETE FROM} and its one table, read from where {@link #DELETION_START} found it. A name directly followed
     * by a character outside ASCII, which PostgreSQL takes as part of the name, is not read short: the text is one the
     * rule cannot read (review of unit M7-U2b, round 1).
     */
    private static final Pattern DELETE_FROM =
            Pattern.compile("(?i)delete\\s+from\\s+(" + LIST_ITEM + ")(?![^\\x00-\\x7F])");

    /**
     * {@code TRUNCATE} and every table of its list. After the list, comments passed over, only what may follow a whole
     * list is taken: the end of the text or of the statement, an identity clause, {@code CASCADE} or {@code RESTRICT}.
     * Anything else (a comma, a {@code *}, a dot, a further word) means a table it could not read, so a comment between
     * two tables of a list never ends the list early (Codex's re-check of units M4-C1c and M4-C1d, 28 Dec 2026).
     */
    private static final Pattern TRUNCATE = Pattern.compile("(?i)truncate(?:\\s+table)?\\s+(" + LIST_ITEM
            + "(?:\\s*,\\s*" + LIST_ITEM + ")*+)(?=" + BLANK + "(?:\\z|;|(?:restart|continue|cascade|restrict)\\b))");

    /** A {@code TRUNCATE} list followed by {@code CASCADE}, with or without an identity clause before it. */
    private static final Pattern TRUNCATE_CASCADE =
            Pattern.compile(TRUNCATE.pattern() + "\\s*+(?:(?:restart|continue)\\s+identity\\s*+)?cascade\\b");

    /** One table of a read list. */
    private static final Pattern LISTED_TABLE = Pattern.compile("(?i)(?:only\\s+)?(" + TABLE + ")");

    /** A read table, split into its schema (or none) and its name. */
    private static final Pattern QUALIFIED =
            Pattern.compile("(?i)(?:(?<schema>" + NAME + ")\\s*\\.\\s*)?(?<name>" + NAME + ")");

    /**
     * A plain {@code CREATE TABLE} and its name; a name followed by a dot (a schema) is not taken for a table, nor is
     * the {@code IF} of an {@code IF NOT EXISTS} with a comment in it or after it in the raw text (the reading without
     * comments takes the name behind it). The whole name is
     * read or none: after it stands white space or the parenthesis of the column list, so a name with a {@code $}, a
     * letter outside a to z or a placeholder is never read short as another table's (review of unit M7-U2b, round 1);
     * such a create is the form "creates a table whose whole name this reading does not take".
     */
    private static final Pattern CREATE_TABLE = Pattern.compile("(?i)\\bcreate\\s+table\\s+"
            + "(?:if\\s+not\\s+exists\\s+)?(?!if\\s+not\\b|if\\s*(?:/\\*|--))([a-z_][a-z0-9_]*+)(?=[\\s(])(?!\\s*\\.)");

    /**
     * The one form of drop the reading accepts (Erratum 1 to section 5f, Y19, step M7.6b): {@code DROP TABLE name;}
     * with one unquoted, unqualified name and nothing between it and the semicolon (no {@code IF EXISTS}, no
     * {@code CASCADE}, no second name, no schema), looked for in a migration's top-level text only
     * ({@link #topLevelOf}).
     */
    private static final Pattern PLAIN_DROP = Pattern.compile("(?i)\\bdrop\\s++table\\s++([a-z_][a-z0-9_]*+)\\s*+;");

    /** The form of {@link #UNREAD_MIGRATION_FORMS} that accepted plain drops answer (step M7.6b). */
    private static final String DROPS_A_TABLE = "drops a table (DROP TABLE)";

    /** The form of {@link #UNREAD_MIGRATION_FORMS} for a table with partitions, or one that is a partition. */
    private static final String CREATES_A_PARTITION =
            "creates a partitioned table or a partition (CREATE TABLE ... PARTITION BY, PARTITION OF)";

    /** The form of {@link #UNREAD_MIGRATION_FORMS} for a table made a partition of another. */
    private static final String ATTACHES_A_PARTITION = "attaches a partition (ALTER TABLE ... ATTACH PARTITION)";

    /** The form of {@link #UNREAD_MIGRATION_FORMS} for a table created as another's child. */
    private static final String CREATES_A_CHILD =
            "creates a table that inherits from another (CREATE TABLE ... INHERITS), which a delete, truncate or drop of"
                    + " the parent reaches unseen";

    /** The form of {@link #UNREAD_MIGRATION_FORMS} for a table made another's child later, or no longer. */
    private static final String CHANGES_A_CHILD =
            "makes or unmakes a table's inheritance (ALTER TABLE ... INHERIT, NO INHERIT), which changes what a delete,"
                    + " truncate or drop of the parent reaches";

    /**
     * A versioned migration's file name as Flyway reads it, {@code V<version>__<description>.sql}, the version's parts
     * split by {@code .} or {@code _} (step M7.6b). A repeatable {@code R__} file, or any other name, gives no version.
     */
    private static final Pattern VERSIONED_MIGRATION = Pattern.compile("V(\\d+(?:[._]\\d+)*)__(.+)\\.sql");

    /** How a finding about {@link #DROPPED_TABLES} says what to do. */
    private static final String REVIEW_THE_MAP = " (a table is dropped only by a plain DROP TABLE at a migration's top"
            + " level, with its reviewed entry on DROPPED_TABLES naming that migration; plan, Erratum 1 to section 5f,"
            + " Y19)";

    /**
     * What makes a table patient-level or department-owned, as its creating statement shows it (step M7.6c): such a
     * table is never "never kept". Read in the statement's raw text, comments and literals included (fail closed), and
     * again with comments and literals left out.
     */
    private static final Map<String, Pattern> KEPT_MARKS = keptMarks();

    private static Map<String, Pattern> keptMarks() {
        Map<String, Pattern> marks = new LinkedHashMap<>();
        marks.put("an is_synthetic column", Pattern.compile("(?i)\\bis_synthetic\\b"));
        marks.put("a department_id column", Pattern.compile("(?i)\\bdepartment_id\\b"));
        marks.put(
                "a REFERENCES to patient, sample, result, result_isolate or audit_event",
                Pattern.compile("(?i)\\breferences\\s++(?:public\\s*+\\.\\s*+)?\"?"
                        + "(?:patient|sample|result|result_isolate|audit_event)\"?(?![a-z0-9_$])"));
        return Collections.unmodifiableMap(marks);
    }

    /**
     * The pinned count of kept names (step M7.6c): the distinct names on {@link #KEPT_RECORDS},
     * {@link AppendOnlyTables#CLASS_A} and {@link AppendOnlyTables#CLASS_B} together, plus the moved entries of
     * {@link #DROPPED_TABLES} ({@link #keptCount}). Counted at this step's base, never guessed: {@code KEPT_RECORDS}
     * holds 41 names; {@code CLASS_A} adds {@code audit_event} and {@code audit_read_action}; {@code CLASS_B}'s two
     * tables ({@code reference_release}, {@code import_write}) are on {@code KEPT_RECORDS} already; the map holds no
     * entry: 43. Raised by every step that adds a kept table, as {@code EarlyCaseSeedIT}'s total is, and recomputed by
     * whichever of two units that each add one merges second. A table that joins {@code CLASS_B} stays on
     * {@code KEPT_RECORDS}, so the count does not change for it; a kept table dropped as moved leaves
     * {@code KEPT_RECORDS} and its moved entry comes in, so the count stays. {@code NEITHER_A_NOR_B} is left out on
     * purpose: a derived table may honestly be dropped as never kept. Lowering this number is a visible edit that the
     * review duty of the class note names.
     */
    private static final int PINNED_KEPT_COUNT = 43;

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
        // A migration whose every DROP TABLE is an accepted plain drop has no finding of this form (step M7.6b).
        forms.put(DROPS_A_TABLE, Pattern.compile("(?i)\\bdrop\\s+table\\b"));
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
        // The three forms after it (review of unit M7-U2b, round 1): a foreign table and a materialized view hold or
        // show
        // rows too, and the reading of created tables takes neither.
        forms.put(
                "creates a table whose whole name this reading does not take",
                Pattern.compile("(?i)\\bcreate\\s+table\\s++(?:if\\s+not\\s+exists\\s+)?+"
                        + "(?!\"|[a-z_][a-z0-9_]*+(?:\\s*\\.|[\\s(]))"));
        forms.put("creates a foreign table", Pattern.compile("(?i)\\bcreate\\s+foreign\\s+table\\b"));
        forms.put("imports a foreign schema", Pattern.compile("(?i)\\bimport\\s+foreign\\s+schema\\b"));
        forms.put("creates a materialized view", Pattern.compile("(?i)\\bcreate\\s+materialized\\s+view\\b"));
        // PostgreSQL drops a table's partitions with it, and an accepted drop takes only the table it names out of the
        // created tables (Codex's review of unit M7-U2b, 29 Dec 2026).
        forms.put(CREATES_A_PARTITION, Pattern.compile("(?i)\\bcreate\\s+table\\b[^;]*?\\bpartition\\s+(?:by|of)\\b"));
        forms.put(ATTACHES_A_PARTITION, Pattern.compile("(?i)\\balter\\s+table\\b[^;]*?\\battach\\s+partition\\b"));
        // A child by INHERITS keeps its rows out of its parent's own, but a DELETE, a TRUNCATE or a DROP ... CASCADE of
        // the parent reaches them. The clause follows the column list, so a column named inherits is none. In an ALTER
        // TABLE the word INHERIT is enough: a NO before it may be the table's own name (Codex, 30 Dec 2026).
        forms.put(CREATES_A_CHILD, Pattern.compile("(?i)\\bcreate\\s+table\\b[^;]*?\\)\\s*inherits\\s*\\("));
        forms.put(CHANGES_A_CHILD, Pattern.compile("(?i)\\balter\\s+table\\b[^;]*?\\binherit\\b"));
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
        // Step M7.6b: with the reviewed drops, and the names their accepted drops took out of the created tables.
        assertThat(classificationFindings(
                        created,
                        REFUSED_TABLES,
                        RETENTION_TARGETS,
                        NOT_PURGED_YET,
                        DROPPED_TABLES.keySet(),
                        reading.dropped()))
                .isEmpty();
        // Step M7.6c: a name taken off KEPT_RECORDS, CLASS_A or CLASS_B without a moved entry lowers the count.
        assertThat(keptCount(KEPT_RECORDS, AppendOnlyTables.CLASS_A, AppendOnlyTables.CLASS_B, DROPPED_TABLES))
                .as("the kept names and the moved entries (PINNED_KEPT_COUNT; review the change that alters it)")
                .isEqualTo(PINNED_KEPT_COUNT);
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

    /**
     * Codex's re-check of units M4-C1c and M4-C1d (28 Dec 2026): a comment before the comma of a {@code TRUNCATE} list
     * ends nothing, so a kept table after it is never passed over. Each text is a finding that shows the kept table: a
     * block comment, a {@code --} comment and a nested block comment before the comma, and a comment before a comma
     * further on; and a comment, nested or not, before a dot, which makes a schema of the name just read.
     */
    @Test
    void aCommentInATruncateListHidesNoTableAfterIt() {
        for (Class<?> type : List.of(
                BlockCommentListTarget.class,
                LineCommentListTarget.class,
                NestedCommentListTarget.class,
                LaterCommentListTarget.class,
                CommentedSchemaTarget.class,
                NestedCommentSchemaTarget.class)) {
            JavaClasses planted = new ClassFileImporter().importClasses(type);
            Map<String, Entry> map = Map.of(
                    COMMENTED_LIST_NAME,
                    new Entry(type.getName(), Kind.TARGET, Set.of("job", "projection_ack"), "planted"));

            assertThat(findings(planted, map))
                    .as(type.getSimpleName())
                    .singleElement()
                    .asString()
                    .contains("cannot read in full")
                    .contains("result_component");
        }
    }

    /**
     * Review of unit M7-U2b, round 1: the other positions the reading of a list rests on. A comment after the comma,
     * after {@code ONLY} and after a schema's dot leaves a word the rule cannot take for the table behind it, so each
     * text is one it cannot read, and shows the kept table.
     */
    @Test
    void aCommentAfterACommaAnOnlyOrADotHidesNoTable() {
        for (Class<?> type :
                List.of(CommentAfterCommaTarget.class, CommentAfterOnlyTarget.class, CommentAfterDotTarget.class)) {
            JavaClasses planted = new ClassFileImporter().importClasses(type);
            Map<String, Entry> map =
                    Map.of(COMMENTED_LIST_NAME, new Entry(type.getName(), Kind.TARGET, Set.of("job"), "planted"));

            assertThat(findings(planted, map))
                    .as(type.getSimpleName())
                    .singleElement()
                    .asString()
                    .contains("cannot read in full")
                    .contains("result_component");
        }
    }

    /**
     * Review of unit M7-U2b, round 1: a comment inside {@code RESTART IDENTITY} does not hide the {@code CASCADE} after
     * it. The list itself is whole (one allowed table), and {@code CASCADE} is found by its own word.
     */
    @Test
    void aCommentInsideAnIdentityClauseHidesNoCascade() {
        JavaClasses planted = new ClassFileImporter().importClasses(CommentInIdentityClauseTarget.class);
        String type = CommentInIdentityClauseTarget.class.getName();

        assertThat(findings(
                        planted, Map.of(COMMENTED_LIST_NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"))))
                .singleElement()
                .asString()
                .contains(type)
                .contains("holds a CASCADE");
    }

    /**
     * The positive control of the case above: an ordinary list is still read table by table, with the comments and the
     * identity clause that may follow a whole list; one table missing from the entry is the one finding.
     */
    @Test
    void anOrdinaryTruncateListWithACommentAfterItIsReadInFull() {
        JavaClasses planted = new ClassFileImporter().importClasses(CommentAfterListTarget.class);
        String type = CommentAfterListTarget.class.getName();

        assertThat(findings(
                        planted,
                        Map.of(
                                COMMENTED_LIST_NAME,
                                new Entry(type, Kind.TARGET, Set.of("job", "projection_ack"), "planted"))))
                .as("both tables in the set")
                .isEmpty();
        assertThat(findings(
                        planted, Map.of(COMMENTED_LIST_NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"))))
                .singleElement()
                .asString()
                .contains("deletes from projection_ack, not its entry's table job");
    }

    /** Review of unit M7-U2b, round 1: {@code DELETE FROM} reads no table's name short at a letter outside ASCII. */
    @Test
    void aDeleteFromANameWithALetterOutsideAsciiIsNotReadShort() {
        JavaClasses planted = new ClassFileImporter().importClasses(LongerNameTarget.class);
        String type = LongerNameTarget.class.getName();

        assertThat(findings(
                        planted, Map.of(LongerNameTarget.NAME, new Entry(type, Kind.TARGET, Set.of("job"), "planted"))))
                .singleElement()
                .asString()
                .contains(type)
                .contains("cannot read in full");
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

    /**
     * Review of unit M7-U2b, round 1: a created table's name is read whole or not at all. Each text is one finding and
     * creates nothing, so a new table never passes as the classified one its name begins with ({@code sample}).
     */
    @Test
    void aCreateTableWhoseNameIsNotReadWholeIsFlagged() {
        for (String text : List.of(
                "CREATE TABLE sample$old (id uuid);",
                "CREATE TABLE sample\u00e9 (id uuid);",
                "CREATE TABLE \u00e9chantillon (id uuid);",
                "CREATE TABLE IF NOT EXISTS sample$old (id uuid);",
                "CREATE TABLE ${flyway:defaultSchema}.sample (id uuid);")) {
            MigrationReading reading = readMigrations(Map.of("V903__planted_name.sql", text), Set.of(), Map.of());

            assertThat(reading.findings())
                    .as(text)
                    .singleElement()
                    .asString()
                    .contains("V903__planted_name.sql")
                    .contains("creates a table whose whole name this reading does not take");
            assertThat(reading.created()).as(text).isEmpty();
        }
    }

    /** Review of unit M7-U2b, round 1: a foreign table is a form the reading does not take. */
    @Test
    void aMigrationCreatingAForeignTableIsFlagged() {
        assertOneFinding(
                "a foreign table",
                "CREATE FOREIGN TABLE planted_far (id uuid) SERVER planted_server;",
                "creates a foreign table");
    }

    /** The same for an imported foreign schema, which creates a foreign table for every table it finds. */
    @Test
    void aMigrationImportingAForeignSchemaIsFlagged() {
        assertOneFinding(
                "a foreign schema",
                "IMPORT FOREIGN SCHEMA planted FROM SERVER planted_server INTO public;",
                "imports a foreign schema");
    }

    /** The same for a materialized view, which stores a copy of the rows it selects. */
    @Test
    void aMigrationCreatingAMaterializedViewIsFlagged() {
        assertOneFinding(
                "a materialized view",
                "CREATE MATERIALIZED VIEW planted_copy AS SELECT id FROM sample;",
                "creates a materialized view");
    }

    /**
     * Codex's review of unit M7-U2b (29 Dec 2026): a table with partitions, a partition, and a table made one later are
     * forms the reading does not follow, since a drop of the parent takes its partitions with it.
     */
    @Test
    void aMigrationCreatingOrAttachingAPartitionIsFlagged() {
        assertOneFinding(
                "a partitioned table",
                "CREATE TABLE planted_whole (id uuid, taken_on date) PARTITION BY RANGE (taken_on);",
                CREATES_A_PARTITION);
        assertOneFinding(
                "a partition", "CREATE TABLE planted_part PARTITION OF planted_whole DEFAULT;", CREATES_A_PARTITION);
        assertOneFinding(
                "a table made a partition",
                "ALTER TABLE ONLY planted_whole ATTACH /* x */ PARTITION planted_part DEFAULT;",
                ATTACHES_A_PARTITION);
        assertThat(readMigrations(Map.of(
                                "V901__planted_window.sql",
                                "CREATE TABLE planted_plain (id uuid);\n"
                                        + "SELECT row_number() OVER (PARTITION BY id) FROM planted_plain;"))
                        .findings())
                .as("the PARTITION BY of a window")
                .isEmpty();
    }

    /**
     * After Codex's review of unit M7-U2b (29 and 30 Dec 2026): a table that inherits from another, from its creation or
     * later, and one that no longer does, are forms the reading does not follow, since a delete of the parent takes the
     * child's rows. A table named {@code no}, which PostgreSQL allows, hides nothing. A column named {@code inherits} and
     * the words in a comment are none.
     */
    @Test
    void aMigrationChangingATablesInheritanceIsFlagged() {
        assertOneFinding(
                "a child from its creation",
                "CREATE TABLE planted_child (note text) INHERITS (planted_parent);",
                CREATES_A_CHILD);
        for (String text : List.of(
                "ALTER TABLE planted_child INHERIT /* x */ planted_parent;",
                "ALTER TABLE no INHERIT planted_parent;",
                "ALTER TABLE public.no INHERIT planted_parent;",
                "ALTER TABLE ONLY no INHERIT planted_parent;",
                "ALTER TABLE no /* x */ INHERIT planted_parent;",
                "DO $$ BEGIN ALTER TABLE no INHERIT planted_parent; END $$;",
                "ALTER TABLE planted_child NO INHERIT planted_parent;")) {
            assertOneFinding(text, text, CHANGES_A_CHILD);
        }
        assertThat(readMigrations(Map.of(
                                "V901__planted_no_child.sql",
                                "CREATE TABLE planted_plain (id uuid, inherits text); -- () INHERITS (planted_parent)\n"
                                        + "ALTER TABLE planted_plain /* INHERIT planted_parent */ ADD COLUMN no text;"))
                        .findings())
                .as("a column named inherits, the words in comments, and a column named no")
                .isEmpty();
    }

    /**
     * Codex's re-check of units M4-C1c and M4-C1d (28 Dec 2026): a comment between {@code CREATE}, {@code TABLE} and the
     * name hides nothing: the table is created, so it must be classified, and here it is classified nowhere.
     */
    @Test
    void aCreateTableWithACommentBetweenItsWordsIsRead() {
        for (String text : List.of(
                "CREATE TABLE /* explanation */ retained_record (id uuid PRIMARY KEY);",
                "CREATE /* explanation */ TABLE retained_record (id uuid PRIMARY KEY);",
                "CREATE TABLE -- explanation\n retained_record (id uuid PRIMARY KEY);",
                "CREATE TABLE IF NOT EXISTS /* explanation */ retained_record (id uuid PRIMARY KEY);",
                "CREATE TABLE IF /* explanation */ NOT EXISTS retained_record (id uuid PRIMARY KEY);",
                "CREATE TABLE IF NOT /* explanation */ EXISTS retained_record (id uuid PRIMARY KEY);",
                // Two controls (Erratum 7 to section 5d, J88): no comment at all, and a create inside a literal.
                "CREATE TABLE retained_record (id uuid PRIMARY KEY);",
                "DO $$ BEGIN EXECUTE 'CREATE TABLE retained_record (id uuid PRIMARY KEY)'; END $$;")) {
            MigrationReading reading = readMigrations(Map.of("V902__planted_comment.sql", text), Set.of(), Map.of());

            assertThat(reading.findings()).as(text).isEmpty();
            assertThat(reading.created()).as(text).containsExactly("retained_record");
            assertThat(classificationFindings(reading.created(), Set.of(), Map.of(), Map.of()))
                    .as(text)
                    .singleElement()
                    .asString()
                    .contains("table retained_record ")
                    .contains("classified nowhere");
        }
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

    // ==== Planted cases of a table's drop (Erratum 1 to section 5f, Y19: step M7.6b) ====

    /** The planted migration that creates the planted table. */
    private static final String PLANTED_CREATE = "CREATE TABLE planted_old (id uuid);";

    /** The refused tables the drop cases give the reading: the planted successor, none of the planted dropped names. */
    private static final Set<String> DROP_CASE_REFUSED = Set.of("planted_successor");

    /** A moved entry for the planted table: dropped by {@code migration}, its rows in planted_successor. */
    private static Dropped plantedMove(String migration) {
        return Dropped.moved(migration, Set.of("planted_successor"), new MigrationProof("planted_create"));
    }

    /** Case (1): a plain top-level drop of a table an earlier migration created, with its entry, is accepted. */
    @Test
    void aPlainDropOfATableAnEarlierMigrationCreatedIsAcceptedWithItsEntry() {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", PLANTED_CREATE, "V2__planted_drop.sql", "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", plantedMove("planted_drop")));

        assertThat(reading.findings()).isEmpty();
        assertThat(reading.created()).as("the name leaves the created tables").doesNotContain("planted_old");
        assertThat(reading.dropped()).containsExactly("planted_old");
    }

    /** Case (2): versions are numbers, so V10 comes after V9, whatever the order of the files' paths. */
    @Test
    void versionsOfDifferentDigitCountsAreComparedAsNumbers() {
        MigrationReading reading = readMigrations(
                Map.of("V9__planted_create.sql", PLANTED_CREATE, "V10__planted_drop.sql", "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", plantedMove("planted_drop")));

        assertThat(reading.findings()).isEmpty();
        assertThat(reading.created()).doesNotContain("planted_old");
    }

    /** Case (3): a plain drop with a never-kept entry, for a name on no refused list, is accepted. */
    @Test
    void aPlainDropWithANeverKeptEntryIsAccepted() {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", PLANTED_CREATE, "V2__planted_drop.sql", "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", Dropped.neverKept("planted_drop", "a migration's scratch table (planted)")));

        assertThat(reading.findings()).isEmpty();
        assertThat(reading.created()).doesNotContain("planted_old");
    }

    /** Case (4): V10 creates and V9 drops, so the drop comes before the create, and is a finding. */
    @Test
    void aDropInALowerVersionThanTheCreateIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of("V10__planted_create.sql", PLANTED_CREATE, "V9__planted_drop.sql", "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", plantedMove("planted_drop")));

        assertThat(reading.findings())
                .anySatisfy(finding -> assertThat(finding)
                        .contains("V9__planted_drop.sql")
                        .contains("drops a table")
                        .contains("planted_old (no migration of a lower version creates it)"));
    }

    /** Case (5): a plain drop of a name no migration creates is a finding. */
    @Test
    void aPlainDropOfANameNoMigrationCreatesIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of("V2__planted_drop.sql", "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", plantedMove("planted_drop")));

        assertThat(reading.findings())
                .anySatisfy(finding -> assertThat(finding)
                        .contains("V2__planted_drop.sql")
                        .contains("drops a table")
                        .contains("no migration of a lower version creates it"));
    }

    /** Case (6): a drop inside a {@code DO} body is not a top-level drop, so it is a finding even with its entry. */
    @Test
    void aDropInsideADoBodyIsFlagged() {
        assertDropNotAccepted("DO $$ BEGIN DROP TABLE planted_old; END $$;");
    }

    /** Case (7): the same inside a function's body. */
    @Test
    void aDropInsideAFunctionBodyIsFlagged() {
        assertDropNotAccepted("CREATE FUNCTION planted_f() RETURNS void LANGUAGE sql AS $$ DROP TABLE planted_old $$;");
    }

    /** Case (8): a drop with {@code CASCADE} (it also drops what depends on the table) is a finding. */
    @Test
    void aDropWithCascadeIsFlagged() {
        assertDropNotAccepted("DROP TABLE planted_old CASCADE;");
    }

    /** Case (9): a drop of two names is a finding. */
    @Test
    void aDropOfTwoNamesIsFlagged() {
        assertDropNotAccepted("DROP TABLE planted_old, planted_other;");
    }

    /** Case (10): a drop of a quoted name is a finding. */
    @Test
    void aDropOfAQuotedNameIsFlagged() {
        assertDropNotAccepted("DROP TABLE \"planted_old\";");
    }

    /** Case (11): a drop of a schema-qualified name is a finding. */
    @Test
    void aDropOfASchemaQualifiedNameIsFlagged() {
        assertDropNotAccepted("DROP TABLE public.planted_old;");
    }

    /**
     * Case (12), the real path: a kept table dropped plainly and taken off the refused lists, with no entry, is a
     * finding (every drop needs its reviewed entry, whatever today's lists say).
     */
    @Test
    void aKeptTableDroppedPlainlyAndTakenOffTheListsWithNoEntryIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", PLANTED_CREATE, "V2__planted_drop.sql", "DROP TABLE planted_old;"),
                Set.of(),
                Map.of());

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("V2__planted_drop.sql")
                .contains("drops a table")
                .contains("planted_old (it is not on DROPPED_TABLES)");
        assertThat(reading.created())
                .as("still a created table, so still to classify")
                .contains("planted_old");
    }

    /** Case (13): a moved entry whose successor table is not refused is a finding. */
    @Test
    void aMovedEntryWhoseSuccessorIsNotRefusedIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", PLANTED_CREATE, "V2__planted_drop.sql", "DROP TABLE planted_old;"),
                Set.of(),
                Map.of("planted_old", plantedMove("planted_drop")));

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("DROPPED_TABLES moves planted_old to planted_successor, which is not a refused table");
    }

    /** Case (14): a refused name that the migrations do not create and the map does not hold is a finding. */
    @Test
    void aRefusedNameTheMigrationsDoNotCreateAndTheMapDoesNotHoldIsFlagged() {
        Set<String> refused = new TreeSet<>(SMALL_REFUSED);
        refused.add("planted_refused_not_created");

        assertThat(classificationFindings(
                        SMALL_CREATED, refused, SMALL_TARGETS, SMALL_NOT_PURGED_YET, Set.of(), Set.of()))
                .singleElement()
                .asString()
                .contains("the refused tables name planted_refused_not_created, which the migrations do not create");
    }

    /** Case (15): a never-kept entry for a name that stands on a refused list is a finding. */
    @Test
    void aNeverKeptEntryForARefusedNameIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", PLANTED_CREATE, "V2__planted_drop.sql", "DROP TABLE planted_old;"),
                Set.of("planted_old"),
                Map.of("planted_old", Dropped.neverKept("planted_drop", "a migration's scratch table (planted)")));

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("DROPPED_TABLES holds planted_old as never kept, but it stands on a refused list");
    }

    /** Case (16): a drop in a file whose name gives no version (in a subfolder or not) is a finding. */
    @Test
    void aDropInAFileWithNoVersionIsFlagged() {
        for (String file : List.of("R__planted_drop.sql", "planted/planted_drop.sql")) {
            Map<String, String> texts =
                    Map.of("V1__planted_create.sql", PLANTED_CREATE, file, "DROP TABLE planted_old;");
            assertThat(readMigrations(texts, DROP_CASE_REFUSED, Map.of("planted_old", plantedMove("planted_drop")))
                            .findings())
                    .as(file)
                    .anySatisfy(finding -> assertThat(finding)
                            .contains(file)
                            .contains("drops a table")
                            .contains("the file's name gives no version"));
        }
    }

    /**
     * Case (19): an entry for a table that no migration drops, with the name taken off the refused lists, is a finding,
     * and the table is still created, so still to classify (the map never takes a name out by itself).
     */
    @Test
    void anEntryForATableNoMigrationDropsIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", PLANTED_CREATE),
                DROP_CASE_REFUSED,
                Map.of("planted_old", plantedMove("planted_drop")));

        assertThat(reading.created()).as("the table still exists").contains("planted_old");
        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("DROPPED_TABLES holds planted_old, but no migration planted_drop drops it");
        assertThat(classificationFindings(
                        reading.created(), Set.of(), Map.of(), Map.of(), Set.of("planted_old"), reading.dropped()))
                .singleElement()
                .asString()
                .contains("table planted_old ")
                .contains("classified nowhere");
    }

    /**
     * Codex's review of unit M7-U2b (29 Dec 2026): PostgreSQL drops a kept partition with its parent, though the map
     * holds an entry for the parent alone. The accounting takes only the parent out, so the partition still counts as
     * created and no other check speaks: the finding is that of the migration that creates them.
     */
    @Test
    void aDropOfAParentThatTakesAKeptPartitionWithItIsFlagged() {
        Set<String> refused = Set.of("planted_successor", "planted_kept_part");
        MigrationReading reading = readMigrations(
                Map.of(
                        "V1__planted_create.sql",
                        "CREATE TABLE planted_old (id uuid) PARTITION BY HASH (id);\n"
                                + "CREATE TABLE planted_kept_part PARTITION OF planted_old"
                                + " FOR VALUES WITH (MODULUS 1, REMAINDER 0);\n"
                                + "CREATE TABLE planted_successor (id uuid);",
                        "V2__planted_drop.sql",
                        "DROP TABLE planted_old;"),
                refused,
                Map.of("planted_old", plantedMove("planted_drop")));

        // Why the form is needed: the rest of the reading takes the partition for a table that is still there.
        assertThat(reading.created()).containsExactly("planted_kept_part", "planted_successor");
        assertThat(classificationFindings(
                        reading.created(), refused, Map.of(), Map.of(), Set.of("planted_old"), reading.dropped()))
                .isEmpty();
        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("V1__planted_create.sql")
                .contains(CREATES_A_PARTITION);
    }

    // ==== The drop map's checks and tripwires (Erratum 1 to section 5f, Y19: step M7.6c) ====

    /**
     * Case (17): an entry naming another migration than the one that drops the table is a finding: the entry accepts
     * its one drop only, so the drop is not accepted, and the entry has no drop in the migration it names.
     */
    @Test
    void anEntryNamingAnotherMigrationThanTheDropIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of(
                        "V1__planted_create.sql",
                        PLANTED_CREATE,
                        "V2__planted_drop.sql",
                        "DROP TABLE planted_old;",
                        "V3__planted_other.sql",
                        "SELECT 1;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", plantedMove("planted_other")));

        assertThat(reading.findings())
                .anySatisfy(finding -> assertThat(finding)
                        .contains("V2__planted_drop.sql")
                        .contains("drops a table")
                        .contains("its entry on DROPPED_TABLES names migration planted_other"))
                .anySatisfy(finding -> assertThat(finding)
                        .contains("DROPPED_TABLES holds planted_old, but no migration planted_other drops it"));
        assertThat(reading.created()).as("not accepted, so still created").contains("planted_old");
    }

    /**
     * Review of unit M7-U2b, round 1: a table created, dropped, created again and dropped again by a second migration of
     * the same description: one entry would accept both drops, so the entry is a finding.
     */
    @Test
    void anEntryWhoseDescriptionNamesTwoMigrationsIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of(
                        "V1__planted_create.sql",
                        PLANTED_CREATE,
                        "V2__planted_drop.sql",
                        "DROP TABLE planted_old;",
                        "V3__planted_create_again.sql",
                        PLANTED_CREATE,
                        "V4__planted_drop.sql",
                        "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", plantedMove("planted_drop")));

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains(
                        "DROPPED_TABLES holds planted_old with the migration planted_drop, which is the description of"
                                + " 2 migrations");
    }

    /** Case (18): a moved entry whose migration proof names no migration of the folder is a finding. */
    @Test
    void aMovedEntryWhoseMigrationProofNamesNoMigrationIsFlagged() {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", PLANTED_CREATE, "V2__planted_drop.sql", "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of(
                        "planted_old",
                        Dropped.moved(
                                "planted_drop",
                                Set.of("planted_successor"),
                                new MigrationProof("planted_no_such_migration"))));

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("DROPPED_TABLES moves planted_old with the proof of migration planted_no_such_migration,"
                        + " which names no migration of the folder");
    }

    /** Case (20): a never-kept entry for a table whose creating statement has a department_id column is a finding. */
    @Test
    void aNeverKeptEntryForADepartmentOwnedTableIsFlagged() {
        assertNeverKeptRefused(
                "CREATE TABLE planted_old (id uuid, department_id uuid NOT NULL);", "a department_id column");
        // A parenthesis in a comment does not end the statement early and hide the column after it.
        assertNeverKeptRefused("""
                CREATE TABLE planted_old (
                    id uuid, -- 1) the row's id
                    department_id uuid NOT NULL
                );
                """, "a department_id column");
    }

    /** Case (21): the same for a table whose creating statement has a REFERENCES to result_isolate. */
    @Test
    void aNeverKeptEntryForATableReferringToAnIsolateIsFlagged() {
        assertNeverKeptRefused(
                "CREATE TABLE planted_old (id uuid, isolate_id uuid REFERENCES result_isolate (id));",
                "a REFERENCES to patient, sample, result, result_isolate or audit_event");
    }

    /**
     * The other two sides of case (14): a refused name the migrations do not create but the map holds is the reading's
     * to check (its drop and its entry), not the classification's; and a name a drop took out that still stands on a
     * refused list is a finding, entry or not.
     */
    @Test
    void aDroppedNameLeftOnARefusedListIsFlaggedAndANameTheMapHoldsIsTheReadingsToCheck() {
        Set<String> refused = new TreeSet<>(SMALL_REFUSED);
        refused.add("planted_refused_not_created");

        assertThat(classificationFindings(
                        SMALL_CREATED,
                        refused,
                        SMALL_TARGETS,
                        SMALL_NOT_PURGED_YET,
                        Set.of("planted_refused_not_created"),
                        Set.of()))
                .as("a name the map holds")
                .isEmpty();
        assertThat(classificationFindings(
                        SMALL_CREATED,
                        refused,
                        SMALL_TARGETS,
                        SMALL_NOT_PURGED_YET,
                        Set.of("planted_refused_not_created"),
                        Set.of("planted_refused_not_created")))
                .as("a dropped name left on a refused list")
                .singleElement()
                .asString()
                .contains("table planted_refused_not_created is dropped by a migration and still stands on a refused");
    }

    /** The other side of case (16): a versioned file in a subfolder is read by its name, so its drop is accepted. */
    @Test
    void aVersionedFileInASubfolderIsReadByItsName() {
        assertThat(readMigrations(
                                Map.of(
                                        "V1__planted_create.sql",
                                        PLANTED_CREATE,
                                        "planted/V2__planted_drop.sql",
                                        "DROP TABLE planted_old;"),
                                DROP_CASE_REFUSED,
                                Map.of("planted_old", plantedMove("planted_drop")))
                        .findings())
                .as("a versioned file in a subfolder is read by its name")
                .isEmpty();
    }

    /** {@code create} in V1, a plain drop in V2, a never-kept entry: one finding, naming {@code mark}. */
    private static void assertNeverKeptRefused(String create, String mark) {
        MigrationReading reading = readMigrations(
                Map.of("V1__planted_create.sql", create, "V2__planted_drop.sql", "DROP TABLE planted_old;"),
                DROP_CASE_REFUSED,
                Map.of("planted_old", Dropped.neverKept("planted_drop", "a migration's scratch table (planted)")));

        assertThat(reading.findings())
                .singleElement()
                .asString()
                .contains("DROPPED_TABLES holds planted_old as never kept, but its creating statement has " + mark);
    }

    /** The drop {@code text} in V2, after V1 created the table, with its entry: not accepted, so "drops a table". */
    private static void assertDropNotAccepted(String text) {
        assertThat(readMigrations(
                                Map.of("V1__planted_create.sql", PLANTED_CREATE, "V2__planted_drop.sql", text),
                                DROP_CASE_REFUSED,
                                Map.of("planted_old", plantedMove("planted_drop")))
                        .findings())
                .as(text)
                .anySatisfy(finding ->
                        assertThat(finding).contains("V2__planted_drop.sql").contains("drops a table"));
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

    /**
     * The distinct names on {@code kept}, {@code classA} and {@code classB} together, plus the moved entries of
     * {@code dropped} (step M7.6c; {@link #PINNED_KEPT_COUNT}).
     */
    static int keptCount(
            Set<String> kept, List<String> classA, List<AppendOnlyTables.ClassB> classB, Map<String, Dropped> dropped) {
        Set<String> names = new HashSet<>(kept);
        names.addAll(classA);
        classB.forEach(entry -> names.add(entry.table()));
        long moved = dropped.values().stream()
                .filter(entry -> entry.kind() == DropKind.MOVED)
                .count();
        return names.size() + (int) moved;
    }

    /**
     * What the migrations create, every migration form the reading does not follow (one finding each) with the findings
     * about the reviewed drops, and the names accepted plain drops took out of the created tables (step M7.6b).
     */
    record MigrationReading(Set<String> created, List<String> findings, Set<String> dropped) {}

    /**
     * A migration file of the folder (step M7.6b): its path, its version's parts as numbers (empty when its file name
     * gives none) and its description ({@code ""} then).
     */
    record Migration(String path, List<BigInteger> version, String description) {

        static Migration of(String path) {
            Matcher matcher = VERSIONED_MIGRATION.matcher(path.substring(path.lastIndexOf('/') + 1));
            if (!matcher.matches()) {
                return new Migration(path, List.of(), "");
            }
            List<BigInteger> version = Stream.of(matcher.group(1).split("[._]"))
                    .map(BigInteger::new)
                    .toList();
            return new Migration(path, version, matcher.group(2));
        }

        boolean versioned() {
            return !version.isEmpty();
        }
    }

    /** A plain top-level drop the reading accepted: the table, and the migration it stands in (step M7.6b). */
    record AcceptedDrop(String table, Migration migration) {}

    /** The names accepted drops take out of the created tables, and the findings about entries no drop bears out. */
    private record Accounting(Set<String> removed, List<String> findings) {}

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

    /** {@link #readMigrations(Map, Set, Map)} with the tree's own refused tables and reviewed drops. */
    static MigrationReading readMigrations(Map<String, String> texts) {
        return readMigrations(texts, REFUSED_TABLES, DROPPED_TABLES);
    }

    /**
     * Every table a plain {@code CREATE TABLE} of {@code texts} (a migration's path to its text) names, in lower case,
     * read with {@link #CREATE_TABLE}, less the names accepted plain drops take out ({@link #accounting}); a finding
     * for every migration holding a form of {@link #UNREAD_MIGRATION_FORMS} (the form "drops a table" unless every
     * {@code DROP TABLE} of the migration is an accepted plain drop), naming the form, the migration's file and, for a
     * plain drop not accepted, the table and why, never the migration's text; and the findings about the entries of
     * {@code dropped} (step M7.6b). {@code refused} and {@code dropped} are the tree's own for the real reading, small
     * ones in the planted cases.
     */
    static MigrationReading readMigrations(
            Map<String, String> texts, Set<String> refused, Map<String, Dropped> dropped) {
        Map<String, String> ordered = new TreeMap<>(texts);
        Set<String> created = new TreeSet<>();
        Map<String, List<Migration>> creators = new HashMap<>();
        Map<String, List<String>> creatingStatements = new HashMap<>();
        for (Map.Entry<String, String> migration : ordered.entrySet()) {
            Migration file = Migration.of(migration.getKey());
            // Read twice: in the raw text, so that a CREATE TABLE inside a comment, a literal or a text run by EXECUTE
            // counts (fail closed), and without comments and literals, so that a comment between CREATE, TABLE and the
            // name hides no table (Codex's re-check of units M4-C1c and M4-C1d, 28 Dec 2026) and a parenthesis in a
            // comment cuts no creating statement short (step M7.6c).
            for (String text : List.of(migration.getValue(), statementsOf(migration.getValue()))) {
                Matcher matcher = CREATE_TABLE.matcher(text);
                while (matcher.find()) {
                    String table = matcher.group(1).toLowerCase(Locale.ROOT);
                    created.add(table);
                    creators.computeIfAbsent(table, name -> new ArrayList<>()).add(file);
                    creatingStatements
                            .computeIfAbsent(table, name -> new ArrayList<>())
                            .add(creatingStatement(text, matcher.start()));
                }
            }
        }
        // How many migrations of the folder have each description (an entry must name exactly one of them).
        Map<String, Long> descriptions = ordered.keySet().stream()
                .map(Migration::of)
                .filter(Migration::versioned)
                .collect(Collectors.groupingBy(Migration::description, Collectors.counting()));
        List<String> findings = new ArrayList<>();
        List<AcceptedDrop> accepted = new ArrayList<>();
        for (Map.Entry<String, String> migration : ordered.entrySet()) {
            Migration file = Migration.of(migration.getKey());
            // The forms are looked for outside SQL comments, string literals and quoted identifiers, and inside
            // dollar-quoted bodies: prose in a comment ("holds SELECT only ... into READ") is not a statement, a "--"
            // inside a literal or an identifier hides nothing, and a DO block's body runs during the migration.
            String statements = statementsOf(migration.getValue());
            // A plain drop is looked for at the top level only, every body blanked (step M7.6b).
            int acceptedHere = 0;
            List<String> notAccepted = new ArrayList<>();
            Matcher drop = PLAIN_DROP.matcher(topLevelOf(migration.getValue()));
            while (drop.find()) {
                String table = drop.group(1).toLowerCase(Locale.ROOT);
                List<String> reasons = dropReasons(file, table, creators.getOrDefault(table, List.of()), dropped);
                if (reasons.isEmpty()) {
                    accepted.add(new AcceptedDrop(table, file));
                    acceptedHere++;
                } else {
                    notAccepted.add(table + " (" + String.join("; ", reasons) + ")");
                }
            }
            for (Map.Entry<String, Pattern> form : UNREAD_MIGRATION_FORMS.entrySet()) {
                boolean found;
                String detail = "";
                if (form.getKey().equals(DROPS_A_TABLE)) {
                    // Every DROP TABLE of the statements, bodies inlined, must be one of the accepted top-level drops.
                    found = occurrences(form.getValue(), statements) != acceptedHere;
                    if (!notAccepted.isEmpty()) {
                        detail = "; its plain drops not accepted: " + String.join(", ", notAccepted);
                    }
                } else {
                    found = form.getValue().matcher(statements).find();
                }
                if (found) {
                    findings.add("migration " + migration.getKey() + " " + form.getKey()
                            + ", which the reading of created tables does not follow" + detail + READ_BY_HAND);
                }
            }
        }
        Accounting accounting = accounting(creators, accepted, dropped);
        findings.addAll(accounting.findings());
        findings.addAll(entryFindings(refused, dropped, descriptions, creatingStatements));
        created.removeAll(accounting.removed());
        return new MigrationReading(created, findings, accounting.removed());
    }

    /**
     * Why a plain top-level drop of {@code table} in {@code file} is not accepted (step M7.6b); none when it is: the
     * file's name gives a version, a migration of a lower version creates the table ({@code creators}), and the table
     * is on {@code dropped}, whatever today's refused lists say; and (step M7.6c) its entry names this very migration,
     * so an entry accepts its one drop and no other.
     */
    private static List<String> dropReasons(
            Migration file, String table, List<Migration> creators, Map<String, Dropped> dropped) {
        List<String> reasons = new ArrayList<>();
        if (!file.versioned()) {
            reasons.add("the file's name gives no version");
        }
        if (creators.stream().noneMatch(creator -> isEarlier(creator, file))) {
            reasons.add("no migration of a lower version creates it");
        }
        Dropped entry = dropped.get(table);
        if (entry == null) {
            reasons.add("it is not on DROPPED_TABLES");
        } else if (!entry.migration().equals(file.description())) {
            reasons.add("its entry on DROPPED_TABLES names migration " + entry.migration());
        }
        return reasons;
    }

    /**
     * The classification's accounting (step M7.6b): a name leaves the created tables only through an accepted plain
     * drop that comes after every migration creating it (a later {@code CREATE TABLE} of the name keeps it), never
     * through the map; and every entry of {@code dropped} must have an accepted plain drop of its table in exactly the
     * migration it names, or it is a finding.
     */
    private static Accounting accounting(
            Map<String, List<Migration>> creators, List<AcceptedDrop> accepted, Map<String, Dropped> dropped) {
        Set<String> removed = new TreeSet<>();
        for (AcceptedDrop drop : accepted) {
            if (creators.getOrDefault(drop.table(), List.of()).stream()
                    .allMatch(creator -> isEarlier(creator, drop.migration()))) {
                removed.add(drop.table());
            }
        }
        List<String> findings = new ArrayList<>();
        for (Map.Entry<String, Dropped> listed : new TreeMap<>(dropped).entrySet()) {
            String migration = listed.getValue().migration();
            boolean droppedThere = accepted.stream()
                    .anyMatch(drop -> drop.table().equals(listed.getKey())
                            && drop.migration().description().equals(migration));
            if (!droppedThere) {
                findings.add("DROPPED_TABLES holds " + listed.getKey() + ", but no migration " + migration
                        + " drops it plainly at its top level after an earlier migration created it; a name leaves the"
                        + " created tables only through that drop" + REVIEW_THE_MAP);
            }
        }
        return new Accounting(removed, findings);
    }

    /**
     * What an entry of {@code dropped} must be (step M7.6b): a moved table's successors are refused tables, and a table
     * never kept stands on no refused list. From step M7.6c also: each migration proof of a moved table names a
     * migration of the folder ({@code descriptions}; a class proof is checked by the compiler), and a table never kept
     * is no patient-level or department-owned table: none of its creating statements ({@code creatingStatements}, as
     * the reading of created tables takes them) has one of {@link #KEPT_MARKS}. And an entry's migration is one: its
     * description names no second migration of the folder (review of unit M7-U2b, round 1).
     */
    private static List<String> entryFindings(
            Set<String> refused,
            Map<String, Dropped> dropped,
            Map<String, Long> descriptions,
            Map<String, List<String>> creatingStatements) {
        List<String> findings = new ArrayList<>();
        for (Map.Entry<String, Dropped> listed : new TreeMap<>(dropped).entrySet()) {
            Dropped entry = listed.getValue();
            long named = descriptions.getOrDefault(entry.migration(), 0L);
            if (named > 1) {
                findings.add("DROPPED_TABLES holds " + listed.getKey() + " with the migration " + entry.migration()
                        + ", which is the description of " + named + " migrations; an entry is tied to one"
                        + REVIEW_THE_MAP);
            }
            if (entry.kind() == DropKind.MOVED) {
                for (String successor : new TreeSet<>(entry.successors())) {
                    if (!refused.contains(successor)) {
                        findings.add("DROPPED_TABLES moves " + listed.getKey() + " to " + successor
                                + ", which is not a refused table" + REVIEW_THE_MAP);
                    }
                }
                for (Proof proof : entry.proofs()) {
                    if (proof instanceof MigrationProof migration
                            && !descriptions.containsKey(migration.description())) {
                        findings.add("DROPPED_TABLES moves " + listed.getKey() + " with the proof of migration "
                                + migration.description() + ", which names no migration of the folder"
                                + REVIEW_THE_MAP);
                    }
                }
            } else {
                if (refused.contains(listed.getKey())) {
                    findings.add("DROPPED_TABLES holds " + listed.getKey()
                            + " as never kept, but it stands on a refused list" + REVIEW_THE_MAP);
                }
                Set<String> marks = new TreeSet<>();
                for (String statement : creatingStatements.getOrDefault(listed.getKey(), List.of())) {
                    KEPT_MARKS.forEach((mark, pattern) -> {
                        if (pattern.matcher(statement).find()) {
                            marks.add(mark);
                        }
                    });
                }
                if (!marks.isEmpty()) {
                    findings.add("DROPPED_TABLES holds " + listed.getKey() + " as never kept, but its creating"
                            + " statement has " + String.join(" and ", marks) + ": a patient-level or"
                            + " department-owned table is never \"never kept\"" + REVIEW_THE_MAP);
                }
            }
        }
        return findings;
    }

    /**
     * The creating statement of a table as the reading of created tables takes it (step M7.6c): from its
     * {@code CREATE TABLE} at {@code start} in {@code text} (the raw text, or the text with comments and literals left
     * out: the caller reads both) to the parenthesis that closes its column list, or to the end of the text when there
     * is none to close (fail closed: more text, more marks).
     */
    static String creatingStatement(String text, int start) {
        int open = text.indexOf('(', start);
        if (open < 0) {
            return text.substring(start);
        }
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            if (text.charAt(i) == '(') {
                depth++;
            } else if (text.charAt(i) == ')' && --depth == 0) {
                return text.substring(start, i + 1);
            }
        }
        return text.substring(start);
    }

    /** Whether {@code earlier}'s version is lower than {@code later}'s, both versioned, as numbers part by part. */
    static boolean isEarlier(Migration earlier, Migration later) {
        return earlier.versioned() && later.versioned() && compareVersions(earlier.version(), later.version()) < 0;
    }

    /** Two versions compared part by part as numbers; a version that is a prefix of the other comes first. */
    static int compareVersions(List<BigInteger> one, List<BigInteger> other) {
        for (int i = 0; i < Math.min(one.size(), other.size()); i++) {
            int part = one.get(i).compareTo(other.get(i));
            if (part != 0) {
                return part;
            }
        }
        return Integer.compare(one.size(), other.size());
    }

    /** How often {@code pattern} is found in {@code text}. */
    private static int occurrences(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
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
        return statementsOf(sql, true);
    }

    /**
     * The top-level statements of {@code sql} (step M7.6b): as {@link #statementsOf(String)}, except that every
     * dollar-quoted body becomes a space instead of its statements, so what is found here stands outside every
     * {@code DO} block and function body.
     */
    static String topLevelOf(String sql) {
        return statementsOf(sql, false);
    }

    /** {@link #statementsOf(String)}, with each dollar-quoted body inlined ({@code bodies}) or blanked. */
    private static String statementsOf(String sql, boolean bodies) {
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
                statements.append(' ');
                if (bodies) {
                    statements.append(statementsOf(body, true)).append(' ');
                }
            } else {
                statements.append(' ');
            }
            from = matcher.end();
        }
        return statements.append(sql, from, sql.length()).toString();
    }

    /** {@link #classificationFindings(Set, Set, Map, Map, Set, Set)} with no reviewed drop and no dropped name. */
    static List<String> classificationFindings(
            Set<String> created, Set<String> refused, Map<String, Entry> targets, Map<String, String> notPurgedYet) {
        return classificationFindings(created, refused, targets, notPurgedYet, Set.of(), Set.of());
    }

    /**
     * What breaks the classification (step M4.16c, part 5): a created table in none of the three classifications (the
     * refused tables, the entries' tables, {@code notPurgedYet}); a created table in more than one; a name on
     * {@code notPurgedYet}, or in an entry's tables, that the migrations do not create. From step M7.6b (Erratum 1 to
     * section 5f, Y19) also: a name an accepted drop took out ({@code dropped}) that still stands on a refused list,
     * and a refused name that the migrations do not create and {@code mapped} (the keys of {@link #DROPPED_TABLES})
     * does not hold. A dropped name needs no class; one left on {@code notPurgedYet} is a name the migrations do not
     * create, so the check above finds it.
     */
    static List<String> classificationFindings(
            Set<String> created,
            Set<String> refused,
            Map<String, Entry> targets,
            Map<String, String> notPurgedYet,
            Set<String> mapped,
            Set<String> dropped) {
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
        for (String table : new TreeSet<>(dropped)) {
            if (refused.contains(table)) {
                findings.add("table " + table + " is dropped by a migration and still stands on a refused list"
                        + " (KEPT_RECORDS, CLASS_A, CLASS_B or NEITHER_A_NOR_B)" + REVIEW_THE_MAP);
            }
        }
        for (String table : new TreeSet<>(refused)) {
            if (!created.contains(table) && !mapped.contains(table)) {
                findings.add("the refused tables name " + table
                        + ", which the migrations do not create and DROPPED_TABLES does not hold" + CLASSIFY);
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

    /** The name of the planted targets whose {@code TRUNCATE} list holds a comment. */
    private static final String COMMENTED_LIST_NAME = "planted-comment-in-list";

    /** A block comment before the comma, then a kept table (the text Codex gave). */
    static final class BlockCommentListTarget implements RetentionTarget {

        static final String PURGE = "TRUNCATE job /* clear */, result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A {@code --} comment before the comma, then a kept table. */
    static final class LineCommentListTarget implements RetentionTarget {

        static final String PURGE = """
                TRUNCATE job -- clear
                , result_component
                """;

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A nested block comment before the comma: what follows its first end is still comment to PostgreSQL. */
    static final class NestedCommentListTarget implements RetentionTarget {

        static final String PURGE = "TRUNCATE job /* a /* b */ c */, result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A comment before the second comma of a list. */
    static final class LaterCommentListTarget implements RetentionTarget {

        static final String PURGE = "TRUNCATE job, projection_ack /* clear */, result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A comment between a name and the dot that makes it a schema. */
    static final class CommentedSchemaTarget implements RetentionTarget {

        static final String PURGE = "DELETE FROM job /* clear */ .result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** The same with a nested block comment. */
    static final class NestedCommentSchemaTarget implements RetentionTarget {

        static final String PURGE = "DELETE FROM job /* a /* b */ c */ .result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** An ordinary list with comments after it and an identity clause. */
    static final class CommentAfterListTarget implements RetentionTarget {

        static final String PURGE = "TRUNCATE job, projection_ack /* all */ RESTART IDENTITY -- done";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A target that deletes from a table whose name begins with an allowed one and goes on outside ASCII. */
    static final class LongerNameTarget implements RetentionTarget {

        static final String NAME = "planted-longer-name";

        static final String PURGE = "DELETE FROM job\u00e9 WHERE done_at < :cutoff";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A comment after the comma of a list, then a kept table. */
    static final class CommentAfterCommaTarget implements RetentionTarget {

        static final String PURGE = "TRUNCATE job, /* clear */ result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A comment between {@code ONLY} and a kept table. */
    static final class CommentAfterOnlyTarget implements RetentionTarget {

        static final String PURGE = "TRUNCATE ONLY /* clear */ result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A comment between a schema's dot and a kept table. */
    static final class CommentAfterDotTarget implements RetentionTarget {

        static final String PURGE = "DELETE FROM public. /* clear */ result_component";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return PURGE.length();
        }
    }

    /** A comment inside the identity clause, before a {@code CASCADE}. */
    static final class CommentInIdentityClauseTarget implements RetentionTarget {

        static final String PURGE = "TRUNCATE job RESTART /* clear */ IDENTITY CASCADE";

        @Override
        public String name() {
            return COMMENTED_LIST_NAME;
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
