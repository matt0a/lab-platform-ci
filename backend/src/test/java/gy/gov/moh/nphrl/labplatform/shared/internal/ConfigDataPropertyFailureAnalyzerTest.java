package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataResource;
import org.springframework.boot.context.config.InactiveConfigDataAccessException;
import org.springframework.boot.context.config.InvalidConfigDataPropertyException;
import org.springframework.boot.context.config.Profiles;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.DescriptiveResource;

/**
 * {@link ConfigDataPropertyFailureAnalyzer} (main-application plan, Amendment 22, change (d), step M2.6r): the exact text
 * for each of its two exception types. Spring Boot's constructors of both are package-private, so they are built by
 * reflection here, with an invented property value, a source name and an origin; the child JVM cases of
 * {@code FirstConfigurationIT} make them the way Spring Boot does.
 */
class ConfigDataPropertyFailureAnalyzerTest {

    private final ConfigDataPropertyFailureAnalyzer analyzer = new ConfigDataPropertyFailureAnalyzer();

    private static final Origin ORIGIN =
            new TextResourceOrigin(new DescriptiveResource("invented.yaml"), new TextResourceOrigin.Location(3, 12));

    @Test
    void aRefusedPropertyIsReportedByItsNameItsReplacementAndItsOriginNeverItsValue() throws Exception {
        Constructor<InvalidConfigDataPropertyException> constructor =
                InvalidConfigDataPropertyException.class.getDeclaredConstructor(
                        ConfigurationProperty.class,
                        boolean.class,
                        ConfigurationPropertyName.class,
                        ConfigDataResource.class);
        constructor.setAccessible(true);
        InvalidConfigDataPropertyException invalid = constructor.newInstance(
                new ConfigurationProperty(ConfigurationPropertyName.of("spring.profiles"), "zz-invented-value", ORIGIN),
                false,
                ConfigurationPropertyName.of("spring.config.activate.on-profile"),
                null);

        FailureAnalysis analysis = analyzer.analyze(new IllegalStateException("a wrapper", invalid));

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("Property 'spring.profiles' is invalid and should be replaced with"
                        + " 'spring.config.activate.on-profile' [origin: invented.yaml - 4:13]")
                .doesNotContain("zz-invented-value");
        assertThat(analysis.getAction())
                .isEqualTo("Correct the configuration file the description names, at the place it gives: remove the"
                        + " property, or replace it as the description says.");
    }

    @Test
    void aPropertyOfAnInactiveDocumentIsReportedByItsNameItsSourceAndItsOrigin() throws Exception {
        Constructor<InactiveConfigDataAccessException> constructor =
                InactiveConfigDataAccessException.class.getDeclaredConstructor(
                        PropertySource.class, ConfigDataResource.class, String.class, Origin.class);
        constructor.setAccessible(true);
        PropertySource<?> source = new MapPropertySource("invented document", Map.of());
        InactiveConfigDataAccessException inactive =
                constructor.newInstance(source, null, Profiles.INCLUDE_PROFILES_PROPERTY_NAME, ORIGIN);

        FailureAnalysis analysis = analyzer.analyze(inactive);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("Inactive property source 'invented document' cannot contain property '"
                        + Profiles.INCLUDE_PROFILES_PROPERTY_NAME + "' [origin: invented.yaml - 4:13]");
        assertThat(analysis.getAction())
                .isEqualTo("Correct the configuration file the description names, at the place it gives: a document"
                        + " activated on a profile that is not active may not include other profiles; move the setting"
                        + " into a document that is always active, or remove it.");
    }

    @Test
    void anotherFailureIsNotAnalyzed() {
        assertThat(analyzer.analyze(new IllegalStateException("not a configuration property")))
                .isNull();
    }

    /** Registered in this module's {@code META-INF/spring.factories} under Spring Boot's failure analyzer key. */
    @Test
    void theAnalyzerIsRegistered() throws IOException {
        assertThat(YamlSyntaxFailureAnalyzerTest.registeredAnalyzers())
                .contains(ConfigDataPropertyFailureAnalyzer.class.getName());
    }
}
