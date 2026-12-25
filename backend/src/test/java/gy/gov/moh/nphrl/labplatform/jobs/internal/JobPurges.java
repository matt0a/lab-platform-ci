package gy.gov.moh.nphrl.labplatform.jobs.internal;

import org.springframework.context.ApplicationContext;

/**
 * Test helper (review of unit M2-U3, the dedupe key's reach): runs the context's real daily purge now, for test helpers
 * outside this package that cannot name the package-private {@link JobMaintenance}. The purge reads the context's queue
 * clock, so a test moves that clock past a keeping time first. It refuses, as in production, inside an access scope or a
 * transaction.
 */
public final class JobPurges {

    private JobPurges() {}

    /**
     * Runs {@link JobMaintenance#purge()} of {@code context}.
     *
     * @return how many rows it removed, done and given-up together
     */
    public static int purgeNow(ApplicationContext context) {
        JobMaintenance.Purged purged = context.getBean(JobMaintenance.class).purge();
        return purged.done() + purged.failed();
    }
}
