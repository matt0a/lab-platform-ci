package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Run;
import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Row 33 of plan S3.13 (U4a4b, plan review round 2): the HIV Ag/Ab ELISA's planted runs and the corrective action of
 * the day-103 plant agree for every anchor weekday, Monday 2026-11-16 to Sunday 2026-11-22, on PostgreSQL 17 through
 * the QC evaluation service. The ELISA runs on working days only, so "N days after the test's first run" (the
 * corrective-action lookup's count, rolled forward to the test's next run day, U4a4a) and seed day N differ with the
 * anchor's weekday; {@code QcSeedServiceEvaluationIT} and {@code QcSeedBackfillIT} hold the golden anchor (a Monday)
 * only, where both agree.
 *
 * <p>For each anchor the application's only {@code Clock} is fixed at 12:00 Guyana time on the anchor day and the QC
 * backfill is off: the test deletes the synthetic QC rows, writes the QC seed of Serology's {@code hiv_elisa} only,
 * evaluates the test in a department task scope, and runs the seed's corrective actions
 * ({@link PlantedCorrectiveActions#afterEvaluated}) in a system scope and transaction, as the backfill unit does. The
 * expected dates are worked out here by hand from the anchor, with a plain weekday loop.
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=fake-test-only-elisa-sweep-jwt-secret-000000000000000000",
            "labplatform.seed.user-password=fake-test-only-elisa-sweep-password",
            "labplatform.qc.backfill.enabled=false",
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
@Import({TestcontainersConfiguration.class, QcSeedElisaAnchorSweepIT.SweepClock.class})
class QcSeedElisaAnchorSweepIT {

    /** The application's clock: set to noon on each anchor day. */
    static final AtomicReference<Instant> NOW = new AtomicReference<>(Instant.now());

    private static final String ELISA = "hiv_elisa";

    @TestConfiguration(proxyBeanMethods = false)
    static class SweepClock {

        @Bean
        Clock elisaSweepClock() {
            return new SettableClock(ZoneOffset.UTC);
        }
    }

    /** A clock that reads {@link #NOW}. */
    static final class SettableClock extends Clock {

        private final ZoneId zone;

        SettableClock(ZoneId zone) {
            this.zone = zone;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId other) {
            return new SettableClock(other);
        }

        @Override
        public Instant instant() {
            return NOW.get();
        }
    }

    /** The seven anchor weekdays: Monday 2026-11-16 (the golden anchor) to Sunday 2026-11-22. */
    static Stream<LocalDate> anchors() {
        return Stream.iterate(LocalDate.of(2026, 11, 16), day -> day.plusDays(1))
                .limit(7);
    }

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JdbcTemplate template;

    @Autowired
    private BoundedLockWaits lockWaits;

    @Autowired
    private EntryProperties entry;

    @Autowired
    private QcConfigDirectory qcConfig;

    @Autowired
    private QcEvaluationService evaluation;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private Clock clock;

    @ParameterizedTest
    @MethodSource("anchors")
    void thePlantedRunsAndTheActionAgreeForEveryAnchorWeekday(LocalDate anchor) {
        Instant noon = anchor.atTime(12, 0).atZone(SeedContext.ZONE).toInstant();
        NOW.set(noon);
        assertThat(clock.instant()).isEqualTo(noon);
        SeedJdbc seedJdbc = new SeedJdbc(jdbc, template, "PT30S", lockWaits, entry);
        UUID serology = SeededDepartments.SEROLOGY_ID;

        UUID test = seedElisaOnly(seedJdbc, SeedContext.of(anchor, clock.instant()));
        AccessContextHolder.callInDepartmentTask(
                serology, "qc-seed-test", Set.of(Permission.QC_ENTER), () -> evaluation.reevaluate(serology, test));
        PlantedCorrectiveActions actions = new PlantedCorrectiveActions(qcConfig, seedJdbc);
        AccessContextHolder.callInSystemScope(
                "qc-backfill",
                () -> new TransactionTemplate(transactionManager).execute(status -> {
                    actions.afterEvaluated(serology, test, evaluation);
                    return null;
                }));

        // By hand: day 0 is anchor - 179; the first ELISA run is on the first weekday from it.
        LocalDate first = weekdayOnOrAfter(anchor.minusDays(179));
        LocalDate closed = weekdayOnOrAfter(first.plusDays(103));
        LocalDate open = weekdayOnOrAfter(first.plusDays(137));
        String why = "anchor " + anchor + " (" + anchor.getDayOfWeek() + ")";

        List<Map<String, Object>> runs =
                jdbc.sql("""
                        SELECT (r.run_at AT TIME ZONE 'America/Guyana')::date AS day, r.status, r.review_state,
                               (SELECT count(*) FROM qc_corrective_action a WHERE a.qc_run_id = r.id) AS actions,
                               (SELECT min(a.action) FROM qc_corrective_action a WHERE a.qc_run_id = r.id) AS action
                          FROM qc_run r
                         WHERE r.test_definition_id = :test
                         ORDER BY r.run_at
                        """).param("test", test).query().listOfRows();

        assertThat(runs).as(why).hasSize(workingDays(anchor));
        assertThat(runs)
                .as(why)
                .allSatisfy(run -> assertThat(day(run).getDayOfWeek()).isNotIn(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        assertThat(day(runs.getFirst())).as(why).isEqualTo(first);
        assertThat(runs)
                .as(why + ": exactly two rejected runs")
                .filteredOn(run -> "REJECTED".equals(run.get("status")))
                .extracting(QcSeedElisaAnchorSweepIT::day)
                .containsExactly(closed, open);
        Map<String, Object> closedRun = runOn(runs, closed);
        assertThat(closedRun.get("review_state")).as(why).isEqualTo("CLOSED");
        assertThat(closedRun.get("actions")).as(why).isEqualTo(1L);
        assertThat(closedRun.get("action")).as(why).isEqualTo(PlantedQcProblems.ELISA_ACTION_TEXT);
        Map<String, Object> openRun = runOn(runs, open);
        assertThat(openRun.get("review_state")).as(why).isEqualTo("OPEN");
        assertThat(openRun.get("actions")).as(why).isEqualTo(0L);
        assertThat(runs)
                .as(why + ": every other ELISA run is accepted")
                .filteredOn(run -> !day(run).equals(closed) && !day(run).equals(open))
                .allSatisfy(run -> {
                    assertThat(run.get("status")).isEqualTo("ACCEPTED");
                    assertThat(run.get("review_state")).isEqualTo("NONE");
                    assertThat(run.get("actions")).isEqualTo(0L);
                });
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM qc_measurement m JOIN qc_run r ON r.id = m.qc_run_id
                         WHERE r.test_definition_id = :test AND cardinality(m.violations) > 0
                        """).param("test", test).query(Long.class).single())
                .as(why + ": the antigen positive control, then both negative controls")
                .isEqualTo(3);
    }

    /**
     * Deletes the synthetic QC rows (and what depends on them) and writes the QC seed of {@code hiv_elisa} only, in
     * the seed's scope and one transaction. Returns the test's id.
     */
    private UUID seedElisaOnly(SeedJdbc seedJdbc, SeedContext context) {
        QcSeed qcSeed = new QcSeed(qcConfig, seedJdbc);
        return AccessContextHolder.callInSystemScope(
                SeedJdbc.SCOPE_REASON,
                () -> new TransactionTemplate(transactionManager).execute(status -> {
                    qcSeed.deleteSynthetic();
                    assertThat(qcSeed.counts().values()).containsOnly(0L);
                    QcSeedData all = new QcSeedGenerator().generate(qcConfig.findAll(), context);
                    UUID test = all.lots().stream()
                            .filter(lot -> lot.testCode().equals(ELISA))
                            .map(Lot::testDefinitionId)
                            .findFirst()
                            .orElseThrow();
                    List<Lot> lots = all.lots().stream()
                            .filter(lot -> lot.testDefinitionId().equals(test))
                            .toList();
                    List<Run> runs = all.runs().stream()
                            .filter(run -> run.testDefinitionId().equals(test))
                            .toList();
                    List<Measurement> readings = all.measurements().stream()
                            .filter(m -> m.testDefinitionId().equals(test))
                            .toList();
                    assertThat(lots).hasSize(4);
                    seedJdbc.insertQcLots(lots);
                    seedJdbc.insertQcRuns(runs);
                    seedJdbc.insertQcMeasurements(readings, SeedUsers.dataEntryUsers(seedJdbc));
                    return test;
                }));
    }

    private static Map<String, Object> runOn(List<Map<String, Object>> runs, LocalDate day) {
        return runs.stream().filter(run -> day(run).equals(day)).findFirst().orElseThrow();
    }

    private static LocalDate day(Map<String, Object> run) {
        Object day = run.get("day");
        return day instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) day;
    }

    /** The first Monday-to-Friday date on or after {@code day}, by a plain weekday loop. */
    private static LocalDate weekdayOnOrAfter(LocalDate day) {
        LocalDate candidate = day;
        while (candidate.getDayOfWeek() == DayOfWeek.SATURDAY || candidate.getDayOfWeek() == DayOfWeek.SUNDAY) {
            candidate = candidate.plusDays(1);
        }
        return candidate;
    }

    /** Monday-to-Friday days of the 180-day window ending on {@code anchor}. */
    private static int workingDays(LocalDate anchor) {
        int days = 0;
        for (LocalDate day = anchor.minusDays(179); !day.isAfter(anchor); day = day.plusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days++;
            }
        }
        return days;
    }
}
