package gy.gov.moh.nphrl.labplatformtest.refused;

import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;

/**
 * A start that fails while its settings are bound (plan M2.6w, {@code RefusedSettingIT}). A {@code SpringApplication} on
 * a configuration that only enables {@link EntryProperties}, web type {@code NONE}, with its arguments passed on (the
 * test gives {@code labplatform.entry.lock-timeout} a value that is no duration). No database is needed: binding fails
 * at the context's refresh, before anything else. The failure is Spring Boot's to report, through the application's
 * logging; this probe catches it, so that the JVM does not print it raw, and prints nothing of it. It prints
 * {@value #DONE} when the start failed as expected.
 */
public final class RefusedSettingProbe {

    /** Printed after the start failed as expected (plain ASCII, no registry marker). */
    public static final String DONE = "refused-setting-probe-done";

    private RefusedSettingProbe() {}

    public static void main(String[] arguments) {
        SpringApplication application = new SpringApplication(EntrySettingsOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try {
            application.run(arguments);
            throw new AssertionError("the start was expected to fail while its settings are bound");
        } catch (RuntimeException expected) {
            // Reported by Spring Boot itself (an analyzer's report); never printed here.
        }
        System.out.println(DONE);
    }

    /**
     * Only {@link EntryProperties}, enabled. A {@code TestConfiguration}, so that no component scan of a test ever takes
     * it ({@code TestSourceStereotypesTest}); as the source of this probe's application it is an ordinary configuration.
     */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EntryProperties.class)
    static class EntrySettingsOnly {}
}
