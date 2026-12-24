package gy.gov.moh.nphrl.labplatform.identity;

import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.LAB_HEAD_ROLE;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

/**
 * The second-person rule of main-application plan M3.5 without a Spring context: the user who entered a record is
 * refused, anyone else passes (the positive control), and a scope that is not a user's is refused (fail closed).
 */
class SecondPersonTest {

    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final DepartmentCatalog CATALOG = DepartmentCatalog.unrestricted(List.of(HAEM_CHEM));

    private final UUID enterer = UUID.randomUUID();
    private final UUID verifier = UUID.randomUUID();

    @Test
    void theUserWhoEnteredTheRecordIsRefusedWithoutBeingNamed() {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(labHead(enterer))) {
            assertThatThrownBy(() -> SecondPerson.requireDifferentFrom(enterer))
                    .isInstanceOf(AccessDeniedException.class)
                    .message()
                    .doesNotContain(enterer.toString());
        }
    }

    @Test
    void anotherUserPasses() {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(labHead(verifier))) {
            assertThatCode(() -> SecondPerson.requireDifferentFrom(enterer)).doesNotThrowAnyException();
        }
    }

    /** A department task or a system scope is nobody: no second person, so refused. */
    @Test
    void aScopeThatIsNotAUsersIsRefused() {
        AccessContextHolder.runInDepartmentTask(
                HAEM_CHEM,
                "scope-test",
                Set.of(Permission.RESULT_VERIFY),
                () -> assertThatThrownBy(() -> SecondPerson.requireDifferentFrom(enterer))
                        .isInstanceOf(AccessDeniedException.class));
        AccessContextHolder.runInSystemScope(
                "scope-test",
                () -> assertThatThrownBy(() -> SecondPerson.requireDifferentFrom(enterer))
                        .isInstanceOf(AccessDeniedException.class));
    }

    @Test
    void withoutAnyScopeItFailsClosed() {
        assertThatThrownBy(() -> SecondPerson.requireDifferentFrom(enterer)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anUnknownEntererIsAProgrammingError() {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(labHead(verifier))) {
            assertThatThrownBy(() -> SecondPerson.requireDifferentFrom(null)).isInstanceOf(NullPointerException.class);
        }
    }

    private static AccessContext labHead(UUID userId) {
        return AccessContext.forUser(
                userId, List.of(AccessContext.Grant.inDepartment(HAEM_CHEM, LAB_HEAD_ROLE)), CATALOG);
    }
}
