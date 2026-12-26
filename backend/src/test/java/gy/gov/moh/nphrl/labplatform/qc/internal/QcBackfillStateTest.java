package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;

/**
 * The backfill's preparation state without a database (Codex and privacy review of S2.3b, round 1): an incomplete
 * backfill never looks ready, retry exhaustion is distinct from success and recovers, an {@link Error} cannot leave the
 * worker stuck, and the switch is refused outside the {@code ci} profile. The check of the switch is never postponed
 * by lazy initialisation (plan Amendment 21, step M2.8b): each of its two means is pinned here on its own.
 * {@code QcBackfillLazyStartupIT} cannot observe them, because in the application the health registry creates the
 * bean at start as well (planted fault Q3, 14 Dec 2026).
 */
@ExtendWith(OutputCaptureExtension.class)
class QcBackfillStateTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private static final QcTestKey TEST = new QcTestKey(UUID.randomUUID(), UUID.randomUUID());

    private final ScriptedService service = new ScriptedService();

    private final List<QcBackfill> started = new ArrayList<>();

    @AfterEach
    void stop() throws InterruptedException {
        service.release.countDown();
        for (QcBackfill backfill : started) {
            backfill.destroy();
        }
    }

    // ---- preparing and ready ----

    @Test
    void beforeTheFirstPassItIsPreparingAndTheGuardAnswers503() {
        QcBackfill backfill = backfill(fast());

        assertThat(backfill.state()).isEqualTo(QcPreparationState.PREPARING);
        assertThat(backfill.isReady()).isFalse();
        assertThatThrownBy(backfill::requireReady).isInstanceOfSatisfying(QcPreparingException.class, refused -> {
            assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(refused.getBody().getTitle()).isEqualTo(QcPreparingException.TITLE);
            assertThat(refused.getBody().getInstance()).hasToString("/");
            assertThat(refused.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))
                    .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
        });
    }

    @Test
    void aStartWithNothingPendingIsReadyAtOnce() {
        QcBackfill backfill = backfill(fast());

        backfill.onApplicationReady();

        assertThat(backfill.state()).isEqualTo(QcPreparationState.READY);
        assertThatCode(backfill::requireReady).doesNotThrowAnyException();
    }

    @Test
    void whileATestIsBlockedItStaysPreparingAndBecomesReadyWhenItFinishes() throws InterruptedException {
        service.pending.add(TEST);
        service.behaviour = test -> service.block();
        QcBackfill backfill = backfill(fast());

        backfill.onApplicationReady();

        assertThat(service.entered.await(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(backfill.state()).isEqualTo(QcPreparationState.PREPARING);
        assertThat(backfill.isIdle()).isFalse();

        service.release.countDown();

        awaitState(backfill, QcPreparationState.READY);
        await().atMost(WAIT).until(backfill::isIdle);
    }

    // ---- retries ----

    @Test
    void aFailedTestIsRetriedAutomaticallyUntilItSucceeds() {
        service.pending.add(TEST);
        service.behaviour = test -> {
            if (service.calls.get() < 2) {
                throw new IllegalStateException("injected");
            }
        };
        QcBackfill backfill = backfill(new QcProperties(Duration.ofSeconds(1), retries(5, Duration.ofHours(1))));

        backfill.onApplicationReady();

        awaitState(backfill, QcPreparationState.READY);
        assertThat(service.calls).hasValue(2);
    }

    @Test
    void exhaustionStaysUnavailableAndDistinctFromSuccessUntilALaterPassSucceeds() {
        service.pending.add(TEST);
        service.behaviour = test -> {
            throw new IllegalStateException("injected");
        };
        QcBackfill backfill = backfill(new QcProperties(Duration.ofSeconds(1), retries(2, Duration.ofMillis(20))));

        backfill.onApplicationReady();

        awaitState(backfill, QcPreparationState.FAILED);
        assertThat(backfill.isReady()).isFalse();
        assertThat(backfill.isIdle()).as("it keeps trying, less often").isFalse();
        assertThatThrownBy(backfill::requireReady).isInstanceOf(QcPreparingException.class);
        int callsAtExhaustion = service.calls.get();
        await().atMost(WAIT).until(() -> service.calls.get() > callsAtExhaustion);
        assertThat(backfill.state()).isEqualTo(QcPreparationState.FAILED);

        service.behaviour = test -> {};

        awaitState(backfill, QcPreparationState.READY);
        assertThatCode(backfill::requireReady).doesNotThrowAnyException();
    }

    @Test
    void anExplicitPassRecoversFromExhaustionAtOnce() {
        service.pending.add(TEST);
        service.behaviour = test -> {
            throw new IllegalStateException("injected");
        };
        QcBackfill backfill = backfill(new QcProperties(Duration.ofSeconds(1), retries(1, Duration.ofHours(1))));
        backfill.onApplicationReady();
        awaitState(backfill, QcPreparationState.FAILED);

        service.behaviour = test -> {};
        backfill.requestPass();

        awaitState(backfill, QcPreparationState.READY);
    }

    // ---- an Error ----

    @Test
    void anErrorLeavesNoStuckWorkerAndLogsOnlyItsType(CapturedOutput output) {
        service.pending.add(TEST);
        service.behaviour = test -> {
            throw new LinkageError("leaked-detail-of-the-error");
        };
        QcBackfill backfill = backfill(new QcProperties(Duration.ofSeconds(1), retries(5, Duration.ofHours(1))));

        backfill.onApplicationReady();

        awaitState(backfill, QcPreparationState.FAILED);
        await().atMost(WAIT).until(backfill::isIdle);
        assertThat(output.getOut()).contains("LinkageError").doesNotContain("leaked-detail-of-the-error");

        service.behaviour = test -> {};
        backfill.requestPass();

        awaitState(backfill, QcPreparationState.READY);
    }

    // ---- a bulk load in progress ----

    @Test
    void aPassThatFinishesDuringABulkLoadDoesNotLookReady() {
        QcBackfill backfill = backfill(fast());
        backfill.onApplicationReady();
        assertThat(backfill.state()).isEqualTo(QcPreparationState.READY);

        backfill.bulkLoadStarted();
        assertThat(backfill.state()).isEqualTo(QcPreparationState.PREPARING);

        backfill.requestPass();
        await().atMost(WAIT).until(backfill::isIdle);
        assertThat(backfill.state()).isEqualTo(QcPreparationState.PREPARING);

        backfill.bulkLoadFinished();

        awaitState(backfill, QcPreparationState.READY);
    }

    /**
     * Codex review of S2.3b, round 2. A seed commits replacement readings while an older pass is still evaluating the
     * previous ones. The seed's completion is paused exactly where it hands over to the replacement pass, and the older
     * pass is let go and allowed to settle there. Readiness must not be READY at that moment, and must become READY
     * only once the replacement readings have been evaluated.
     */
    @Test
    void aSeedCompletingWhileAnOlderPassSettlesNeverLooksReadyBeforeTheReplacementIsEvaluated() throws Exception {
        QcTestKey older = TEST;
        QcTestKey replacement = new QcTestKey(UUID.randomUUID(), UUID.randomUUID());
        service.pending.add(older);
        service.behaviour = test -> {
            if (test.equals(older)) {
                service.block();
            }
        };
        HandoffBackfill backfill = new HandoffBackfill(service, fast());
        started.add(backfill);
        backfill.onApplicationReady();
        assertThat(service.entered.await(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        backfill.bulkLoadStarted();
        service.pending.add(replacement); // the seed's committed replacement readings
        AtomicReference<QcPreparationState> atTheHandoff = new AtomicReference<>();
        backfill.handoff = () -> {
            service.release.countDown();
            await().atMost(WAIT).until(service::olderPassHasSettledOrIsWaitingToSettle);
            atTheHandoff.set(backfill.state());
        };

        backfill.bulkLoadFinished();

        assertThat(atTheHandoff.get())
                .as("readiness while the older pass settles at the seed's handoff")
                .isNotNull()
                .isNotEqualTo(QcPreparationState.READY);
        awaitState(backfill, QcPreparationState.READY);
        assertThat(service.evaluated).containsSubsequence(older, replacement);
    }

    /** A bulk load that starts while the startup check lists the pending tests keeps it from declaring READY. */
    @Test
    void aBulkLoadStartingDuringTheStartupCheckKeepsItPreparing() {
        QcBackfill backfill = backfill(fast());
        service.onListing = backfill::bulkLoadStarted;

        backfill.onApplicationReady();

        assertThat(backfill.state()).isEqualTo(QcPreparationState.PREPARING);
        service.onListing = () -> {};
        backfill.bulkLoadFinished();
        awaitState(backfill, QcPreparationState.READY);
    }

    // ---- the switch ----

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "prod", "test", "staging", "ci,dev", "ci,demo", "ci,prod", "ci,staging"})
    void switchingItOffIsRefusedOutsideTheCiProfile(String profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.split(","));

        assertThatThrownBy(() -> new QcBackfill(service, off(), environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcBackfill.SWITCH_REFUSED);
    }

    @Test
    void switchingItOffWithNoActiveProfileIsRefused() {
        assertThatThrownBy(() -> new QcBackfill(service, off(), new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcBackfill.SWITCH_REFUSED);
    }

    @Test
    void offInTheCiProfileWarnsNeverRunsAndIsNeverReady(CapturedOutput output) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("ci");
        service.pending.add(TEST);

        QcBackfill backfill = new QcBackfill(service, off(), environment);
        started.add(backfill);
        backfill.onApplicationReady();
        backfill.requestPass();

        assertThat(backfill.state()).isEqualTo(QcPreparationState.DISABLED);
        assertThat(backfill.isReady()).isFalse();
        assertThat(service.calls).hasValue(0);
        assertThat(output.getOut()).contains("WARN").contains(QcBackfill.SWITCHED_OFF_WARNING);
    }

    /**
     * An allowed-callback smoke check: the callback on an allowed instance throws nothing. It would pass with an empty
     * callback too, and no case can tell the two apart without a seam made only for the test: the callback reads only
     * the settings record and the copied set of active profiles, both fixed in the constructor (Amendment 21,
     * suggestion 4).
     */
    @Test
    void theCallbackOnAnAllowedInstanceThrowsNothing() {
        MockEnvironment ci = new MockEnvironment();
        ci.setActiveProfiles("ci");
        QcBackfill allowed = new QcBackfill(service, off(), ci);
        started.add(allowed);

        assertThatCode(allowed::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    /** The first means: a bean definition whose laziness is set is left alone by Spring Boot's lazy initialisation. */
    @Test
    void theBackfillIsNeverLazy() {
        Lazy lazy = QcBackfill.class.getAnnotation(Lazy.class);
        assertThat(lazy).as("@Lazy on the backfill").isNotNull();
        assertThat(lazy.value()).as("@Lazy(false)").isFalse();
    }

    /** The second means: Spring Boot keeps every bean of this type eager under lazy initialisation. */
    @Test
    void theBackfillIsASmartInitializingSingleton() {
        assertThat(SmartInitializingSingleton.class.isAssignableFrom(QcBackfill.class))
                .as("QcBackfill implements SmartInitializingSingleton")
                .isTrue();
    }

    // ---- health ----

    @Test
    void theHealthIndicatorIsUpOnlyWhenReadyAndNamesTheState() {
        assertThat(new QcBackfillHealthIndicator(() -> QcPreparationState.READY)
                        .health()
                        .getStatus())
                .isEqualTo(Status.UP);
        for (QcPreparationState state :
                List.of(QcPreparationState.PREPARING, QcPreparationState.FAILED, QcPreparationState.DISABLED)) {
            var health = new QcBackfillHealthIndicator(() -> state).health();

            assertThat(health.getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
            assertThat(health.getDetails()).containsEntry("state", state.name());
        }
    }

    // ---- helpers ----

    private QcBackfill backfill(QcProperties properties) {
        QcBackfill backfill = new QcBackfill(service, properties, new MockEnvironment());
        started.add(backfill);
        return backfill;
    }

    private static void awaitState(QcBackfill backfill, QcPreparationState state) {
        await().atMost(WAIT).until(() -> backfill.state() == state);
    }

    private static QcProperties fast() {
        return new QcProperties(Duration.ofSeconds(1), retries(3, Duration.ofMillis(20)));
    }

    private static QcProperties.Backfill retries(int maxAttempts, Duration exhausted) {
        return new QcProperties.Backfill(true, Duration.ofMillis(5), maxAttempts, exhausted);
    }

    private static QcProperties off() {
        return new QcProperties(
                Duration.ofSeconds(1), new QcProperties.Backfill(false, Duration.ofMillis(5), 3, Duration.ofMillis(5)));
    }

    /** The backfill with a pause where a finished bulk load asks for the replacement pass. */
    private static final class HandoffBackfill extends QcBackfill {

        volatile Runnable handoff;

        HandoffBackfill(QcEvaluationService service, QcProperties properties) {
            super(service, properties, new MockEnvironment());
        }

        @Override
        void requestPass() {
            Runnable pause = handoff;
            handoff = null;
            if (pause != null) {
                pause.run();
            }
            super.requestPass();
        }
    }

    /** The backfill's two service calls, scripted; nothing else of the service is used. */
    private static final class ScriptedService extends QcEvaluationService {

        final List<QcTestKey> pending = new CopyOnWriteArrayList<>();
        final List<QcTestKey> evaluated = new CopyOnWriteArrayList<>();
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile Consumer<QcTestKey> behaviour = test -> {};
        volatile Runnable onListing = () -> {};
        volatile Thread worker;

        /**
         * The worker returned from its first unit and has either settled the pass (it is back waiting for work) or is
         * waiting to enter the backfill's monitor to settle it.
         */
        boolean olderPassHasSettledOrIsWaitingToSettle() {
            Thread thread = worker;
            if (thread == null || evaluated.isEmpty()) {
                return false;
            }
            Thread.State state = thread.getState();
            return state == Thread.State.BLOCKED
                    || state == Thread.State.WAITING
                    || state == Thread.State.TIMED_WAITING;
        }

        ScriptedService() {
            super(null, null, null, null, null, null, null, null, null, null);
        }

        void block() {
            entered.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        List<QcTestKey> pendingBackfillTests() {
            List<QcTestKey> listed = List.copyOf(pending);
            onListing.run();
            return listed;
        }

        @Override
        QcEvaluationOutcome backfill(QcTestKey test) {
            worker = Thread.currentThread();
            calls.incrementAndGet();
            behaviour.accept(test);
            pending.remove(test);
            evaluated.add(test);
            return new QcEvaluationOutcome(test.departmentId(), test.testDefinitionId(), 1, List.of(), List.of());
        }
    }
}
