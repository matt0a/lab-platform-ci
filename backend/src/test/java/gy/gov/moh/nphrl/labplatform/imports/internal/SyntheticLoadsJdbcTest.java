package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.imports.SyntheticLoads;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The refusals of {@link SyntheticLoadsJdbc} (main-application plan 5c (l), S5.3), without a database: outside the
 * seed's system scope, without a transaction, or outside the seed's reset rule ({@code (dev | ci) & !demo & !prod}), it
 * refuses before any statement ({@code verifyNoInteractions} on the {@code JdbcClient}). The deletes themselves are
 * proven on PostgreSQL in {@code ImportBatchJdbcIT}. The transaction is the synchronisation manager's flag, set inside
 * the scope (a system scope is not opened inside a transaction).
 */
class SyntheticLoadsJdbcTest {

    private final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);

    @AfterEach
    void noTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "test", "demo", "prod", "dev,prod", "ci,prod", "dev,demo", "ci,demo", "demo,test"})
    void outsideTheSeedsResetProfilesItRefusesBeforeAnyStatement(String profiles) {
        SyntheticLoadsJdbc loads = new SyntheticLoadsJdbc(jdbc, environment(profiles));

        assertThatThrownBy(() -> AccessContextHolder.callInSystemScope(
                        SyntheticLoads.SEED_SCOPE_REASON, inTransaction(loads::deleteAll)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(SyntheticLoadsJdbc.REFUSED);
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "ci", "ci,test", "dev,test"})
    void inTheSeedsResetProfilesItDeletesTheRowsThenTheLoads(String profiles) {
        when(jdbc.sql(anyString()).update()).thenReturn(4, 2);
        SyntheticLoadsJdbc loads = new SyntheticLoadsJdbc(jdbc, environment(profiles));

        assertThat(AccessContextHolder.callInSystemScope(
                        SyntheticLoads.SEED_SCOPE_REASON, inTransaction(loads::deleteAll)))
                .isEqualTo(new SyntheticLoads.Deleted(4, 2));
    }

    @Test
    void outsideTheSeedsScopeOrTransactionItRefusesBeforeAnyStatement() {
        SyntheticLoadsJdbc loads = new SyntheticLoadsJdbc(jdbc, environment("ci"));

        assertThatThrownBy(() -> inTransaction(loads::deleteAll).get())
                .as("no scope")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(SyntheticLoadsJdbc.REFUSED);
        assertThatThrownBy(
                        () -> AccessContextHolder.callInSystemScope("rollups-build", inTransaction(loads::deleteAll)))
                .as("another system scope")
                .hasMessage(SyntheticLoadsJdbc.REFUSED);
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        UUID.randomUUID(), "seed", Set.of(Permission.RESULT_READ), inTransaction(loads::deleteAll)))
                .as("a department task, even one named like the seed")
                .hasMessage(SyntheticLoadsJdbc.REFUSED);
        assertThatThrownBy(
                        () -> AccessContextHolder.callInSystemScope(SyntheticLoads.SEED_SCOPE_REASON, loads::deleteAll))
                .as("the seed's scope without a transaction")
                .hasMessage(SyntheticLoadsJdbc.REFUSED);
        verifyNoInteractions(jdbc);
    }

    /** {@code work} with the transaction flag set while it runs. */
    private static <T> Supplier<T> inTransaction(Supplier<T> work) {
        return () -> {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                return work.get();
            } finally {
                TransactionSynchronizationManager.setActualTransactionActive(false);
            }
        };
    }

    private static MockEnvironment environment(String profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.isEmpty() ? new String[0] : profiles.split(","));
        return environment;
    }
}
