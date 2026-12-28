package gy.gov.moh.nphrl.labplatform.identity.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The one way a signed-in user's {@link AccessContext} is built (plan §2.6 item 0, S3b.1), used by both
 * construction paths: the request filter {@code AccessContextFilter} and {@code GET /api/v1/me}. It combines the
 * user's grants from {@link IdentityLookup} (never from the token) with the {@link DepartmentCatalog} (which
 * departments exist and which are restricted), so effective permissions, allowed departments and
 * {@code allDepartments()} are computed identically everywhere.
 *
 * <p>The catalog is read through {@link DepartmentDirectory} and cached for {@value #CATALOG_TTL_SECONDS} s, like the
 * grants. Department rows change only at startup (migrations, then the config loader, both before the server accepts
 * requests), so the cache never serves a stale catalog in production; tests that insert a department call
 * {@link #evictDepartments()}. A department missing from a catalog counts as sealed (fail closed, main-application
 * plan M3.6).
 *
 * <p>Final, and it implements no interface, so that no class builds contexts through a subclass or an interface type
 * that {@code ScopingArchitectureTest}'s rules would not name (code review of A27-U0, round 2, finding 2).
 */
@Component
public final class AccessContextBuilder {

    static final long CATALOG_TTL_SECONDS = 60;

    private static final String CATALOG_KEY = "departments";

    private final IdentityLookup identityLookup;
    private final DepartmentDirectory departmentDirectory;
    private final Cache<String, DepartmentCatalog> catalog = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(CATALOG_TTL_SECONDS))
            .maximumSize(1)
            .build();

    public AccessContextBuilder(IdentityLookup identityLookup, DepartmentDirectory departmentDirectory) {
        this.identityLookup = identityLookup;
        this.departmentDirectory = departmentDirectory;
    }

    /**
     * The grants and access context of an enabled user.
     *
     * @param userId the validated JWT subject
     * @return empty for an unknown or disabled user
     */
    public Optional<UserAccess> forUser(UUID userId) {
        Objects.requireNonNull(userId, "userId");
        return identityLookup
                .loadGrants(userId)
                .filter(UserGrants::enabled)
                .map(grants -> new UserAccess(grants, grants.toAccessContext(catalog())));
    }

    /** The current department catalog (cached). */
    public DepartmentCatalog catalog() {
        return catalog.get(CATALOG_KEY, key -> DepartmentCatalog.of(departmentDirectory.findAll()));
    }

    /** Forgets the cached department catalog (tests that add a department). */
    public void evictDepartments() {
        catalog.invalidateAll();
    }

    /**
     * An enabled user's grants and the access context built from them.
     *
     * @param grants as loaded by {@link IdentityLookup}
     * @param access the effective access context
     */
    public record UserAccess(UserGrants grants, AccessContext access) {}
}
