package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.UUID;
import org.springframework.context.ApplicationContext;

/** What tests of the seed module need from the QC backfill's package-private classes. */
public final class QcBackfillTestAccess {

    private QcBackfillTestAccess() {}

    /** One real backfill unit of a test, on the calling thread, as the worker runs it. */
    public static void backfillUnit(ApplicationContext application, UUID departmentId, UUID testId) {
        QcEvaluationService service = application.getBean(QcEvaluationService.class);
        AccessContextHolder.runInSystemScope(
                "qc-interleaving-test", () -> service.backfill(new QcTestKey(departmentId, testId)));
    }

    /** Stops the worker as a shutdown does: a pass requested from now on never runs. */
    public static void stopWorker(ApplicationContext application) {
        try {
            application.getBean(QcBackfill.class).destroy();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while stopping the backfill worker");
        }
    }

    /** True while no pass is running or waiting to be retried. */
    public static boolean isIdle(ApplicationContext application) {
        return application.getBean(QcBackfill.class).isIdle();
    }
}
