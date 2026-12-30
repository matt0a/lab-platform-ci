package gy.gov.moh.nphrl.labplatformtest.events.twin.one;

import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import org.springframework.context.event.EventListener;

/**
 * For {@code PublishedEventsArchitectureTest} (code review of M2-U7, round 2, finding 2): a listener with the same simple
 * name and signature as the application's {@code audit.internal.AuditLog#on(ExportGenerated)}, in another package. Its
 * twin is {@code twin.two.AuditLog}. Not a bean; read as a class by ArchUnit.
 */
public class AuditLog {

    @EventListener
    void on(ExportGenerated event) {}
}
