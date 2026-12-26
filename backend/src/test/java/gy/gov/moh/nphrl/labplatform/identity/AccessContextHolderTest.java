package gy.gov.moh.nphrl.labplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The thread-bound access scope (plan §2.2 "Execution scopes"): fail closed without a scope, the three scope
 * types, clearing in {@code finally} (also after exceptions), no nesting, no opening inside a transaction, no
 * inheritance by other threads, and reason codes that cannot carry identifiers. No Spring context.
 */
class AccessContextHolderTest {

    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000102");
    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");

    @AfterEach
    void holderIsAlwaysLeftEmpty() {
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void withoutAScopeEverythingFailsClosed() {
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThatThrownBy(AccessContextHolder::require)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No access scope");
        assertThatThrownBy(() -> AccessContextHolder.requireDepartment(SEROLOGY, Permission.RESULT_READ))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.requirePermission(Permission.RESULT_READ))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void systemScopeWorksWithoutAnHttpRequestAndAllowsEverything() {
        AccessContext seen = AccessContextHolder.callInSystemScope("config-load", () -> {
            AccessContextHolder.requireDepartment(SEROLOGY, Permission.RESULT_ENTER);
            AccessContextHolder.requireDepartment(HAEM_CHEM, Permission.QC_CORRECTIVE_ACTION);
            AccessContextHolder.requirePermission(Permission.HUB_READ);
            // S3b.1: AUDIT_READ and RESTRICTED_DEPARTMENT_ACCESS are global, held by the system scope but in no
            // department (they never make a department visible).
            AccessContextHolder.require().requireGlobalPermission(Permission.AUDIT_READ);
            AccessContextHolder.require().requireGlobalPermission(Permission.RESTRICTED_DEPARTMENT_ACCESS);
            return AccessContextHolder.require();
        });

        assertThat(seen.scope()).isEqualTo(new ExecutionScope.SystemScope("config-load"));
        assertThat(seen.allDepartments()).isTrue();
        assertThat(seen.userId()).isEmpty();
    }

    @Test
    void departmentTaskScopeAllowsOnlyItsDepartment() {
        AccessContextHolder.runInDepartmentTask(SEROLOGY, "rollups-update", Permission.DEPARTMENT_LEVEL, () -> {
            AccessContext context = AccessContextHolder.require();
            assertThat(context.scope()).isEqualTo(new ExecutionScope.DepartmentTaskScope(SEROLOGY, "rollups-update"));
            assertThat(context.allDepartments()).isFalse();
            assertThat(context.departmentIds()).containsExactly(SEROLOGY);
            assertThatCode(() -> AccessContextHolder.requireDepartment(SEROLOGY, Permission.QC_CORRECTIVE_ACTION))
                    .doesNotThrowAnyException();
            assertThatThrownBy(() -> AccessContextHolder.requireDepartment(HAEM_CHEM, Permission.RESULT_READ))
                    .isInstanceOf(AccessDeniedException.class);
        });
    }

    @Test
    void departmentTaskScopeNeverHoldsGlobalPermissions() {
        AccessContextHolder.runInDepartmentTask(SEROLOGY, "rollups-update", Permission.DEPARTMENT_LEVEL, () -> {
            AccessContext context = AccessContextHolder.require();
            assertThat(context.permissions()).isEqualTo(Permission.DEPARTMENT_LEVEL);
            for (Permission global : Set.of(
                    Permission.AUDIT_READ,
                    Permission.HUB_READ,
                    Permission.AI_ASK,
                    Permission.RESTRICTED_DEPARTMENT_ACCESS)) {
                assertThatThrownBy(() -> AccessContextHolder.requirePermission(global))
                        .as("%s inside a department task", global)
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> AccessContextHolder.requireDepartment(SEROLOGY, global))
                        .isInstanceOf(AccessDeniedException.class);
            }
        });
        // Main-application plan M3.4: also never user administration, the identity store or the identified view.
        assertThat(Permission.DEPARTMENT_LEVEL)
                .doesNotContain(
                        Permission.AUDIT_READ,
                        Permission.HUB_READ,
                        Permission.AI_ASK,
                        Permission.RESTRICTED_DEPARTMENT_ACCESS,
                        Permission.USER_ADMIN,
                        Permission.IDENTITY_STORE_READ,
                        Permission.IDENTIFIED_VIEW)
                .hasSize(Permission.values().length - 7);
    }

    @Test
    void departmentTaskScopeCanBeNarrowedToExplicitPermissions() {
        Set<Permission> readOnly = Set.of(Permission.RESULT_READ, Permission.QC_READ);

        AccessContextHolder.runInDepartmentTask(SEROLOGY, "rollups-update", readOnly, () -> {
            assertThat(AccessContextHolder.require().permissions()).isEqualTo(readOnly);
            assertThatCode(() -> AccessContextHolder.requireDepartment(SEROLOGY, Permission.RESULT_READ))
                    .doesNotThrowAnyException();
            assertThatThrownBy(() -> AccessContextHolder.requireDepartment(SEROLOGY, Permission.RESULT_ENTER))
                    .isInstanceOf(AccessDeniedException.class);
        });
        assertThat(AccessContextHolder.callInDepartmentTask(
                        SEROLOGY,
                        "rollups-update",
                        readOnly,
                        () -> AccessContextHolder.require().permissions()))
                .isEqualTo(readOnly);
    }

    @Test
    void everyDepartmentTaskEntryPointMakesTheCallerNameThePermissions() {
        java.util.List<java.lang.reflect.Method> taskMethods = java.util.Arrays.stream(
                        AccessContextHolder.class.getMethods())
                .filter(method -> method.getName()
                        .matches("runInDepartmentTask|callInDepartmentTask|" + "openDepartmentTaskScope"))
                .toList();

        assertThat(taskMethods)
                .hasSize(3)
                .allSatisfy(method -> assertThat(method.getParameterTypes())
                        .as("%s has a permission set parameter", method)
                        .contains(Set.class));
    }

    @Test
    void departmentTaskScopeRefusesGlobalPermissionsWhenAskedForThem() {
        for (Permission global : Set.of(
                Permission.AUDIT_READ,
                Permission.HUB_READ,
                Permission.AI_ASK,
                Permission.RESTRICTED_DEPARTMENT_ACCESS)) {
            assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                            SEROLOGY, "rollups-update", Set.of(Permission.RESULT_READ, global), () -> {}))
                    .as("asking for %s", global)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(SEROLOGY, "rollups-update", null, () -> {}))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void userScopeIsSetAndClearedByTheHandle() {
        AccessContext user = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(AccessContext.Grant.inDepartment(SEROLOGY, PermissionMatrixTest.DATA_ENTRY)),
                DepartmentCatalog.EMPTY);

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(user)) {
            assertThat(AccessContextHolder.current()).containsSame(user);
            assertThat(scope.context()).isSameAs(user);
        }
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void userScopeNeedsAUserContext() {
        AccessContext system = AccessContextHolder.callInSystemScope("config-load", AccessContextHolder::require);

        assertThatThrownBy(() -> AccessContextHolder.openUserScope(system))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void scopeIsClearedWhenTheWorkThrows() {
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        SEROLOGY, "rollups-update", Permission.DEPARTMENT_LEVEL, () -> {
                            throw new IllegalStateException("simulated handler failure");
                        }))
                .hasMessage("simulated handler failure");
        assertThat(AccessContextHolder.current()).isEmpty();

        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope("seed-run", () -> {
                    throw new IllegalArgumentException("simulated seed failure");
                }))
                .hasMessage("simulated seed failure");
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void scopesDoNotNest() {
        AccessContextHolder.runInDepartmentTask(SEROLOGY, "rollups-update", Permission.DEPARTMENT_LEVEL, () -> {
            assertThatThrownBy(() -> AccessContextHolder.runInSystemScope("seed-run", () -> {}))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("already active");
            // the outer scope is untouched by the refused attempt
            assertThat(AccessContextHolder.require().departmentIds()).containsExactly(SEROLOGY);
        });
    }

    @Test
    void scopeCannotBeOpenedInsideATransaction() {
        // The wrong listener shape: the transaction (and with it the department filter) started before the
        // scope existed, so opening the scope now would be too late (plan §2.2: scope -> transaction -> filter).
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                            SEROLOGY, "rollups-update", Permission.DEPARTMENT_LEVEL, () -> {}))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("before the transaction");
            assertThatThrownBy(() -> AccessContextHolder.openSystemScope("seed-run"))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void scopeIsNotInheritedByOtherThreads() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> seenOnOtherThread = AccessContextHolder.callInSystemScope(
                    "seed-run",
                    () -> pool.submit(() -> AccessContextHolder.current().isPresent()));
            assertThat(seenOnOtherThread.get(5, TimeUnit.SECONDS)).isFalse();

            boolean[] childSaw = new boolean[1];
            AccessContextHolder.runInSystemScope("seed-run", () -> {
                Thread virtual = Thread.ofVirtual()
                        .start(() -> childSaw[0] = AccessContextHolder.current().isPresent());
                try {
                    virtual.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertThat(childSaw[0]).isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void closingTwiceIsHarmless() {
        AccessContextHolder.OpenScope scope = AccessContextHolder.openSystemScope("seed-run");
        scope.close();
        scope.close();
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void reasonsAreShortKebabCaseCodesSoTheyCannotCarryIdentifiers() {
        for (String bad : new String[] {
            null, "", "Config load", "NPHRL-261116-0042", "P-7F3K9Q", "seed run", "a".repeat(65), "-leading"
        }) {
            assertThatThrownBy(() -> AccessContextHolder.runInSystemScope(bad, () -> {}))
                    .as("reason %s", bad)
                    .isInstanceOf(IllegalArgumentException.class)
                    .satisfies(e -> {
                        if (bad != null && !bad.isEmpty()) {
                            assertThat(e.getMessage()).doesNotContain(bad);
                        }
                    });
        }
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        null, "rollups-update", Permission.DEPARTMENT_LEVEL, () -> {}))
                .isInstanceOf(NullPointerException.class);
        assertThatCode(() -> AccessContextHolder.runInSystemScope("registry-resubmit-2", () -> {}))
                .doesNotThrowAnyException();
    }
}
