package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * The login names of users, for the audit log page (plan S3.5): each audit row names its actor by role login (e.g.
 * {@code haemchem.entry}, never a person's name; plan §2.3). Logins are given only to readers of the audit log: the
 * caller's scope must hold {@link Permission#AUDIT_READ} through an all-departments grant
 * ({@link AccessContext#requireGlobalPermission}), otherwise it refuses (fail closed).
 */
public interface UserLogins {

    /**
     * The login of each of {@code userIds} that exists (an id that matches no user is left out). A user granted only in
     * sealed departments, or in departments the department catalog does not know (counted as sealed), is left out too
     * (main-application plan M3.7): staff of a sealed department are never named outside it.
     *
     * @throws IllegalStateException without an access scope
     * @throws org.springframework.security.access.AccessDeniedException without {@code AUDIT_READ} in an
     *     all-departments grant
     */
    Map<UUID, String> loginsOf(Collection<UUID> userIds);
}
