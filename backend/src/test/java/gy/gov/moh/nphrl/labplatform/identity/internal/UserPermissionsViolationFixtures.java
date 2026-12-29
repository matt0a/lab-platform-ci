package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.UserPermissions;
import java.util.UUID;

/**
 * Deliberately wrong test-only classes for {@code ScopingArchitectureTest}'s rules on who may ask about another user's
 * permissions (code review of A27-U0, round 2, finding 1). They live in {@code identity.internal} because the adapter
 * is package-private. Never instantiated; never Spring beans.
 */
public final class UserPermissionsViolationFixtures {

    private UserPermissionsViolationFixtures() {}

    /** Wrong: asks through the concrete adapter, never naming the interface. */
    public static class RogueAdapterCaller {
        boolean ask(UserPermissionsAdapter adapter, UUID userId, UUID departmentId) {
            return adapter.holds(userId, Permission.RESULT_READ, departmentId);
        }
    }

    /**
     * Wrong: asks through a method reference, with the receiver from another class, so the reference is its only
     * mention of {@code UserPermissions}.
     */
    public static class RogueHoldsByReference {
        Object ask() {
            Asker asker = PermissionsSource.permissions()::holds;
            return asker;
        }
    }

    /** A functional interface that names no type of the port. */
    interface Asker {
        boolean ask(UUID userId, Permission permission, UUID departmentId);
    }

    /** Hands out the port; not itself planted. */
    static final class PermissionsSource {
        private PermissionsSource() {}

        static UserPermissions permissions() {
            return (userId, permission, departmentId) -> false;
        }
    }

    /** Wrong: a subinterface of the port. */
    public interface RogueWiderPermissions extends UserPermissions {}

    /** Wrong: asks through the subinterface only. */
    public static class RogueWiderPermissionsCaller {
        boolean ask(RogueWiderPermissions permissions, UUID userId, UUID departmentId) {
            return permissions.holds(userId, Permission.RESULT_READ, departmentId);
        }
    }

    /**
     * Wrong: a second implementation as a lambda, held as an {@code Object}, which ArchUnit does not see (code review of
     * A27-U0, round 3, finding 2); the bytecode scan does.
     */
    public static class RogueLambdaImplementation {
        Object make() {
            return (UserPermissions) (userId, permission, departmentId) -> true;
        }
    }

    /** Wrong: a second implementation of the port. */
    public static class RogueSecondImplementation implements UserPermissions {
        @Override
        public boolean holds(UUID userId, Permission permission, UUID departmentId) {
            return false;
        }
    }
}
