package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The invariant of the logger context's turbo filter chain that the level floor of plan M2.6b (Amendment 13) needs:
 * {@link LibraryLevelFloor} is in the chain exactly once and is its FIRST filter, and every other filter is on
 * {@link #HARMLESS}, named with the reason it cannot weaken the floor or the logger levels. Any other filter is refused.
 *
 * <ul>
 *   <li><b>Why first.</b> Logback asks the turbo filters in order and stops at the first that answers {@code ACCEPT} or
 *       {@code DENY} ({@code TurboFilterList.getTurboFilterChainDecision}, logback-classic 1.5.38), and an
 *       {@code ACCEPT} lets the event through without the logger's level check ({@code Logger.filterAndLog_*}; for
 *       {@code isDebugEnabled()} too). A filter before the floor that answered {@code ACCEPT} would let a library build
 *       its line below INFO whatever the floor says; the redacting appender's drop would then be the only line left.
 *   <li><b>Why a named list.</b> The floor answers only {@code DENY} or {@code NEUTRAL}, so a filter after it never sees
 *       the events it refuses; but one that answered {@code ACCEPT} for the events the floor lets pass would bypass the
 *       logger levels, the privacy pins of {@code logback-spring.xml} among them.
 *   <li><b>Why Micrometer's filter is there.</b> In a normal start of the application, Spring Boot initialises logging
 *       from {@code logback-spring.xml} (the floor, its only turbo filter) when the environment is ready; much later,
 *       after the singletons are made, {@code MeterRegistryPostProcessor} binds the {@code LogbackMetrics} bean of
 *       {@code LogbackMetricsAutoConfiguration}, whose {@code bindTo} APPENDS its filter: the chain is the floor, then
 *       Micrometer's. A later start in the same JVM that finds logging already initialised (Spring Boot skips it while
 *       another context keeps it marked) keeps that chain. A start that does initialise logging drops it: Spring Boot
 *       stops the logger context (logback's {@code stop()} resets it, which re-adds Micrometer's filter through its
 *       reset-resistant listener, then removes every listener) and resets it again, which clears the chain before
 *       {@code logback-spring.xml} is read.
 * </ul>
 */
public final class TurboFilterChain {

    /** Micrometer's {@code logback.events} counter (package-private in Micrometer, so named by its class name). */
    public static final String MICROMETER = "io.micrometer.core.instrument.binder.logging.MetricsTurboFilter";

    /** The filters allowed beside the floor, each with the reason it is harmless (checked in TurboFilterChainTest). */
    public static final Map<String, String> HARMLESS = Map.of(
            MICROMETER,
            "Micrometer 1.17's logback.events counter: answers NEUTRAL to every question, reads only the level, the"
                    + " logger's effective level and whether a format is present; never the format's text, the"
                    + " arguments or the throwable");

    private TurboFilterChain() {}

    /** What is wrong with {@code chain} (empty if it holds the invariant); class names only, never an event's text. */
    public static List<String> findings(List<TurboFilter> chain) {
        List<String> findings = new ArrayList<>();
        long floors = chain.stream().filter(LibraryLevelFloor.class::isInstance).count();
        if (floors != 1) {
            findings.add("the chain holds " + floors + " library level floors, not one");
        }
        if (chain.isEmpty() || !(chain.getFirst() instanceof LibraryLevelFloor)) {
            findings.add("the library level floor is not the first turbo filter");
        }
        for (int i = 0; i < chain.size(); i++) {
            TurboFilter filter = chain.get(i);
            if (!(filter instanceof LibraryLevelFloor)
                    && !HARMLESS.containsKey(filter.getClass().getName())) {
                findings.add("turbo filter " + i + " is not on the named list: "
                        + filter.getClass().getName());
            }
        }
        return findings;
    }

    /** Asserts the invariant on {@code context}'s chain as it is now. */
    public static void assertHolds(LoggerContext context, String when) {
        List<TurboFilter> chain = new ArrayList<>(context.getTurboFilterList());
        List<String> names =
                chain.stream().map(filter -> filter.getClass().getName()).toList();
        assertThat(findings(chain))
                .as("the turbo filter chain, %s: %s", when, names)
                .isEmpty();
    }
}
