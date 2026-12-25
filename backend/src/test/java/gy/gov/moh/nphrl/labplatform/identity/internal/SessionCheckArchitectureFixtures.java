package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.UUID;

/**
 * Test-only code shapes for {@code ScopingArchitectureTest}'s rule of main-application plan M3.10a (only
 * {@code SessionService} depends on {@link SessionCheckConnections}). In this package because the connections class is
 * package-private. Not Spring beans (no stereotype), never registered.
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
}
