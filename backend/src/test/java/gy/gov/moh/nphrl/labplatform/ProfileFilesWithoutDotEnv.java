package gy.gov.moh.nphrl.labplatform;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * Starts the dev or demo profile in a test without reading the developer's {@code .env} (plan §2.1), which may hold
 * real secrets: {@code application-dev.yaml} and {@code application-demo.yaml} import {@code ../.env}. Used by
 * {@code ApiDocsExposureIT}, {@code QcBackfillStartupIT}, {@code PurgeSwitchStartupIT} and
 * {@code EnvironmentAiKeyProbe}.
 *
 * <p>The application loads no configuration files itself (the caller passes {@code --spring.config.name=}
 * {@link #NO_CONFIG_FILES}, a name no file has) and {@link #apply} adds, through an initializer, the real
 * {@code application-<profile>.yaml} above the real {@code application.yaml}, each minus exactly its configuration
 * import (the profile file's {@code .env} import, the base file's secrets directory of plan M2.1; properties added after
 * startup are never imported anyway) and its Docker Compose settings ({@link #dropped} reports what was left out), below
 * the command-line arguments and the environment as Spring Boot orders them.
 *
 * <p>{@code DotEnvStandInScanTest} reads the test sources and proves every start of dev or demo is written this way;
 * that is the first line. {@link #assertNothingFromDotEnv} is the second: each such start also checks its own started
 * environment, which catches what a source scan cannot see (a configuration location, additional location or import
 * passed some other way, an environment variable, a constant from another file). It runs after startup, so it cannot
 * stop a read that already happened: it detects it, the test fails, and the fault is seen.
 */
public final class ProfileFilesWithoutDotEnv {

    /** Pass as {@code --spring.config.name=...}: no file has this name, so Spring Boot loads none. */
    public static final String NO_CONFIG_FILES = "profile-files-without-dot-env-loads-no-config-files";

    private static final String IMPORT = "spring.config.import";

    /**
     * The one configuration import allowed (plan M2.1): {@code application.yaml}'s secrets directory, a config tree,
     * exactly as the file writes it. It reads one value per file from a directory and never a {@code .env} file.
     */
    public static final String SECRETS_DIRECTORY_IMPORT =
            "optional:configtree:${LABPLATFORM_SECRETS_DIR:/run/secrets/}";

    private static final String CONFIG_TREE = "configtree:";

    /** A scheme at the start of a path ({@code file:}, {@code classpath:}, {@code optional:}); not a drive letter. */
    private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]+:");

    private ProfileFilesWithoutDotEnv() {}

    /**
     * What in {@code environment} came from a {@code .env} file or sets a configuration import other than the secrets
     * directory, as property source names with a fixed reason; empty when nothing did. The same rule as
     * {@code TestProfileEnvironmentTests}: no property source's name contains {@code .env} (any case), and the
     * configuration import is either not set at all, or set only as the single property {@code spring.config.import}
     * holding exactly {@link #SECRETS_DIRECTORY_IMPORT} (as written, before placeholders are resolved), and the
     * environment's import, resolved and parsed the way Spring Boot parses it, is that one location alone (see
     * {@link #resolvesToTheSecretsDirectoryAlone}; Codex round 1 on M2-U1, finding 1). Any other form (a list element,
     * the {@code SPRING_CONFIG_IMPORT} variable, another value, a second location, a location the directory variable
     * adds) is reported. A secrets directory that holds files is reported too (review note N2): no test start may read
     * one. Never a property value.
     */
    public static List<String> fromDotEnv(ConfigurableEnvironment environment) {
        List<String> found = new ArrayList<>();
        boolean secretsDirectoryImportSeen = false;
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source.getName().toLowerCase(Locale.ROOT).contains(".env")) {
                found.add(source.getName() + " (named after a .env file)");
            }
            if (source instanceof ConfigTreePropertySource tree && tree.getPropertyNames().length > 0) {
                found.add(source.getName() + " (a secrets directory holding files)");
            }
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                List<String> imports = Stream.of(enumerable.getPropertyNames())
                        .filter(ProfileFilesWithoutDotEnv::isImport)
                        .toList();
                if (isSecretsDirectoryImportOnly(enumerable, imports)) {
                    secretsDirectoryImportSeen = true;
                } else if (!imports.isEmpty()) {
                    found.add(source.getName() + " (sets the configuration import)");
                }
            }
        }
        if (environment.containsProperty(IMPORT)) {
            if (!secretsDirectoryImportSeen) {
                if (found.isEmpty()) {
                    found.add("(a source that cannot list its names sets the configuration import)");
                }
            } else if (!resolvesToTheSecretsDirectoryAlone(environment)) {
                found.add("(the configuration import resolves to something other than the secrets directory alone)");
            }
        }
        return found;
    }

    /**
     * Two checks, both on the import as Spring Boot parses it (a comma-separated list of {@link ConfigDataLocation},
     * the way {@code ConfigDataProperties} binds {@code spring.config.import}):
     *
     * <ul>
     *   <li>the approved literal {@link #SECRETS_DIRECTORY_IMPORT}, resolved on its own against the environment (so
     *       whatever {@code LABPLATFORM_SECRETS_DIR} expands to counts), is exactly one optional config tree directory
     *       (Codex round 1 on M2-U1, finding 1). Spring Boot follows the import of each configuration file
     *       separately, so this is what the base file's own import does, whatever else is in the environment;
     *   <li>the environment's winning import, as the binder sees it, is that same location: a source that cannot list
     *       its names, or any other source, may not put another import in front of it (Codex round 2, finding 1).
     * </ul>
     *
     * "One config tree directory": optional, the {@code configtree:} prefix, no further split on semicolons
     * ({@link ConfigDataLocation#split()}, as Boot's standard resolver splits), a directory that ends with {@code /}
     * and has no wildcard, comma, surrounding space or scheme of its own ({@code file:}, {@code classpath:},
     * {@code optional:}; a drive letter such as {@code C:} is a path). Anything that cannot be resolved or bound counts
     * as not the secrets directory.
     */
    static boolean resolvesToTheSecretsDirectoryAlone(ConfigurableEnvironment environment) {
        List<ConfigDataLocation> approved;
        List<ConfigDataLocation> winning;
        try {
            String resolved = environment.resolveRequiredPlaceholders(SECRETS_DIRECTORY_IMPORT);
            approved = new Binder(ConfigurationPropertySources.from(
                            new MapPropertySource("approved import, resolved", Map.of(IMPORT, resolved))))
                    .bind(IMPORT, Bindable.listOf(ConfigDataLocation.class))
                    .orElse(List.of());
            winning = Binder.get(environment)
                    .bind(IMPORT, Bindable.listOf(ConfigDataLocation.class))
                    .orElse(List.of());
        } catch (RuntimeException e) {
            return false;
        }
        // Compared as written (ConfigDataLocation's own equality ignores the "optional:" prefix).
        return isOneConfigTreeDirectory(approved)
                && approved.stream()
                        .map(ConfigDataLocation::toString)
                        .toList()
                        .equals(winning.stream()
                                .map(ConfigDataLocation::toString)
                                .toList());
    }

    private static boolean isOneConfigTreeDirectory(List<ConfigDataLocation> locations) {
        if (locations.size() != 1) {
            return false;
        }
        ConfigDataLocation location = locations.getFirst();
        if (!location.isOptional() || !location.hasPrefix(CONFIG_TREE) || location.split().length != 1) {
            return false;
        }
        String directory = location.getNonPrefixedValue(CONFIG_TREE);
        return !directory.isBlank()
                && directory.equals(directory.strip())
                && directory.endsWith("/")
                && !directory.contains("*")
                && !directory.contains(",")
                && !SCHEME.matcher(directory).find();
    }

    /** The source's only import property is {@code spring.config.import}, holding exactly the secrets directory. */
    private static boolean isSecretsDirectoryImportOnly(EnumerablePropertySource<?> source, List<String> imports) {
        return imports.equals(List.of(IMPORT))
                && SECRETS_DIRECTORY_IMPORT.equals(String.valueOf(source.getProperty(IMPORT)));
    }

    /** Fails, naming property sources only (never a value), if {@link #fromDotEnv} finds anything. */
    public static void assertNothingFromDotEnv(ConfigurableEnvironment environment) {
        List<String> found = fromDotEnv(environment);
        if (!found.isEmpty()) {
            throw new AssertionError("The started application read a .env file or has a configuration import other"
                    + " than the secrets directory (property source names only, values are not printed): " + found);
        }
    }

    /** {@code spring.config.import}, {@code spring.config.import[0]} or {@code SPRING_CONFIG_IMPORT}, in any case. */
    private static boolean isImport(String name) {
        return name.toLowerCase(Locale.ROOT).replace('_', '.').startsWith(IMPORT);
    }

    /** Adds the stand-in to the application; also pass {@code --spring.config.name=} {@link #NO_CONFIG_FILES}. */
    public static void apply(SpringApplication application, String profile) {
        application.addInitializers(
                context -> sources(profile).forEach(context.getEnvironment().getPropertySources()::addLast));
    }

    /** The profile file above the base file, each without its configuration import and Compose settings. */
    public static List<PropertySource<?>> sources(String profile) {
        return List.of(
                kept("application-" + profile + ".yaml", new TreeMap<>()), kept("application.yaml", new TreeMap<>()));
    }

    /** What the stand-in leaves out, as "file property" to value (only the configuration imports and Compose). */
    public static Map<String, Object> dropped(String profile) {
        Map<String, Object> dropped = new TreeMap<>();
        kept("application-" + profile + ".yaml", dropped);
        kept("application.yaml", dropped);
        return dropped;
    }

    private static PropertySource<?> kept(String file, Map<String, Object> dropped) {
        List<PropertySource<?>> loaded;
        try {
            loaded = new YamlPropertySourceLoader().load(file, new ClassPathResource(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (loaded.size() != 1) {
            throw new IllegalStateException(file + " must hold exactly one document.");
        }
        EnumerablePropertySource<?> source = (EnumerablePropertySource<?>) loaded.getFirst();
        Map<String, Object> kept = new TreeMap<>();
        for (String name : new TreeSet<>(List.of(source.getPropertyNames()))) {
            Object value = source.getProperty(name);
            if (name.startsWith("spring.config.import") || name.startsWith("spring.docker.compose.")) {
                dropped.put(file + " " + name, value);
            } else {
                kept.put(name, value);
            }
        }
        return new MapPropertySource("stand-in " + file, kept);
    }
}
