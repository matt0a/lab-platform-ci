package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * An unreadable count behind the {@code jobs} health contributor (main-application plan, Amendment 16, "an unreadable
 * count"): the contributor answers {@code UNKNOWN} without details, and with every other contributor healthy the
 * overall status stays 200 {@code UP} (Spring Boot's default order puts {@code UNKNOWN} after {@code UP}), and so does
 * readiness. The failure is logged by its class name only: at WARN for an exception, at ERROR for an {@link Error}.
 *
 * <p>Its own context (the test double below, and the property {@code labplatform.test.fixture}) and its own database,
 * closed after the class ({@link DirtiesContext}), so its database container does not stay up for the rest of the run.
 * The double is a SECOND {@code JobMaintenance} bean beside the real one, which stays in the context: the double, whose
 * count throws what the test sets and reads normally otherwise, is the {@code @Primary} one, which
 * {@code JobsHealthIndicator} receives. Whether {@code UNKNOWN} should count as DOWN is a separate decision for the owner
 * and is not made here.
 */
@Import({TestcontainersConfiguration.class, JobsUnreadableCountHealthIT.UnreadableCount.class})
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "labplatform.test.fixture=jobs-unreadable-count")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
class JobsUnreadableCountHealthIT {

    /** What the count throws next; null: it reads normally. */
    static final AtomicReference<Supplier<Throwable>> FAILURE = new AtomicReference<>();

    @TestConfiguration(proxyBeanMethods = false)
    static class UnreadableCount {

        @Bean
        @Primary
        JobMaintenance unreadableCountMaintenance(
                JdbcClient jdbc,
                JobsClock clock,
                JobsProperties properties,
                PlatformTransactionManager transactionManager,
                PurgeSwitchGuard purgeSwitch,
                ApplicationEventPublisher events) {
            // The guard as the real bean receives it (unit M2-U3: the purge cannot be built before the guard ran);
            // the publisher of its audit events too (M4.16a).
            return new JobMaintenance(jdbc, clock, properties, transactionManager, purgeSwitch, events) {
                @Override
                long recentFailures() {
                    Supplier<Throwable> failure = FAILURE.get();
                    if (failure != null) {
                        Throwable thrown = failure.get();
                        if (thrown instanceof Error error) {
                            throw error;
                        }
                        throw (RuntimeException) thrown;
                    }
                    return super.recentFailures();
                }
            };
        }
    }

    /** An exception the count throws (test only). */
    static final class UnreadableCountException extends RuntimeException {
        UnreadableCountException() {
            super("the count could not be read (test only)", null, false, false);
        }
    }

    /** An Error the count throws (test only). */
    static final class UnreadableCountError extends Error {
        UnreadableCountError() {
            super("the count could not be read (test only)", null, false, false);
        }
    }

    @Autowired
    private JsonMapper jsonMapper;

    @LocalServerPort
    private int port;

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @AfterEach
    void readNormallyAgain() {
        FAILURE.set(null);
    }

    @Test
    void anExceptionLeavesOverallAndReadinessUpAndIsLoggedAtWarn() throws Exception {
        awaitEverythingUp();

        List<ILoggingEvent> logged = indicatorEvents(() -> {
            FAILURE.set(UnreadableCountException::new);
            assertOverallAndReadinessUp();
        });

        assertThat(logged).isNotEmpty().allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .isEqualTo("The jobs health check could not read the queue (UnreadableCountException)");
        });
    }

    @Test
    void anErrorLeavesOverallAndReadinessUpAndIsLoggedAtError() throws Exception {
        awaitEverythingUp();

        List<ILoggingEvent> logged = indicatorEvents(() -> {
            FAILURE.set(UnreadableCountError::new);
            assertOverallAndReadinessUp();
        });

        assertThat(logged).isNotEmpty().allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage())
                    .isEqualTo("The jobs health check could not read the queue (UnreadableCountError)");
        });
    }

    /** With the count readable, the application is up (the statistics are prepared at start). */
    private void awaitEverythingUp() {
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(get("/actuator/health").statusCode())
                        .as("everything is up before the count is made unreadable")
                        .isEqualTo(200));
    }

    private void assertOverallAndReadinessUp() {
        try {
            for (String path : new String[] {"/actuator/health", "/actuator/health/readiness"}) {
                HttpResponse<String> response = get(path);
                assertThat(response.statusCode()).as(path).isEqualTo(200);
                assertThat(jsonMapper.readTree(response.body()).get("status").asString())
                        .as(path)
                        .isEqualTo("UP");
            }
        } catch (Exception failure) {
            throw new AssertionError("the health request failed", failure);
        }
    }

    /** The log events of {@code JobsHealthIndicator} while {@code work} runs. */
    private static List<ILoggingEvent> indicatorEvents(Runnable work) {
        Logger logger = (Logger) org.slf4j.LoggerFactory.getLogger(JobsHealthIndicator.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            work.run();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        return List.copyOf(appender.list);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .timeout(Duration.ofSeconds(30))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
