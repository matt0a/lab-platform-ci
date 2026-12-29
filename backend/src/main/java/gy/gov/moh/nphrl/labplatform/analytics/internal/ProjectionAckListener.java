package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Records a saved result as pending confirmation (plan S2.4b). Synchronous, inside the transaction that saves the
 * result and in the saver's scope: the pending row commits or rolls back with the result, so
 * {@code GET /api/v1/projections/{eventId}} knows an event id exactly when its result exists. Not transactional itself
 * (scoped-module listener rule): the write joins the saver's transaction ({@code MANDATORY}).
 */
@Component
class ProjectionAckListener {

    private final ProjectionStatusService projections;

    ProjectionAckListener(ProjectionStatusService projections) {
        this.projections = projections;
    }

    @EventListener
    void on(ResultRecorded event) {
        projections.registerPending(event.eventId(), event.departmentId());
    }
}
