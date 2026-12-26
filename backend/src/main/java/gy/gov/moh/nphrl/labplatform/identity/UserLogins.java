package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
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

    /**
     * The ids of every user whose login {@link #loginsOf} leaves out for this reader (unit M3-U3, review 1, finding 1):
     * the users granted only in sealed departments, or in departments the department catalog does not know (counted as
     * sealed), with at least one grant. A user with an all-departments grant, with any grant in a department the
     * catalog shows unsealed, or with no grant at all is never in it, and a system action has no user to be in it. The
     * audit page binds it to its queries, so a row of no department whose actor is withheld is neither listed nor
     * counted (in SQL, never filtered after the page is read). Bounded by the number of such users (none while no
     * department is sealed; a sealed department's staff otherwise).
     *
     * @throws IllegalStateException without an access scope
     * @throws org.springframework.security.access.AccessDeniedException without {@code AUDIT_READ} in an
     *     all-departments grant
     */
    Set<UUID> withheldUsers();
}
