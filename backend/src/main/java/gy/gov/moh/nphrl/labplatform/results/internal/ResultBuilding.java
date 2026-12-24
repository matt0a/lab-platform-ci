package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup.SampleRef;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The rules a result is built by, shared by typed entry ({@link ResultService}) and a file's load (main-application plan
 * S5.8, used by {@link ImportedResultsService} to classify a file's rows and, since S5.9b, to build the rows an accept
 * inserts): the test (configured in the department, not retired), the sample (within the department), the form version
 * (the test's current one), the value columns (the configured value and interpretation fields, at least one present)
 * and the flags (from the version's ranges and the patient's sex). Extracted from {@code ResultService.enterOnce}
 * without a change of behaviour: the same checks, in the same order, with the same answers.
 *
 * <p>Nothing here concerns who enters a result: that stays with the caller (typed entry's actor; for a load, the
 * accepting person from {@code ImportBatchContext.actorId}, and the person who loaded the file on the manifest, D272).
 */
@Component
class ResultBuilding {

    private final ResultForms forms;
    private final SampleLookup samples;

    ResultBuilding(ResultForms forms, SampleLookup samples) {
        this.forms = forms;
        this.samples = samples;
    }

    /**
     * The test rule: the department's configured test {@code testCode} with its current form.
     *
     * @throws org.springframework.web.ErrorResponseException 404 for a test the department does not have (the same
     *     for another department's test code as for an unknown one); 409 for a retired test
     */
    ResultForm offeredForm(UUID departmentId, String testCode) {
        ResultForm form = forms.currentForm(departmentId, testCode)
                .orElseThrow(() -> Problems.notFound(ResultService.TEST_NOT_FOUND));
        if (form.retired()) {
            throw Problems.retiredTest();
        }
        return form;
    }

    /**
     * The sample rule: the department's sample with this accession number.
     *
     * @throws org.springframework.web.ErrorResponseException 404, the same for another department's sample as for an
     *     unknown number
     */
    SampleRef sample(UUID departmentId, String accessionNo) {
        return samples.findInDepartment(departmentId, accessionNo)
                .orElseThrow(() -> Problems.notFound(ResultService.SAMPLE_NOT_FOUND));
    }

    /**
     * The form rule: {@code version} must be the test's current one.
     *
     * @throws org.springframework.web.ErrorResponseException 409 for an older stored version (stale form, reload); 400
     *     for a version the test never had
     */
    void requireCurrentVersion(UUID departmentId, ResultForm form, int version) {
        if (version != form.version()) {
            if (forms.hasVersion(departmentId, form.testDefinitionId(), version)) {
                throw Problems.conflict(ResultService.STALE_TITLE, ResultService.STALE_DETAIL);
            }
            throw Problems.invalid("formSchemaVersion", "is not a version of this test's form");
        }
    }

    /**
     * The value-column and flag rules: the configured value field copied as a number, the interpretation field as text
     * (at least one present), and the flag from the version's ranges and the patient's sex ({@link ResultFlag#of}).
     *
     * @param attributes already validated against {@code form}
     * @throws org.springframework.web.ErrorResponseException 400 when neither the value nor the interpretation is there
     */
    ResultValue value(ResultForm form, JsonNode attributes, String patientSex) {
        BigDecimal numeric = form.valueField() == null
                ? null
                : attributes
                        .optional(form.valueField())
                        .filter(JsonNode::isNumber)
                        .map(JsonNode::decimalValue)
                        .orElse(null);
        String interpretation = form.interpretationField() == null
                ? null
                : attributes
                        .optional(form.interpretationField())
                        .filter(JsonNode::isString)
                        .map(JsonNode::stringValue)
                        .orElse(null);
        if (numeric == null && interpretation == null) {
            throw Problems.invalid("attributes", "must contain the result");
        }
        Set<ResultFlag> flags =
                ResultFlag.of(numeric, form.ranges(), patientSex).map(Set::of).orElse(Set.of());
        return new ResultValue(numeric, null, interpretation, flags);
    }
}
