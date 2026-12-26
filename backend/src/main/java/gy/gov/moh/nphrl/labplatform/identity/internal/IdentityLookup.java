package gy.gov.moh.nphrl.labplatform.identity.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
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
 * accepts no other parameter and is not a general user service; its two other reads, {@link #grantScopesOf} and
 * {@link #usersGrantedOnlyOutside}, are described below.
 *
 * <p>Results are cached per user id for {@value #CACHE_TTL_SECONDS} s (Caffeine, at most
 * {@value #MAX_CACHED_USERS} users): disabling a user or changing grants takes effect at the latest after that
 * time, or at once after {@link #evict(UUID)}. A missing user is cached as empty, so a token for a deleted user
 * keeps failing without a query per request.
 *
 * <p><b>The one other read</b> (main-application plan M3.7, erratum F8): {@link #grantScopesOf}, package-private, for
 * {@code UserLoginLookup} only, which has already required a global {@code AUDIT_READ}. It answers where the given
 * users hold grants (all departments, or which departments), never their roles or permissions, so the audit page can
 * leave out the logins of users granted only in sealed departments. One SQL, not cached.
 *
 * <p><b>And its pair</b> (unit M3-U3, review 1, finding 1): {@link #usersGrantedOnlyOutside}, package-private, for the
 * same caller after the same check: the ids of the users whose every grant is a department grant outside the given
 * departments, so the audit page can leave out, in SQL, the rows of no department whose actor's login is withheld. It
 * answers user ids only, never a department, role or permission. One SQL, not cached.
 */
@Component
public class IdentityLookup {

    static final long CACHE_TTL_SECONDS = 60;
    static final long MAX_CACHED_USERS = 10_000;

    private static final String GRANT_SCOPES_SQL = """
            SELECT g.user_id, g.department_id
              FROM user_department_role g
             WHERE g.user_id = ANY(:userIds)
            """;

    /**
     * The users with at least one grant, none of them an all-departments one ({@code department_id} null) and none in
     * {@code :departments}: exactly the users {@link GrantScopes#onlyIn} accepts for "not one of the departments".
     */
    private static final String GRANTED_ONLY_OUTSIDE_SQL = """
            SELECT g.user_id
              FROM user_department_role g
             GROUP BY g.user_id
            HAVING bool_and(g.department_id IS NOT NULL AND g.department_id <> ALL(:departments))
            """;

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

    /**
     * Where each of {@code userIds} holds grants (main-application plan M3.7, erratum F8): whether any grant is an
     * all-departments one ({@code department_id} null), and the departments of the department grants. A user without
     * any grant, or unknown, is not in the answer. Only for {@code UserLoginLookup}, after its {@code AUDIT_READ} check;
     * read fresh, not from the cache.
     */
    Map<UUID, GrantScopes> grantScopesOf(Collection<UUID> userIds) {
        Objects.requireNonNull(userIds, "userIds");
        if (userIds.isEmpty()) {
            return Map.of();
        }
        UUID[] ids = userIds.toArray(UUID[]::new);
        List<GrantRow> rows = readOnly.execute(status -> jdbc.sql(GRANT_SCOPES_SQL)
                .param("userIds", ids)
                .query((rs, rowNum) ->
                        new GrantRow(rs.getObject("user_id", UUID.class), rs.getObject("department_id", UUID.class)))
                .list());
        Set<UUID> withAllDepartments = new HashSet<>();
        Map<UUID, Set<UUID>> departments = new HashMap<>();
        for (GrantRow row : rows == null ? List.<GrantRow>of() : rows) {
            Set<UUID> held = departments.computeIfAbsent(row.userId(), id -> new HashSet<>());
            if (row.departmentId() == null) {
                withAllDepartments.add(row.userId());
            } else {
                held.add(row.departmentId());
            }
        }
        Map<UUID, GrantScopes> scopes = new HashMap<>();
        departments.forEach((user, held) -> scopes.put(user, new GrantScopes(withAllDepartments.contains(user), held)));
        return Map.copyOf(scopes);
    }

    private record GrantRow(UUID userId, UUID departmentId) {}

    /**
     * The ids of the users whose every grant is a department grant in a department not in {@code departments}, with at
     * least one grant (unit M3-U3, review 1, finding 1): the users {@link GrantScopes#onlyIn} accepts for the predicate
     * "not one of {@code departments}". A user with an all-departments grant, with any grant in one of
     * {@code departments}, or with no grant at all is not in the answer. Only for {@code UserLoginLookup}, after its
     * {@code AUDIT_READ} check; read fresh, not from the cache.
     *
     * @param departments the departments a grant in which keeps a user named (the catalog's unsealed departments)
     */
    Set<UUID> usersGrantedOnlyOutside(Collection<UUID> departments) {
        Objects.requireNonNull(departments, "departments");
        UUID[] shown = departments.toArray(UUID[]::new);
        List<UUID> ids = readOnly.execute(status -> jdbc.sql(GRANTED_ONLY_OUTSIDE_SQL)
                .param("departments", shown)
                .query(UUID.class)
                .list());
        return ids == null ? Set.of() : Set.copyOf(ids);
    }

    /**
     * Where one user holds grants.
     *
     * @param allDepartments true if any grant is an all-departments one (Admin, Director, Quality assurance)
     * @param departments the departments of the department grants (Lab head, Data entry, ...)
     */
    record GrantScopes(boolean allDepartments, Set<UUID> departments) {

        GrantScopes {
            departments = Set.copyOf(departments);
        }

        /**
         * True if every grant is a department grant in a department {@code sealed} accepts, and there is at least one
         * grant. A user with an all-departments grant, or with any department grant elsewhere, is not.
         */
        boolean onlyIn(Predicate<UUID> sealed) {
            return !allDepartments
                    && !departments.isEmpty()
                    && departments.stream().allMatch(sealed);
        }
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
