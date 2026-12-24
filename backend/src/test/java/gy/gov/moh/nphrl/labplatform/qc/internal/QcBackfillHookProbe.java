package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcPostEvaluationHook;
import gy.gov.moh.nphrl.labplatform.qc.QcSyntheticCorrectiveActions;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * A test-only {@link QcPostEvaluationHook} (S2.6b review, round 2): does nothing unless armed for one test, then, in
 * that test's next backfill unit, records a synthetic corrective action on the run of a given day, the way the
 * synthetic seed's hook does. Lets the shared test context prove that the actions commit with the evaluation.
 *
 * <p>Imported by {@code DepartmentIsolationIT}, so every subclass shares one context with it.
 */
@TestConfiguration(proxyBeanMethods = false)
public class QcBackfillHookProbe {

    @Bean
    Probe qcBackfillHookProbe() {
        return new Probe();
    }

    /** One armed action at a time. Thread-safe: the backfill runs on its own thread. */
    public static class Probe implements QcPostEvaluationHook {

        record Armed(UUID testDefinitionId, int runDay, UUID recordedBy, String action) {}

        private final AtomicReference<Armed> armed = new AtomicReference<>();

        /** The next backfill unit of {@code testDefinitionId} records {@code action} on its run of {@code runDay}. */
        void armAction(UUID testDefinitionId, int runDay, UUID recordedBy, String action) {
            armed.set(new Armed(
                    Objects.requireNonNull(testDefinitionId), runDay, Objects.requireNonNull(recordedBy), action));
        }

        void disarm() {
            armed.set(null);
        }

        /** 0: the shared context's reads never wait for a post-evaluation phase. */
        @Override
        public int version() {
            return 0;
        }

        @Override
        public void afterEvaluated(
                UUID departmentId, UUID testDefinitionId, QcSyntheticCorrectiveActions correctiveActions) {
            Armed current = armed.get();
            if (current != null
                    && current.testDefinitionId().equals(testDefinitionId)
                    && armed.compareAndSet(current, null)) {
                correctiveActions.recordOnOpenSyntheticRuns(
                        departmentId, testDefinitionId, current.runDay(), current.recordedBy(), current.action());
            }
        }
    }
}
