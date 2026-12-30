package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import gy.gov.moh.nphrl.labplatform.shared.internal.SecretsDirectoryGuard;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

/**
 * {@code backend/ENVIRONMENT.md} against the code, in both directions (plan M2.1; Codex round 1 on M2-U1, suggestion 3;
 * privacy and security review of M2-U1, note N1).
 *
 * <p><strong>What the code declares.</strong> Every production class annotated with {@link ConfigurationProperties}
 * (found with ArchUnit's importer, test classes excluded) must be a record; each component is a setting, named by the
 * prefix and the component in kebab case, and a component that is itself one of this application's records is followed
 * one level down. Its default is the value the packaged {@code application.yaml} sets, else the record's
 * {@link DefaultValue}. Settings read through a placeholder outside a record are listed in {@link #OUTSIDE_RECORDS},
 * each with the constant that holds its default; the test checks that the placeholder is in that class's source. Settings
 * a class asks the {@code Environment} for, with no default, are listed in {@link #READ_FROM_THE_ENVIRONMENT}, each with
 * the constant that names it.
 *
 * <p><strong>What the document says.</strong> The tables of every {@code ##} section are parsed by their header row.
 * The checks: the {@code labplatform.*} names in the "Setting" columns equal the declared settings (an invented, an
 * obsolete and an undocumented setting are all reported); every "Variable" is Spring Boot's environment form of its
 * setting, or, for a secret, the placeholder {@code application.yaml} binds it from; every "Default" equals the declared
 * default (a setting with no default anywhere has the pinned wording of {@link #NO_DEFAULT_WORDING}); the secrets
 * directory's documented default is the one in {@code application.yaml}'s import; and the "File" column of the
 * "Secrets" table is exactly {@link SecretsDirectoryGuard#ALLOWED_FILE_NAMES}. {@link #thePlantedDriftIsFound} proves
 * each check.
 */
class EnvironmentDocTest {

    private static final String APPLICATION_PACKAGE = "gy.gov.moh.nphrl.labplatform";

    /** Settings read through a placeholder outside a properties record: name to {@code class#constant} of the default. */
    static final Map<String, String> OUTSIDE_RECORDS = Map.of(
            "labplatform.events.recovery-cron",
            "gy.gov.moh.nphrl.labplatform.analytics.internal.EventRegistryMaintenance#RECOVERY_CRON",
            "labplatform.rollups.nightly-cron",
            "gy.gov.moh.nphrl.labplatform.analytics.internal.RollupBuilds#NIGHTLY_CRON");

    /**
     * Settings a class reads from the {@code Environment} itself, with no default: name to {@code class#constant} of the
     * constant the class reads it by, which must be that name (main-application plan M4.32b).
     */
    static final Map<String, String> READ_FROM_THE_ENVIRONMENT =
            Map.of("labplatform.data.installation", "gy.gov.moh.nphrl.labplatform.shared.InstallationData#SETTING");

    /** The documented wording of a setting that has no default anywhere. */
    static final Map<String, String> NO_DEFAULT_WORDING = Map.ofEntries(
            Map.entry("labplatform.rollups.rebuild", "not set"),
            Map.entry("labplatform.seed.anchor", "today in Guyana"),
            // The file store's folder (plan M2.13): no store unless it is set.
            Map.entry("labplatform.files.root", "not set"),
            // The runtime group role (plan M4.2): empty means one account, and the migration grants nothing.
            Map.entry("labplatform.db.app-role", "empty"),
            // What the installation holds (main-application plan M4.31): a start no profile decides must state it.
            Map.entry("labplatform.data.installation", "not set"),
            // The identity mode and the provider's settings (main-application plan M3.9): no default on purpose; the
            // start stops without the mode, and in oidc mode without each required setting.
            Map.entry("labplatform.identity.mode", "not set"),
            Map.entry("labplatform.identity.oidc.issuer-uri", "not set"),
            Map.entry("labplatform.identity.oidc.client-id", "not set"),
            Map.entry("labplatform.identity.oidc.public-origin", "not set"),
            Map.entry("labplatform.identity.oidc.mfa-policy-verification", "not set"),
            Map.entry("labplatform.identity.oidc.fresh-authentication-verification", "not set"),
            Map.entry("labplatform.identity.oidc.logout-style", "not set"));

    private static final Pattern PLACEHOLDER_ONLY = Pattern.compile("^\\$\\{([A-Za-z0-9_]+):?\\}$");
    private static final Pattern SECRETS_DIRECTORY_DEFAULT =
            Pattern.compile("\\$\\{LABPLATFORM_SECRETS_DIR:([^}]*)\\}");

    @Test
    void theDocumentAndTheCodeAgreeInBothDirections() throws Exception {
        Path module = NoAiServiceInMvpTest.moduleDirectory();
        String document = document();
        Map<String, Object> base = baseConfiguration(module);

        List<Class<?>> propertiesTypes = propertiesTypes();
        assertThat(propertiesTypes)
                .extracting(Class::getSimpleName)
                .contains(
                        "JwtProperties",
                        "SeedProperties",
                        "SyntheticSeedProperties",
                        "RollupProperties",
                        "ConfigProperties",
                        "ExportProperties",
                        "QcProperties",
                        "EntryProperties",
                        "FilesProperties",
                        "DatabaseAccountsProperties",
                        "IdentityProperties",
                        "SessionProperties",
                        "SessionCheckPoolProperties",
                        // Main-application plan 5c (i), S5.10a: the gate for real data.
                        "ImportsProperties");
        assertThat(propertiesTypes)
                .as("properties types are records, so their settings can be read from their components")
                .allMatch(Class::isRecord);

        Map<String, String> declared = new HashMap<>();
        for (Class<?> type : propertiesTypes) {
            declared.putAll(recordDefaults(type));
        }
        for (Map.Entry<String, String> outside : OUTSIDE_RECORDS.entrySet()) {
            declared.put(outside.getKey(), outsideDefault(module, outside.getKey(), outside.getValue()));
        }
        for (Map.Entry<String, String> read : READ_FROM_THE_ENVIRONMENT.entrySet()) {
            assertThat(constant(read.getValue()))
                    .as("the setting's name in " + read.getValue())
                    .isEqualTo(read.getKey());
            declared.put(read.getKey(), null);
        }
        Map<String, String> placeholders = new HashMap<>();
        for (String setting : List.copyOf(declared.keySet())) {
            Object value = base.get(setting);
            if (value == null) {
                continue;
            }
            Matcher placeholder = PLACEHOLDER_ONLY.matcher(String.valueOf(value));
            if (placeholder.matches()) {
                placeholders.put(setting, placeholder.group(1));
            } else {
                declared.put(setting, String.valueOf(value));
            }
        }
        assertThat(declared)
                .containsKeys(
                        "labplatform.security.jwt-secret",
                        "labplatform.seed.user-password",
                        "labplatform.qc.backfill.max-attempts",
                        "labplatform.exports.max-concurrent",
                        "labplatform.rollups.nightly-cron")
                .hasSizeGreaterThanOrEqualTo(19);
        assertThat(placeholders)
                .containsEntry("labplatform.security.jwt-secret", "JWT_SECRET")
                .containsEntry("labplatform.seed.user-password", "SEED_USER_PASSWORD");
        // The base file's one value that names the secrets directory (its import), found by that placeholder.
        List<String> secretsDirectoryValues = base.values().stream()
                .map(String::valueOf)
                .filter(value -> SECRETS_DIRECTORY_DEFAULT.matcher(value).find())
                .toList();
        assertThat(secretsDirectoryValues)
                .as("values naming the secrets directory")
                .hasSize(1);
        Matcher secretsDirectory = SECRETS_DIRECTORY_DEFAULT.matcher(secretsDirectoryValues.getFirst());
        assertThat(secretsDirectory.find())
                .as("the secrets directory's default in application.yaml")
                .isTrue();

        assertThat(tables(document)).as("table rows read").hasSizeGreaterThanOrEqualTo(25);
        assertThat(problems(
                        document,
                        declared,
                        placeholders,
                        NO_DEFAULT_WORDING,
                        SecretsDirectoryGuard.ALLOWED_FILE_NAMES,
                        secretsDirectory.group(1)))
                .isEmpty();
    }

    @Test
    void thePlantedDriftIsFound() {
        String planted = """
                ## Secrets

                | Variable | File | Setting | Notes |
                | --- | --- | --- | --- |
                | `PLANTED_SECRET` | `PLANTED_SECRET` | `labplatform.planted.secret` | Read from a placeholder. |
                | `PLANTED_TWO` | `planted.unknown` | none | A file the guard does not allow. |

                ## Where secrets are read from

                | Variable | Default | What it is |
                | --- | --- | --- |
                | `LABPLATFORM_SECRETS_DIR` | `/planted/` | A wrong default. |

                ## Optional settings

                | Setting | Variable | Default | What it does |
                | --- | --- | --- | --- |
                | `labplatform.planted.kept` | `LABPLATFORM_PLANTED_KEPT` | `PT1S` | Right. |
                | `labplatform.planted.wrong-default` | `LABPLATFORM_PLANTED_WRONGDEFAULT` | `6` | A wrong default. |
                | `labplatform.planted.no-default` | `LABPLATFORM_PLANTED_NO_DEFAULT` | not set | A wrong variable. |
                | `labplatform.planted.unworded` | `LABPLATFORM_PLANTED_UNWORDED` | none | No default and no wording. |
                | `labplatform.planted.invented` | `LABPLATFORM_PLANTED_INVENTED` | `1` | Never declared. |
                | `labplatform.planted.obsolete` | `LABPLATFORM_PLANTED_OBSOLETE` | `1` | No longer declared. |
                | `server.port` | `SERVER_PORT` | `8080` | Not ours: variable only. |
                """;
        Map<String, String> declared = new HashMap<>();
        declared.put("labplatform.planted.secret", null);
        declared.put("labplatform.planted.kept", "PT1S");
        declared.put("labplatform.planted.wrong-default", "5");
        declared.put("labplatform.planted.no-default", null);
        declared.put("labplatform.planted.unworded", null);
        declared.put("labplatform.planted.undocumented", "1");

        assertThat(problems(
                        planted,
                        declared,
                        Map.of("labplatform.planted.secret", "PLANTED_SECRET"),
                        Map.of("labplatform.planted.no-default", "not set"),
                        Set.of("PLANTED_SECRET", "planted.extra"),
                        "/run/secrets/"))
                .containsExactlyInAnyOrder(
                        "documented but not declared: labplatform.planted.invented",
                        "documented but not declared: labplatform.planted.obsolete",
                        "declared but not documented: labplatform.planted.undocumented",
                        "wrong variable for labplatform.planted.no-default: documented LABPLATFORM_PLANTED_NO_DEFAULT,"
                                + " expected LABPLATFORM_PLANTED_NODEFAULT",
                        "wrong default for labplatform.planted.wrong-default: documented 6, declared 5",
                        "no default and no pinned wording for labplatform.planted.unworded",
                        "wrong default for LABPLATFORM_SECRETS_DIR: documented /planted/, declared /run/secrets/",
                        "a file the guard allows is not in the Secrets table: planted.extra",
                        "a file in the Secrets table is not allowed by the guard: planted.unknown");

        // The record walk: kebab case, a nested record followed, defaults from @DefaultValue.
        assertThat(recordDefaults(PlantedProperties.class))
                .containsOnlyKeys(
                        "labplatform.planted.listed-setting",
                        "labplatform.planted.unlisted-timeout",
                        "labplatform.planted.nested.max-attempts")
                .containsEntry("labplatform.planted.unlisted-timeout", "PT9S")
                .containsEntry("labplatform.planted.listed-setting", null)
                .containsEntry("labplatform.planted.nested.max-attempts", "3");
    }

    /** The document never holds a made-up test or CI value either (it holds no secret values at all). */
    @Test
    void theDocumentHoldsNoTestValue() throws IOException {
        assertThat(document()).doesNotContain("fake-test-only-").doesNotContain("fake-ci-only-");
    }

    /** Every broken rule; names, variables and defaults only (the document holds no secret values). */
    static List<String> problems(
            String document,
            Map<String, String> declared,
            Map<String, String> placeholders,
            Map<String, String> noDefaultWording,
            Set<String> allowedFiles,
            String secretsDirectoryDefault) {
        List<String> problems = new ArrayList<>();
        Set<String> documented = new TreeSet<>();
        Set<String> secretFiles = new TreeSet<>();
        for (Row row : tables(document)) {
            String setting = row.cell("Setting");
            String variable = row.cell("Variable");
            String defaultValue = row.cell("Default");
            if (row.section().equals("Secrets")
                    && row.cell("File") != null
                    && !row.cell("File").equals("none")) {
                secretFiles.add(row.cell("File"));
            }
            if (variable != null
                    && variable.equals("LABPLATFORM_SECRETS_DIR")
                    && defaultValue != null
                    && !defaultValue.equals(secretsDirectoryDefault)) {
                problems.add("wrong default for LABPLATFORM_SECRETS_DIR: documented " + defaultValue + ", declared "
                        + secretsDirectoryDefault);
            }
            if (setting == null || setting.equals("none")) {
                continue;
            }
            boolean ours = setting.startsWith("labplatform.");
            if (ours) {
                documented.add(setting);
                if (!declared.containsKey(setting)) {
                    continue;
                }
            }
            if (variable != null) {
                String expected = placeholders.getOrDefault(setting, environmentForm(setting));
                if (!variable.equals(expected)) {
                    problems.add(
                            "wrong variable for " + setting + ": documented " + variable + ", expected " + expected);
                }
            }
            if (ours && defaultValue != null) {
                String expected = declared.get(setting);
                if (expected == null) {
                    expected = noDefaultWording.get(setting);
                    if (expected == null) {
                        problems.add("no default and no pinned wording for " + setting);
                        continue;
                    }
                }
                if (!defaultValue.equals(expected)) {
                    problems.add(
                            "wrong default for " + setting + ": documented " + defaultValue + ", declared " + expected);
                }
            }
        }
        for (String setting : documented) {
            if (!declared.containsKey(setting)) {
                problems.add("documented but not declared: " + setting);
            }
        }
        for (String setting : new TreeSet<>(declared.keySet())) {
            if (!documented.contains(setting)) {
                problems.add("declared but not documented: " + setting);
            }
        }
        for (String file : new TreeSet<>(allowedFiles)) {
            if (!secretFiles.contains(file)) {
                problems.add("a file the guard allows is not in the Secrets table: " + file);
            }
        }
        for (String file : secretFiles) {
            if (!allowedFiles.contains(file)) {
                problems.add("a file in the Secrets table is not allowed by the guard: " + file);
            }
        }
        return problems;
    }

    /** One table row: its section's title and its cells by column header, each without its backticks. */
    record Row(String section, Map<String, String> cells) {

        String cell(String header) {
            return cells.get(header);
        }
    }

    /** The rows of every table, by section. */
    static List<Row> tables(String document) {
        List<Row> rows = new ArrayList<>();
        String section = "";
        List<String> headers = null;
        for (String line : document.lines().toList()) {
            if (line.startsWith("## ")) {
                section = line.substring(3).strip();
                headers = null;
                continue;
            }
            if (!line.startsWith("|")) {
                headers = null;
                continue;
            }
            List<String> cells = cells(line);
            if (headers == null) {
                headers = cells;
            } else if (cells.stream().allMatch(cell -> cell.matches("-+"))) {
                continue;
            } else {
                Map<String, String> byHeader = new LinkedHashMap<>();
                for (int i = 0; i < headers.size() && i < cells.size(); i++) {
                    byHeader.put(headers.get(i), cells.get(i));
                }
                rows.add(new Row(section, byHeader));
            }
        }
        return rows;
    }

    private static List<String> cells(String line) {
        String[] parts = line.split("\\|", -1);
        List<String> cells = new ArrayList<>();
        for (int i = 1; i < parts.length - 1; i++) {
            String cell = parts[i].strip();
            if (cell.length() >= 2
                    && cell.startsWith("`")
                    && cell.endsWith("`")
                    && cell.indexOf('`', 1) == cell.length() - 1) {
                cell = cell.substring(1, cell.length() - 1);
            }
            cells.add(cell);
        }
        return cells;
    }

    /** Spring Boot's environment-variable form: upper case, dots to underscores, dashes removed. */
    static String environmentForm(String setting) {
        return setting.toUpperCase(Locale.ROOT).replace('.', '_').replace("-", "");
    }

    /** Every production class annotated with {@link ConfigurationProperties}, by name. */
    private static List<Class<?>> propertiesTypes() {
        List<Class<?>> types = new ArrayList<>();
        for (JavaClass javaClass : new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(APPLICATION_PACKAGE)) {
            if (javaClass.isAnnotatedWith(ConfigurationProperties.class)) {
                types.add(javaClass.reflect());
            }
        }
        types.sort(Comparator.comparing((Class<?> type) -> type.getName()));
        return types;
    }

    /** The settings of one properties record with their {@link DefaultValue} (null where there is none). */
    static Map<String, String> recordDefaults(Class<?> type) {
        ConfigurationProperties annotation = type.getAnnotation(ConfigurationProperties.class);
        String prefix = annotation.prefix().isEmpty() ? annotation.value() : annotation.prefix();
        Map<String, String> settings = new HashMap<>();
        collect(type, prefix, settings);
        return settings;
    }

    private static void collect(Class<?> type, String prefix, Map<String, String> settings) {
        if (!type.isRecord()) {
            throw new IllegalStateException(type.getName() + " is not a record");
        }
        RecordComponent[] components = type.getRecordComponents();
        Parameter[] parameters;
        try {
            parameters = type.getDeclaredConstructor(Arrays.stream(components)
                            .map(RecordComponent::getType)
                            .toArray(Class<?>[]::new))
                    .getParameters();
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(type.getName() + " has no canonical constructor", e);
        }
        for (int i = 0; i < components.length; i++) {
            String name = prefix + "." + kebab(components[i].getName());
            Class<?> componentType = components[i].getType();
            if (componentType.isRecord() && componentType.getName().startsWith(APPLICATION_PACKAGE + ".")) {
                collect(componentType, name, settings);
            } else {
                DefaultValue defaultValue = parameters[i].getAnnotation(DefaultValue.class);
                settings.put(
                        name,
                        defaultValue == null || defaultValue.value().length == 0
                                ? null
                                : String.join(",", defaultValue.value()));
            }
        }
    }

    /** {@code accessTokenTtl} to {@code access-token-ttl}. */
    static String kebab(String camelCase) {
        StringBuilder kebab = new StringBuilder();
        for (char c : camelCase.toCharArray()) {
            if (Character.isUpperCase(c)) {
                kebab.append('-').append(Character.toLowerCase(c));
            } else {
                kebab.append(c);
            }
        }
        return kebab.toString();
    }

    /** The default constant of a setting read outside a record, after checking its placeholder is in that class. */
    private static String outsideDefault(Path module, String setting, String classAndConstant) throws Exception {
        String className = classAndConstant.substring(0, classAndConstant.indexOf('#'));
        String constant = classAndConstant.substring(classAndConstant.indexOf('#') + 1);
        Path source = module.resolve("src/main/java").resolve(className.replace('.', '/') + ".java");
        assertThat(Files.readString(source, StandardCharsets.UTF_8))
                .as("the placeholder of " + setting + " in " + className)
                .contains("\"${" + setting + ":\" + " + constant + " + \"}\"");
        return constant(classAndConstant);
    }

    /** The value of a {@code class#constant}. */
    private static String constant(String classAndConstant) throws Exception {
        String[] parts = classAndConstant.split("#");
        Field field = Class.forName(parts[0]).getDeclaredField(parts[1]);
        field.setAccessible(true);
        return String.valueOf(field.get(null));
    }

    private static Map<String, Object> baseConfiguration(Path module) throws IOException {
        Map<String, Object> values = new HashMap<>();
        for (PropertySource<?> source : new YamlPropertySourceLoader()
                .load(
                        "application.yaml",
                        new FileSystemResource(module.resolve("src/main/resources/application.yaml")))) {
            for (String name : ((EnumerablePropertySource<?>) source).getPropertyNames()) {
                values.put(name, source.getProperty(name));
            }
        }
        return values;
    }

    private static String document() throws IOException {
        return Files.readString(
                NoAiServiceInMvpTest.moduleDirectory().resolve(CommittedSecretsScanTest.DOC), StandardCharsets.UTF_8);
    }

    /** Planted for {@link #thePlantedDriftIsFound}; never registered with Spring. */
    @ConfigurationProperties("labplatform.planted")
    record PlantedProperties(
            String listedSetting, @DefaultValue("PT9S") Duration unlistedTimeout, Nested nested) {

        record Nested(@DefaultValue("3") int maxAttempts) {}
    }
}
