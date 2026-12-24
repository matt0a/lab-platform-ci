package gy.gov.moh.nphrl.labplatform.privacyplantedround3.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted case of {@code PrivacyArchitectureTest} before round 3 on unit M4-C2 (the fresh reading, suggestion 4): an
 * enum whose constant has a class body carrying {@code @JsonValue}, which Jackson can find on the constant's runtime
 * class while the walk's method and annotation checks see only the enum. The control is a plain enum. Never called.
 */
public final class PlantedEnums {

    private PlantedEnums() {}

    /** One constant with a body. */
    enum WithBody {
        LOW {
            @JsonValue
            public String value() {
                return "3";
            }
        },
        HIGH
    }

    /** The control. */
    enum Plain {
        LOW,
        HIGH
    }

    /** The handlers. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/enums/body")
        WithBody withBody() {
            return null;
        }

        @GetMapping("/enums/plain")
        Plain plain() {
            return null;
        }
    }
}
