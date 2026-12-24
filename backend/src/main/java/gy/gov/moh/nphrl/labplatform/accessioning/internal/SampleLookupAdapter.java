package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The accessioning module's {@link SampleLookup}, over the department-filtered sample repository. */
@Service
class SampleLookupAdapter implements SampleLookup {

    private final SampleRepository samples;

    SampleLookupAdapter(SampleRepository samples) {
        this.samples = samples;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The {@code canSeeDepartment} test below is only the filter's own answer made explicit, not the caller's
     * permission check: see the interface.
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<SampleRef> findInDepartment(UUID departmentId, String accessionNo) {
        if (!AccessionNumbers.isWellFormed(accessionNo)
                || !AccessContextHolder.require().canSeeDepartment(departmentId)) {
            return Optional.empty();
        }
        return samples.findByDepartmentIdAndAccessionNo(departmentId, accessionNo)
                .map(sample -> new SampleRef(
                        sample.getId(),
                        sample.getDepartmentId(),
                        sample.getAccessionNo(),
                        sample.getReceivedAt(),
                        samples.findPatientOfSample(sample.getId())
                                .orElseThrow(() -> new IllegalStateException("A sample without its patient."))
                                .getSex()
                                .name()));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> accessionNumbers(Collection<UUID> sampleIds) {
        Map<UUID, String> numbers = new HashMap<>();
        samples.findAllById(sampleIds).forEach(sample -> numbers.put(sample.getId(), sample.getAccessionNo()));
        return numbers;
    }
}
