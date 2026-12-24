package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.CompletedEventPublications;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Recovery of the event publication registry (plan §2.2, step S2.4b), a named infrastructure entry point that opens
 * {@code SystemScope("registry-resubmit")} (allow-listed in {@code DataAccessArchitectureTest}). Every five minutes:
 *
 * <ol>
 *   <li>Incomplete publications older than {@link #RESUBMIT_OLDER_THAN} are delivered again. Delivery is asynchronous
 *       and the listeners are idempotent, so delivering one that is still running changes no totals.
 *   <li>Completed publications older than {@link #KEEP_COMPLETED} are deleted.
 * </ol>
 *
 * <p>Two settings in {@code application.yaml} complete the recovery. Outstanding publications are delivered again when
 * the application starts ({@code spring.modulith.events.republish-outstanding-events-on-restart}). And Spring Modulith
 * never resubmits a publication whose status is {@code RESUBMITTED}, so one interrupted right after being resubmitted
 * would stay undelivered for good: its staleness monitor ({@code spring.modulith.events.staleness.*}) marks publications
 * still in flight after two minutes as failed, which makes them eligible here.
 */
@Component
class EventRegistryMaintenance {

    static final String SCOPE_REASON = "registry-resubmit";

    static final Duration RESUBMIT_OLDER_THAN = Duration.ofMinutes(2);

    static final Duration KEEP_COMPLETED = Duration.ofDays(7);

    /** Every five minutes; {@code labplatform.events.recovery-cron} replaces it ({@code -} switches it off). */
    static final String RECOVERY_CRON = "0 */5 * * * *";

    private static final Logger log = LoggerFactory.getLogger(EventRegistryMaintenance.class);

    private final IncompleteEventPublications incomplete;
    private final CompletedEventPublications completed;

    EventRegistryMaintenance(IncompleteEventPublications incomplete, CompletedEventPublications completed) {
        this.incomplete = incomplete;
        this.completed = completed;
    }

    @Scheduled(cron = "${labplatform.events.recovery-cron:" + RECOVERY_CRON + "}", zone = "UTC")
    void scheduled() {
        try {
            recover();
        } catch (RuntimeException failure) {
            // The next run tries again; the publications stay in the registry.
            log.warn("Event registry recovery failed ({})", failure.getClass().getSimpleName());
        }
    }

    /** One recovery run. */
    void recover() {
        AccessContextHolder.runInSystemScope(SCOPE_REASON, () -> {
            incomplete.resubmitIncompletePublicationsOlderThan(RESUBMIT_OLDER_THAN);
            completed.deletePublicationsOlderThan(KEEP_COMPLETED);
        });
    }
}
