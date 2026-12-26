package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Deliberately wrong test-only classes for {@code ScopingArchitectureTest}'s caller rules on the two older exempt
 * builders (code review of A27-U0, round 3, finding 1): each would build or read another user's context through a class
 * the builder rule exempts, with a principal it made up. They live in {@code identity.internal} because both classes
 * are package-private. Never instantiated; never Spring beans; synthetic ids only.
 */
public final class ExemptBuilderViolationFixtures {

    private ExemptBuilderViolationFixtures() {}

    /** Wrong: asks {@code /me}'s method directly, with a token it built for another user. */
    public static class RogueMeCaller {
        Object ask(MeController controller, UUID otherUser) {
            Jwt madeUp = Jwt.withTokenValue("synthetic")
                    .header("alg", "none")
                    .subject(otherUser.toString())
                    .build();
            return controller.me(madeUp);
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
