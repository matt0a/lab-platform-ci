package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.Configurator;
import ch.qos.logback.classic.spi.ConfiguratorRank;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * The competing providers of logback's first configuration, pinned exactly (main-application plan, Amendment 22, change
 * (g), step M2.6l), on the test class path. Logback finds {@link Configurator} services through the class loader that
 * defined its own {@code Configurator} (fact 1) and runs them by rank from high to low; a rank that is lowered changes
 * no output line (Spring Boot's {@code RootLogLevelConfigurator} returns {@code INVOKE_NEXT_IF_ANY}), so only this test
 * sees it. The packaged jar's providers are
 * checked by {@code FirstConfigurationPackagedIT} (step M2.6m), after the {@code package} phase.
 *
 * <p>The expected ranks are written out (50 and 20), not taken from {@link ConfiguratorRank}'s constants: a test that
 * takes its expectation from the constant it guards cannot see that constant change.
 */
class ConfiguratorProvidersTest {

    static final String DESCRIPTOR = "META-INF/services/ch.qos.logback.classic.spi.Configurator";

    static final String SPRING_BOOT_PROVIDER = "org.springframework.boot.logging.logback.RootLogLevelConfigurator";

    @Test
    void theClassPathNamesExactlyTwoProvidersOursAtFiftyAndSpringBootsWithoutARank() throws Exception {
        ClassLoader logbacks = Configurator.class.getClassLoader();

        List<String> named = new ArrayList<>();
        Enumeration<URL> files = logbacks.getResources(DESCRIPTOR);
        while (files.hasMoreElements()) {
            URL file = files.nextElement();
            try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(file.openStream(), StandardCharsets.UTF_8))) {
                reader.lines()
                        .map(line -> line.replaceFirst("#.*", "").trim())
                        .filter(line -> !line.isEmpty())
                        .forEach(named::add);
            }
        }
        assertThat(named)
                .as("the providers the service files name, each once")
                .containsExactlyInAnyOrder(FirstLoggingConfigurator.class.getName(), SPRING_BOOT_PROVIDER);

        List<String> loaded = ServiceLoader.load(Configurator.class, logbacks).stream()
                .map(provider -> provider.type().getName())
                .toList();
        assertThat(loaded)
                .as("the providers logback's ServiceLoader finds")
                .containsExactlyInAnyOrder(FirstLoggingConfigurator.class.getName(), SPRING_BOOT_PROVIDER);

        ConfiguratorRank ours = FirstLoggingConfigurator.class.getAnnotation(ConfiguratorRank.class);
        assertThat(ours).as("the first configuration's rank annotation").isNotNull();
        assertThat(ours.value()).as("the first configuration's rank").isEqualTo(50);

        Class<?> springBoots = Class.forName(SPRING_BOOT_PROVIDER, false, logbacks);
        assertThat(springBoots.getAnnotation(ConfiguratorRank.class))
                .as("Spring Boot's provider carries no rank annotation")
                .isNull();
        // Logback's rank for a provider without the annotation (ContextInitializer's comparator, lines 199 to 213).
        assertThat(ConfiguratorRank.DEFAULT).as("logback's default rank").isEqualTo(20);
    }
}
