package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ResultSubjects;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link ResultSubjects} through {@link ResultRepository} (department filter; plan S3b.11). Results whose department
 * lacks {@code RESULT_READ} in the current scope are left out, also when the filter would let them through.
 */
@Service
class ResultSubjectsAdapter implements ResultSubjects {

    private final ResultRepository results;

    ResultSubjectsAdapter(ResultRepository results) {
        this.results = results;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, ResultSubject> describe(Collection<UUID> resultIds) {
        AccessContext access = AccessContextHolder.require();
        if (resultIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ResultSubject> subjects = new LinkedHashMap<>();
        results.findAllById(Set.copyOf(resultIds)).stream()
                .filter(result -> access.hasPermission(result.getDepartmentId(), Permission.RESULT_READ))
                .forEach(result -> subjects.put(
                        result.getId(),
                        new ResultSubject(
                                result.getId(),
                                result.getDepartmentId(),
                                result.getTestDefinitionId(),
                                result.getEnteredAt())));
        return subjects;
    }
}
