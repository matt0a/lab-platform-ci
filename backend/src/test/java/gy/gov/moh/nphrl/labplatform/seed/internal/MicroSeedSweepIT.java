package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricsProbe;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import gy.gov.moh.nphrl.labplatform.testsupport.LetterRows;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The planted Microbiology stories across a sweep of anchors (plan S3b.8): 1 to 9 December 2026, where the last
 * calendar month is a few days long, and a first-of-month day (1 January 2027, also a year edge). Calendar-month
 * buckets are cut at the period's edges, so the stories must hold whatever the anchor. For each anchor the
 * application's only {@code Clock} is fixed at 12:00 Guyana time on the anchor day, for both the seed (its cutoff,
 * S2.14: these anchors are otherwise in the future and refused) and the metrics (the {@code 90d} preset ends on the
 * anchor). The early mode (plan S3.7) fixes it at 07:00 Guyana time on the day after the anchor instead. Only
 * Microbiology is seeded here, on a database of its own (the full multi-department seed runs at the golden anchor,
 * {@code MicroSeedIT}); each anchor's reset deletes the seed's made-up facilities (D66) and its seed creates them
 * again. One extra anchor can be added for a local run ({@link #EXTRA_ANCHOR_PROPERTY}).
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=fake-test-only-micro-sweep-jwt-secret-0000000000000000",
            "labplatform.seed.user-password=fake-test-only-micro-sweep-password",
            "labplatform.qc.backfill.enabled=false",
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
@Import({TestcontainersConfiguration.class, MicroSeedSweepIT.SweepClock.class})
class MicroSeedSweepIT {

    /** The application's clock: set to noon on each anchor day. */
    static final AtomicReference<Instant> NOW = new AtomicReference<>(Instant.now());

    @TestConfiguration(proxyBeanMethods = false)
    static class SweepClock {

        @Bean
        Clock sweepClock() {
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

    /**
     * Test-only (plan S3.7, "Demo date and the Microbiology seed"): one extra anchor, {@code YYYY-MM-DD}, added to
     * {@link #anchors()} for both modes. Passed only on the command line of a local run, e.g.
     * {@code -Dlabplatform.test.micro-sweep.extra-anchor=YYYY-MM-DD}; its value is never written into the repository
     * (D96). Unset, the sweep is the fixed anchors only. A value that is not a date fails the sweep.
     */
    static final String EXTRA_ANCHOR_PROPERTY = "labplatform.test.micro-sweep.extra-anchor";

    static Stream<LocalDate> anchors() {
        Stream<LocalDate> fixed = Stream.concat(
                Stream.iterate(LocalDate.of(2026, 12, 1), day -> day.plusDays(1))
                        .limit(9),
                Stream.of(LocalDate.of(2027, 1, 1)));
        String extra = System.getProperty(EXTRA_ANCHOR_PROPERTY);
        if (extra == null || extra.isBlank()) {
            return fixed;
        }
        return Stream.concat(fixed, Stream.of(LocalDate.parse(extra.strip()))).distinct();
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
    private ResultForms resultForms;

    @Autowired
    private IsolateVocabularies isolateVocabularies;

    @Autowired
    private Facilities facilities;

    @Autowired
    private AccessContextBuilder accessContexts;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private Clock clock;

    @Autowired
    private ApplicationContext context;

    @ParameterizedTest
    @MethodSource("anchors")
    void thePlantedStoriesHoldThroughTheMetrics(LocalDate anchor) {
        Instant noon = anchor.atTime(12, 0).atZone(SeedContext.ZONE).toInstant();
        NOW.set(noon);
        assertThat(clock.instant()).isEqualTo(noon);

        Map<String, Long> written = seedMicrobiologyOnly(SeedContext.of(anchor, clock.instant()));

        assertThat(written.get("samples")).isGreaterThan(3000);
        assertThat(jdbc.sql("SELECT count(*) FROM sample WHERE department_id <> :micro")
                        .param("micro", SeededDepartments.MICRO_ID)
                        .query(Long.class)
                        .single())
                .as("Microbiology only")
                .isZero();
        assertThat(jdbc.sql("SELECT max(received_at) FROM sample")
                        .query(java.time.OffsetDateTime.class)
                        .single()
                        .toInstant())
                .isBeforeOrEqualTo(noon);

        MicroStoryAssertions stories = stories(anchor);
        stories.esblRise();
        stories.creCluster(true);
        stories.contamination();
        stories.thirtyRule();
        stories.volumes(jdbc, false);
        stories.facilitiesAndNoAlerts(jdbc);
        stories.storiesSitAtMadeUpFacilities(jdbc);
        stories.realFacilitiesShowNoResistanceThatStandsOut();
        // S3b.13 U4b: the seeded susceptibility results at every anchor of the sweep.
        assertThat(written.get(MicroSeed.LETTERS)).isGreaterThan(5000);
        stories.seededLetters(jdbc);
    }

    /**
     * Plan S3.7, "Data on the day", early case, check 2: the database is seeded on the morning after the anchor (the
     * clock at 07:00 Guyana time on the day after), so the seed's cutoff is the end of the anchor day and the presets end
     * on the day after. The stories run twice: with the anchor as the windows' last day (custom ranges), and with the
     * day after as the last day, as the demo's presets show it (the {@code 90d} preset ending today). Volumes and the
     * facility checks run once; once per anchor also the made-up facilities and the seeded letters (no Enterobacterales
     * at a real facility with a carbapenem I or R). A story or safeguard that fails only on the shifted window is a seed
     * finding (D66).
     */
    @ParameterizedTest
    @MethodSource("anchors")
    void thePlantedStoriesHoldInTheEarlyCase(LocalDate anchor) {
        Instant sevenNextMorning =
                anchor.plusDays(1).atTime(7, 0).atZone(SeedContext.ZONE).toInstant();
        NOW.set(sevenNextMorning);
        assertThat(clock.instant()).isEqualTo(sevenNextMorning);
        SeedContext seedContext = SeedContext.of(anchor, clock.instant());
        assertThat(seedContext).as("the cutoff is the end of the anchor day").isEqualTo(SeedContext.of(anchor));

        Map<String, Long> written = seedMicrobiologyOnly(seedContext);

        assertThat(written.get("samples")).isGreaterThan(3000);
        assertThat(jdbc.sql("SELECT count(*) FROM sample WHERE department_id <> :micro")
                        .param("micro", SeededDepartments.MICRO_ID)
                        .query(Long.class)
                        .single())
                .as("Microbiology only")
                .isZero();
        assertThat(jdbc.sql("SELECT max(received_at) FROM sample")
                        .query(java.time.OffsetDateTime.class)
                        .single()
                        .toInstant())
                .as("nothing received on the day after the anchor %s", anchor)
                .isBefore(seedContext.end());

        MicroStoryAssertions onTheAnchor = stories(anchor);
        onTheAnchor.esblRise();
        onTheAnchor.creCluster(false);
        onTheAnchor.contamination();
        onTheAnchor.thirtyRule();
        onTheAnchor.realFacilitiesShowNoResistanceThatStandsOut();

        MicroStoryAssertions onTheDayAfter = stories(anchor.plusDays(1));
        onTheDayAfter.esblRise();
        onTheDayAfter.creCluster(true);
        onTheDayAfter.contamination();
        onTheDayAfter.thirtyRule();
        onTheDayAfter.realFacilitiesShowNoResistanceThatStandsOut();

        onTheAnchor.volumes(jdbc, true);
        onTheAnchor.facilitiesAndNoAlerts(jdbc);
        onTheAnchor.storiesSitAtMadeUpFacilities(jdbc);
        assertThat(written.get(MicroSeed.LETTERS)).isGreaterThan(5000);
        onTheAnchor.seededLetters(jdbc);
    }

    /**
     * Deletes the Microbiology rows and the made-up facilities and seeds them again for {@code seedContext}, in the
     * seed's order (facilities first, deleted last), in one transaction.
     */
    private Map<String, Long> seedMicrobiologyOnly(SeedContext seedContext) {
        SeedJdbc seedJdbc = new SeedJdbc(jdbc, template, "PT30S", lockWaits, entry);
        MadeUpFacilitiesSeed madeUp = new MadeUpFacilitiesSeed(seedJdbc);
        MicroSeed micro = new MicroSeed(resultForms, isolateVocabularies, facilities, seedJdbc);
        // Stage 7, M7.6a: the new tables' synthetic rows first, committed before the transaction, with this context's
        // client (5f (h)'s owner rule moves the call later), so the delete below meets no susceptibility test, before
        // step M7.7a and after it.
        LetterRows.deleteSyntheticOfDepartment(jdbc, SeededDepartments.MICRO_ID);
        return AccessContextHolder.callInSystemScope(
                SeedJdbc.SCOPE_REASON,
                () -> new TransactionTemplate(transactionManager).execute(status -> {
                    micro.deleteSynthetic();
                    madeUp.deleteSynthetic();
                    assertThat(micro.counts().values()).containsOnly(0L);
                    assertThat(madeUp.counts().values()).containsOnly(0L);
                    madeUp.seed(seedContext);
                    return micro.seed(seedContext);
                }));
    }

    private MicroStoryAssertions stories(LocalDate anchor) {
        AmrMetricsProbe probe = new AmrMetricsProbe(context);
        UUID head = jdbc.sql("SELECT id FROM app_user WHERE username = 'micro.head'")
                .query(UUID.class)
                .single();
        AccessContext access = accessContexts.forUser(head).orElseThrow().access();
        return new MicroStoryAssertions(
                anchor,
                (metric, range, from, to, groupBy, facility) ->
                        probe.metric(access, metric, range, from, to, groupBy, facility));
    }
}
