package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.UserLogins;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link UserLogins} from {@code app_user} through JPA ({@code app_user} is not department-owned). Checks the caller's
 * global {@code AUDIT_READ} before reading anything; returns login names only, never display names, password hashes or
 * grants.
 *
 * <p><b>Sealed departments</b> (main-application plan M3.7, section 5a (e), erratum F8). A user whose every grant is a
 * department grant in a sealed department (or in one the department catalog does not know, counted as sealed) is staff
 * of a department that is hidden from everyone outside it: such a user's login is left out of the answer, as if the
 * user did not exist. Where the user's grants are read: {@link IdentityLookup#grantScopesOf}, the class that may name
 * the grant table. A user with an all-departments grant, with any grant in an unsealed department, or with no grant at
 * all keeps the login.
 */
@Component
class UserLoginLookup implements UserLogins {

    private final AppUserRepository users;
    private final IdentityLookup identityLookup;
    private final AccessContextBuilder accessContexts;

    UserLoginLookup(AppUserRepository users, IdentityLookup identityLookup, AccessContextBuilder accessContexts) {
        this.users = users;
        this.identityLookup = identityLookup;
        this.accessContexts = accessContexts;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> loginsOf(Collection<UUID> userIds) {
        AccessContextHolder.require().requireGlobalPermission(Permission.AUDIT_READ);
        Set<UUID> wanted = Set.copyOf(userIds);
        if (wanted.isEmpty()) {
            return Map.of();
        }
        DepartmentCatalog catalog = accessContexts.catalog();
        Map<UUID, IdentityLookup.GrantScopes> scopes = identityLookup.grantScopesOf(wanted);
        Map<UUID, String> logins = new HashMap<>();
        users.findAllById(wanted).forEach(user -> {
            IdentityLookup.GrantScopes held = scopes.get(user.getId());
            if (held == null || !held.onlyIn(catalog::isSealed)) {
                logins.put(user.getId(), user.getUsername());
            }
        });
        return Map.copyOf(logins);
    }

    /**
     * The same rule as {@link #loginsOf}, for every user at once (unit M3-U3, review 1, finding 1): the catalog's
     * unsealed departments are the ones a grant in which keeps a user named, so {@link IdentityLookup#usersGrantedOnlyOutside}
     * answers exactly the users {@code GrantScopes.onlyIn(catalog::isSealed)} accepts.
     */
    @Override
    @Transactional(readOnly = true)
    public Set<UUID> withheldUsers() {
        AccessContextHolder.require().requireGlobalPermission(Permission.AUDIT_READ);
        DepartmentCatalog catalog = accessContexts.catalog();
        Set<UUID> unsealed = new HashSet<>();
        for (UUID department : catalog.departments()) {
            if (!catalog.isSealed(department)) {
                unsealed.add(department);
            }
        }
        return identityLookup.usersGrantedOnlyOutside(unsealed);
    }
}
