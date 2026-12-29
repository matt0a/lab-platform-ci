package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationContext;

/**
 * Test helper (plan M2.9, Amendment 11, Change 4): what the application's {@link JobRunner} registered at startup, for
 * test classes outside this package ({@code JobHandlersIT}), which cannot name the package-private runner.
 */
public final class RegisteredJobHandlers {

    private RegisteredJobHandlers() {}

    /** {@code JobRunner.registeredPermissions()} of the runner in {@code context}: each kind to its set. */
    public static Map<String, Set<Permission>> permissions(ApplicationContext context) {
        return context.getBean(JobRunner.class).registeredPermissions();
    }
}
