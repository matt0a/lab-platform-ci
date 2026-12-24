package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.shared.BulkDataLoaded;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs every {@link SeedComponent} (plan S1.9/S1.10): a named infrastructure entry point that opens a
 * {@code SystemScope("seed")} (allow-listed in {@code DataAccessArchitectureTest}), then one transaction, so a seed
 * run is written completely or not at all. In that transaction:
 *
 * <ol>
 *   <li>an advisory lock serialises concurrent seed runs;
 *   <li>if any row the seed could touch has {@code is_synthetic = false}, it refuses ({@link SeedRefusedException})
 *       before writing or deleting anything;
 *   <li>with {@code reset}, every component deletes its synthetic rows (in reverse order);
 *   <li>each component whose data is absent is seeded; one whose data is present is left alone (idempotent);
 *   <li>after each component that wrote rows, the demo-data tables are analysed ({@link SeedJdbc#analyzeSeedTables()}),
 *       so the next component's checks, and the work that starts at the commit, are planned from the rows actually
 *       there;
 *   <li>if anything was written or reset, {@link BulkDataLoaded} ({@value #EVENT_SOURCE}) is published, still inside
 *       the transaction: derived data (the daily rollups, plan S2.4a) is invalidated with the write and rebuilt after
 *       the commit.
 * </ol>
 *
 * Logs the outcome as counts with the elapsed time ({@value #COMPLETE_MESSAGE} ...); never row contents. That line
 * names the random seed, the anchor and the cutoff (S2.14), which fully determine the rows, so it is the record of the
 * seed batch
 * (synthetic-data skill: "seed batch ID recorded"); the tables carry {@code is_synthetic} but no batch column.
 */
@Service
@SeedEnabled
class SyntheticSeeder {

    /** Start of the log line CI waits for (plan S1.15). */
    static final String COMPLETE_MESSAGE = "Synthetic seed complete";

    /** {@link BulkDataLoaded#source()} of the seed's event. */
    static final String EVENT_SOURCE = "seed";

    private static final Logger log = LoggerFactory.getLogger(SyntheticSeeder.class);

    private final List<SeedComponent> components;
    private final SeedJdbc jdbc;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    /**
     * @param components in {@code @Order}
     * @param clock the {@code Clock} bean if there is one, else the system clock: the seed's "now" (S2.14)
     */
    SyntheticSeeder(
            List<SeedComponent> components,
            SeedJdbc jdbc,
            PlatformTransactionManager transactionManager,
            ApplicationEventPublisher events,
            ObjectProvider<Clock> clock) {
        this.components = List.copyOf(components);
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.events = events;
        this.clock = clock.getIfAvailable(() -> Clock.system(SeedContext.ZONE));
    }

    /**
     * Seeds the 180 days ending on {@code anchor}, with patients, samples and results up to now: the cutoff is
     * captured once, here, from the clock (plan S2.14). QC rows are not cut ({@link SeedContext}: seed at or after
     * 11:30 on the anchor day to avoid future QC runs).
     *
     * @param reset delete the seed's synthetic rows first
     * @throws SeedRefusedException if {@code anchor} is after today in Guyana, or if the database holds non-synthetic
     *     rows (nothing is written or deleted)
     */
    SeedReport run(LocalDate anchor, boolean reset) {
        return run(anchor, clock.instant(), reset);
    }

    /**
     * Seeds the 180 days ending on {@code anchor} as a run started at {@code now}: no patient, sample or result after
     * {@code min(now, end of the anchor day)} is written (plan S2.14); QC rows are not cut (see {@link SeedContext}).
     * Tests pass a fixed {@code now}.
     *
     * @throws SeedRefusedException if {@code anchor} is after the Guyana date of {@code now}, or if the database holds
     *     non-synthetic rows (nothing is written or deleted)
     */
    SeedReport run(LocalDate anchor, Instant now, boolean reset) {
        if (anchor.isAfter(LocalDate.ofInstant(now, SeedContext.ZONE))) {
            throw new SeedRefusedException(SyntheticSeedRunner.FUTURE_ANCHOR);
        }
        SeedContext context = SeedContext.of(anchor, now);
        long started = System.nanoTime();
        List<ComponentReport> reports = AccessContextHolder.callInSystemScope(
                SeedJdbc.SCOPE_REASON,
                () -> Objects.requireNonNull(transaction.execute(status -> runInTransaction(context, reset))));
        SeedReport report = new SeedReport(reports, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        log.info(
                "{} in {} ms (anchor {}, seed {}, cutoff {}): {}",
                COMPLETE_MESSAGE,
                report.elapsedMillis(),
                anchor,
                context.seed(),
                context.cutoff(),
                report.summary());
        return report;
    }

    private List<ComponentReport> runInTransaction(SeedContext context, boolean reset) {
        jdbc.lock();
        if (jdbc.nonSyntheticRows() > 0) {
            throw new SeedRefusedException("The database holds rows that are not synthetic, so the synthetic seed"
                    + " refuses to write or delete anything.");
        }
        List<ComponentReport> reports = new ArrayList<>();
        Map<String, Map<String, Long>> deleted = new HashMap<>();
        if (reset) {
            for (SeedComponent component : components.reversed()) {
                deleted.put(component.name(), component.deleteSynthetic());
            }
        }
        for (SeedComponent component : components) {
            Map<String, Long> existing = component.counts();
            boolean present = existing.values().stream().anyMatch(count -> count > 0);
            if (present) {
                reports.add(new ComponentReport(component.name(), false, existing, deleted.get(component.name())));
                continue;
            }
            reports.add(new ComponentReport(
                    component.name(), true, component.seed(context), deleted.get(component.name())));
            // The next component's checks query the rows just loaded: give the planner their statistics now.
            jdbc.analyzeSeedTables();
        }
        if (reset || reports.stream().anyMatch(ComponentReport::wroteRows)) {
            events.publishEvent(new BulkDataLoaded(EVENT_SOURCE));
        }
        return reports;
    }

    /**
     * What one run did.
     *
     * @param elapsedMillis wall-clock time of the run
     */
    record SeedReport(List<ComponentReport> components, long elapsedMillis) {

        SeedReport {
            components = List.copyOf(components);
        }

        /**
         * E.g. {@code clinical: wrote 16155 patients, 22062 samples, 41602 results; qc: wrote 22 lots, 1260 runs,
         * 2520 measurements}. Counts only, never row contents.
         */
        String summary() {
            return components.stream().map(ComponentReport::summary).collect(Collectors.joining("; "));
        }

        ComponentReport component(String name) {
            return components.stream()
                    .filter(component -> component.name().equals(name))
                    .findFirst()
                    .orElseThrow();
        }
    }

    /**
     * One component's outcome.
     *
     * @param written true if it was seeded in this run, false if its data was already present
     * @param counts the rows written, or the rows already present
     * @param deleted rows deleted by a reset; null without reset
     */
    record ComponentReport(String name, boolean written, Map<String, Long> counts, Map<String, Long> deleted) {

        /** True if this run inserted at least one row (a component with nothing to write inserts none). */
        boolean wroteRows() {
            return written && counts.values().stream().anyMatch(count -> count > 0);
        }

        String summary() {
            String reset = deleted == null ? "" : "deleted " + describe(deleted) + ", then ";
            return name + ": " + reset
                    + (written
                            ? "wrote " + describe(counts)
                            : "already present (" + describe(counts) + "), nothing written");
        }

        private static String describe(Map<String, Long> counts) {
            return counts.entrySet().stream()
                    .map(entry -> entry.getValue() + " " + entry.getKey())
                    .collect(Collectors.joining(", "));
        }
    }
}
