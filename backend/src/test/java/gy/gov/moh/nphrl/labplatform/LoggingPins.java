package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.TurboFilterList;
import ch.qos.logback.classic.turbo.TurboFilter;
import gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber;
import gy.gov.moh.nphrl.labplatform.shared.logging.LibraryLevelFloor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggerConfiguration;
import org.springframework.boot.logging.LoggingSystem;

/**
 * The privacy pins of {@code logback-spring.xml} (loggers that would print request paths with accession numbers,
 * fixed at INFO) and the tools tests use around them:
 *
 * <ul>
 *   <li>{@link #assertEffective}: every pin is in effect (effective level INFO);
 *   <li>{@link #raise}: raises loggers for a test and remembers their exact configured levels, so
 *       {@link Raised#close()} restores them, including explicit levels (never just "unset"). Tests share one JVM and
 *       one logging system; a test must leave it exactly as it found it;
 *   <li>{@link #withTheFloorDetached}: runs a check with the library level floor of plan M2.6b taken out of the logger
 *       context and put back, to show that the pins hold on their own (the floor refuses every library line below INFO,
 *       so with it in place a pin cannot be seen to work);
 *   <li>{@link #libraryLinesBelowInfo}: the lines of captured console output below INFO from loggers outside the
 *       application, which the floor must keep out.
 * </ul>
 *
 * Since plan M2.6b the pins are a second line: the floor refuses every library line below INFO first.
 */
public final class LoggingPins {

    /** Must match the {@code <logger>} entries of {@code logback-spring.xml} ({@code LoggingPinsIT} checks it). */
    public static final List<String> PINNED = List.of(
            "org.springframework.security.web.FilterChainProxy",
            "org.springframework.security.web.access.intercept",
            "org.springframework.web.servlet.DispatcherServlet",
            "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver",
            "org.springframework.web.servlet.resource.ResourceHttpRequestHandler",
            "org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor",
            // S2.13 privacy review: Hibernate's SQL error logger, defence in depth.
            "org.hibernate.orm.jdbc.error",
            // M2-U1 privacy review, note B: the two loggers that write SQL bind values at TRACE.
            "org.hibernate.orm.jdbc.bind",
            "org.springframework.jdbc.core.StatementCreatorUtils",
            // M2-U2 privacy review: logs a rolled-back callback's exception, with its message, at DEBUG.
            "org.springframework.transaction.support.TransactionTemplate");

    private LoggingPins() {}

    /** Every pinned logger is effectively at INFO (fails with the logger names that are not). */
    public static void assertEffective(LoggingSystem loggingSystem) {
        Map<String, LogLevel> effective = new LinkedHashMap<>();
        for (String name : PINNED) {
            LoggerConfiguration configuration = loggingSystem.getLoggerConfiguration(name);
            effective.put(name, configuration == null ? null : configuration.getEffectiveLevel());
        }
        assertThat(effective)
                .as("privacy pins of logback-spring.xml in effect")
                .allSatisfy((name, level) -> assertThat(level).as(name).isEqualTo(LogLevel.INFO));
    }

    /**
     * Runs {@code check} with the library level floor of plan M2.6b detached from the logger context, and puts it back
     * where it was, whatever happens. Fails if the context does not hold exactly one floor. Keep {@code check} short:
     * while it runs, a library logger that is raised does log below INFO.
     */
    public static <T> T withTheFloorDetached(Supplier<T> check) {
        TurboFilterList turboFilters = ((LoggerContext) LoggerFactory.getILoggerFactory()).getTurboFilterList();
        List<TurboFilter> floors = turboFilters.stream()
                .filter(LibraryLevelFloor.class::isInstance)
                .toList();
        assertThat(floors).as("the library level floor in the logger context").hasSize(1);
        TurboFilter floor = floors.getFirst();
        int index = turboFilters.indexOf(floor);
        turboFilters.remove(floor);
        try {
            return check.get();
        } finally {
            turboFilters.add(index, floor);
        }
    }

    /**
     * A line of Spring Boot's console pattern at DEBUG or TRACE: the level after the date, then (after the process id,
     * {@code ---} and the bracketed fields) the logger column before the first {@code " : "}.
     */
    private static final Pattern BELOW_INFO_LINE = Pattern.compile("^\\S+\\s+(?:DEBUG|TRACE)\\s.*?---\\s(.*?)\\s:\\s");

    /** One colour sequence of the console's output (removed before the lines are read). */
    private static final Pattern COLOUR = Pattern.compile("\\x1B\\[[0-9;]*m");

    private static final String[] APPLICATION_SEGMENTS = LibraryLevelFloor.APPLICATION_PACKAGE.split("\\.");

    /**
     * The lines of {@code output} (captured console output in Spring Boot's console pattern) at DEBUG or TRACE whose
     * logger is outside the application. The pattern prints the logger abbreviated ({@code %-40.40logger{39}}: leading
     * segments cut to their first letter, and the name cut from the left if it is still longer than 40), so a logger
     * counts as the application's when its first five segments are those of {@value
     * LibraryLevelFloor#APPLICATION_PACKAGE}, each whole or as its first letter. A long application name that is cut
     * from the left is reported here too: the check fails loudly rather than letting a library line through.
     */
    public static List<String> libraryLinesBelowInfo(String output) {
        List<String> found = new ArrayList<>();
        for (String line : COLOUR.matcher(output).replaceAll("").split("\\R")) {
            Matcher matcher = BELOW_INFO_LINE.matcher(line);
            if (matcher.find()) {
                // Correction 3: a logger name that ended in an identifier shape is printed scrubbed; the replacement
                // texts hold a space, which would split the logger column.
                String fields = matcher.group(1)
                        .replace(IdentifierScrubber.PATIENT_CODE, "[patient_code]")
                        .replace(IdentifierScrubber.ACCESSION_NUMBER, "[accession_number]")
                        .trim();
                String logger = fields.substring(fields.lastIndexOf(' ') + 1);
                if (!isApplicationColumn(logger)) {
                    found.add(line);
                }
            }
        }
        return found;
    }

    private static boolean isApplicationColumn(String logger) {
        String[] segments = logger.split("\\.");
        if (segments.length < APPLICATION_SEGMENTS.length) {
            return false;
        }
        for (int i = 0; i < APPLICATION_SEGMENTS.length; i++) {
            String expected = APPLICATION_SEGMENTS[i];
            if (!segments[i].equals(expected) && !segments[i].equals(expected.substring(0, 1))) {
                return false;
            }
        }
        return true;
    }

    /** Sets {@code levels} (logger name to level) and returns a handle that restores the previous levels exactly. */
    public static Raised raise(LoggingSystem loggingSystem, Map<String, LogLevel> levels) {
        Map<String, LogLevel> previous = new LinkedHashMap<>();
        levels.keySet().forEach(name -> {
            if (!previous.containsKey(name)) {
                LoggerConfiguration configuration = loggingSystem.getLoggerConfiguration(name);
                previous.put(name, configuration == null ? null : configuration.getConfiguredLevel());
            }
        });
        levels.forEach(loggingSystem::setLogLevel);
        return new Raised(loggingSystem, previous);
    }

    /** Restores the configured levels that were in place before {@link #raise} (null stays null). */
    public static final class Raised implements AutoCloseable {

        private final LoggingSystem loggingSystem;
        private final Map<String, LogLevel> previous;
        private boolean closed;

        private Raised(LoggingSystem loggingSystem, Map<String, LogLevel> previous) {
            this.loggingSystem = loggingSystem;
            this.previous = previous;
        }

        /** Raises more loggers under the same handle (their previous levels are remembered too). */
        public void also(String name, LogLevel level) {
            if (!previous.containsKey(name)) {
                LoggerConfiguration configuration = loggingSystem.getLoggerConfiguration(name);
                previous.put(name, configuration == null ? null : configuration.getConfiguredLevel());
            }
            loggingSystem.setLogLevel(name, level);
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            previous.forEach(loggingSystem::setLogLevel);
        }
    }
}
