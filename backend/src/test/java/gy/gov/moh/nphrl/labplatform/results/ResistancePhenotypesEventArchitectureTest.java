package gy.gov.moh.nphrl.labplatform.results;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Only result entry raises CRE alerts (plan S3b.11, acceptance row 14): {@code results.internal.ResultService} is the
 * only production class that constructs {@link ResistancePhenotypesRecorded}, so the synthetic seed (which writes
 * cultures with plain JDBC) or any other code can never publish it. The rule is also run against a test-only class that
 * constructs the event, to prove it can fail.
 */
class ResistancePhenotypesEventArchitectureTest {

    private static final String EVENT = ResistancePhenotypesRecorded.class.getName();

    private static final String RESULT_SERVICE = "gy.gov.moh.nphrl.labplatform.results.internal.ResultService";

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    static final ArchRule ONLY_RESULT_ENTRY_CONSTRUCTS_THE_EVENT = noClasses()
            .that(DescribedPredicate.not(named(Set.of(RESULT_SERVICE, EVENT))))
            .should()
            .callConstructorWhere(DescribedPredicate.describe(
                    "a constructor call of " + EVENT,
                    (JavaConstructorCall call) ->
                            call.getTargetOwner().getName().equals(EVENT)))
            .because("only result entry publishes resistance phenotypes, so the seed never raises CRE alerts");

    @Test
    void onlyResultServiceConstructsTheEvent() {
        ONLY_RESULT_ENTRY_CONSTRUCTS_THE_EVENT.check(PRODUCTION);
        assertThat(PRODUCTION.get(RESULT_SERVICE).getConstructorCallsFromSelf())
                .as("the allow-listed service really is the publisher")
                .anyMatch(call -> call.getTargetOwner().getName().equals(EVENT));
    }

    @Test
    void theRuleCatchesAnyOtherConstructor() {
        assertThat(ONLY_RESULT_ENTRY_CONSTRUCTS_THE_EVENT
                        .evaluate(new ClassFileImporter().importClasses(RoguePublisher.class))
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains(RoguePublisher.class.getName()));
    }

    private static DescribedPredicate<JavaClass> named(Set<String> names) {
        return DescribedPredicate.describe("named one of " + names, javaClass -> names.contains(javaClass.getName()));
    }

    /** Test-only: what the seed must never do. Never instantiated. */
    static final class RoguePublisher {

        Object event() {
            return new ResistancePhenotypesRecorded(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    List.of("CRE"),
                    Instant.EPOCH);
        }
    }
}
