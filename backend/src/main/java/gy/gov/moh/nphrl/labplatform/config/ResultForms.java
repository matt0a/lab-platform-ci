package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The configured tests and their result forms, as result entry and the results list need them (plan §2.3, §2.7,
 * step S1.8). Part of the config module's public API.
 *
 * <p>Call only inside the caller's transaction, after the caller has established that its scope may use the
 * department (the reads are department-filtered, and the configuration cache is filled only after that check).
 * Tests are resolved by department and code, and form versions by test and version: never by an id from a client.
 */
public interface ResultForms {

    /**
     * The test {@code testCode} as configured for the department, with its current form version; empty when the
     * department has no such configured test (unknown, or another department's). A retired test (S2.15) is answered
     * too, with {@link ResultForm#retired()} true, for historical lookups such as a results filter: a caller entering
     * new data must refuse it.
     */
    Optional<ResultForm> currentForm(UUID departmentId, String testCode);

    /** True if {@code version} is a stored version of the test's form (the current one or an older one). */
    boolean hasVersion(UUID departmentId, UUID testDefinitionId, int version);

    /**
     * Validates result attributes against {@code form} with the strict draft 2020-12 dialect of the config module.
     *
     * @return every error, sorted; empty when valid
     */
    List<AttributeError> validate(ResultForm form, JsonNode attributes);

    /**
     * The importable projection of {@code form}'s version (main-application plan 5c (b), S5.4): the properties a row of a
     * file may carry, and whether the form is importable at all. Same calling rules as {@link #validate}.
     */
    ImportProjection importProjection(ResultForm form);

    /**
     * Code, name and unit of every test of the department (configured or not, retired or not: stored results keep their
     * labels), and each form schema's version.
     */
    TestLabels labels(UUID departmentId);

    /**
     * A configured test with its current result form.
     *
     * @param numeric true for a {@code numeric} test (a measured value), false for {@code qualitative}
     * @param unit display unit of a numeric test; null for qualitative tests
     * @param displayDecimals display precision of a numeric test; null for qualitative tests
     * @param formSchemaId the current form version's id
     * @param version the current form version
     * @param valueField form field copied to {@code result.value_numeric}; null if none
     * @param interpretationField form field copied to {@code result.interpretation}; null if none
     * @param isolatesField form field (a repeatable group of isolates) copied to {@code result_isolate} rows (S3b.4);
     *     null if none
     * @param ranges reference and critical ranges of {@code valueField} in the current version
     * @param plausibleRange the {@code minimum} and {@code maximum} of {@code valueField} in the current version, both
     *     included (S2.16: QC entry refuses a reading outside it); null when there is no value field or it lacks either
     * @param retired true for a retired test (S2.15): kept for its stored results, never entered on again
     */
    record ResultForm(
            UUID testDefinitionId,
            String testCode,
            String testName,
            boolean numeric,
            String unit,
            Integer displayDecimals,
            UUID formSchemaId,
            int version,
            String valueField,
            String interpretationField,
            String isolatesField,
            NumericRanges ranges,
            NumericRanges.Range plausibleRange,
            boolean retired) {}

    /**
     * One schema error, normalised as in {@code config-fixtures/README.md}.
     *
     * @param pointer JSON Pointer of the field (for {@code required} and {@code additionalProperties}, of the named
     *     property); empty for the attributes object itself
     * @param keyword the JSON Schema keyword that failed, e.g. {@code required}, {@code maximum}, {@code false}
     * @param location JSON Pointer of the value the error is about: for {@code required} and
     *     {@code additionalProperties} the object holding the property (so it never contains a submitted member
     *     name), otherwise equal to {@code pointer}
     */
    record AttributeError(String pointer, String keyword, String location) {}

    /**
     * Labels for result lists.
     *
     * @param tests test definition id to its label
     * @param formVersions form schema id to its version number
     */
    record TestLabels(Map<UUID, TestLabel> tests, Map<UUID, Integer> formVersions) {

        public TestLabels {
            tests = Map.copyOf(tests);
            formVersions = Map.copyOf(formVersions);
        }
    }

    /**
     * A test's code, display name, unit and display precision (both null for qualitative tests).
     *
     * @param displayDecimals display precision of a numeric test's value (S3.6 polish: the Excel export's value cells
     *     show it); null for qualitative tests
     * @param retired true for a test retired in its department file (S2.15): kept for its stored results, not offered
     *     for new results or QC runs
     */
    record TestLabel(
            String code, String name, boolean numeric, String unit, Integer displayDecimals, boolean retired) {}
}
