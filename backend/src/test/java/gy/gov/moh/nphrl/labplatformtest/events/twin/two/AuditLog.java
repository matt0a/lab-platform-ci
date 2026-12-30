package gy.gov.moh.nphrl.labplatformtest.events.twin.two;

import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import org.springframework.context.event.EventListener;

/** The twin of {@code twin.one.AuditLog}: the same simple name and signature, another package. Not a bean. */
public class AuditLog {

    @EventListener
    void on(ExportGenerated event) {}
}
