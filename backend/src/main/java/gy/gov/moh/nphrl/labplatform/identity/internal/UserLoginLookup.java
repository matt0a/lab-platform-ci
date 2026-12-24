package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.UserLogins;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link UserLogins} from {@code app_user} through JPA ({@code app_user} is not department-owned). Checks the caller's
 * global {@code AUDIT_READ} before reading anything; returns login names only, never display names, password hashes or
 * grants.
 */
@Component
class UserLoginLookup implements UserLogins {

    private final AppUserRepository users;

    UserLoginLookup(AppUserRepository users) {
        this.users = users;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> loginsOf(Collection<UUID> userIds) {
        AccessContextHolder.require().requireGlobalPermission(Permission.AUDIT_READ);
        Set<UUID> wanted = Set.copyOf(userIds);
        if (wanted.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> logins = new HashMap<>();
        users.findAllById(wanted).forEach(user -> logins.put(user.getId(), user.getUsername()));
        return Map.copyOf(logins);
    }
}
