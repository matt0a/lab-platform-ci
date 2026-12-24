package gy.gov.moh.nphrl.labplatform.privacy;

import java.util.function.Supplier;

/**
 * Planted cases of the inside half of {@code PrivacyArchitectureTest}'s rule A (code review round 2 of unit M4-C2, the
 * coordinator's addition): classes inside {@code privacy} (test sources) that read {@code Audience.RECORD_READER}, by
 * field access and by a method reference, as a later class such as a file-only engine must not; and the control, which
 * only calls {@code Audience.leavingDepartment()}. Never called.
 */
public final class PlantedRecordReaderUse {

    private PlantedRecordReaderUse() {}

    /** Reads the constant. */
    public static final class ReadsRecordReader {

        private ReadsRecordReader() {}

        static Audience audience() {
            return Audience.RECORD_READER;
        }
    }

    /** Reads it through a supplier made from a lambda over the constant. */
    public static final class ReadsRecordReaderByReference {

        private ReadsRecordReaderByReference() {}

        static Supplier<Audience> audience() {
            return () -> Audience.RECORD_READER;
        }
    }

    /** Self-attack: picks it by position from the list, never naming the constant. */
    public static final class PicksByPosition {

        private PicksByPosition() {}

        static Audience audience() {
            return Audience.values()[0];
        }
    }

    /** Self-attack: parses its name. */
    public static final class ParsesItsName {

        private ParsesItsName() {}

        static Audience audience() {
            return Audience.valueOf("RECORD_" + "READER");
        }
    }

    /** Self-attack: through the enum's class, from a value it was given. */
    public static final class ThroughTheClass {

        private ThroughTheClass() {}

        static Audience audience(Audience given) {
            return Enum.valueOf(given.getDeclaringClass(), "RECORD_" + "READER");
        }
    }

    /** Self-attack: through the class literal. */
    public static final class ThroughTheLiteral {

        private ThroughTheLiteral() {}

        static Object audience() {
            return java.util.EnumSet.allOf(Audience.class).iterator().next();
        }
    }

    /** Before round 3, suggestion 5: the complement of the leaving audience, touching only FIGURES_ONLY of Audience. */
    public static final class ComplementOfTheLeavingOne {

        private ComplementOfTheLeavingOne() {}

        static Audience audience() {
            return java.util.EnumSet.complementOf(java.util.EnumSet.of(Audience.FIGURES_ONLY))
                    .iterator()
                    .next();
        }
    }

    /** Before round 3, suggestion 5: enum reflection on the {@code Enum} type, so the owner of each call is not Audience. */
    public static final class ThroughEnumReflection {

        private ThroughEnumReflection() {}

        static Object audience() {
            return ((Enum<?>) Audience.FIGURES_ONLY).getDeclaringClass().getEnumConstants()[0];
        }
    }

    /** Deny by default: any other member of Audience, here its name. */
    public static final class NamesIt {

        private NamesIt() {}

        static String name() {
            return Audience.FIGURES_ONLY.name();
        }
    }

    /** Code review round 3, suggestion 7 (b): the reviewer's form, the class by name, then its field read reflectively. */
    public static final class ByClassForName {

        private ByClassForName() {}

        static Object audience() throws ReflectiveOperationException {
            return Class.forName("gy.gov.moh.nphrl.labplatform.privacy." + "Audience")
                    .getField("RECORD_" + "READER")
                    .get(null);
        }
    }

    /** The same through a field it is given: only {@code Field.get} is in its code. */
    public static final class ByFieldGet {

        private ByFieldGet() {}

        static Object audience(java.lang.reflect.Field constant) throws IllegalAccessException {
            return constant.get(null);
        }
    }

    /** Through a method handle found by name, from a class it is given. */
    public static final class ByMethodHandles {

        private ByMethodHandles() {}

        static Object audience(Class<?> type) throws Throwable {
            return java.lang.invoke.MethodHandles.lookup()
                    .findStaticGetter(type, "RECORD_" + "READER", type)
                    .invoke();
        }
    }

    /** The self-attack's careless spelling of the same: a getter handle made from a field it is given. */
    public static final class ByUnreflect {

        private ByUnreflect() {}

        static Object audience(java.lang.reflect.Field constant) throws Throwable {
            return java.lang.invoke.MethodHandles.lookup()
                    .unreflectGetter(constant)
                    .invoke();
        }
    }

    /**
     * The self-attack's find V20 (code review round 3): the static {@code Enum.valueOf(Class, String)} called through
     * another enum of {@code privacy}, so the call's owner in the class file is {@code ChangeBasis}, not {@code Enum}.
     */
    public static final class ThroughAnotherEnum {

        private ThroughAnotherEnum() {}

        static <T extends Enum<T>> T audience(Class<T> type) {
            return ChangeBasis.valueOf(type, "RECORD_" + "READER");
        }
    }

    /** Code review round 4, suggestion 5 (a): the class literal of an array of audiences, compared by its base type. */
    public static final class ThroughTheArrayLiteral {

        private ThroughTheArrayLiteral() {}

        static Class<?> arrayType() {
            return Audience[].class;
        }
    }

    /** Code review round 4, suggestion 5 (c): the class of a value typed {@code Object} (owner {@code Object}). */
    public static final class ThroughGetClass {

        private ThroughGetClass() {}

        static Class<?> type(Object given) {
            return given.getClass();
        }
    }

    /** The same through a value typed {@code Enum} (owner {@code Enum}). */
    public static final class ThroughEnumGetClass {

        private ThroughEnumGetClass() {}

        static Class<?> type(Enum<?> given) {
            return given.getClass();
        }
    }

    /** The control: reads FIGURES_ONLY, declares and passes the type, hands it to the engine. */
    public static final class UsesFiguresOnlyAndTheEngine {

        private UsesFiguresOnlyAndTheEngine() {}

        static boolean hides(Audience audience) {
            return audience == Audience.FIGURES_ONLY;
        }

        static ShownCount show(SmallCounts engine, Audience audience) {
            return engine.count(3, 5, hides(audience) ? Audience.FIGURES_ONLY : audience);
        }
    }

    /** The control: takes only the audience for files leaving the department. */
    public static final class UsesLeavingDepartment {

        private UsesLeavingDepartment() {}

        static Audience audience() {
            return Audience.leavingDepartment();
        }
    }
}
