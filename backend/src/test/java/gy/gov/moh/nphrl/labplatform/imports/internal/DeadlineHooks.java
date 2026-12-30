package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Test-only hooks into one upload's deadlines (main-application plan 5c, step S5.10c: "parsing held … by a test hook",
 * and the staging lock held by another upload's write "a latch"). A {@code @TestConfiguration}, so Spring Boot's test
 * filter leaves it out of every component scan; a context imports it. Disarmed, nothing happens. None is given anything
 * of the file.
 */
@TestConfiguration(proxyBeanMethods = false)
class DeadlineHooks {

    @Bean
    Armed deadlineHooks() {
        return new Armed();
    }

    /** The armed actions. */
    static final class Armed implements UploadHooks {

        private final AtomicReference<Runnable> beforeParse = new AtomicReference<>();
        private final AtomicReference<Runnable> onEveryDeadlineAsk = new AtomicReference<>();
        private final AtomicReference<Runnable> afterStagingLock = new AtomicReference<>();

        void disarm() {
            beforeParse.set(null);
            onEveryDeadlineAsk.set(null);
            afterStagingLock.set(null);
        }

        /** Runs {@code action} once, after the body was received and before parsing (after the request filter). */
        void armBeforeParse(Runnable action) {
            beforeParse.set(action);
        }

        /** Runs {@code action} each time the reader asks its deadline, until disarmed. */
        void armEveryDeadlineAsk(Runnable action) {
            onEveryDeadlineAsk.set(action);
        }

        /** Runs {@code action} once, in phase 3's transaction, once the department's staging lock is held. */
        void armAfterStagingLock(Runnable action) {
            afterStagingLock.set(action);
        }

        @Override
        public void beforeParse() {
            once(beforeParse);
        }

        @Override
        public void beforeDeadlineAsked() {
            Runnable action = onEveryDeadlineAsk.get();
            if (action != null) {
                action.run();
            }
        }

        @Override
        public void afterStagingLock() {
            once(afterStagingLock);
        }

        private static void once(AtomicReference<Runnable> armed) {
            Runnable action = armed.getAndSet(null);
            if (action != null) {
                action.run();
            }
        }
    }
}
