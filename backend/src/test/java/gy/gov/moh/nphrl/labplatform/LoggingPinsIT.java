package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The privacy pins of {@code logback-spring.xml} apply on every logging initialisation, in every profile, whatever
 * else is configured (CI failure of 18 Nov 2026: an application context started without {@code application.yaml}
 * reset logging and dropped pins that then lived in {@code logging.level.*}).
 *
 * <p>Each case starts a real Spring Boot application (its logging is initialised by Spring Boot exactly as at
 * production startup) with a profile and <em>no</em> configuration files at all, raises the parent loggers to TRACE
 * and checks that every pin is still effective at INFO. The levels are restored exactly afterwards. The profile does
 * not change the logging configuration (no {@code <springProfile>} in it), which the dev and demo cases prove.
 */
class LoggingPinsIT {

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    @Test
    void theTestListMatchesLogbackSpringXml() throws Exception {
        List<String> configured = new ArrayList<>();
        try (InputStream xml = getClass().getClassLoader().getResourceAsStream("logback-spring.xml")) {
            assertThat(xml).as("logback-spring.xml on the classpath").isNotNull();
            NodeList loggers = DocumentBuilderFactory.newInstance()
                    .newDocumentBuilder()
                    .parse(xml)
                    .getDocumentElement()
                    .getElementsByTagName("logger");
            for (int i = 0; i < loggers.getLength(); i++) {
                Element logger = (Element) loggers.item(i);
                assertThat(logger.getAttribute("level"))
                        .as(logger.getAttribute("name"))
                        .isEqualTo("INFO");
                configured.add(logger.getAttribute("name"));
            }
        }

        assertThat(configured).containsExactlyInAnyOrderElementsOf(LoggingPins.PINNED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "ci", "test", "default"})
    void thePinsApplyAtStartupInEveryProfileEvenWithoutConfigurationFiles(String profile) {
        SpringApplication application = new SpringApplication(LoggingOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);

        // No configuration files (so no .env import) and no beans; the shared name lets DotEnvStandInScanTest see it.
        try (ConfigurableApplicationContext context = application.run(
                "--spring.profiles.active=" + profile,
                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES)) {
            // The run-time check beside the scan: nothing in the started environment came from .env.
            ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(context.getEnvironment());
            LoggingPins.assertEffective(loggingSystem);
            try (LoggingPins.Raised raised = LoggingPins.raise(
                    loggingSystem,
                    Map.of(
                            "org.springframework", LogLevel.TRACE,
                            "org.springframework.security", LogLevel.TRACE,
                            "org.springframework.web", LogLevel.TRACE,
                            "com", LogLevel.TRACE))) {
                raised.also(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
                LoggingPins.assertEffective(loggingSystem);
            }
            assertThat(context.getEnvironment().getActiveProfiles()).contains(profile);
        }
        LoggingPins.assertEffective(loggingSystem);
    }

    /**
     * M2-U1 privacy review, note B: the two loggers that write SQL bind values (patient codes, accession numbers) at
     * TRACE stay at INFO, and do not log at TRACE or DEBUG, when every parent of theirs, root included, is at TRACE.
     */
    @Test
    void theBindValueLoggersStayOffWhenEveryParentIsAtTrace() {
        SpringApplication application = new SpringApplication(LoggingOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);

        // No profile and no arguments: the packaged application.yaml only, which reads no .env.
        try (ConfigurableApplicationContext context = application.run()) {
            ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(context.getEnvironment());
            try (LoggingPins.Raised raised = LoggingPins.raise(
                    loggingSystem,
                    Map.of(
                            "org.hibernate", LogLevel.TRACE,
                            "org.hibernate.orm", LogLevel.TRACE,
                            "org.hibernate.orm.jdbc", LogLevel.TRACE,
                            "org.springframework", LogLevel.TRACE,
                            "org.springframework.jdbc", LogLevel.TRACE,
                            "org.springframework.jdbc.core", LogLevel.TRACE))) {
                raised.also(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
                for (String name :
                        List.of("org.hibernate.orm.jdbc.bind", "org.springframework.jdbc.core.StatementCreatorUtils")) {
                    assertThat(loggingSystem.getLoggerConfiguration(name).getEffectiveLevel())
                            .as(name)
                            .isEqualTo(LogLevel.INFO);
                    org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(name);
                    assertThat(logger.isTraceEnabled() || logger.isDebugEnabled())
                            .as(name + " logs below INFO")
                            .isFalse();
                }
                assertRaisingWorksTheFloorHoldsAndThePinsHoldOnTheirOwn(
                        "org.hibernate.orm.jdbc.unpinned",
                        List.of("org.hibernate.orm.jdbc.bind", "org.springframework.jdbc.core.StatementCreatorUtils"));
            }
        }
        LoggingPins.assertEffective(loggingSystem);
    }

    /**
     * M2-U2 privacy review: the transaction template's logger, which writes a rolled-back callback's exception (a job
     * handler's, with its message) at DEBUG, stays at INFO when every parent of it, root included, is at TRACE.
     */
    @Test
    void theTransactionTemplateLoggerStaysOffWhenEveryParentIsAtTrace() {
        SpringApplication application = new SpringApplication(LoggingOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);

        // No profile and no arguments: the packaged application.yaml only, which reads no .env.
        try (ConfigurableApplicationContext context = application.run()) {
            ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(context.getEnvironment());
            try (LoggingPins.Raised raised = LoggingPins.raise(
                    loggingSystem,
                    Map.of(
                            "org.springframework", LogLevel.TRACE,
                            "org.springframework.transaction", LogLevel.TRACE,
                            "org.springframework.transaction.support", LogLevel.TRACE))) {
                raised.also(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
                String name = "org.springframework.transaction.support.TransactionTemplate";
                assertThat(loggingSystem.getLoggerConfiguration(name).getEffectiveLevel())
                        .as(name)
                        .isEqualTo(LogLevel.INFO);
                org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(name);
                assertThat(logger.isTraceEnabled() || logger.isDebugEnabled())
                        .as(name + " logs below INFO")
                        .isFalse();
                assertRaisingWorksTheFloorHoldsAndThePinsHoldOnTheirOwn(
                        "org.springframework.transaction.support.Unpinned", List.of(name));
            }
        }
        LoggingPins.assertEffective(loggingSystem);
    }

    /**
     * Plan M2.6b (Amendment 13, measure 3): with the parents raised, (1) raising works: a logger under the application's
     * package logs at TRACE; (2) the floor: the unpinned library sibling does not; (3) the pins hold on their own: with
     * the floor detached (and put back), the sibling does log at TRACE while the pinned loggers still log neither at
     * TRACE nor at DEBUG. Before the floor, (2) was the check that raising works; under the floor no library logger is
     * enabled below INFO, so that is shown on the application's logger instead.
     */
    private static void assertRaisingWorksTheFloorHoldsAndThePinsHoldOnTheirOwn(String sibling, List<String> pinned) {
        assertThat(org.slf4j.LoggerFactory.getLogger(LoggingPinsIT.class).isTraceEnabled())
                .as("raising works: a logger of the application logs at TRACE")
                .isTrue();
        assertThat(org.slf4j.LoggerFactory.getLogger(sibling).isTraceEnabled())
                .as("the floor: an unpinned library logger does not log at TRACE")
                .isFalse();

        Map<String, Boolean> withoutTheFloor = LoggingPins.withTheFloorDetached(() -> {
            Map<String, Boolean> enabled = new java.util.LinkedHashMap<>();
            enabled.put(sibling, org.slf4j.LoggerFactory.getLogger(sibling).isTraceEnabled());
            for (String name : pinned) {
                org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(name);
                enabled.put(name, logger.isTraceEnabled() || logger.isDebugEnabled());
            }
            return enabled;
        });

        assertThat(withoutTheFloor)
                .as("with the floor detached: the sibling logs at TRACE, the pinned loggers below INFO not at all")
                .containsEntry(sibling, true);
        for (String name : pinned) {
            assertThat(withoutTheFloor).as(name).containsEntry(name, false);
        }
    }

    /** No beans: only Spring Boot's startup (environment, logging) runs. */
    @Configuration(proxyBeanMethods = false)
    static class LoggingOnly {}
}
