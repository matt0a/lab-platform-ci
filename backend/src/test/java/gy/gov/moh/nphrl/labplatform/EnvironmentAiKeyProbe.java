package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.testsupport.IdentityModeArguments;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Child-JVM main class of {@link EnvironmentAiKeyIT} (plan D110, "S3.12 removed from the MVP build", row 7). Not a
 * test itself. Arguments: {@code <mode> <profile> <marker>}, with mode {@code check}, {@code control} or
 * {@code dotenv}, and profile {@code default} (mapped to an empty {@code --spring.profiles.active=}), {@code ci},
 * {@code demo} or {@code dev}. The marker is a synthetic value made by the test, never a real key.
 *
 * <p>Starts the real application with {@code ANTHROPIC_API_KEY} set (from the process environment, or, in mode
 * {@code dotenv}, only from the {@code .env} file the demo profile imports), checks that the key really is resolvable
 * and that nothing AI-related was built, and shuts down. Every path ends in {@link System#exit}; each failure has its
 * own exit code (see the constants), which the parent names in its failure message. A daemon thread halts the child
 * with code 10 after {@link #TIME_LIMIT}, so it cannot linger if the parent is killed. The probe never prints the
 * marker except in mode {@code control}, whose purpose is to show that the parent would find a printed key.
 *
 * <p>Each start also runs the run-time check of {@link ProfileFilesWithoutDotEnv#fromDotEnv}: in modes {@code check}
 * and {@code control} nothing may come from a {@code .env} (code 11); in mode {@code dotenv}, the one start in the test
 * tree that loads configuration files for dev or demo on purpose (a synthetic {@code .env} in a temporary directory),
 * the check must see that file (code 12), so it is shown to recognise a real {@code .env} import.
 */
public final class EnvironmentAiKeyProbe {

    static final int EXIT_OK = 0;
    static final int EXIT_USAGE = 2;
    static final int EXIT_EXCEPTION = 3;
    static final int EXIT_NOT_IN_PROCESS_ENVIRONMENT = 4;
    static final int EXIT_NOT_RESOLVED_BY_SPRING = 5;
    static final int EXIT_WRONG_PROFILES = 6;
    static final int EXIT_ASSISTANT_BEAN = 7;
    static final int EXIT_NOT_LIVE = 8;
    static final int EXIT_DEVTOOLS_ON_CLASS_PATH = 9;
    static final int EXIT_TIME_LIMIT = 10;
    static final int EXIT_READ_DOT_ENV = 11;
    static final int EXIT_DOT_ENV_NOT_SEEN = 12;

    /** The child halts itself after this, below the parent's 180 s wait, so it never outlives a killed parent. */
    static final Duration TIME_LIMIT = Duration.ofSeconds(170);

    static final String KEY = "ANTHROPIC_API_KEY";
    static final String CLOSED_LINE = "environment-ai-key-probe: closed";
    static final String DEFAULT_PROFILE = "default";
    static final Set<String> MODES = Set.of("check", "control", "dotenv");
    static final Set<String> DOT_ENV_PROFILES = Set.of("dev", "demo");

    private static final String ASSISTANT_PACKAGE = "gy.gov.moh.nphrl.labplatform.assistant";

    private EnvironmentAiKeyProbe() {}

    public static void main(String[] args) {
        // If the parent test JVM is killed, nobody destroys this child: it halts itself (no shutdown hooks needed).
        Thread.ofPlatform().daemon().name("environment-ai-key-probe-time-limit").start(() -> {
            try {
                Thread.sleep(TIME_LIMIT);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            System.err.println("environment-ai-key-probe: time limit reached, halting");
            System.err.flush();
            Runtime.getRuntime().halt(EXIT_TIME_LIMIT);
        });
        int code;
        try {
            code = run(args);
        } catch (Throwable e) {
            e.printStackTrace();
            code = EXIT_EXCEPTION;
        }
        System.out.flush();
        System.err.flush();
        System.exit(code);
    }

    private static int run(String[] args) throws Exception {
        if (devtoolsPresent()) {
            return EXIT_DEVTOOLS_ON_CLASS_PATH;
        }
        if (args.length != 3 || !MODES.contains(args[0]) || args[2].isBlank()) {
            return EXIT_USAGE;
        }
        String mode = args[0];
        String profile = DEFAULT_PROFILE.equals(args[1]) ? "" : args[1];
        String marker = args[2];

        String fromEnvironment = System.getenv(KEY);
        if (mode.equals("dotenv") ? fromEnvironment != null : !marker.equals(fromEnvironment)) {
            return EXIT_NOT_IN_PROCESS_ENVIRONMENT;
        }

        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        // Spring Boot names the first stack frame called "main" in its "Started ..." line; that would be this probe.
        application.setMainApplicationClass(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> arguments = new ArrayList<>(List.of(
                "--spring.profiles.active=" + profile,
                "--spring.docker.compose.enabled=false",
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false"));
        // Main-application plan M3.9: every start states its identity mode. The default profile runs in oidc mode, with
        // placeholder provider settings and an empty seed password (the command line outranks the SEED_USER_PASSWORD
        // the parent puts in this process's environment; oidc refuses one); the others in local mode.
        arguments.addAll(IdentityModeArguments.forProfile(profile));
        if (!mode.equals("dotenv") && DOT_ENV_PROFILES.contains(profile)) {
            // Tests never read the developer's .env (plan §2.1): the profile files without their .env import.
            arguments.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
            ProfileFilesWithoutDotEnv.apply(application, profile);
        }

        int code;
        try (ConfigurableApplicationContext context = application.run(arguments.toArray(String[]::new))) {
            code = dotEnvCheck(context, mode);
            if (code == EXIT_OK) {
                code = inspect(context, profile, marker);
            }
            if (code == EXIT_OK && mode.equals("control")) {
                String value = context.getEnvironment().getProperty(KEY);
                LoggerFactory.getLogger(EnvironmentAiKeyProbe.class).warn("control case, the key: {}", value);
                System.err.println("control case, the key: " + value);
            }
        }
        System.out.println(CLOSED_LINE);
        return code;
    }

    /**
     * The run-time check of {@link ProfileFilesWithoutDotEnv#fromDotEnv} on this start. In modes {@code check} and
     * {@code control} (every profile) nothing may come from a {@code .env}; the source names found, never a value, go
     * to standard error. In mode {@code dotenv}, which imports the synthetic {@code .env} the parent wrote on purpose,
     * the check must find it: proof that it recognises a real {@code .env} import by Spring Boot.
     */
    private static int dotEnvCheck(ConfigurableApplicationContext context, String mode) {
        List<String> found = ProfileFilesWithoutDotEnv.fromDotEnv(context.getEnvironment());
        if (mode.equals("dotenv")) {
            return found.isEmpty() ? EXIT_DOT_ENV_NOT_SEEN : EXIT_OK;
        }
        if (!found.isEmpty()) {
            System.err.println("environment-ai-key-probe: property sources from a .env file or with a configuration"
                    + " import: " + found);
            return EXIT_READ_DOT_ENV;
        }
        return EXIT_OK;
    }

    private static int inspect(ConfigurableApplicationContext context, String profile, String marker) throws Exception {
        if (!marker.equals(context.getEnvironment().getProperty(KEY))) {
            return EXIT_NOT_RESOLVED_BY_SPRING;
        }
        String[] expectedProfiles = profile.isEmpty() ? new String[0] : new String[] {profile};
        if (!Arrays.equals(context.getEnvironment().getActiveProfiles(), expectedProfiles)) {
            return EXIT_WRONG_PROFILES;
        }
        ConfigurableListableBeanFactory beans = context.getBeanFactory();
        for (String name : beans.getBeanDefinitionNames()) {
            Class<?> type = beans.getType(name, false);
            BeanDefinition definition = beans.getBeanDefinition(name);
            String className = definition.getBeanClassName();
            if ((type != null && type.getName().startsWith(ASSISTANT_PACKAGE))
                    || (className != null && className.startsWith(ASSISTANT_PACKAGE))
                    || namesAnthropic(name)
                    || (type != null && namesAnthropic(type.getName()))
                    || (className != null && namesAnthropic(className))) {
                return EXIT_ASSISTANT_BEAN;
            }
        }
        int port = context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health/liveness"))
                                .timeout(Duration.ofSeconds(30))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            return EXIT_NOT_LIVE;
        }
        JsonNode status = JsonMapper.builder().build().readTree(response.body()).get("status");
        return status != null && "UP".equals(status.asString()) ? EXIT_OK : EXIT_NOT_LIVE;
    }

    private static boolean namesAnthropic(String value) {
        return value.toLowerCase(Locale.ROOT).contains("anthropic");
    }

    private static boolean devtoolsPresent() {
        try {
            Class.forName(
                    "org.springframework.boot.devtools.restart.Restarter",
                    false,
                    EnvironmentAiKeyProbe.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** What an exit code means, for the parent's failure message. */
    static String meaning(int code) {
        return switch (code) {
            case EXIT_OK -> "passed";
            case EXIT_USAGE -> "wrong arguments";
            case EXIT_EXCEPTION -> "an exception (see standard error)";
            case EXIT_NOT_IN_PROCESS_ENVIRONMENT -> "the process environment did not hold the key as expected";
            case EXIT_NOT_RESOLVED_BY_SPRING -> "Spring did not resolve the key to the marker";
            case EXIT_WRONG_PROFILES -> "the active profiles differ from the one asked for";
            case EXIT_ASSISTANT_BEAN ->
                "a bean class is under " + ASSISTANT_PACKAGE + ", or a bean name or class name contains anthropic"
                        + " (any case)";
            case EXIT_NOT_LIVE -> "liveness did not answer 200 with status UP";
            case EXIT_DEVTOOLS_ON_CLASS_PATH -> "spring-boot-devtools is on the child's class path";
            case EXIT_TIME_LIMIT ->
                "the child reached its own time limit of " + TIME_LIMIT.toSeconds() + " s and halted";
            case EXIT_READ_DOT_ENV ->
                "a property source came from a .env file or holds a configuration import (names on standard error)";
            case EXIT_DOT_ENV_NOT_SEEN -> "the run-time check did not see the synthetic .env of the dotenv mode";
            default -> "unknown exit code";
        };
    }
}
