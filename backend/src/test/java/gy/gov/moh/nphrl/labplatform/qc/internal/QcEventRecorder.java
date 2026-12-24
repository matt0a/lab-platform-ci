package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectionCleared;
import gy.gov.moh.nphrl.labplatform.qc.QcRunReopened;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Test-only listeners for the QC events (plan S2.3b): a synchronous recorder of everything published, and after-commit
 * listeners, which are what make the Spring Modulith event publication registry track an event.
 */
@TestConfiguration(proxyBeanMethods = false)
class QcEventRecorder {

    @Bean
    Recorder qcEventRecorderBean() {
        return new Recorder();
    }

    /** Modulith proxies this bean (CGLIB), so state is read through methods. */
    static class Recorder {

        private final List<Object> published = new CopyOnWriteArrayList<>();
        private final List<Object> committed = new CopyOnWriteArrayList<>();

        @EventListener({
            QcMeasurementRecorded.class,
            QcRunRejectRulesAdded.class,
            QcRunReopened.class,
            QcRunRejectionCleared.class,
            QcCorrectiveActionRecorded.class
        })
        public void onPublished(Object event) {
            published.add(event);
        }

        @TransactionalEventListener
        public void onCommitted(QcMeasurementRecorded event) {
            committed.add(event);
        }

        @TransactionalEventListener
        public void onCommitted(QcRunRejectRulesAdded event) {
            committed.add(event);
        }

        @TransactionalEventListener
        public void onCommitted(QcRunReopened event) {
            committed.add(event);
        }

        @TransactionalEventListener
        public void onCommitted(QcCorrectiveActionRecorded event) {
            committed.add(event);
        }

        public void clear() {
            published.clear();
            committed.clear();
        }

        /** Everything published since the last {@link #clear()}, in order. */
        public List<Object> published() {
            return List.copyOf(published);
        }

        /** Everything delivered after a commit since the last {@link #clear()}, in order. */
        public List<Object> committed() {
            return List.copyOf(committed);
        }

        public <T> List<T> published(Class<T> type) {
            return published.stream().filter(type::isInstance).map(type::cast).toList();
        }

        /** The reject rules announced per day, for the runs in {@code runDays}. */
        public Map<Integer, Set<String>> rejectRulesAnnounced(Map<UUID, Integer> runDays) {
            TreeMap<Integer, Set<String>> rules = new TreeMap<>();
            for (QcRunRejectRulesAdded event : published(QcRunRejectRulesAdded.class)) {
                Integer day = runDays.get(event.runId());
                if (day != null) {
                    rules.computeIfAbsent(day, key -> new TreeSet<>()).addAll(event.newRuleCodes());
                }
            }
            return rules;
        }
    }
}
