package gy.gov.moh.nphrl.labplatform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMembers;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.PolymorphicTypeValidator;

/**
 * No polymorphic typing in the main sources (plan Amendment 24, change (f), step F.2): the condition of Jackson
 * CVE-2026-142546 (nested polymorphic values re-buffered) and CVE-2026-150521 (deduction typing past the base-type
 * check) is untrusted JSON bound into a type that uses polymorphic type information. Request bodies bind only into the
 * application's records and {@code JsonNode}; these rules keep it so. Jackson 3.1.10 and 2.21.10 (change (h)) close both
 * in the library as well.
 *
 * <ul>
 *   <li>No main class carries {@link JsonTypeInfo} or {@link JsonSubTypes}, directly or through an annotation that
 *       carries one (Jackson's annotation bundles).
 *   <li>No field, method or constructor of a main class carries either (a record component's annotation reaches its
 *       field and its accessor).
 *   <li>No parameter of a main class's constructor or method carries either: a {@code @JsonCreator} constructor or
 *       factory of a non-record class is a supported Jackson form that the member rule does not see (code review
 *       round 1 of unit F-U1, suggestion 3).
 *   <li>No main class switches on default typing: no call or method reference of a Jackson method named
 *       {@code activateDefaultTyping…}, {@code enableDefaultTyping…} or {@code setDefaultTyping}.
 * </ul>
 *
 * The planted classes below (test sources, outside the rules' import) show that each rule finds what it is for. Fault 6
 * of step F.2 puts {@code @JsonTypeInfo} on one request record and turns the first rule red.
 *
 * <p><b>The limit</b> (privacy review of F-U1, note 4): these rules read the application's own classes, mix-ins
 * written in them included. A third-party type that already carries {@code @JsonTypeInfo} and is bound from a request
 * is not seen; nothing does that today, since request bodies bind only into the application's records and
 * {@code JsonNode}.
 */
class JsonTypingArchitectureTest {

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    private static final JavaClasses PLANTED = new ClassFileImporter()
            .importClasses(
                    PlantedTypedRecord.class,
                    PlantedTypedComponent.class,
                    PlantedCreatorParameter.class,
                    PlantedDefaultTyping.class);

    /** A Jackson method that switches on default typing. */
    private static final DescribedPredicate<JavaAccess<?>> DEFAULT_TYPING =
            new DescribedPredicate<>("a Jackson method that switches on default typing") {
                @Override
                public boolean test(JavaAccess<?> access) {
                    String owner = access.getTargetOwner().getName();
                    String name = access.getTarget().getName();
                    return (owner.startsWith("tools.jackson.") || owner.startsWith("com.fasterxml.jackson."))
                            && (name.startsWith("activateDefaultTyping")
                                    || name.startsWith("enableDefaultTyping")
                                    || name.equals("setDefaultTyping"));
                }
            };

    static final ArchRule NO_TYPE_INFORMATION_ON_CLASSES = noClasses()
            .should()
            .beMetaAnnotatedWith(JsonTypeInfo.class)
            .orShould()
            .beMetaAnnotatedWith(JsonSubTypes.class)
            .because("polymorphic typing is kept out of the main sources (Jackson CVE-2026-142546, CVE-2026-150521)");

    static final ArchRule NO_TYPE_INFORMATION_ON_MEMBERS = noMembers()
            .should()
            .beMetaAnnotatedWith(JsonTypeInfo.class)
            .orShould()
            .beMetaAnnotatedWith(JsonSubTypes.class)
            .because("polymorphic typing is kept out of the main sources (Jackson CVE-2026-142546, CVE-2026-150521)");

    /** A parameter of the code unit carries {@code @JsonTypeInfo} or {@code @JsonSubTypes}, directly or meta. */
    private static final ArchCondition<JavaCodeUnit> NO_TYPED_PARAMETER =
            new ArchCondition<>("have no parameter meta-annotated with @JsonTypeInfo or @JsonSubTypes") {
                @Override
                public void check(JavaCodeUnit unit, ConditionEvents events) {
                    for (JavaParameter parameter : unit.getParameters()) {
                        if (parameter.isMetaAnnotatedWith(JsonTypeInfo.class)
                                || parameter.isMetaAnnotatedWith(JsonSubTypes.class)) {
                            events.add(SimpleConditionEvent.violated(
                                    unit, unit.getFullName() + " parameter " + parameter.getIndex()));
                        }
                    }
                }
            };

    static final ArchRule NO_TYPE_INFORMATION_ON_PARAMETERS = codeUnits()
            .should(NO_TYPED_PARAMETER)
            .because("polymorphic typing is kept out of the main sources (Jackson CVE-2026-142546, CVE-2026-150521)");

    static final ArchRule NO_DEFAULT_TYPING = noClasses()
            .should()
            .accessTargetWhere(DEFAULT_TYPING)
            .because("default typing is kept out of the main sources (Jackson CVE-2026-110879, CVE-2026-142546)");

    @Test
    void noMainClassCarriesPolymorphicTypeInformation() {
        NO_TYPE_INFORMATION_ON_CLASSES.check(PRODUCTION);
    }

    @Test
    void noMemberOfAMainClassCarriesPolymorphicTypeInformation() {
        NO_TYPE_INFORMATION_ON_MEMBERS.check(PRODUCTION);
    }

    @Test
    void noParameterOfAMainClassCarriesPolymorphicTypeInformation() {
        NO_TYPE_INFORMATION_ON_PARAMETERS.check(PRODUCTION);
    }

    @Test
    void noMainClassSwitchesOnDefaultTyping() {
        NO_DEFAULT_TYPING.check(PRODUCTION);
    }

    /** Not vacuous: each rule finds its planted class, and the main import holds the request records. */
    @Test
    void eachRuleFindsWhatItIsFor() {
        assertThat(PRODUCTION.contain("gy.gov.moh.nphrl.labplatform.identity.internal.LoginRequestReader"))
                .as("the main classes are imported")
                .isTrue();
        for (ArchRule rule : List.of(
                NO_TYPE_INFORMATION_ON_CLASSES,
                NO_TYPE_INFORMATION_ON_MEMBERS,
                NO_TYPE_INFORMATION_ON_PARAMETERS,
                NO_DEFAULT_TYPING)) {
            assertThat(rule.evaluate(PLANTED).hasViolation())
                    .as("the rule \"%s\" on the planted classes", rule.getDescription())
                    .isTrue();
        }
        // The creator parameter alone: the parameter rule sees it, the member rule does not (the gap it closes).
        JavaClasses creator = new ClassFileImporter().importClasses(PlantedCreatorParameter.class);
        assertThat(NO_TYPE_INFORMATION_ON_PARAMETERS.evaluate(creator).hasViolation())
                .as("the parameter rule on a @JsonCreator parameter")
                .isTrue();
        assertThat(NO_TYPE_INFORMATION_ON_MEMBERS.evaluate(creator).hasViolation())
                .as("the member rule on a @JsonCreator parameter")
                .isFalse();
    }

    /** Planted: type information on the class. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
    @JsonSubTypes(@JsonSubTypes.Type(value = PlantedTypedRecord.class, name = "planted"))
    record PlantedTypedRecord(String value) {}

    /** Planted: type information on a record component (its field and its accessor). */
    record PlantedTypedComponent(
            @JsonTypeInfo(use = JsonTypeInfo.Id.CLASS) Object value) {}

    /** Planted: type information on a {@code @JsonCreator} constructor's parameter of a class (not a record). */
    static final class PlantedCreatorParameter {

        private final Object value;

        @JsonCreator
        PlantedCreatorParameter(@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS) @JsonProperty("value") Object value) {
            this.value = value;
        }

        Object value() {
            return value;
        }
    }

    /** Planted: default typing switched on through the mapper's builder (never run). */
    static final class PlantedDefaultTyping {

        private PlantedDefaultTyping() {}

        static JsonMapper.Builder plant(JsonMapper.Builder builder, PolymorphicTypeValidator validator) {
            return builder.activateDefaultTyping(validator);
        }
    }
}
