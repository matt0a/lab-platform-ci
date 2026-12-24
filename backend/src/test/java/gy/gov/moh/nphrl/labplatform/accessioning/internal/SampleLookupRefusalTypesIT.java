package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The lookup's refusals are one result, not exception types (register item 104; M4.6's evidence, section 8.2, and the
 * merge with unit M3-U2's rule that a record the caller may not read answers like an unknown one):
 * {@link SampleService#lookupByAccessionNo} returns an EMPTY result for every refusal it makes (an unknown number, one
 * of an impossible date, a malformed number, a sample of a department the caller cannot see, and one of a department the caller sees
 * but may not read results in), so {@code SampleController.lookupSample} records each the same way and answers each with
 * the same 404, without depending on what was thrown. This test was the tripwire of the merge (it pinned the exception
 * types before); it now pins the empty result. The coarse check's refusal (no {@code RESULT_READ} anywhere) is the
 * controller's, before the service, and stays a recorded 403 ({@code ReadAuditApiIT}).
 */
class SampleLookupRefusalTypesIT extends SamplesAndResultsApiSupport {

    @Autowired
    private SampleService service;

    @Test
    void eachRefusalOfTheLookupIsAnEmptyResultAndAReadableSampleIsFound() throws Exception {
        String reader =
                testUser("refusal.types", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of(QC_READER_ROLE)));
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        String microAccession = microAccession("micro.entry");
        String serologyAccession = newAccession(SEROLOGY_ENTRY, "serology");

        Optional<SampleResponse> unknown;
        Optional<SampleResponse> impossibleDate;
        Optional<SampleResponse> malformed;
        Optional<SampleResponse> notVisible;
        Optional<SampleResponse> notReadable;
        Optional<SampleResponse> readable;
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(reader))) {
            unknown = service.lookupByAccessionNo("NPHRL-970103-0001");
            impossibleDate = service.lookupByAccessionNo("NPHRL-261399-0001");
            // Only a direct call can send a malformed number: the request's own pattern refuses one first (400).
            malformed = service.lookupByAccessionNo("not-a-number");
            notVisible = service.lookupByAccessionNo(microAccession);
            notReadable = service.lookupByAccessionNo(haemAccession);
            readable = service.lookupByAccessionNo(serologyAccession);
        }

        assertThat(List.of(unknown, impossibleDate, malformed, notVisible, notReadable))
                .allSatisfy(refused -> assertThat(refused).isEmpty());
        assertThat(readable).map(SampleResponse::accessionNo).contains(serologyAccession);
    }
}
