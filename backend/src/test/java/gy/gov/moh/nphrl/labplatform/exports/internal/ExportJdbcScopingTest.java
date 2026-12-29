package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The export SQL's department scoping under the effective-permissions model (plan S3b.1, privacy review finding 5),
 * without a database: the {@code allowed} list bound to every statement is the Admin's explicit list of the
 * departments it covers (never "every department"), a restricted department is refused before any SQL, and the
 * Director too binds an explicit list (main-application plan M3.6: only a system scope reads the department list; the
 * older Director case below still passes because its list holds the same three departments). The SQL is proven against
 * PostgreSQL in {@code ExportsIT} and {@code RestrictedDepartmentAccessIT}.
 */
class ExportJdbcScopingTest {

    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000102");
    private static final UUID RESTRICTED = UUID.fromString("01900000-0000-7000-8000-0000000001f1");

    private static final DepartmentCatalog CATALOG =
            new DepartmentCatalog(Set.of(HAEM_CHEM, SEROLOGY, RESTRICTED), Set.of(RESTRICTED));

    private static final Set<Permission> ADMIN = EnumSet.of(
            Permission.RESULT_READ,
            Permission.DASHBOARD_READ,
            Permission.HUB_READ,
            Permission.QC_READ,
            Permission.EXPORT,
            Permission.ALERT_READ,
            Permission.AUDIT_READ,
            Permission.AI_ASK);

    private static final Set<Permission> DIRECTOR = EnumSet.of(
            Permission.RESULT_READ,
            Permission.DASHBOARD_READ,
            Permission.HUB_READ,
            Permission.QC_READ,
            Permission.EXPORT,
            Permission.ALERT_READ,
            Permission.AUDIT_READ,
            Permission.AI_ASK,
            Permission.RESTRICTED_DEPARTMENT_ACCESS);

    private final JdbcClient jdbc = mock(JdbcClient.class);
    private final JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class, Answers.RETURNS_SELF);

    @SuppressWarnings("unchecked")
    private final JdbcClient.MappedQuerySpec<Long> counted = mock(JdbcClient.MappedQuerySpec.class);

    @SuppressWarnings("unchecked")
    private final JdbcClient.MappedQuerySpec<UUID> departments = mock(JdbcClient.MappedQuerySpec.class);

    private final ExportJdbc exportJdbc = new ExportJdbc(jdbc);

    @AfterEach
    void clearTransactionFlag() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void theAdminBindsItsExplicitListEvenWhileNoDepartmentIsRestricted() {
        stubStatements();
        for (DepartmentCatalog catalog :
                List.of(CATALOG, DepartmentCatalog.unrestricted(List.of(HAEM_CHEM, SEROLOGY)))) {
            AccessContext admin = user(ADMIN, catalog);

            assertThat(allowedFor(admin, HAEM_CHEM)).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
        }
        verify(jdbc, never()).sql("SELECT id FROM department");
    }

    @Test
    void theAdminIsRefusedTheRestrictedDepartmentBeforeAnySql() {
        AccessContext admin = user(ADMIN, CATALOG);

        assertThatThrownBy(() -> within(admin, () -> exportJdbc.count(RESTRICTED, Instant.EPOCH, Instant.now())))
                .isInstanceOf(AccessDeniedException.class);
        verify(jdbc, never()).sql(anyString());
    }

    @Test
    void theDirectorReadsEveryDepartmentIncludingTheRestrictedOne() {
        stubStatements();
        when(jdbc.sql("SELECT id FROM department")).thenReturn(statement);
        when(statement.query(UUID.class)).thenReturn(departments);
        when(departments.list()).thenReturn(List.of(HAEM_CHEM, SEROLOGY, RESTRICTED));
        AccessContext director = user(DIRECTOR, CATALOG);

        assertThat(allowedFor(director, RESTRICTED)).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
    }

    @Test
    void theMixedAdminAddsOnlyItsDepartmentGrantsDepartment() {
        stubStatements();
        AccessContext mixed = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(
                        AccessContext.Grant.allDepartments(ADMIN),
                        AccessContext.Grant.inDepartment(RESTRICTED, EnumSet.of(Permission.RESULT_READ))),
                CATALOG);

        assertThat(allowedFor(mixed, RESTRICTED)).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
        verify(jdbc, never()).sql("SELECT id FROM department");
    }

    /**
     * Main-application plan M3.6: the Director binds the explicit list of every unsealed catalog department, never the
     * department list (only a system scope reads it), and is refused a sealed department before any SQL. Positive
     * control: the sealed department's own grant binds it.
     */
    @Test
    void theDirectorBindsTheExplicitListOfTheUnsealedDepartmentsAndIsRefusedASealedOneBeforeAnySql() {
        DepartmentCatalog sealedCatalog =
                new DepartmentCatalog(Set.of(HAEM_CHEM, SEROLOGY, RESTRICTED), Set.of(RESTRICTED), Set.of(RESTRICTED));
        AccessContext director = user(DIRECTOR, sealedCatalog);

        assertThatThrownBy(() -> within(director, () -> exportJdbc.count(RESTRICTED, Instant.EPOCH, Instant.now())))
                .isInstanceOf(AccessDeniedException.class);
        verify(jdbc, never()).sql(anyString());

        stubStatements();
        assertThat(allowedFor(director, HAEM_CHEM)).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
        AccessContext sealedHead = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(AccessContext.Grant.inDepartment(RESTRICTED, EnumSet.of(Permission.RESULT_READ))),
                sealedCatalog);
        assertThat(allowedFor(sealedHead, RESTRICTED)).containsExactly(RESTRICTED);
        verify(jdbc, never()).sql("SELECT id FROM department");
    }

    // ---- the culture export's statements (plan S3b.12; privacy review follow-up 3) ----

    private static final UUID CULTURE_TEST = UUID.fromString("01900000-0000-7000-8000-0000000002a1");

    private final JdbcClient.ResultQuerySpec counts = mock(JdbcClient.ResultQuerySpec.class);

    @Test
    void theAdminIsRefusedARestrictedDepartmentsCulturesBeforeAnySql() {
        AccessContext admin = user(ADMIN, CATALOG);

        assertThatThrownBy(() -> within(
                        admin,
                        () -> exportJdbc.countCultures(
                                RESTRICTED, List.of(CULTURE_TEST), Instant.EPOCH, Instant.now(), null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> within(
                        admin,
                        () -> exportJdbc.streamCultures(
                                RESTRICTED,
                                List.of(CULTURE_TEST),
                                Instant.EPOCH,
                                Instant.now(),
                                UUID.randomUUID(),
                                row -> {})))
                .isInstanceOf(AccessDeniedException.class);
        verify(jdbc, never()).sql(anyString());
    }

    @Test
    void bothCultureStatementsBindTheScopesExplicitList() {
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.query()).thenReturn(counts);
        when(counts.singleRow()).thenReturn(Map.of("n", 0L, "outside", 0L));
        AccessContext admin = user(ADMIN, CATALOG);

        within(
                admin,
                () -> exportJdbc.countCultures(HAEM_CHEM, List.of(CULTURE_TEST), Instant.EPOCH, Instant.now(), null));
        within(
                admin,
                () -> exportJdbc.streamCultures(
                        HAEM_CHEM, List.of(CULTURE_TEST), Instant.EPOCH, Instant.now(), null, row -> {}));

        verify(jdbc).sql(ExportJdbc.CULTURE_COUNT);
        verify(jdbc).sql(ExportJdbc.CULTURE_ROWS);
        ArgumentCaptor<Object> allowed = ArgumentCaptor.forClass(Object.class);
        verify(statement, times(2)).param(eq("allowed"), allowed.capture());
        assertThat(allowed.getAllValues())
                .hasSize(2)
                .allSatisfy(value -> assertThat(Set.of((UUID[]) value)).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY));
        verify(jdbc, never()).sql("SELECT id FROM department");
    }

    private void stubStatements() {
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.query(Long.class)).thenReturn(counted);
        when(counted.single()).thenReturn(0L);
    }

    /** Runs {@code count} for {@code department} in {@code context} and returns the bound {@code allowed} list. */
    private Set<UUID> allowedFor(AccessContext context, UUID department) {
        ArgumentCaptor<Object> allowed = ArgumentCaptor.forClass(Object.class);
        within(context, () -> exportJdbc.count(department, Instant.EPOCH, Instant.now()));
        verify(statement, org.mockito.Mockito.atLeastOnce()).param(eq("allowed"), allowed.capture());
        org.mockito.Mockito.clearInvocations(statement);
        return Set.of((UUID[]) allowed.getValue());
    }

    private static <T> T within(AccessContext context, java.util.function.Supplier<T> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                return work.get();
            } finally {
                TransactionSynchronizationManager.setActualTransactionActive(false);
            }
        }
    }

    private static AccessContext user(Set<Permission> permissions, DepartmentCatalog catalog) {
        return AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(permissions)), catalog);
    }
}
