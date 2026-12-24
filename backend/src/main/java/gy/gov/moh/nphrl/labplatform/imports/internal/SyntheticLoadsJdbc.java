package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.imports.SyntheticLoads;
import java.util.Objects;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Deletes the synthetic loads for the seed's reset ({@link SyntheticLoads}; main-application plan 5c (l), S5.3).
 * Allow-listed for native SQL in {@code DataAccessArchitectureTest}.
 *
 * <p>Database-wide by design, like the seed's own reset: it runs only in the seed's system scope
 * ({@value SyntheticLoads#SEED_SCOPE_REASON}), inside a transaction, under the seed's reset rule
 * ({@value SyntheticLoads#RESET_PROFILES}); anything else is refused before any statement. It touches only loads with
 * {@code is_synthetic} and the staged rows of those loads; a load marked non-synthetic, and its rows, stay (the seed
 * refuses such a database before its reset begins).
 */
@Component
class SyntheticLoadsJdbc implements SyntheticLoads {

    static final String REFUSED = "Synthetic loads are deleted only by the seed's reset, in the dev or ci profile.";

    private static final Profiles RESET = Profiles.of(RESET_PROFILES);

    private static final String DELETE_ROWS = """
            DELETE FROM import_row r
             USING import_batch b
             WHERE b.id = r.batch_id AND b.department_id = r.department_id AND b.is_synthetic
            """;

    private static final String DELETE_BATCHES = "DELETE FROM import_batch WHERE is_synthetic";

    private final JdbcClient jdbc;
    private final Environment environment;

    SyntheticLoadsJdbc(JdbcClient jdbc, Environment environment) {
        this.jdbc = jdbc;
        this.environment = environment;
    }

    @Override
    public Deleted deleteAll() {
        requireSeedReset();
        long rows = jdbc.sql(DELETE_ROWS).update();
        long loads = jdbc.sql(DELETE_BATCHES).update();
        return new Deleted(rows, loads);
    }

    /** Fails closed: the seed's scope, a transaction and the seed's reset rule, all three. */
    private void requireSeedReset() {
        boolean seedScope = AccessContextHolder.current()
                .map(context -> context.scope() instanceof ExecutionScope.SystemScope system
                        && Objects.equals(SEED_SCOPE_REASON, system.reason()))
                .orElse(false);
        if (!seedScope
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !environment.acceptsProfiles(RESET)) {
            throw new IllegalStateException(REFUSED);
        }
    }
}
