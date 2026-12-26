package gy.gov.moh.nphrl.labplatform.testsupport;

import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Makes every insert into {@code audit_event} fail while it is open (main-application plan, section 5d, step M4.5; reused
 * by M4.6, M4.16a and Part 2's steps): it creates a test-only {@code BEFORE INSERT} row trigger on {@code audit_event}
 * whose function raises, and drops both when closed.
 *
 * <pre>{@code
 * try (AuditInsertFailure failing = AuditInsertFailure.install(jdbc)) {
 *     // every audit row is refused here
 * }
 * }</pre>
 *
 * <p><b>The connection it is given.</b> Creating and dropping a trigger needs the table's owner. On the shared test
 * database that is the test context's {@link JdbcClient}, while that database is one account (its superuser); M4.3
 * (Part 2) points the callers at {@code OwnerJdbc} once the shared database has two accounts. The error it raises is a
 * fixed text, SQLSTATE {@value #SQLSTATE}.
 *
 * <p>Install it only in a test class that runs alone on its database at that moment (the failsafe run executes classes
 * one after another), and always close it: an open one makes every audited change of the database fail.
 */
public final class AuditInsertFailure implements AutoCloseable {

    /** The trigger and its function: names no migration uses. */
    static final String TRIGGER = "test_audit_insert_failure";

    /** The SQLSTATE of the raised error (a user-defined code of class 'P0'). */
    public static final String SQLSTATE = "P0001";

    /** The raised error's fixed text. */
    public static final String MESSAGE = "test: audit insert refused";

    private final JdbcClient owner;
    private boolean closed;

    private AuditInsertFailure(JdbcClient owner) {
        this.owner = owner;
    }

    /** Creates the function and the trigger on the connection given; from now on every audit insert fails. */
    public static AuditInsertFailure install(JdbcClient owner) {
        Objects.requireNonNull(owner, "owner");
        owner.sql("CREATE OR REPLACE FUNCTION " + TRIGGER + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN"
                        + " RAISE EXCEPTION '" + MESSAGE + "'; END $$")
                .update();
        owner.sql("DROP TRIGGER IF EXISTS " + TRIGGER + " ON audit_event").update();
        owner.sql("CREATE TRIGGER " + TRIGGER + " BEFORE INSERT ON audit_event FOR EACH ROW EXECUTE FUNCTION " + TRIGGER
                        + "()")
                .update();
        return new AuditInsertFailure(owner);
    }

    /** Whether the trigger exists now (read from the catalogue). */
    public static boolean isInstalled(JdbcClient jdbc) {
        return jdbc.sql("SELECT count(*) FROM pg_trigger WHERE tgname = :name AND NOT tgisinternal")
                        .param("name", TRIGGER)
                        .query(Long.class)
                        .single()
                > 0;
    }

    /** Drops the trigger and its function; audit inserts work again. Idempotent. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        owner.sql("DROP TRIGGER IF EXISTS " + TRIGGER + " ON audit_event").update();
        owner.sql("DROP FUNCTION IF EXISTS " + TRIGGER + "()").update();
        closed = true;
    }
}
