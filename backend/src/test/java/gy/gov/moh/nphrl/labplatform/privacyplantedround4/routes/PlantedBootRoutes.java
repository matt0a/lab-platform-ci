package gy.gov.moh.nphrl.labplatform.privacyplantedround4.routes;

import java.util.Map;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.web.context.request.WebRequest;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s rule over the other routes to a body (code review round 3 of unit
 * M4-C2, suggestion 4): the reviewer's two examples, a health contributor with a count in its details (written as soon
 * as health details are shown) and error attributes that add a count; and the control. Boot 4 keeps both outside
 * {@code org.springframework.boot.actuate}. No annotation makes any of them a bean; never called.
 */
public final class PlantedBootRoutes {

    private PlantedBootRoutes() {}

    /** A health contributor with a raw count in its details. */
    public static final class OpenAlertsHealth implements HealthIndicator {

        @Override
        public Health health() {
            return Health.up().withDetail("open", 3L).build();
        }
    }

    /** Error attributes that add a raw count. */
    public static final class CountingErrorAttributes extends DefaultErrorAttributes {

        @Override
        public Map<String, Object> getErrorAttributes(WebRequest request, ErrorAttributeOptions options) {
            Map<String, Object> attributes = super.getErrorAttributes(request, options);
            attributes.put("open", 3L);
            return attributes;
        }
    }

    /** The control. */
    public static final class NoBootRoute {

        private NoBootRoute() {}

        static String label() {
            return "health";
        }
    }
}
