package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleRegistered;
import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Test-only hook into the create transactions (plan steps S1.8b, S2.6a): a synchronous listener for
 * {@link SampleRegistered}, {@link ResultRecorded} and {@link QcMeasurementRecorded} that runs <em>after</em> the domain
 * rows and the audit row were written (the audit log listens first), still inside the create's transaction. For a QC
 * entry that is after the run and all its readings were written and before they are evaluated. Disarmed it does
 * nothing; {@link Hook#armOnce} makes the next event run one action, e.g. pause on a latch (concurrency tests) or throw
 * (failure injection).
 *
 * <p>Imported by {@link DepartmentIsolationIT}, so every subclass shares one context with it.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(CreateHooks.Hook.class)
public class CreateHooks {

    /**
     * The patient code source of sample registration with scripted codes first (S1.13b, D40): lets a test force a
     * collision with an existing patient. Unscripted it is the real secure generator.
     */
    @Bean
    @Primary
    ScriptedPatientCodes scriptedPatientCodes() {
        return new ScriptedPatientCodes();
    }

    /** The hook bean. Thread-safe: requests run on MockMvc caller threads. */
    public static class Hook {

        private final AtomicReference<Consumer<Object>> next = new AtomicReference<>();

        /** The next sample or result event (on any thread) runs {@code action} with the event; later ones do not. */
        public void armOnce(Consumer<Object> action) {
            next.set(action);
        }

        /** Forgets an action that has not run. */
        public void disarm() {
            next.set(null);
        }

        @EventListener
        @Order(Ordered.LOWEST_PRECEDENCE)
        public void on(SampleRegistered event) {
            fire(event);
        }

        @EventListener
        @Order(Ordered.LOWEST_PRECEDENCE)
        public void on(ResultRecorded event) {
            fire(event);
        }

        @EventListener
        @Order(Ordered.LOWEST_PRECEDENCE)
        public void on(QcMeasurementRecorded event) {
            fire(event);
        }

        /** S2.6b: after the corrective action was written, the review closed and the event audited. */
        @EventListener
        @Order(Ordered.LOWEST_PRECEDENCE)
        public void on(QcCorrectiveActionRecorded event) {
            fire(event);
        }

        private void fire(Object event) {
            Consumer<Object> action = next.getAndSet(null);
            if (action != null) {
                action.accept(event);
            }
        }
    }
}
