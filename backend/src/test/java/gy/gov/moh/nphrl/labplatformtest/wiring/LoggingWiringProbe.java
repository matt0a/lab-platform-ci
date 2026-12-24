package gy.gov.moh.nphrl.labplatformtest.wiring;

import ch.qos.logback.classic.LoggerContext;
import gy.gov.moh.nphrl.labplatform.shared.logging.LoggingWiring;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The child JVM's main class for {@code LoggingWiringIT} (main-application plan, Amendment 22, change (e), step
 * M2.6k). It describes the JVM's one global logger context at two moments, with {@link LoggingWiring#describe}, and
 * writes each description to a file in its working directory, for the parent to compare:
 *
 * <ol>
 *   <li>{@value #FIRST}: right after its first SLF4J use, which is its first statement. Logback's own
 *       auto-configuration has then run the application's first configuration ({@code FirstLoggingConfigurator}).
 *   <li>{@value #SPRING_BOOT}: while a bare {@code SpringApplication} is open, started with the arguments it is given
 *       (no configuration files, no Compose) and no web server, so that Spring Boot has set up logging from
 *       {@code logback-spring.xml} under default properties.
 * </ol>
 *
 * It prints nothing of its own and writes no value of the application's: a description holds class names, names,
 * states, levels, the pattern and the charset. The files are written with {@link Properties#store}, which escapes every
 * character a key or value could hold.
 */
public final class LoggingWiringProbe {

    /** The file of the description right after the first SLF4J use. */
    public static final String FIRST = "wiring-first.properties";

    /** The file of the description while the bare application is open. */
    public static final String SPRING_BOOT = "wiring-spring-boot.properties";

    private LoggingWiringProbe() {}

    public static void main(String[] arguments) throws IOException {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        write(Path.of(FIRST), LoggingWiring.describe(context));

        SpringApplication application = new SpringApplication(Bare.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try (ConfigurableApplicationContext ignored = application.run(arguments)) {
            write(Path.of(SPRING_BOOT), LoggingWiring.describe(context));
        }
    }

    private static void write(Path file, LoggingWiring.Description description) throws IOException {
        Properties items = new Properties();
        items.putAll(description.items());
        try (OutputStream out = Files.newOutputStream(file)) {
            items.store(out, null);
        }
    }

    /**
     * No beans and no auto-configuration: only Spring Boot's start (environment, logging) runs. Deliberately not
     * annotated as a configuration, so that the component scan of the application's own test contexts never picks it
     * up.
     */
    static class Bare {}
}
