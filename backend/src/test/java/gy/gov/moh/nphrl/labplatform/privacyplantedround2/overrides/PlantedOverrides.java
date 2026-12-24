package gy.gov.moh.nphrl.labplatform.privacyplantedround2.overrides;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s answer shape, code review round 2 of unit M4-C2, finding 3: every
 * Jackson annotation is refused unless reviewed, on the type, its members and every supertype's members, and an enum is
 * checked before the walk leaves it. Controls: an ordinary enum, and a sealed interface closed by an ordinary enum. Never
 * instantiated.
 */
public final class PlantedOverrides {

    private PlantedOverrides() {}

    /** Codex's probe (a): a non-getter method named into the output. */
    record NonGetterProperty(ShownCount shown) {
        @JsonProperty("total")
        public long total() {
            return 3;
        }
    }

    /** Declares the value Jackson writes for every implementer. */
    interface Valued {
        @JsonValue
        default long code() {
            return 3;
        }
    }

    /** Codex's probe (b): the {@code @JsonValue} method is inherited. */
    record InheritsValue(ShownCount count) implements Valued {}

    /** A sealed interface closed by an enum. */
    sealed interface Kind permits Level {}

    /** Codex's probe (c): an enum implementing a sealed interface, written as a number by {@code @JsonValue}. */
    enum Level implements Kind {
        LOW,
        HIGH;

        @JsonValue
        public long code() {
            return ordinal();
        }
    }

    /** An enum written as its ordinal by a type annotation. */
    @JsonFormat(shape = JsonFormat.Shape.NUMBER_INT)
    enum Ordinal {
        FIRST,
        SECOND
    }

    /** The control: an ordinary enum. */
    enum Plain {
        ONE,
        TWO
    }

    /** The control: a sealed interface closed by an ordinary enum. */
    sealed interface PlainKind permits PlainLevel {}

    /** The control's enum. */
    enum PlainLevel implements PlainKind {
        LOW,
        HIGH
    }

    /** The handlers. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/overrides/property")
        NonGetterProperty property() {
            return null;
        }

        @GetMapping("/overrides/inherited")
        InheritsValue inherited() {
            return null;
        }

        @GetMapping("/overrides/kind")
        Kind kind() {
            return null;
        }

        @GetMapping("/overrides/ordinal")
        Ordinal ordinal() {
            return null;
        }

        @GetMapping("/overrides/plain")
        Plain plain() {
            return null;
        }

        @GetMapping("/overrides/plain-kind")
        PlainKind plainKind() {
            return null;
        }
    }
}
