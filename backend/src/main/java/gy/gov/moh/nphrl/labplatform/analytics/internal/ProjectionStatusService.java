package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The per-save confirmation (plan S2.4b): a saved result is {@code PENDING} until the rollup handler has committed the
 * recompute that includes it, then {@code DONE}. The department's {@code rollup_version} plays no part here: another
 * key's recompute advances it without saying anything about this save.
 */
@Service
class ProjectionStatusService {

    static final String NOT_FOUND = "Save not found.";

    private final RollupJdbc jdbc;

    ProjectionStatusService(RollupJdbc jdbc) {
        this.jdbc = jdbc;
    }

    /** Records the event as pending, in the transaction that saves its result. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void registerPending(UUID eventId, UUID departmentId) {
        jdbc.registerProjection(eventId, departmentId);
    }

    /**
     * The status of one save.
     *
     * @throws org.springframework.web.ErrorResponseException 404, the same answer for an unknown or malformed id, an
     *     event of a department the caller cannot see, and one where the caller lacks {@code RESULT_READ}
     */
    @Transactional(readOnly = true)
    public ProjectionStatusResponse status(String eventId) {
        AccessContext access = AccessContextHolder.require();
        UUID id = parseId(eventId).orElseThrow(() -> Problems.notFound(NOT_FOUND));
        RollupJdbc.Projection projection = jdbc.findProjection(id)
                .filter(found -> access.hasPermission(found.departmentId(), Permission.RESULT_READ))
                .orElseThrow(() -> Problems.notFound(NOT_FOUND));
        return new ProjectionStatusResponse(
                id, projection.completed() ? ProjectionStatusResponse.DONE : ProjectionStatusResponse.PENDING);
    }

    private static Optional<UUID> parseId(String id) {
        if (id == null || id.length() != 36) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(id));
        } catch (IllegalArgumentException notAUuid) {
            return Optional.empty();
        }
    }
}
