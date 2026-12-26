package gy.gov.moh.nphrl.labplatform.identity;

import java.util.UUID;

/**
 * Whether a user, who need not be the caller, holds a permission in a department now (plan Amendment 27 (c) and K2;
 * A27-U0). For a check made away from the user's own request: a job that rechecks, after its locks, that the person
 * who asked for it may still do it (stage 5's accept and reverse).
 *
 * <p>The answer is the one the user's own request would get at this moment: the same effective permissions in the
 * department, computed by the one builder of user contexts from the user's grants and the department catalog. Like the
 * request's, it is as fresh as the identity caches: the grants are cached up to 60 s per user ({@code IdentityLookup},
 * evicted by {@code evict(UUID)}), the catalog up to 60 s. A user who is unknown or not enabled holds nothing. A
 * permission that belongs to no department ({@link Permission#GLOBAL_ONLY}) is never held in one. A department the
 * catalog does not know counts as restricted, as for the request: a grant naming that department holds its
 * permissions there, and of the grants covering every department only one that includes restricted departments does.
 *
 * <p><b>Who may ask.</b> Only the classes {@code ScopingArchitectureTest} lists may depend on this interface (none in
 * A27-U0; stage 5's accept and reverse jobs, each after review). A caller never returns or logs the answer about
 * another user: it decides with it and nothing more.
 *
 * <p>The signature is fixed here; stage M3's identity unit replaces the body (account status, the separation rules
 * at request time, sealed departments; plan section 5a, (d) to (f)), not the signature.
 */
public interface UserPermissions {

    /**
     * @param userId the user ({@code app_user.id})
     * @param permission the permission
     * @param departmentId the department
     * @return true if the user is enabled and holds {@code permission} in {@code departmentId}, as the identity
     *     caches see it now
     */
    boolean holds(UUID userId, Permission permission, UUID departmentId);
}
