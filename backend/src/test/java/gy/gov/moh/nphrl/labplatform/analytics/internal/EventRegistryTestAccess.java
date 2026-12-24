package gy.gov.moh.nphrl.labplatform.analytics.internal;

import org.springframework.context.ApplicationContext;

/** What tests of other modules need from the package-private event registry recovery. */
public final class EventRegistryTestAccess {

    private EventRegistryTestAccess() {}

    /** One run of the production recovery job (resubmits incomplete publications older than two minutes). */
    public static void recover(ApplicationContext application) {
        application.getBean(EventRegistryMaintenance.class).recover();
    }
}
