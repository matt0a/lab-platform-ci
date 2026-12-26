package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.UserPermissions;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@link UserPermissions} on today's grants (plan Amendment 27, K2; A27-U0): the user's context is built by
 * {@link AccessContextBuilder#forUser}, the one builder the request filter and {@code /me} use, so the answer is the
 * one the user's own request would get. It never reads the grant table itself. {@code ScopingArchitectureTest} names
 * this class as the one stated exception to "only the request filter and {@code /me} build user contexts". Final, and
 * the one implementation of {@link UserPermissions} (code review of A27-U0, round 2, finding 1).
 */
@Component
final class UserPermissionsAdapter implements UserPermissions {

    private final AccessContextBuilder builder;

    UserPermissionsAdapter(AccessContextBuilder builder) {
        this.builder = builder;
    }

    @Override
    public boolean holds(UUID userId, Permission permission, UUID departmentId) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(permission, "permission");
        Objects.requireNonNull(departmentId, "departmentId");
        return builder.forUser(userId)
                .map(user -> user.access().hasPermission(departmentId, permission))
                .orElse(false);
    }
}
