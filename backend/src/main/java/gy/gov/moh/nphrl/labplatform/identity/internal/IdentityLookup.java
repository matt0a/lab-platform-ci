package gy.gov.moh.nphrl.labplatform.identity.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads a user's authorisation data for a request (plan §2.2 "Execution scopes", {@code UserScope} bootstrap).
 *
 * <p>This is the <strong>one deliberately unscoped read</strong> in the system: a read-only {@link JdbcClient}
 * query (no JPA entities, so the department filter does not apply) that takes only the validated JWT subject
 * and returns only that user's enabled flag, role grants and permissions ({@code WHERE u.id = :userId}). It
 * accepts no other parameter and is not a general user service.
 *
 * <p>Results are cached per user id for {@value #CACHE_TTL_SECONDS} s (Caffeine, at most
 * {@value #MAX_CACHED_USERS} users): disabling a user or changing grants takes effect at the latest after that
 * time, or at once after {@link #evict(UUID)}. A missing user is cached as empty, so a token for a deleted user
 * keeps failing without a query per request.
 */
@Component
public class IdentityLookup {

    static final long CACHE_TTL_SECONDS = 60;
    static final long MAX_CACHED_USERS = 10_000;

    private static final String GRANTS_SQL = """
            SELECT u.username, u.display_name, u.enabled,
                   g.id AS grant_id, r.code AS role_code, r.all_departments, g.department_id,
                   p.code AS permission_code
              FROM app_user u
              LEFT JOIN user_department_role g ON g.user_id = u.id
              LEFT JOIN role r ON r.id = g.role_id
              LEFT JOIN role_permission rp ON rp.role_id = r.id
              LEFT JOIN permission p ON p.id = rp.permission_id
             WHERE u.id = :userId
            """;

    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final Cache<UUID, Optional<UserGrants>> cache;

    @Autowired
    public IdentityLookup(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this(jdbc, transactionManager, Ticker.systemTicker());
    }

    /** For tests: {@code ticker} controls the cache clock. */
    IdentityLookup(JdbcClient jdbc, PlatformTransactionManager transactionManager, Ticker ticker) {
        this.jdbc = jdbc;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(CACHE_TTL_SECONDS))
                .maximumSize(MAX_CACHED_USERS)
                .ticker(ticker)
                .build();
    }

    /**
     * @param userId the validated JWT subject
     * @return the user's grants, or empty if no such user exists
     */
    public Optional<UserGrants> loadGrants(UUID userId) {
        Objects.requireNonNull(userId, "userId");
        return cache.get(userId, this::query);
    }

    /** Forgets one user's cached grants, e.g. after disabling the user. */
    public void evict(UUID userId) {
        cache.invalidate(userId);
    }

    /** Forgets all cached grants. */
    public void evictAll() {
        cache.invalidateAll();
    }

    private Optional<UserGrants> query(UUID userId) {
        List<Row> rows = readOnly.execute(status -> jdbc.sql(GRANTS_SQL)
                .param("userId", userId)
                .query((rs, rowNum) -> new Row(
                        rs.getString("username"),
                        rs.getString("display_name"),
                        rs.getBoolean("enabled"),
                        rs.getObject("grant_id", UUID.class),
                        rs.getString("role_code"),
                        rs.getBoolean("all_departments"),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("permission_code")))
                .list());
        if (rows == null || rows.isEmpty()) {
            return Optional.empty();
        }
        Map<UUID, GrantBuilder> grants = new LinkedHashMap<>();
        for (Row row : rows) {
            if (row.grantId() == null) {
                continue; // user without any grant
            }
            GrantBuilder grant = grants.computeIfAbsent(
                    row.grantId(), id -> new GrantBuilder(row.roleCode(), row.allDepartments(), row.departmentId()));
            if (row.permissionCode() != null) {
                grant.permissions.add(row.permissionCode());
            }
        }
        Row user = rows.getFirst();
        List<UserGrants.Grant> built = new ArrayList<>();
        grants.values().forEach(grant -> built.add(grant.build()));
        return Optional.of(new UserGrants(userId, user.username(), user.displayName(), user.enabled(), built));
    }

    private record Row(
            String username,
            String displayName,
            boolean enabled,
            UUID grantId,
            String roleCode,
            boolean allDepartments,
            UUID departmentId,
            String permissionCode) {}

    private static final class GrantBuilder {
        private final String roleCode;
        private final boolean allDepartments;
        private final UUID departmentId;
        private final Set<String> permissions = new HashSet<>();

        GrantBuilder(String roleCode, boolean allDepartments, UUID departmentId) {
            this.roleCode = roleCode;
            this.allDepartments = allDepartments;
            this.departmentId = departmentId;
        }

        UserGrants.Grant build() {
            return new UserGrants.Grant(roleCode, allDepartments, departmentId, permissions);
        }
    }
}
