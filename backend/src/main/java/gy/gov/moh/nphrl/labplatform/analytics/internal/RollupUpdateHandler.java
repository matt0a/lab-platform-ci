package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Brings the rollups up to date for one saved result (plan §2.2, step S2.4b), in a transaction of its own that starts
 * inside the {@link RollupUpdateListener}'s department task scope, so the department filter is bound to the event's
 * department. The recompute runs after the result committed and under the key's lock, so it includes that result; the
 * confirmation commits with it. Replaying an event recomputes from the raw rows again and cannot double count.
 */
@Service
class RollupUpdateHandler {

    private final RollupService service;
    private final RollupJdbc jdbc;

    RollupUpdateHandler(RollupService service, RollupJdbc jdbc) {
        this.service = service;
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void apply(ResultRecorded event) {
        service.recompute(RollupKey.of(event.departmentId(), event.testDefinitionId(), event.receivedAt()));
        jdbc.completeProjection(event.eventId(), event.departmentId());
    }
}
