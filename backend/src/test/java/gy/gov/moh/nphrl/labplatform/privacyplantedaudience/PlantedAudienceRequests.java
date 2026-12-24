package gy.gov.moh.nphrl.labplatform.privacyplantedaudience;

import gy.gov.moh.nphrl.labplatform.privacy.Audience;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Planted requests of {@code PrivacyArchitectureTest}'s rule A (code review round 2 of unit M4-C2, finding 8): a request
 * DTO that carries an audience, directly, nested, in a list, in a map, in an array, through a generic DTO's argument, and
 * a handler parameter; and the control, an audience-free DTO. Never instantiated or called.
 */
public final class PlantedAudienceRequests {

    private PlantedAudienceRequests() {}

    /** Codex's probe: {@code @RequestBody Request} with {@code record Request(Audience audience)}. */
    public record Request(Audience audience) {}

    /** The audience one level down: {@code Nested} holds it; {@code Outer} holds {@code Nested} only. */
    public record Nested(String label, Audience audience) {}

    /** Holds only {@code Nested}: no use of its own. */
    public record Outer(Nested nested) {}

    /** In a list. */
    public record Listed(List<Audience> audiences) {}

    /** In a map's values. */
    public record Mapped(Map<String, Audience> audiences) {}

    /** In an array. */
    public record Arrayed(Audience[] audiences) {}

    /** A generic DTO; bound to {@code Audience} only at the handler. */
    public record Box<T>(T value) {}

    /** A class whose only use is a generic argument of a field's type. */
    public record Generic(Box<Audience> box) {}

    /** The control: an audience-free request. */
    public record AudienceFree(String label, int size) {}

    /** The handlers. */
    public static final class Controller {

        private Controller() {}

        @PostMapping("/planted/requests")
        String body(@RequestBody Request request) {
            return "";
        }

        @PostMapping("/planted/requests/outer")
        String outer(@RequestBody Outer outer) {
            return "";
        }

        @PostMapping("/planted/requests/box")
        String box(@RequestBody Box<Audience> box) {
            return "";
        }

        @GetMapping("/planted/requests/parameter")
        String parameter(@RequestParam("audience") Audience audience) {
            return "";
        }

        @PostMapping("/planted/requests/free")
        String free(@RequestBody AudienceFree request) {
            return "";
        }
    }
}
