package gy.gov.moh.nphrl.labplatform;

import java.util.Locale;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class LabPlatformApplication {

    /** The logger of uncaught exceptions (plan M2.6b). */
    static final String UNCAUGHT_EXCEPTIONS_LOGGER = "gy.gov.moh.nphrl.labplatform.UncaughtExceptions";

    public static void main(String[] args) {
        useEnglishUnlessAlready(); // first: before any Tomcat StringManager or logger of ours exists
        initialiseLoggingFirst(); // second: the first logging configuration, before anything else can log
        installUncaughtExceptionHandler();
        SpringApplication.run(LabPlatformApplication.class, args);
    }

    /**
     * Makes the JVM's default locale English if its language is not English (plan M2.6c, Amendment 13, correction 4;
     * the early privacy read). Tomcat words its log lines from message bundles in the default locale, and the table of
     * known log lines ({@code LogTextRules}) matches Tomcat's English wording. A default that is already English, in
     * whatever country ({@code en_GY}, {@code en_US}), is left as it is, so that no machine that runs today changes its
     * number or date formatting. Covers a start through {@link #main} only: a JVM that hosts the application another
     * way (a test, an embedding) keeps its own language.
     */
    static void useEnglishUnlessAlready() {
        if (!"en".equals(Locale.getDefault().getLanguage())) {
            Locale.setDefault(Locale.ENGLISH);
        }
    }

    /**
     * Initialises SLF4J, and so logback's first configuration ({@code shared.logging.FirstLoggingConfigurator}), as
     * {@link #main}'s second statement (main-application plan, Amendment 22, change (h), step M2.6i). Without it, the
     * first SLF4J use would be {@code SpringApplication}'s static logger, at {@code main}'s third statement today, only
     * because of that field (fact 17). The call makes it independent of that field and of anything added between the two
     * later. It must come after {@link #useEnglishUnlessAlready}: logback's date converter takes the default locale when
     * the encoder starts. {@code LabPlatformApplicationMainOrderTest} pins the order from the class file.
     *
     * <p>Before it, in {@code main}: this class's initialisation (one string constant) and the locale. A
     * {@code java.util.logging} record written before it, by the JVM, the JDK's platform loggers or a Java agent, is
     * printed by JUL's own console handler: no logback configuration exists yet (fact 1).
     */
    private static void initialiseLoggingFirst() {
        LoggerFactory.getILoggerFactory();
    }

    /**
     * Installs, before the application starts, a default handler for exceptions no one catches (plan M2.6b): it logs
     * at ERROR on {@value #UNCAUGHT_EXCEPTIONS_LOGGER}, text {@code Uncaught exception in thread}, with the throwable
     * attached, so the line passes the redacting appender (class names and stack frames, no message) and the scrubbing
     * encoder, instead of the JVM printing the whole throwable, message included, to standard error.
     *
     * <p>Its limit: it covers threads that have no handler of their own and whose thread group does not override
     * {@code uncaughtException}. A thread with its own handler, or in such a group, is outside it, like any text written
     * straight to standard output or standard error (Amendment 13, "Only what passes logback").
     */
    static void installUncaughtExceptionHandler() {
        Thread.setDefaultUncaughtExceptionHandler(LabPlatformApplication::logUncaught);
    }

    private static void logUncaught(Thread thread, Throwable failure) {
        try {
            LoggerFactory.getLogger(UNCAUGHT_EXCEPTIONS_LOGGER).error("Uncaught exception in thread", failure);
        } catch (Throwable ignored) {
            // Nothing else is printed: the JVM's fallback would print the whole throwable, message included.
        }
    }
}
