package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.DuplicateMessageFilter;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.spi.FilterReply;
import io.micrometer.core.instrument.binder.logging.LogbackMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.Marker;

/**
 * The turbo filter chain's invariant ({@link TurboFilterChain}): the level floor once and first, every other filter on
 * the named list. The real filters are used: the floor as the application makes it, Micrometer's as
 * {@code LogbackMetrics.bindTo} makes it. Also pinned here: the reason Micrometer's filter is on the list (it answers
 * {@code NEUTRAL} and reads no argument), and the reason the floor must be first (a filter before it that answers
 * {@code ACCEPT} lets a library's DEBUG through).
 */
class TurboFilterChainTest {

    /** A library's logger name (outside the application's package). */
    static final String LIBRARY = "com.example.invented.library.Client";

    private final LoggerContext context = newContext("chain-test");

    @Test
    void theFloorAloneHoldsTheInvariant() {
        assertThat(TurboFilterChain.findings(List.of(floor()))).isEmpty();
    }

    @Test
    void theFloorThenMicrometersFilterHoldsTheInvariant() {
        TurboFilter micrometer = micrometersFilter();
        assertThat(micrometer.getClass().getName()).isEqualTo(TurboFilterChain.MICROMETER);

        assertThat(TurboFilterChain.findings(List.of(floor(), micrometer))).isEmpty();
    }

    @Test
    void theFloorInSecondPlaceIsRefusedEvenBehindAFilterOnTheList() {
        assertThat(TurboFilterChain.findings(List.of(micrometersFilter(), floor())))
                .containsExactly("the library level floor is not the first turbo filter");
    }

    @Test
    void aFilterNotOnTheListIsRefusedWhereverItStands() {
        String unknown = DuplicateMessageFilter.class.getName();

        assertThat(TurboFilterChain.findings(List.of(floor(), new DuplicateMessageFilter())))
                .containsExactly("turbo filter 1 is not on the named list: " + unknown);
        assertThat(TurboFilterChain.findings(List.of(new DuplicateMessageFilter(), floor())))
                .containsExactly(
                        "the library level floor is not the first turbo filter",
                        "turbo filter 0 is not on the named list: " + unknown);
    }

    @Test
    void noFloorOrTwoFloorsIsRefused() {
        assertThat(TurboFilterChain.findings(List.of()))
                .containsExactly(
                        "the chain holds 0 library level floors, not one",
                        "the library level floor is not the first turbo filter");
        assertThat(TurboFilterChain.findings(List.of(micrometersFilter())))
                .contains("the chain holds 0 library level floors, not one");
        assertThat(TurboFilterChain.findings(List.of(floor(), floor())))
                .containsExactly("the chain holds 2 library level floors, not one");
    }

    /**
     * The reason on the list: Micrometer's filter answers {@code NEUTRAL} at every level, below and above the logger's
     * level, with and without a format, and never reads the arguments (one whose {@code toString()} throws).
     */
    @Test
    void micrometersFilterAnswersNeutralAndReadsNoArgument() {
        TurboFilter micrometer = micrometersFilter();
        Logger logger = context.getLogger(LIBRARY);
        logger.setLevel(Level.INFO);
        Object[] arguments = {new Untouchable()};
        Throwable throwable = new IllegalStateException("not read");

        for (Level level : List.of(Level.TRACE, Level.DEBUG, Level.INFO, Level.WARN, Level.ERROR)) {
            for (String format : new String[] {null, "event {}"}) {
                assertThat(micrometer.decide((Marker) null, logger, level, format, arguments, throwable))
                        .as("%s, format %s", level, format == null ? "absent" : "present")
                        .isEqualTo(FilterReply.NEUTRAL);
            }
        }
    }

    /**
     * Why first: with a filter that answers {@code ACCEPT} BEFORE the floor, a library logger at INFO is
     * debug-enabled (neither the floor nor the logger's level is asked); with the same filter AFTER the floor, it is
     * not (the floor's {@code DENY} ends the chain).
     */
    @Test
    void aFilterBeforeTheFloorThatAcceptsLetsALibrarysDebugThrough() {
        LoggerContext before = newContext("accept-before");
        before.addTurboFilter(acceptAll());
        before.addTurboFilter(floorIn(before));
        before.getLogger(LIBRARY).setLevel(Level.INFO);

        LoggerContext after = newContext("accept-after");
        after.addTurboFilter(floorIn(after));
        after.addTurboFilter(acceptAll());
        after.getLogger(LIBRARY).setLevel(Level.INFO);

        assertThat(before.getLogger(LIBRARY).isDebugEnabled())
                .as("ACCEPT before the floor")
                .isTrue();
        assertThat(after.getLogger(LIBRARY).isDebugEnabled())
                .as("ACCEPT after the floor")
                .isFalse();
        assertThat(TurboFilterChain.findings(new ArrayList<>(before.getTurboFilterList())))
                .contains("the library level floor is not the first turbo filter");
    }

    private LibraryLevelFloor floor() {
        return floorIn(context);
    }

    private static LibraryLevelFloor floorIn(LoggerContext context) {
        LibraryLevelFloor floor = new LibraryLevelFloor();
        floor.setContext(context);
        floor.start();
        return floor;
    }

    /** Micrometer's own filter, made as Spring Boot's binding makes it, taken from a context of its own. */
    private static TurboFilter micrometersFilter() {
        LoggerContext own = newContext("micrometer");
        new LogbackMetrics(List.of(), own).bindTo(new SimpleMeterRegistry());
        assertThat(own.getTurboFilterList()).as("bindTo adds one filter").hasSize(1);
        return own.getTurboFilterList().getFirst();
    }

    private static TurboFilter acceptAll() {
        TurboFilter accept = new TurboFilter() {
            @Override
            public FilterReply decide(
                    Marker marker, Logger logger, Level level, String format, Object[] params, Throwable t) {
                return FilterReply.ACCEPT;
            }
        };
        accept.start();
        return accept;
    }

    private static LoggerContext newContext(String name) {
        LoggerContext created = new LoggerContext();
        created.setName(name);
        created.setMDCAdapter(new LogbackMDCAdapter());
        return created;
    }

    /** An argument that fails the test if anything turns it into text. */
    private static final class Untouchable {
        @Override
        public String toString() {
            throw new AssertionError("Micrometer's filter read an argument");
        }
    }
}
