package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponseException;

/**
 * Pins the exception types of {@link SampleService#findByAccessionNo}'s refusals as they are on this branch
 * (main-application plan, section 5d, step M4.6; unit M4-C1b's code review, round 1, suggestion 10).
 * {@code SampleController.lookupSample} records a refusal only for an {@link AccessDeniedException} or an
 * {@link ErrorResponseException} with status 404, so a refusal of another type would be answered with no row.
 *
 * <p><b>Merge condition with unit M3-U2</b> (the evidence of M4.6, section 4): whichever unit merges second sees this
 * test red when a refusal's type changes. The merged code must make every refusal (unknown number, malformed number,
 * department not visible, visible but not readable) the same {@code sampleNotFound()} 404 with an identical body, one
 * identical {@code found:false} row and an identical 503 under a failing audit; this test then changes to say so.
 */
class SampleLookupRefusalTypesIT extends SamplesAndResultsApiSupport {

    @Autowired
    private SampleService service;

    @Test
    void eachRefusalOfTheLookupHasTheTypeTheControllerRecords() throws Exception {
        String reader =
                testUser("refusal.types", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of(QC_READER_ROLE)));
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        String microAccession = microAccession("micro.entry");

        Throwable unknown;
        Throwable malformed;
        Throwable notVisible;
        Throwable notReadable;
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(reader))) {
            unknown = catchThrowable(() -> service.findByAccessionNo("NPHRL-970103-0001"));
            malformed = catchThrowable(() -> service.findByAccessionNo("not-a-number"));
            notVisible = catchThrowable(() -> service.findByAccessionNo(microAccession));
            notReadable = catchThrowable(() -> service.findByAccessionNo(haemAccession));
        }

        for (Throwable notFound : List.of(unknown, malformed, notVisible)) {
            assertThat(notFound).isExactlyInstanceOf(ErrorResponseException.class);
            assertThat(((ErrorResponseException) notFound).getStatusCode().value())
                    .isEqualTo(404);
        }
        assertThat(notReadable).isExactlyInstanceOf(AccessDeniedException.class);
    }
}
