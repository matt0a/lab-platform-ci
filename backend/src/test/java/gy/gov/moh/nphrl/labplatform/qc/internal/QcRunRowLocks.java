package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Raw interferers on a QC run's row for the stale-version tests. Wait for the service's write to queue behind one with
 * {@link gy.gov.moh.nphrl.labplatform.LockWaits#awaitBlockedBy}, keyed to the interferer's own backend (see there why
 * never a global count of ungranted locks).
 */
final class QcRunRowLocks {

    private QcRunRowLocks() {}

    /** A raw connection with an open transaction and no statement yet. */
    static Connection openTransaction(DataSource dataSource) throws SQLException {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        return connection;
    }

    /** Bumps the run's version and holds its row lock until the returned connection commits or closes. */
    static Connection bumpRunVersionAndHoldIt(DataSource dataSource, UUID runId) throws SQLException {
        Connection connection = openTransaction(dataSource);
        try {
            bumpRunVersion(connection, runId);
        } catch (SQLException | RuntimeException failure) {
            connection.close();
            throw failure;
        }
        return connection;
    }

    /** Bumps the run's version in the connection's open transaction (waits while another session holds the row). */
    static void bumpRunVersion(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement update =
                connection.prepareStatement("UPDATE qc_run SET version = version + 1 WHERE id = ?")) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
    }
}
