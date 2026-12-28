package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.config.ResultForms.AttributeError;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The seed tests' failure message for stored results that fail the result form validator names counts, rules and
 * schema paths, never a submitted member name (plan M1.8). Every planted name is artificial.
 */
class InvalidStoredAttributesTest {

    /** A submitted member name, as the validator's pointer would carry it for an additionalProperties error. */
    private static final String PLANTED_MEMBER = "Zzplantedmember-P-7F3K9Q";

    private static final List<AttributeError> ERRORS = List.of(
            new AttributeError("/value", "required", ""),
            new AttributeError("/" + PLANTED_MEMBER, "additionalProperties", ""),
            new AttributeError("/isolates/0/" + PLANTED_MEMBER, "additionalProperties", "/isolates/0"),
            new AttributeError("/value", "maximum", "/value"),
            new AttributeError("/isolates/0/organism", "false", "/isolates/0/organism"));

    @Test
    void anInvalidResultIsDescribedByRulesAndSchemaPathsOnly() {
        String described = InvalidStoredAttributes.describe("culture", ERRORS);

        assertThat(described)
                .isEqualTo("culture: required at /value, additionalProperties at (the attributes object),"
                        + " additionalProperties at /isolates/0, maximum at /value, false at /isolates/0/organism")
                .doesNotContain(PLANTED_MEMBER, "Zz", "P-7F3K9Q");
    }

    /**
     * Privacy note N6: the path is printed only if it is a plain schema path (as {@code ResultService.fieldError}
     * checks), so a member name carried by any other keyword's pointer, or by a location, is not printed either.
     */
    @Test
    void aPathThatIsNotAPlainSchemaPathIsPrintedAsTheAttributesObject() {
        List<AttributeError> errors = List.of(
                new AttributeError("/" + PLANTED_MEMBER, "type", "/" + PLANTED_MEMBER),
                new AttributeError("/isolates/0/" + PLANTED_MEMBER + "/x", "minimum", "/isolates/0"),
                new AttributeError("/value", "additionalProperties", "/" + PLANTED_MEMBER),
                new AttributeError("/value", "enum", "/value"));

        String described = InvalidStoredAttributes.describe("culture", errors);

        assertThat(described)
                .isEqualTo("culture: type at (the attributes object), minimum at (the attributes object),"
                        + " additionalProperties at (the attributes object), enum at /value")
                .doesNotContain(PLANTED_MEMBER, "Zz", "P-7F3K9Q");
    }

    /** The copied pattern stays the production twin's, so the two cannot drift apart unnoticed. */
    @Test
    void thePlainPointerPatternIsResultServicesOwn() throws ReflectiveOperationException {
        Field production = Class.forName("gy.gov.moh.nphrl.labplatform.results.internal.ResultService")
                .getDeclaredField("PLAIN_POINTER");
        production.setAccessible(true);

        assertThat(InvalidStoredAttributes.PLAIN_POINTER.pattern())
                .isEqualTo(((Pattern) production.get(null)).pattern());
    }

    @Test
    void theFailureNamesCountsAndDescriptionsButNoMemberName() {
        List<String> invalid = List.of(
                InvalidStoredAttributes.describe("culture", ERRORS),
                InvalidStoredAttributes.describe("creatinine", List.of(ERRORS.get(1))));

        Throwable failure = catchThrowable(() -> InvalidStoredAttributes.assertNoneInvalid(10, invalid));

        assertThat(failure).isInstanceOf(AssertionError.class);
        assertThat(failure.getMessage())
                .isEqualTo(InvalidStoredAttributes.message(10, invalid))
                .startsWith("2 of 10 stored results fail the result form validator (stored values and member names"
                        + " are not printed).")
                .contains(
                        "invalid result 1: culture: required at /value",
                        "invalid result 2: creatinine: additionalProperties at (the attributes object)")
                .doesNotContain(PLANTED_MEMBER, "Zz", "P-7F3K9Q");
        assertThat(String.valueOf(failure)).doesNotContain(PLANTED_MEMBER, "Zz", "P-7F3K9Q");
    }

    /** The assertion fails exactly when the seed test found an invalid result. */
    @Test
    void noInvalidResultPasses() {
        assertThatCode(() -> InvalidStoredAttributes.assertNoneInvalid(10, List.of()))
                .doesNotThrowAnyException();
        assertThat(catchThrowable(() -> InvalidStoredAttributes.assertNoneInvalid(
                        1, List.of(InvalidStoredAttributes.describe("culture", List.of(ERRORS.get(3)))))))
                .isInstanceOf(AssertionError.class);
    }

    /** Past {@link InvalidStoredAttributes#LISTED} invalid results the rest are counted. */
    @Test
    void manyInvalidResultsAreCountedNotListed() {
        List<String> invalid = new ArrayList<>();
        for (int i = 0; i < InvalidStoredAttributes.LISTED + 3; i++) {
            invalid.add(InvalidStoredAttributes.describe("culture", ERRORS));
        }

        String message = catchThrowable(() -> InvalidStoredAttributes.assertNoneInvalid(100, invalid))
                .getMessage();

        assertThat(message)
                .startsWith("53 of 100 stored results")
                .contains("invalid result 50: culture")
                .doesNotContain("invalid result 51")
                .endsWith("and 3 more invalid results")
                .doesNotContain(PLANTED_MEMBER, "Zz", "P-7F3K9Q");
    }
}
