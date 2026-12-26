package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.Map;
import java.util.Objects;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The entry point other stages' tests use to run the seed's class B phase alone (main-application plan M4.2b; "What
 * other stages can rely on", part 1): no lock, no refusal check, no component. It takes the context's
 * {@link SyntheticSeeder} and {@link PlatformTransactionManager} and calls {@code classBReset()} inside the seed's
 * system scope and one transaction, which commits; it returns the rows deleted per class B table.
 *
 * <p>Conditions: the context has {@code labplatform.seed.enabled=true} (every seed bean exists only then, so the
 * start-up seed runs once when the context starts) and an active profile set that
 * {@link SyntheticSeedRunner#RESET_PROFILES} accepts ({@code ci} in tests); on {@code TwoAccountDatabase}, the
 * context's data source is the runtime login with the {@code SET} grant. Outside them {@code classBReset()} refuses and
 * deletes nothing. A test source in the seed's package, so it can reach the package-private method.
 */
public final class ClassBResetCall {

    private ClassBResetCall() {}

    /** Runs the class B phase alone, in the seed's system scope and one committed transaction. */
    public static Map<String, Long> run(ApplicationContext context) {
        SyntheticSeeder seeder = context.getBean(SyntheticSeeder.class);
        TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        return AccessContextHolder.callInSystemScope(
                SeedJdbc.SCOPE_REASON,
                () -> Objects.requireNonNull(transaction.execute(status -> seeder.classBReset())));
    }
}
