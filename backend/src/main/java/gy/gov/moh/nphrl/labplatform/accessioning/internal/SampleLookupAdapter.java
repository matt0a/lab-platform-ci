package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The accessioning module's {@link SampleLookup}, over the department-filtered sample repository, and for the bulk
 * lookup of a file's samples (S5.7) over one native statement of {@link AccessioningSql}.
 */
@Service
class SampleLookupAdapter implements SampleLookup {

    private final SampleRepository samples;
    private final AccessioningSql sql;

    SampleLookupAdapter(SampleRepository samples, AccessioningSql sql) {
        this.samples = samples;
        this.sql = sql;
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

    /**
     * One native statement through {@link AccessioningSql#samplesInDepartment} (an array parameter needs native SQL,
     * which the department filter does not cover): both department predicates are written out, the department asked
     * for and the caller's allowed set ({@code AccessContext.departmentIds()}, or the department itself for a system
     * scope, the only one that can see every department since the sealed tier, main-application plan M3.6; a user,
     * the Director included, never). Malformed numbers are dropped before the statement.
     */
    @Override
    @Transactional(readOnly = true)
    public Map<String, SampleRef> findAllInDepartment(UUID departmentId, Collection<String> accessionNumbers) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (accessionNumbers.size() > MAX_BULK_NUMBERS) {
            throw new IllegalArgumentException("too many accession numbers for one lookup");
        }
        AccessContext access = AccessContextHolder.require();
        if (!access.canSeeDepartment(departmentId)) {
            return Map.of();
        }
        String[] numbers = accessionNumbers.stream()
                .filter(AccessionNumbers::isWellFormed)
                .distinct()
                .toArray(String[]::new);
        if (numbers.length == 0) {
            return Map.of();
        }
        UUID[] allowed = access.allDepartments()
                ? new UUID[] {departmentId}
                : access.departmentIds().toArray(UUID[]::new);
        Map<String, SampleRef> found = new HashMap<>();
        for (SampleRef sample : sql.samplesInDepartment(departmentId, allowed, numbers)) {
            found.put(sample.accessionNo(), sample);
        }
        return found;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> accessionNumbers(Collection<UUID> sampleIds) {
        Map<UUID, String> numbers = new HashMap<>();
        samples.findAllById(sampleIds).forEach(sample -> numbers.put(sample.getId(), sample.getAccessionNo()));
        return numbers;
    }
}
