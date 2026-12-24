package gy.gov.moh.nphrl.labplatform.privacy;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s rule A, inside half (code review round 3 of unit M4-C2, suggestion
 * 7 (a)): an audience that configuration or JSON could set with no access to {@code Audience} in the bytecode at all.
 * Configuration binds a component (the reviewer's example, {@code Audience defaultAudience} in a settings record), a
 * setter that keeps no field, and a field that holds audiences in a map. The control takes an audience as a parameter
 * only, as the engine does. In {@code privacy} (test sources) because the rule holds that package. No component scan
 * finds a {@code @ConfigurationProperties} type (the application enables its settings by name); never bound or called.
 */
public final class PlantedBoundAudience {

    private PlantedBoundAudience() {}

    /** A settings record whose component configuration would set. */
    @ConfigurationProperties("labplatform.planted-audience")
    public record DefaultAudience(Audience defaultAudience) {}

    /** A setter configuration or JSON would call; it keeps only a boolean. */
    public static final class Setter {

        private boolean figuresOnly;

        public void setAudience(Audience audience) {
            figuresOnly = audience == Audience.FIGURES_ONLY;
        }

        boolean figuresOnly() {
            return figuresOnly;
        }
    }

    /** Audiences held by name. */
    public static final class HeldInAMap {

        private final Map<String, Audience> byName = Map.of();

        int size() {
            return byName.size();
        }
    }

    /** Code review round 4, suggestion 5 (b): a setting injected by {@code @Value}, kept only as a boolean. */
    public static final class ValueInjected {

        private final boolean figuresOnly;

        ValueInjected(@Value("${labplatform.planted-audience}") Audience audience) {
            figuresOnly = audience == Audience.FIGURES_ONLY;
        }

        boolean figuresOnly() {
            return figuresOnly;
        }
    }

    /** A home-made annotation carrying {@code @Value}. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.PARAMETER)
    @Value("${labplatform.planted-audience}")
    public @interface PlantedSetting {}

    /** The same through the home-made annotation. */
    public static final class MetaValueInjected {

        private final boolean figuresOnly;

        MetaValueInjected(@PlantedSetting Audience audience) {
            figuresOnly = audience == Audience.FIGURES_ONLY;
        }

        boolean figuresOnly() {
            return figuresOnly;
        }
    }

    /** The control: an audience passed as a parameter, never held or bound. */
    public static final class ParameterOnly {

        private ParameterOnly() {}

        static boolean figuresOnly(Audience audience) {
            return audience == Audience.FIGURES_ONLY;
        }
    }
}
