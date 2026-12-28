package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The early case of the demo, proven for the whole seed (plan S3.7, "Data on the day", check 1): the database is seeded
 * on the morning of the day after the anchor, so the seed keeps everything up to the end of the anchor day. The
 * application starts in profile {@code ci} with the synthetic seed on, the QC backfill on, and its only {@code Clock}
 * bean (the seed's "now" and the metrics' "today") fixed at 07:00 Guyana time on the day after the anchor. The seed runs
 * through the real start-up path; the backfill then evaluates the QC readings and records the planted corrective
 * actions.
 *
 * <p>One subclass per anchor ({@code EarlyCaseSeedSundayIT}, {@code EarlyCaseSeedWednesdayIT}), each with its own
 * application context and so its own PostgreSQL container and empty database ({@code TestcontainersConfiguration}
 * declares the container as a bean of the context), closed when the class ends ({@code @DirtiesContext}). There is no
 * reset between the anchors: {@code audit_event} is not a seed table, so a reset would keep the first anchor's backfill
 * audit rows.
 *
 * <p>The tests only read. The database checks run first, the API reads last.
 */
@TestPropertySource(
        properties = {
            "labplatform.seed.enabled=true",
            // As in production: the backfill evaluates the seeded readings and records the planted actions.
            "labplatform.qc.backfill.enabled=true"
        })
@Import(EarlyCaseSeedIT.DayAfterTheAnchor.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
abstract class EarlyCaseSeedIT extends DepartmentIsolationIT {

    // ---- the four lists of every timestamptz column (every migration: the column guard below compares them) ----

    /** Event time: no value after the end of the anchor day, and none later than the seed moment. */
    static final List<String> EVENT_TIME = List.of(
            "patient.created_at",
            "sample.collected_at",
            "sample.received_at",
            "sample.created_at",
            "result.received_at",
            "result.entered_at",
            "result.released_at",
            "qc_lot.valid_from",
            "qc_lot.valid_to",
            "qc_run.run_at",
            "qc_measurement.measured_at",
            // Main-application plan, stage 7, M7.2: a letters test's recorded_at is its culture's entered_at.
            "ast_test.recorded_at");

    /**
     * Processing time: written with the system clock, not the {@code Clock} bean, while the QC backfill runs after the
     * seed ({@code QcEvaluationService} has its own {@code Clock.systemUTC()}, {@code AuditLog} uses
     * {@code Instant.now()}), so they carry the real time of this run.
     */
    static final List<String> PROCESSING_TIME = List.of(
            "qc_run.review_changed_at",
            "qc_corrective_action.recorded_at",
            "qc_measurement.evaluated_at",
            "audit_event.occurred_at");

    /** Start-up bookkeeping: written by the application's own start-up and background work; no bound asserted. */
    static final List<String> START_UP_BOOKKEEPING = List.of(
            "app_user.created_at",
            "form_schema.created_at",
            "event_publication.publication_date",
            "event_publication.completion_date",
            "event_publication.last_resubmission_date",
            "daily_result_stats.computed_at",
            "rollup_build_progress.completed_at",
            "qc_backfill_progress.completed_at",
            "rollup_version.updated_at",
            "projection_ack.completed_at",
            // Main-application plan, stage 6, M6.1: written by the configuration load at start-up.
            "reference_release.loaded_at",
            // Main-application plan, stage 7, M7.1: written by migration A1 and by a setting's first use.
            "interpretation_setting.created_at");

    /**
     * Live entry only: their tables stay empty after the seed and the backfill. The job queue (V36, plan M2.4) too: the
     * seed and the backfill enqueue nothing. Loads of results from files (main-application plan 5c (d), S5.3) too: the
     * seed's imports component seeds nothing. Sessions (main-application plan 5a, M3.10) too: a session starts at a
     * sign-in, and the seed signs nobody in.
     */
    static final List<String> LIVE_ENTRY_ONLY = List.of(
            "operation.issued_at",
            "operation.resolved_at",
            "operation.acknowledged_at",
            "idempotency_record.created_at",
            "idempotency_record.completed_at",
            "alert_event.raised_at",
            "notification.created_at",
            "notification.acknowledged_at",
            "operation_lease.active_until",
            "job.created_at",
            "job.run_after",
            "job.lease_expires_at",
            "job.finished_at",
            "import_batch.created_at",
            "import_batch.operation_started_at",
            "import_batch.finished_at",
            "import_batch.accepted_at",
            "import_batch.reversed_at",
            // The write manifest (S5.9a): written only by an accept or a reverse, never by the seed.
            "import_write.written_at",
            "user_session.created_at",
            "user_session.last_activity_at",
            "user_session.idle_deadline",
            "user_session.absolute_deadline",
            "user_session.ended_at");

    /** The logger of {@code QcBackfill} (package-private in another module). */
    static final String QC_BACKFILL_LOGGER = "gy.gov.moh.nphrl.labplatform.qc.internal.QcBackfill";

    static final String QC_BACKFILL_COMPLETE = "QC backfill complete";

    /**
     * The limit of each of two separate waits after the context has started (check 1, plan S3.7): first for the
     * backfill's "complete" line, then for readiness UP.
     */
    private static final Duration READY_WITHIN = Duration.ofSeconds(300);

    /** The departments of the seed: code, a login that reads its dashboard, id. */
    private record Department(String code, String head, UUID id) {}

    private static final List<Department> DEPARTMENTS = List.of(
            new Department(SeededDepartments.HAEM_CHEM_CODE, HAEM_CHEM_HEAD, SeededDepartments.HAEM_CHEM_ID),
            new Department(SeededDepartments.SEROLOGY_CODE, SEROLOGY_HEAD, SeededDepartments.SEROLOGY_ID),
            new Department(SeededDepartments.MICRO_CODE, "micro.head", SeededDepartments.MICRO_ID));

    /**
     * The application's only {@code Clock} bean, at 07:00 Guyana time on the day after {@code labplatform.seed.anchor}.
     * Creating it reads the wall clock (the lower bound of the processing times) and starts listening to the seed's and
     * the backfill's log lines; both happen before the start-up seed, which needs the clock.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class DayAfterTheAnchor {

        @Bean
        Watch earlyCaseWatch(Environment environment) {
            return new Watch(LocalDate.parse(environment.getRequiredProperty("labplatform.seed.anchor")));
        }

        @Bean
        Clock earlyCaseClock(Watch watch) {
            return watch.start();
        }
    }

    /** What the test reads around the start-up seed and the backfill of one anchor's context. */
    static final class Watch implements DisposableBean {

        private final LocalDate anchor;
        private final List<String> lines = new CopyOnWriteArrayList<>();
        private final AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                lines.add(event.getFormattedMessage());
            }
        };
        private volatile Instant beforeSeed;
        private volatile Instant afterBackfill;

        Watch(LocalDate anchor) {
            this.anchor = anchor;
        }

        Clock start() {
            // Stored values have microsecond precision: truncating the bound keeps it at or before every later value.
            beforeSeed = Instant.now().truncatedTo(ChronoUnit.MICROS);
            appender.setName("early-case-seed-" + anchor);
            appender.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
            appender.start();
            loggers().forEach(logger -> logger.addAppender(appender));
            return Clock.fixed(seedMoment(anchor), ZoneOffset.UTC);
        }

        @Override
        public void destroy() {
            loggers().forEach(logger -> logger.detachAppender(appender));
            appender.stop();
        }

        private static Stream<Logger> loggers() {
            return Stream.of(SyntheticSeeder.class.getName(), QC_BACKFILL_LOGGER)
                    .map(name -> (Logger) LoggerFactory.getLogger(name));
        }
    }

    /** 07:00 Guyana time on the day after {@code anchor}: the seed's "now" in the early case. */
    static Instant seedMoment(LocalDate anchor) {
        return anchor.plusDays(1).atTime(7, 0).atZone(SeedContext.ZONE).toInstant();
    }

    protected final LocalDate anchor;

    /** Midnight at the start of the anchor day, Guyana time. */
    protected final Instant anchorDayStart;

    /** Midnight at the end of the anchor day, Guyana time (exclusive). */
    protected final Instant anchorDayEnd;

    private final Instant seedMoment;

    @Autowired
    private Watch watch;

    @Autowired
    private Clock clock;

    @Autowired
    private ResultForms resultForms;

    @Autowired
    private IsolateVocabularies isolateVocabularies;

    @Autowired
    private Facilities facilities;

    @Autowired
    private PlatformTransactionManager transactionManager;

    protected EarlyCaseSeedIT(LocalDate anchor) {
        this.anchor = anchor;
        this.anchorDayStart = anchor.atStartOfDay(SeedContext.ZONE).toInstant();
        this.anchorDayEnd = anchor.plusDays(1).atStartOfDay(SeedContext.ZONE).toInstant();
        this.seedMoment = seedMoment(anchor);
    }

    /**
     * Once per context: waits until "QC backfill complete" is logged after the start-up seed, then reads the wall clock
     * (the upper bound of the processing times), and waits until readiness is UP.
     */
    @BeforeEach
    void waitForTheSeedAndTheBackfill() throws Exception {
        assertThat(watch.anchor).isEqualTo(anchor);
        assertThat(clock.instant()).isEqualTo(seedMoment);
        if (watch.afterBackfill != null) {
            return;
        }
        Awaitility.await()
                .atMost(READY_WITHIN)
                .pollInterval(Duration.ofMillis(200))
                .until(() -> watch.lines.stream().anyMatch(line -> line.startsWith(QC_BACKFILL_COMPLETE)));
        watch.afterBackfill = Instant.now();

        // The seed ran at start-up, once, with the anchor and the cutoff at the end of the anchor day.
        assertThat(watch.lines)
                .filteredOn(line -> line.startsWith(SyntheticSeeder.COMPLETE_MESSAGE))
                .singleElement()
                .asString()
                .contains("(anchor " + anchor + ", seed " + SeedContext.SEED + ", cutoff " + anchorDayEnd + ")");
        Awaitility.await()
                .atMost(READY_WITHIN)
                .pollInterval(Duration.ofMillis(500))
                .until(() -> mockMvc.perform(get("/actuator/health/readiness"))
                                .andReturn()
                                .getResponse()
                                .getStatus()
                        == 200);
    }

    // ---- the column guard ----

    @Test
    @Order(1)
    void everyTimestamptzColumnIsOnExactlyOneOfTheFourLists() {
        List<String> listed = Stream.of(EVENT_TIME, PROCESSING_TIME, START_UP_BOOKKEEPING, LIVE_ENTRY_ONLY)
                .flatMap(List::stream)
                .toList();
        assertThat(listed).as("no column on two lists").doesNotHaveDuplicates().hasSize(52);

        List<String> columns = jdbc.sql("""
                        SELECT table_name || '.' || column_name FROM information_schema.columns
                         WHERE table_schema = 'public' AND data_type = 'timestamp with time zone'
                        """).query(String.class).list();

        assertThat(columns)
                .as("every timestamptz column of schema public is placed on one of the four lists, and every listed"
                        + " column exists; a new column must be placed")
                .containsExactlyInAnyOrderElementsOf(listed);
    }

    // ---- event time ----

    @Test
    @Order(2)
    void noEventTimeIsAfterTheEndOfTheAnchorDayOrTheSeedMoment() {
        for (String column : EVENT_TIME) {
            Bounds bounds = bounds(column);
            if (!column.equals("qc_lot.valid_to")) {
                assertThat(bounds.values()).as("%s has values", column).isPositive();
            }
            if (bounds.values() == 0) {
                continue;
            }
            assertThat(bounds.max())
                    .as("%s: nothing on the day after the anchor %s", column, anchor)
                    .isBefore(anchorDayEnd)
                    .isBeforeOrEqualTo(seedMoment);
        }
        // The previous lots of the lot change have an end; the current lots none.
        assertThat(bounds("qc_lot.valid_to").values()).isPositive();
        assertThat(count("SELECT count(*) FROM qc_lot WHERE valid_to IS NULL")).isPositive();
    }

    // ---- processing time ----

    @Test
    @Order(2)
    void processingTimesLieBetweenTheStartOfTheSeedAndTheEndOfTheBackfill() {
        Instant before = watch.beforeSeed;
        Instant after = watch.afterBackfill;
        assertThat(before).isNotNull().isBefore(after);
        for (String column : PROCESSING_TIME) {
            Bounds bounds = bounds(column);
            assertThat(bounds.values()).as("%s has values", column).isPositive();
            assertThat(bounds.min())
                    .as("%s: not before the wall clock read before the seed (%s)", column, before)
                    .isAfterOrEqualTo(before)
                    .as("%s: after the end of the anchor day %s", column, anchor)
                    .isAfter(anchorDayEnd);
            assertThat(bounds.max())
                    .as("%s: not after the wall clock read once the backfill was complete (%s)", column, after)
                    .isBeforeOrEqualTo(after);
        }
        assertThat(count("SELECT count(*) FROM qc_measurement WHERE evaluated_at IS NULL"))
                .as("the backfill evaluated every reading")
                .isZero();
        // On a fresh database every audit row was written in this run: the backfill's findings and the planted actions,
        // and (stage 6, M6.2) the start-up's reference release rows, checked apart below.
        assertThat(jdbc.sql("SELECT DISTINCT action FROM audit_event WHERE action <> 'REFERENCE_RELEASE_LOADED'")
                        .query(String.class)
                        .list())
                .containsExactlyInAnyOrder("QC_RUN_REJECT_RULES_ADDED", "QC_CORRECTIVE_ACTION_RECORDED");
    }

    /**
     * Stage 6, M6.2: the start-up stored every shipped reference release and wrote one audit row for each, a system row
     * (no actor, no department, {@code "source": "config-load"}). Their number equals the stored releases, so no later
     * step that ships a release changes this case; their {@code occurred_at} is checked with every other audit row by
     * the processing-time case above.
     */
    @Test
    @Order(2)
    void theReferenceReleaseRowsAreOnePerStoredReleaseEachASystemRow() {
        long releases = count("SELECT count(*) FROM reference_release");
        assertThat(releases).as("the shipped releases were stored").isPositive();
        assertThat(count("SELECT count(*) FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED'"))
                .isEqualTo(releases);
        assertThat(count("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED'
                           AND actor_id IS NULL AND department_id IS NULL AND diff->>'source' = 'config-load'
                           AND entity_type = 'REFERENCE_RELEASE'
                           AND entity_id IN (SELECT id FROM reference_release)
                        """))
                .as("each a system row of no department, naming its stored release")
                .isEqualTo(releases);
    }

    // ---- live entry only, and no alert ----

    @Test
    @Order(2)
    void theLiveEntryTablesAreEmpty() {
        Set<String> tables = LIVE_ENTRY_ONLY.stream()
                .map(column -> column.substring(0, column.indexOf('.')))
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(tables)
                .containsExactly(
                        "alert_event",
                        "idempotency_record",
                        "import_batch",
                        "import_write",
                        "job",
                        "notification",
                        "operation",
                        "operation_lease",
                        "user_session");
        for (String table : tables) {
            assertThat(count("SELECT count(*) FROM " + table)).as(table).isZero();
        }
    }

    @Test
    @Order(2)
    void noAlertIsRaised() {
        assertThat(count("SELECT count(*) FROM alert_event")).isZero();
        assertThat(count("SELECT count(*) FROM notification")).isZero();
    }

    // ---- the anchor day in full ----

    /**
     * Per department, the samples received and the results entered on the anchor day are the generators' own for the
     * same anchor with the cutoff at the end of the day; Serology's include the seeded HIV ELISA results, which the
     * clinical generator writes (those entered after the cutoff are left out by it).
     */
    @Test
    @Order(3)
    void theAnchorDayIsThereInFull() {
        SeedContext endOfDay = SeedContext.of(anchor, anchorDayEnd);
        assertThat(endOfDay)
                .as("the seed's own context: a run on the day after the anchor")
                .isEqualTo(SeedContext.of(anchor))
                .isEqualTo(SeedContext.of(anchor, seedMoment));

        ClinicalSeedData clinical = inSeedTransaction(
                () -> new ClinicalSeedGenerator().generate(ClinicalSeed.currentForms(resultForms), endOfDay));
        Set<String> clinicalCodes =
                clinical.patients().stream().map(Patient::patientCode).collect(Collectors.toSet());
        MicroSeedData micro = inSeedTransaction(() -> new MicroSeedGenerator()
                .generate(
                        MicroSeed.cultureForm(resultForms),
                        MicroSeed.cultureVocabulary(isolateVocabularies, MicroSeed.cultureForm(resultForms)),
                        MicroSeed.facilitiesByCode(facilities),
                        clinicalCodes,
                        endOfDay));

        Map<String, Long> expectedSamples = new TreeMap<>();
        Map<String, Long> expectedResults = new TreeMap<>();
        for (Department department : DEPARTMENTS) {
            expectedSamples.put(department.code(), 0L);
            expectedResults.put(department.code(), 0L);
        }
        clinical.samples().stream()
                .filter(sample -> onAnchorDay(sample.receivedAt()))
                .forEach(sample -> expectedSamples.merge(code(sample.departmentId()), 1L, Long::sum));
        micro.samples().stream()
                .filter(sample -> onAnchorDay(sample.receivedAt()))
                .forEach(sample -> expectedSamples.merge(SeededDepartments.MICRO_CODE, 1L, Long::sum));
        Stream.concat(clinical.results().stream(), micro.results().stream())
                .filter(result -> onAnchorDay(result.enteredAt()))
                .forEach(result -> expectedResults.merge(code(result.departmentId()), 1L, Long::sum));

        assertThat(storedOnAnchorDay("sample", "received_at"))
                .as("samples received on the anchor day %s, per department", anchor)
                .isEqualTo(expectedSamples);
        assertThat(storedOnAnchorDay("result", "entered_at"))
                .as("results entered on the anchor day %s, per department", anchor)
                .isEqualTo(expectedResults);
        assertThat(expectedSamples.values().stream().mapToLong(Long::longValue).sum())
                .as("seeded samples received on the anchor day")
                .isPositive();
        assertThat(expectedResults.values().stream().mapToLong(Long::longValue).sum())
                .as("seeded results entered on the anchor day")
                .isPositive();
    }

    // ---- the pages, through the API, with the clock still on the day after ----

    @Test
    @Order(4)
    void thePagesAnswerWithTheDayAfterTheAnchorAsTodaySoFar() throws Exception {
        String dayAfter = anchor.plusDays(1).toString();
        for (Department department : DEPARTMENTS) {
            for (String range : List.of("7d", "30d", "90d")) {
                MvcResult dashboard = getAs(
                        department.head(), "/api/v1/departments/" + department.code() + "/dashboard?range=" + range);
                assertThat(dashboard.getResponse().getStatus())
                        .as(
                                "%s dashboard %s: %s",
                                department.code(),
                                range,
                                dashboard.getResponse().getContentAsString())
                        .isEqualTo(200);
                assertThat(json(dashboard).at("/range/lastDay").asString())
                        .as("%s dashboard %s ends today, the day after the anchor", department.code(), range)
                        .isEqualTo(dayAfter);
            }
        }
        for (String range : List.of("7d", "30d", "90d")) {
            MvcResult hub = getAs(DIRECTOR, "/api/v1/hub?range=" + range);
            assertThat(hub.getResponse().getStatus())
                    .as("hub %s: %s", range, hub.getResponse().getContentAsString())
                    .isEqualTo(200);
            List<String> panels = new ArrayList<>();
            json(hub)
                    .get("departments")
                    .forEach(panel -> panels.add(panel.get("department").asString()));
            assertThat(panels).as("hub %s", range).containsExactly("haem-chem", "micro", "serology");
        }
        for (Department department : DEPARTMENTS.subList(0, 2)) {
            MvcResult runs = getAs(department.head(), "/api/v1/qc/runs?department=" + department.code() + "&size=1");
            assertThat(runs.getResponse().getStatus())
                    .as("%s QC runs: %s", department.code(), runs.getResponse().getContentAsString())
                    .isEqualTo(200);
            JsonNode newest = json(runs).at("/items/0");
            assertThat(newest.isMissingNode())
                    .as("%s has QC runs", department.code())
                    .isFalse();
            assertThat(LocalDate.ofInstant(Instant.parse(newest.get("runAt").asString()), SeedContext.ZONE))
                    .as("%s: the newest QC run is on the anchor day", department.code())
                    .isEqualTo(anchor);
        }
        MvcResult readiness = mockMvc.perform(get("/actuator/health/readiness")).andReturn();
        assertThat(readiness.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(readiness).get("status").asString()).isEqualTo("UP");
    }

    // ---- helpers ----

    /** Count of non-null values, with their minimum and maximum. */
    record Bounds(long values, Instant min, Instant max) {}

    /** {@code column} is {@code table.column}, one of the constant lists above. */
    protected Bounds bounds(String column) {
        String table = column.substring(0, column.indexOf('.'));
        String name = column.substring(column.indexOf('.') + 1);
        return jdbc.sql("SELECT count(" + name + "), min(" + name + "), max(" + name + ") FROM " + table)
                .query((rs, n) -> new Bounds(
                        rs.getLong(1),
                        instant(rs.getObject(2, OffsetDateTime.class)),
                        instant(rs.getObject(3, OffsetDateTime.class))))
                .single();
    }

    /** Per department code, the rows of {@code table} whose {@code column} falls on the anchor day. */
    private Map<String, Long> storedOnAnchorDay(String table, String column) {
        Map<String, Long> counts = new TreeMap<>();
        for (Department department : DEPARTMENTS) {
            counts.put(
                    department.code(),
                    jdbc.sql("SELECT count(*) FROM " + table + " WHERE department_id = :department AND " + column
                                    + " >= :from AND " + column + " < :to")
                            .param("department", department.id())
                            .param("from", anchorDayStart.atOffset(ZoneOffset.UTC))
                            .param("to", anchorDayEnd.atOffset(ZoneOffset.UTC))
                            .query(Long.class)
                            .single());
        }
        return counts;
    }

    private boolean onAnchorDay(Instant time) {
        return time != null && !time.isBefore(anchorDayStart) && time.isBefore(anchorDayEnd);
    }

    private static String code(UUID departmentId) {
        return DEPARTMENTS.stream()
                .filter(department -> department.id().equals(departmentId))
                .findFirst()
                .orElseThrow()
                .code();
    }

    protected long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private <T> T inSeedTransaction(Supplier<T> work) {
        return AccessContextHolder.callInSystemScope(
                "seed-test", () -> new TransactionTemplate(transactionManager).execute(status -> work.get()));
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }
}
