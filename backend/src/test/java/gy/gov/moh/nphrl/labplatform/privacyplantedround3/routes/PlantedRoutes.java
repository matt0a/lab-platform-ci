package gy.gov.moh.nphrl.labplatform.privacyplantedround3.routes;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s rule over the other routes to a body (the fresh reading before
 * round 3, suggestion 8 and the table of roots): a servlet response, a functional route, an outbound client and an
 * emitter, each a way to write figures that no handler answer type describes; and the control. No annotation makes any
 * of them a bean. Never called.
 */
public final class PlantedRoutes {

    private PlantedRoutes() {}

    /** Writes to the servlet response. */
    public static final class ServletWriter {

        private ServletWriter() {}

        static void write(HttpServletResponse response) {}
    }

    /** A functional route (a {@code RouterFunction} bean would serve it). */
    public static final class FunctionalRoute {

        private FunctionalRoute() {}

        static RouterFunction<ServerResponse> routes() {
            return null;
        }
    }

    /** Posts a body to another system. */
    public static final class Outbound {

        private Outbound() {}

        static void send(RestClient client) {}
    }

    /** Streams events. */
    public static final class Emitter {

        private Emitter() {}

        static SseEmitter events() {
            return null;
        }
    }

    /** The control. */
    public static final class NoRoute {

        private NoRoute() {}

        static String label() {
            return "figures";
        }
    }
}
