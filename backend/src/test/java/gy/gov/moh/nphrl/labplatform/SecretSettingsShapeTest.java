package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy;
import org.springframework.validation.Validator;
import org.springframework.validation.annotation.Validated;

/**
 * No report of a failed start can print a secret setting (privacy review of unit M2-U2a, round 1 note 5 and round 2
 * note 1). Spring Boot's report of a setting that could not be converted to its type ({@code BindFailureAnalyzer}) or
 * that failed validation ({@code BindValidationFailureAnalyzer}) prints the rejected value ({@code Value: "…"}).
 * Spring Boot 4.1.2 validates a bound configuration class when it is {@code @Validated}, when it implements Spring's
 * {@link Validator} itself (instance or constructor-bound type: {@code ConfigurationPropertiesBinder.getSelfValidator}),
 * and for every class when a bean named {@value EnableConfigurationProperties#VALIDATOR_BEAN_NAME} exists
 * ({@code ConfigurationPropertiesBinder.getValidators}).
 *
 * <p>The secret settings are the dotted setting names of the "Secrets" table of {@code ENVIRONMENT.md}, read with
 * {@link CommittedSecretsScanTest#secretNames} (the table's variables, file names and settings; a variable that the
 * application never reads, such as the local database container's password, has no setting and so nothing to map).
 * Each must map to a member that is a {@code String} with no Bean Validation constraint on it (record component, field,
 * accessor, constructor parameter; for a JavaBean of Spring Boot's, field, getter, setter and its parameter), in a class
 * that is neither {@code @Validated} nor a {@link Validator}. A row that maps to nothing fails. Second net: a
 * component of the application's configuration records whose name looks like a secret but is not in the table fails,
 * with the instruction to add the row. Also refused: {@code @ConfigurationProperties} on a {@code @Bean} method of the
 * application (there is none, and this pins it: such a binding is not a class this test can read), and the name of
 * the global validator bean anywhere in the main sources.
 *
 * <p>What it still cannot see: a secret under a name that is neither in the table nor secret-like (an {@code apiKey}
 * no row names); a secret read another way ({@code @Value}, {@code Environment.getProperty}); a library's own
 * configuration class other than the ones the table names; a global validator bean that a library would register.
 */
class SecretSettingsShapeTest {

    private static final String APPLICATION_PACKAGE = "gy.gov.moh.nphrl.labplatform";

    /** A setting's name as the table writes it: lower case, dotted, kebab-case parts. */
    private static final Pattern SETTING = Pattern.compile("[a-z][a-z0-9-]*(?:\\.[a-z0-9-]+)+");

    /**
     * A component name that looks like a secret (the second net). Not "token": {@code JwtProperties.accessTokenTtl} is a
     * token's lifetime, not a secret.
     */
    private static final Pattern SECRET_LIKE = Pattern.compile("(?i)secret|password|credential|api-?key|private-?key");

    /** Spring Boot's own settings the table names, mapped by hand to their JavaBean property. */
    private static final Map<String, BootProperty> BOOT_SETTINGS =
            Map.of("spring.datasource.password", new BootProperty(DataSourceProperties.class, "password"));

    record BootProperty(Class<?> type, String property) {}

    /** A record component of the application, by setting name. */
    record Component(Class<?> owner, RecordComponent[] components, int index) {}

    @Test
    void everySecretOfTheTableIsPlainTextWithoutAConstraintInAClassThatIsNotValidated() throws IOException {
        Path module = NoAiServiceInMvpTest.moduleDirectory();
        Set<String> tableSettings = new TreeSet<>();
        for (String name : CommittedSecretsScanTest.secretNames(
                Files.readString(module.resolve(CommittedSecretsScanTest.DOC), StandardCharsets.UTF_8))) {
            if (SETTING.matcher(name).matches()) {
                tableSettings.add(name);
            }
        }
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(APPLICATION_PACKAGE);
        List<Class<?>> propertiesTypes = new ArrayList<>();
        List<String> findings = new ArrayList<>();
        for (JavaClass javaClass : production) {
            if (javaClass.isAnnotatedWith(ConfigurationProperties.class)) {
                propertiesTypes.add(javaClass.reflect());
            }
            for (JavaMethod method : javaClass.getMethods()) {
                if (method.isAnnotatedWith(ConfigurationProperties.class)) {
                    findings.add(javaClass.getSimpleName() + "." + method.getName()
                            + " binds settings on a @Bean method (not readable here: bind a record instead)");
                }
            }
        }
        assertThat(propertiesTypes).as("the configuration classes found").isNotEmpty();

        Map<String, Component> applicationSettings = new LinkedHashMap<>();
        for (Class<?> type : propertiesTypes) {
            checkClass(type, findings);
            collect(type, prefixOf(type), 0, applicationSettings, findings);
        }
        for (BootProperty boot : BOOT_SETTINGS.values()) {
            checkClass(boot.type(), findings);
        }

        for (String setting : tableSettings) {
            Component component = applicationSettings.get(setting);
            BootProperty boot = BOOT_SETTINGS.get(setting);
            if (component != null) {
                checkComponent(setting, component, findings);
            } else if (boot != null) {
                checkBootProperty(setting, boot, findings);
            } else {
                findings.add("the Secrets table's setting " + setting + " maps to no configuration member");
            }
        }
        for (Map.Entry<String, Component> entry : applicationSettings.entrySet()) {
            String name =
                    entry.getValue().components()[entry.getValue().index()].getName();
            if (SECRET_LIKE.matcher(name).find() && !tableSettings.contains(entry.getKey())) {
                findings.add(
                        entry.getKey() + " looks like a secret: add its row to the Secrets table of ENVIRONMENT.md");
            }
        }
        findings.addAll(globalValidatorFindings(module));

        assertThat(findings)
                .as("secret settings that a failed-start report could print")
                .isEmpty();
        // Not vacuous: the table's three secret settings were read and each was checked above.
        assertThat(tableSettings)
                .as("the secret settings of the table")
                .containsExactlyInAnyOrder(
                        "labplatform.security.jwt-secret",
                        "labplatform.seed.user-password",
                        "spring.datasource.password");
    }

    /** No class of the configuration is validated or validates itself. */
    private static void checkClass(Class<?> type, List<String> findings) {
        if (MergedAnnotations.from(type, SearchStrategy.TYPE_HIERARCHY).isPresent(Validated.class)) {
            findings.add(type.getSimpleName() + " is @Validated");
        }
        if (Validator.class.isAssignableFrom(type)) {
            findings.add(type.getSimpleName() + " implements Spring's Validator (Spring Boot then validates it)");
        }
    }

    private static void collect(
            Class<?> type, String prefix, int depth, Map<String, Component> settings, List<String> findings) {
        if (!type.isRecord()) {
            findings.add(type.getSimpleName() + " is not a record (EnvironmentDocTest requires one)");
            return;
        }
        RecordComponent[] components = type.getRecordComponents();
        for (int index = 0; index < components.length; index++) {
            String setting = prefix + "." + kebab(components[index].getName());
            Class<?> componentType = components[index].getType();
            if (depth == 0
                    && componentType.isRecord()
                    && componentType.getName().startsWith(APPLICATION_PACKAGE)) {
                collect(componentType, setting, depth + 1, settings, findings);
            } else {
                settings.put(setting, new Component(type, components, index));
            }
        }
    }

    private static void checkComponent(String setting, Component component, List<String> findings) {
        RecordComponent recordComponent = component.components()[component.index()];
        if (recordComponent.getType() != String.class) {
            findings.add(setting + " is a " + recordComponent.getType().getSimpleName() + ", not a String");
        }
        Class<?> owner = component.owner();
        List<AnnotatedElement> places = new ArrayList<>();
        places.add(recordComponent);
        places.add(recordComponent.getAccessor());
        places.add(field(owner, recordComponent.getName()));
        Class<?>[] parameterTypes = Arrays.stream(component.components())
                .map(RecordComponent::getType)
                .toArray(Class<?>[]::new);
        try {
            places.add(owner.getDeclaredConstructor(parameterTypes).getParameters()[component.index()]);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
        constraints(setting, places, findings);
    }

    private static void checkBootProperty(String setting, BootProperty boot, List<String> findings) {
        String suffix = Character.toUpperCase(boot.property().charAt(0))
                + boot.property().substring(1);
        Field field = field(boot.type(), boot.property());
        Method getter;
        Method setter;
        try {
            getter = boot.type().getMethod("get" + suffix);
            setter = boot.type().getMethod("set" + suffix, String.class);
        } catch (NoSuchMethodException e) {
            findings.add(setting + " has no String getter and setter in "
                    + boot.type().getSimpleName());
            return;
        }
        if (field.getType() != String.class || getter.getReturnType() != String.class) {
            findings.add(setting + " is not a String in " + boot.type().getSimpleName());
        }
        constraints(setting, List.of(field, getter, setter, setter.getParameters()[0]), findings);
    }

    private static void constraints(String setting, List<AnnotatedElement> places, List<String> findings) {
        for (AnnotatedElement place : places) {
            for (Annotation annotation : place.getAnnotations()) {
                if (annotation.annotationType().getName().startsWith("jakarta.validation.")) {
                    findings.add(
                            setting + " carries @" + annotation.annotationType().getSimpleName());
                }
            }
        }
    }

    /** The name of the bean that would validate every configuration class appears nowhere in the main sources. */
    private static List<String> globalValidatorFindings(Path module) throws IOException {
        List<String> findings = new ArrayList<>();
        try (Stream<Path> files = Files.walk(module.resolve("src/main/java"))) {
            for (Path file :
                    files.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (Files.readString(file, StandardCharsets.UTF_8)
                        .contains(EnableConfigurationProperties.VALIDATOR_BEAN_NAME)) {
                    findings.add(file.getFileName() + " names the bean "
                            + EnableConfigurationProperties.VALIDATOR_BEAN_NAME);
                }
            }
        }
        return findings;
    }

    private static String prefixOf(Class<?> type) {
        return MergedAnnotations.from(type).get(ConfigurationProperties.class).getString("prefix");
    }

    private static Field field(Class<?> type, String name) {
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code jwtSecret} as Spring Boot's canonical setting part, {@code jwt-secret}. */
    static String kebab(String camel) {
        return camel.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
    }
}
