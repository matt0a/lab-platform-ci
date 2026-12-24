package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The public API of {@code privacy}, pinned (plan (f), "The rule that keeps the list complete"; M4.8b): every public
 * type of the module's main classes, and each one's public constructors, methods and fields, by signature. A Part 2 step
 * that finds a form missing stops and amends Part 1 (a plan amendment that reopens unit M4-C2 under Amendment 27 (c));
 * a member added quietly turns this test red.
 */
class PrivacyApiSurfaceTest {

    private static final String PACKAGE = "gy.gov.moh.nphrl.labplatform.privacy";

    /**
     * The pinned surface, one line per member: {@code Type kind}, {@code Type#<init>(parameters)},
     * {@code Type#method(parameters):return[ static]}, {@code Type.FIELD:type}; names within the module are written
     * without its package. Written by hand from plan (f) and M4.8, M4.8b, not copied from the test's output.
     */
    static final List<String> PINNED = List.of(
            // The audience (R0).
            "Audience enum",
            "Audience#leavingDepartment():Audience static",
            "Audience#valueOf(java.lang.String):Audience static",
            "Audience#values():Audience[] static",
            "Audience.FIGURES_ONLY:Audience",
            "Audience.RECORD_READER:Audience",
            // The change's basis and direction (queries of (f)).
            "ChangeBasis enum",
            "ChangeBasis#valueOf(java.lang.String):ChangeBasis static",
            "ChangeBasis#values():ChangeBasis[] static",
            "ChangeBasis.FROM_COUNT:ChangeBasis",
            "ChangeBasis.HOURS:ChangeBasis",
            "ChangeBasis.PERCENT:ChangeBasis",
            "ChangeBasis.POINTS:ChangeBasis",
            "ChangeDirection enum",
            "ChangeDirection#valueOf(java.lang.String):ChangeDirection static",
            "ChangeDirection#values():ChangeDirection[] static",
            "ChangeDirection.DOWN:ChangeDirection",
            "ChangeDirection.NONE:ChangeDirection",
            "ChangeDirection.UP:ChangeDirection",
            // The mark (M4.8b; carried by M4.12).
            "FigureMark final class",
            "FigureMark#equals(java.lang.Object):boolean",
            "FigureMark#hashCode():int",
            "FigureMark#key():java.lang.String",
            "FigureMark#kind():FigureMark$Kind",
            "FigureMark#toString():java.lang.String",
            "FigureMark$Kind enum",
            "FigureMark$Kind#valueOf(java.lang.String):FigureMark$Kind static",
            "FigureMark$Kind#values():FigureMark$Kind[] static",
            "FigureMark$Kind.CHANGE:FigureMark$Kind",
            "FigureMark$Kind.COUNT:FigureMark$Kind",
            "FigureMark$Kind.HOURS:FigureMark$Kind",
            "FigureMark$Kind.INTERVAL:FigureMark$Kind",
            "FigureMark$Kind.LOWER:FigureMark$Kind",
            "FigureMark$Kind.PERCENT:FigureMark$Kind",
            "FigureMark$Kind.UPPER:FigureMark$Kind",
            // The percent forms.
            "PercentForm enum",
            "PercentForm#valueOf(java.lang.String):PercentForm static",
            "PercentForm#values():PercentForm[] static",
            "PercentForm.DIGITS:PercentForm",
            "PercentForm.WITH_SIGN:PercentForm",
            // The narrow reader (f): count, rate, lower, upper, hours.
            "PlotValues final class",
            "PlotValues#count(ShownCount):java.lang.Long static",
            "PlotValues#hours(ShownMeasure):java.lang.Double static",
            "PlotValues#lower(ShownRate):java.lang.Double static",
            "PlotValues#rate(ShownRate):java.lang.Double static",
            "PlotValues#upper(ShownRate):java.lang.Double static",
            // The settings.
            "PrivacyProperties record",
            "PrivacyProperties#<init>(int,boolean)",
            "PrivacyProperties#equals(java.lang.Object):boolean",
            "PrivacyProperties#hashCode():int",
            "PrivacyProperties#hideForRecordReaders():boolean",
            "PrivacyProperties#minimumCount():int",
            "PrivacyProperties#toString():java.lang.String",
            "PrivacyProperties.DEFAULT_MINIMUM_COUNT:int",
            "PrivacyProperties.HIGHEST_MINIMUM_COUNT:int",
            "PrivacyProperties.LOWEST_MINIMUM_COUNT:int",
            // The shown types: number accessors (privacy only), queries, and the shown form.
            "ShownChange final class",
            "ShownChange#amount():java.lang.Double",
            "ShownChange#basis():ChangeBasis",
            "ShownChange#direction():ChangeDirection",
            "ShownChange#equals(java.lang.Object):boolean",
            "ShownChange#hashCode():int",
            "ShownChange#isHidden():boolean",
            "ShownChange#toString():java.lang.String",
            "ShownCount final class",
            "ShownCount#equals(java.lang.Object):boolean",
            "ShownCount#fewerThan():java.lang.Integer",
            "ShownCount#hashCode():int",
            "ShownCount#isHidden():boolean",
            "ShownCount#isZero():boolean",
            "ShownCount#toString():java.lang.String",
            "ShownCount#value():java.lang.Long",
            "ShownMeasure final class",
            "ShownMeasure#equals(java.lang.Object):boolean",
            "ShownMeasure#hasData():boolean",
            "ShownMeasure#hashCode():int",
            "ShownMeasure#isHidden():boolean",
            "ShownMeasure#isLowConfidence():boolean",
            "ShownMeasure#n():ShownCount",
            "ShownMeasure#toString():java.lang.String",
            "ShownMeasure#value():java.lang.Double",
            "ShownRate final class",
            "ShownRate#denominator():ShownCount",
            "ShownRate#equals(java.lang.Object):boolean",
            "ShownRate#hasBand():boolean",
            "ShownRate#hasNoTests():boolean",
            "ShownRate#hashCode():int",
            "ShownRate#isHidden():boolean",
            "ShownRate#isLowConfidence():boolean",
            "ShownRate#isTooFew():boolean",
            "ShownRate#lower():java.lang.Double",
            "ShownRate#numerator():ShownCount",
            "ShownRate#rate():java.lang.Double",
            "ShownRate#toString():java.lang.String",
            "ShownRate#upper():java.lang.Double",
            // The one formatter: every signature of (f), "The formatter's contract", and the mark.
            "ShownText final class",
            "ShownText#change(ShownChange):java.lang.String static",
            "ShownText#count(ShownCount):java.lang.String static",
            "ShownText#count(ShownCount,java.lang.String,java.lang.String):java.lang.String static",
            "ShownText#hours(ShownMeasure):java.lang.String static",
            "ShownText#interval(ShownRate,PercentForm):java.lang.String static",
            "ShownText#lower(ShownRate,PercentForm):java.lang.String static",
            "ShownText#percent(ShownRate,PercentForm):java.lang.String static",
            "ShownText#upper(ShownRate,PercentForm):java.lang.String static",
            // The engine (not final: Spring Modulith's observability proxies its bean, M4.8 deviation 11).
            "SmallCounts class",
            "SmallCounts#<init>(PrivacyProperties)",
            "SmallCounts#change(ShownCount,ShownCount):ShownChange",
            "SmallCounts#change(ShownMeasure,ShownMeasure):ShownChange",
            "SmallCounts#change(ShownRate,ShownRate):ShownChange",
            "SmallCounts#count(long,int,Audience):ShownCount",
            "SmallCounts#measure(java.lang.Double,long,int,Audience):ShownMeasure",
            "SmallCounts#rate(long,long,int,Audience):ShownRate",
            "SmallCounts#rate(long,long,int,Audience,int):ShownRate",
            "SmallCounts.LOW_CONFIDENCE_BELOW:int",
            "SmallCounts.SMALL_PREVIOUS_COUNT:int");

    @Test
    void theModulesPublicTypesAreTheOnesThePlanNames() {
        assertThat(surface().stream()
                        .filter(line -> line.endsWith(" enum") || line.endsWith(" class") || line.endsWith(" record"))
                        .map(line -> line.substring(0, line.indexOf(' ')))
                        .toList())
                .containsExactly(
                        "Audience",
                        "ChangeBasis",
                        "ChangeDirection",
                        "FigureMark",
                        "FigureMark$Kind",
                        "PercentForm",
                        "PlotValues",
                        "PrivacyProperties",
                        "ShownChange",
                        "ShownCount",
                        "ShownMeasure",
                        "ShownRate",
                        "ShownText",
                        "SmallCounts");
    }

    @Test
    void thePublicApiEqualsItsPinnedList() {
        assertThat(surface()).containsExactlyElementsOf(new TreeSet<>(PINNED));
    }

    /** The surface of the main classes now, sorted. */
    static List<String> surface() {
        TreeSet<String> members = new TreeSet<>();
        for (JavaClass type : new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(PACKAGE)) {
            if (!type.getModifiers().contains(JavaModifier.PUBLIC) || type.isAnonymousClass()) {
                continue;
            }
            Class<?> loaded = type.reflect();
            if (!isPublicAllTheWayOut(loaded)) {
                continue;
            }
            String owner = name(loaded);
            members.add(owner + " " + kind(loaded));
            for (Constructor<?> constructor : loaded.getDeclaredConstructors()) {
                if (Modifier.isPublic(constructor.getModifiers()) && !constructor.isSynthetic()) {
                    members.add(owner + "#<init>(" + parameters(constructor.getParameterTypes()) + ")");
                }
            }
            for (Method method : loaded.getDeclaredMethods()) {
                if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic() && !method.isBridge()) {
                    members.add(owner + "#" + method.getName() + "(" + parameters(method.getParameterTypes()) + "):"
                            + name(method.getReturnType())
                            + (Modifier.isStatic(method.getModifiers()) ? " static" : ""));
                }
            }
            for (Field field : loaded.getDeclaredFields()) {
                if (Modifier.isPublic(field.getModifiers()) && !field.isSynthetic()) {
                    members.add(owner + "." + field.getName() + ":" + name(field.getType()));
                }
            }
        }
        return List.copyOf(members);
    }

    private static boolean isPublicAllTheWayOut(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getEnclosingClass()) {
            if (!Modifier.isPublic(current.getModifiers())) {
                return false;
            }
        }
        return true;
    }

    private static String kind(Class<?> type) {
        if (type.isEnum()) {
            return "enum";
        }
        if (type.isRecord()) {
            return "record";
        }
        if (type.isInterface()) {
            return "interface";
        }
        return Modifier.isFinal(type.getModifiers()) ? "final class" : "class";
    }

    private static String parameters(Class<?>[] types) {
        return Arrays.stream(types).map(PrivacyApiSurfaceTest::name).collect(Collectors.joining(","));
    }

    /** A type's name with the module's package left off. */
    private static String name(Class<?> type) {
        String name = type.getTypeName();
        return name.startsWith(PACKAGE + ".") ? name.substring(PACKAGE.length() + 1) : name;
    }
}
