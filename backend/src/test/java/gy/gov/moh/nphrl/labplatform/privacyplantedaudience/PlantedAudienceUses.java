package gy.gov.moh.nphrl.labplatform.privacyplantedaudience;

import gy.gov.moh.nphrl.labplatform.privacy.Audience;
import gy.gov.moh.nphrl.labplatform.privacy.PrivacyProperties;
import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import gy.gov.moh.nphrl.labplatform.privacy.ShownText;
import gy.gov.moh.nphrl.labplatform.privacy.SmallCounts;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Planted violations of {@code PrivacyArchitectureTest}'s audience and engine rules (privacy review of unit M4-C2,
 * finding 2; code review round 2, finding 7), outside {@code privacy}, each in its own class; and two controls. Never
 * called. Since code review round 2 every use of {@code Audience} outside {@code privacy} is refused by rule A, so
 * {@code UsesLeavingDepartment}, round 1's control, is now a planted case.
 */
public final class PlantedAudienceUses {

    private PlantedAudienceUses() {}

    /** Chooses the record readers' audience itself. */
    public static final class ChoosesRecordReader {

        private ChoosesRecordReader() {}

        static Audience audience() {
            return Audience.RECORD_READER;
        }
    }

    /** Parses an audience from text, as a request value would be. */
    public static final class ParsesAudience {

        private ParsesAudience() {}

        static Audience parse(String text) {
            return Audience.valueOf(text);
        }
    }

    /** The same by a method reference. */
    public static final class ParsesAudienceByReference {

        private ParsesAudienceByReference() {}

        static Function<String, Audience> parser() {
            return Audience::valueOf;
        }
    }

    /** Lists the audiences, to pick one. */
    public static final class ListsAudiences {

        private ListsAudiences() {}

        static Audience last() {
            Audience[] all = Audience.values();
            return all[all.length - 1];
        }
    }

    /** Makes a second engine with settings of its own. */
    public static final class MakesAnEngine {

        private MakesAnEngine() {}

        static SmallCounts engine() {
            return new SmallCounts(new PrivacyProperties(5, false));
        }
    }

    /** Extends the engine. */
    public static final class ExtendsTheEngine extends SmallCounts {

        ExtendsTheEngine(PrivacyProperties properties) {
            super(properties);
        }
    }

    /**
     * Takes the audience the engine's module gives for files leaving the department: round 1's control; since round 2
     * refused outside {@code privacy} unless the class is on {@code AUDIENCE_USERS}.
     */
    public static final class UsesLeavingDepartment {

        private UsesLeavingDepartment() {}

        static Audience audience() {
            return Audience.leavingDepartment();
        }
    }

    /** Finding 7: parses through {@code Enum.valueOf} with the class literal; answers {@code Object}, names no field. */
    public static final class EnumValueOf {

        private EnumValueOf() {}

        static Object parse(String text) {
            return Enum.valueOf(Audience.class, text);
        }
    }

    /** Finding 7, the method-reference form; the function is a local variable, so no signature holds it. */
    public static final class EnumValueOfByReference {

        private EnumValueOfByReference() {}

        static Object parse(String text) {
            BiFunction<Class<Audience>, String, Audience> parser = Enum::valueOf;
            return parser.apply(Audience.class, text);
        }
    }

    /** Passes an audience it got from another class into the engine, never naming the type in its own signatures. */
    public static final class PassesAnAudienceOn {

        private PassesAnAudienceOn() {}

        static ShownCount show(SmallCounts engine) {
            return engine.count(3, 5, UsesLeavingDepartment.audience());
        }
    }

    /** Self-attack: an annotation whose element is an audience. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    public @interface AudienceMark {
        Audience value();
    }

    /** Self-attack: carries an audience in an annotation's element only (something reading it by reflection). */
    @AudienceMark(Audience.RECORD_READER)
    public static final class MarkedWithAudience {

        private MarkedWithAudience() {}
    }

    /** The control: uses nothing of privacy. */
    public static final class AudienceFree {

        private AudienceFree() {}

        static String label() {
            return "figures";
        }
    }

    /** The control: formats a shown value through privacy's formatter, with no audience anywhere. */
    public static final class UsesOtherPrivacyTypes {

        private UsesOtherPrivacyTypes() {}

        static String text(ShownCount count) {
            return ShownText.count(count);
        }
    }
}
