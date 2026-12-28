package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

/**
 * {@link ServletReporterSeams#uncaughtOnAnExecutorThread}: when it returns, the default uncaught-exception handler has
 * finished with the task's exception, whichever way the task's thread and the executor's shutdown raced.
 *
 * <p>Case 14 ({@code ServletContainerLoggingIT}) and the unprotected control's section 14 read the handler's line
 * right after the seam returns, so a seam that returns early makes them fail by timing alone. The shared run of
 * 23 Dec 2026 did: the task had thrown before {@code shutdown()} was called, the executor had made a replacement
 * worker, and the seam joined only that replacement.
 */
class ServletReporterSeamsTest {

    /** How long the stand-in handler takes: long enough that a seam which does not wait for it returns first. */
    private static final long HANDLER_MILLIS = 400;

    @Test
    void theHandlerHasFinishedWhenTheTaskThrewBeforeTheShutdown() throws InterruptedException {
        AtomicInteger threadsSeenByTheHook = new AtomicInteger();
        Observed observed = observe(threadsMade -> {
            // Hold the shutdown back until the executor has replaced the worker whose task threw: the replacement is
            // made on the dying thread before the exception reaches the handler.
            awaitAtLeast(threadsMade, 2);
            threadsSeenByTheHook.set(threadsMade.getAsInt());
        });

        assertThat(threadsSeenByTheHook.get())
                .as("the executor replaced the worker before the shutdown (the raced order)")
                .isEqualTo(2);
        assertThat(observed.handledWhenTheSeamReturned())
                .as("the handler had finished when the seam returned")
                .isEqualTo(1);
        assertOrdinary(observed.uncaught());
    }

    @Test
    void theHandlerHasFinishedInTheOrdinaryOrder() throws InterruptedException {
        Observed observed = observe(threadsMade -> {});

        assertThat(observed.handledWhenTheSeamReturned())
                .as("the handler had finished when the seam returned")
                .isEqualTo(1);
        assertOrdinary(observed.uncaught());
    }

    private static void assertOrdinary(ServletReporterSeams.Uncaught uncaught) {
        assertThat(uncaught.ran()).as("the task ran once").isEqualTo(1);
        assertThat(uncaught.noHandlerOfItsOwn())
                .as("no thread of the executor has a handler of its own")
                .isTrue();
        assertThat(uncaught.terminated()).as("the executor ended").isTrue();
        assertThat(uncaught.threadEnded()).as("every thread ended").isTrue();
    }

    private record Observed(ServletReporterSeams.Uncaught uncaught, int handledWhenTheSeamReturned) {}

    /**
     * Runs the seam under a stand-in default handler that takes {@link #HANDLER_MILLIS} and then counts, and reads the
     * count the moment the seam returns. The handler that was there before is put back.
     */
    private static Observed observe(Consumer<IntSupplier> beforeShutdown) throws InterruptedException {
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        AtomicInteger handled = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException("the task's failure");
        Thread.setDefaultUncaughtExceptionHandler((thread, thrown) -> {
            if (thrown != failure) {
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(HANDLER_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            handled.incrementAndGet();
        });
        try {
            ServletReporterSeams.Uncaught uncaught =
                    ServletReporterSeams.uncaughtOnAnExecutorThread(failure, beforeShutdown);
            return new Observed(uncaught, handled.get());
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before);
        }
    }

    private static void awaitAtLeast(IntSupplier threadsMade, int wanted) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (threadsMade.getAsInt() < wanted && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
    }
}
