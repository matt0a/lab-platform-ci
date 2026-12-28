package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.nio.file.Paths;
import java.util.List;
import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.config.ConfigDataLocationNotFoundException;
import org.springframework.boot.context.config.ConfigDataLocationResolver;
import org.springframework.boot.context.config.ConfigDataLocationResolverContext;
import org.springframework.boot.context.config.ConfigTreeConfigDataLocationResolver;
import org.springframework.boot.context.config.ConfigTreeConfigDataResource;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.core.Ordered;
import org.springframework.core.io.ResourceLoader;

/**
 * Checks a secrets directory's file names before Spring Boot reads anything from it (Codex round 2 on M2-U1, finding
 * 2). Every {@code configtree:} location, wherever it is declared (the base file's import, a command-line or
 * environment import, an import inside another imported file, a configuration location), is resolved by the first
 * resolver that accepts it. This one is registered in {@code META-INF/spring.factories} under
 * {@code org.springframework.boot.context.config.ConfigDataLocationResolver} and ordered first
 * ({@link Ordered#HIGHEST_PRECEDENCE}; Spring Boot 4.1.4 sorts the resolvers by order and takes the first one whose
 * {@code isResolvable} accepts the location, {@code ConfigDataLocationResolvers}), so it sees every config tree
 * location before Boot's own {@link ConfigTreeConfigDataLocationResolver}, which declares no order.
 *
 * <p>It hands the location to Boot's own resolver (so the format rules, such as the trailing {@code /}, and the
 * resource stay Boot's, and Boot's own loader loads it), then lists the directory's file names with Boot's own rules
 * ({@link ConfigTreePropertySource}: names only, no content is read) and refuses any name outside
 * {@link SecretsDirectoryGuard#ALLOWED_FILE_NAMES}, a sub-folder included. That happens during resolution, before the
 * directory's settings exist: a stray import is never followed, a stray profile never activated, a stray value never
 * converted. The failure names files only. A wildcard location (several directories) is refused outright: the platform
 * never uses one. A missing directory is left to Boot (an optional one is skipped).
 */
public final class SecretsDirectoryResolver
        implements ConfigDataLocationResolver<ConfigTreeConfigDataResource>, Ordered {

    private static final String PREFIX = "configtree:";

    private final ConfigTreeConfigDataLocationResolver boot;

    public SecretsDirectoryResolver(ResourceLoader resourceLoader) {
        this.boot = new ConfigTreeConfigDataLocationResolver(resourceLoader);
    }

    @Override
    public boolean isResolvable(ConfigDataLocationResolverContext context, ConfigDataLocation location) {
        return location.hasPrefix(PREFIX);
    }

    @Override
    public List<ConfigTreeConfigDataResource> resolve(
            ConfigDataLocationResolverContext context, ConfigDataLocation location)
            throws ConfigDataLocationNotFoundException {
        String directory = location.getNonPrefixedValue(PREFIX);
        if (directory.contains("*")) {
            throw new SecretsDirectoryGuard.SecretsDirectoryException(
                    "A secrets directory with a wildcard is not supported; name one directory.");
        }
        List<ConfigTreeConfigDataResource> resources = this.boot.resolve(context, location);
        SecretsDirectoryGuard.check(Paths.get(directory).toAbsolutePath());
        return resources;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
