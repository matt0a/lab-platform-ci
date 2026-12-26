package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Test-only code shapes for {@code ScopingArchitectureTest}'s rules of main-application plan M3.10a (only
 * {@code SessionService} depends on {@link SessionCheckConnections}; the check's read runs inside its catch-all). In
 * this package because the connections class is package-private. Not Spring beans (no stereotype), never registered.
 */
public final class SessionCheckArchitectureFixtures {

    private SessionCheckArchitectureFixtures() {}

    /** Wrong: a class other than the session service reads through the check pool. */
    public static class RogueCheckReader {

        private final SessionCheckConnections connections;

        RogueCheckReader(SessionCheckConnections connections) {
            this.connections = connections;
        }

        Object read(UUID sessionId) {
            return connections.read("SELECT 1", sessionId);
        }
    }

    /**
     * Wrong (unit M3-U4, final code review, suggestion 2): the read's statement in the method's own body, behind a catch
     * of database failures only, so any other runtime failure of the read escapes instead of answering "unavailable".
     */
    public static class ReadOutsideTheCatchAll {

        private final JdbcClient jdbc;

        ReadOutsideTheCatchAll(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        Object read(String sql, UUID sessionId) {
            try {
                return jdbc.sql(sql).param("id", sessionId).query(Integer.class).optional();
            } catch (DataAccessException failure) {
                return null;
            }
        }
    }
}
