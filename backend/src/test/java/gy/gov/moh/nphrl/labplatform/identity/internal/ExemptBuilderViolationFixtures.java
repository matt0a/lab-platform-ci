package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;

/**
 * Deliberately wrong test-only classes for {@code ScopingArchitectureTest}'s caller rules on the two older exempt
 * builders (code review of A27-U0, round 3, finding 1): each would build or read another user's context through a class
 * the builder rule exempts, with a principal it made up. They live in {@code identity.internal} because both classes
 * are package-private. Never instantiated; never Spring beans; synthetic ids only.
 */
public final class ExemptBuilderViolationFixtures {

    private ExemptBuilderViolationFixtures() {}

    /**
     * Wrong: asks {@code /me}'s method directly (until main-application plan M3.11 with a token it built for another
     * user; since then {@code me} reads the user from the access context, and the call is still refused).
     */
    public static class RogueMeCaller {
        Object ask(MeController controller, UUID otherUser) {
            return controller.me();
        }
    }

    /** Wrong: a subclass of {@code MeController}, which inherits {@code me}. */
    public static class RogueMeSubclass extends MeController {
        RogueMeSubclass() {
            super(null, null);
        }
    }

    /** Wrong: makes its own request filter and runs it (with whatever authentication it put in the context). */
    public static class RogueFilterUser {
        void run(
                AccessContextBuilder builder,
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain chain)
                throws ServletException, IOException {
            new AccessContextFilter(builder).doFilter(request, response, chain);
        }
    }
}
