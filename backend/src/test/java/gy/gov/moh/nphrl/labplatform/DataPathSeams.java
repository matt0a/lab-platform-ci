package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The seams of the data-path cases of plan M2.6e1 (Amendment 13, correction 6: cases 7 to 11, rows B1 to B4 and R1),
 * shared by the protected cases ({@code DataPathReportersLoggingIT}) and the unprotected control
 * ({@code UnprotectedControlMain}), as {@link TransactionSeams} is for M2.6d1. Arming {@link FailingDataSource} is the
 * caller's.
 *
 * <p>Every statement binds the values as a parameter ({@code :v}), never as part of the SQL text: the text of
 * {@link SyntheticMarkers#REPORTER_VALUES}, handed to the statement here (so this class is marked {@link MarkerBoundary}).
 *
 * <ul>
 *   <li>"Through Hibernate" ({@link #hibernateQuery}): a native query on the transaction's own entity manager
 *       ({@code EntityManagerFactoryUtils.getTransactionalEntityManager}) inside a {@link TransactionTemplate} of the
 *       given transaction manager; Hibernate binds the {@code String} through {@code VarcharJdbcType}.
 *   <li>"Through {@code JdbcClient}" ({@link #jdbcQuery}): the application's {@code JdbcClient}, outside a transaction;
 *       Spring binds the {@code String} through {@code StatementCreatorUtils} with no SQL type, and reads a
 *       {@code String} result through {@code SingleColumnRowMapper} and {@code JdbcUtils.getResultSetValue}
 *       ({@code rs.getString}, spring-jdbc 7.0.10 line 162).
 * </ul>
 */
@MarkerBoundary
public final class DataPathSeams {

    /** Returns the bound text: a cast that the server accepts. */
    public static final String CAST_TO_TEXT = "SELECT CAST(:v AS text)";

    /** The server refuses it with SQLSTATE {@value #INVALID_TEXT} and a primary message that quotes the value. */
    public static final String CAST_TO_UUID = "SELECT CAST(:v AS uuid)";

    /** As {@link #CAST_TO_UUID}, for {@code integer}. */
    public static final String CAST_TO_INTEGER = "SELECT CAST(:v AS integer)";

    /** Invalid text representation: what the server answers to the two refused casts. */
    public static final String INVALID_TEXT = "22P02";

    /** Connection failure: HikariCP 7.0.2 evicts the connection and reports it. */
    public static final String CONNECTION_FAILURE = "08006";

    /** A real SQLSTATE that HikariCP 7.0.2 does not treat as a broken connection. */
    public static final String INTERNAL_ERROR = "XX000";

    /** A warning's state (SQL standard: warning). */
    public static final String WARNING = "01000";

    private DataPathSeams() {}

    /** {@code sql} through Hibernate, the values bound as {@code :v}, in a transaction of {@code manager}. */
    public static Object hibernateQuery(PlatformTransactionManager manager, EntityManagerFactory factory, String sql) {
        return new TransactionTemplate(manager).execute(status -> {
            EntityManager em = EntityManagerFactoryUtils.getTransactionalEntityManager(factory);
            if (em == null) {
                throw new IllegalStateException("no transactional entity manager");
            }
            return em.createNativeQuery(sql)
                    .setParameter("v", SyntheticMarkers.REPORTER_VALUES.boundaryText())
                    .getSingleResult();
        });
    }

    /** {@code sql} through the application's {@code JdbcClient}, the values bound as {@code :v}, one text result. */
    public static String jdbcQuery(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql)
                .param("v", SyntheticMarkers.REPORTER_VALUES.boundaryText())
                .query(String.class)
                .single();
    }

    /** {@link #jdbcQuery} inside a READ-ONLY transaction of {@code manager} (case 10d: the reset afterwards). */
    public static String readOnlyJdbcQuery(PlatformTransactionManager manager, JdbcClient jdbc, String sql) {
        TransactionTemplate readOnly = new TransactionTemplate(manager);
        readOnly.setReadOnly(true);
        return readOnly.execute(status -> jdbcQuery(jdbc, sql));
    }

    /** What {@code work} threw, or null. */
    public static Throwable caught(Supplier<?> work) {
        return TransactionSeams.caught(work::get);
    }
}
