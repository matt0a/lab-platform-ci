package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Fails a test class whose run made a servlet container create a session (main-application plan M3.11, section 5a (c)):
 * compares {@link ServletSessionSentinel#created()} before and after the class. Only a real container calls the
 * sentinel (MockMvc's mock sessions do not), so it guards the classes that start a server; the MockMvc checks are
 * {@link NoServletSessionMockMvc}'s. Assumes the classes of one JVM run one after another (Failsafe's default here).
 */
public final class NoServletSessionExtension implements BeforeAllCallback, AfterAllCallback {

    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(NoServletSessionExtension.class);

    private static final String BEFORE = "sessionsCreatedBefore";

    @Override
    public void beforeAll(ExtensionContext context) {
        context.getStore(NAMESPACE).put(BEFORE, ServletSessionSentinel.created());
    }

    @Override
    public void afterAll(ExtensionContext context) {
        Long before = context.getStore(NAMESPACE).get(BEFORE, Long.class);
        long created = ServletSessionSentinel.created() - (before == null ? 0 : before);
        if (created != 0) {
            throw new AssertionError(context.getRequiredTestClass().getSimpleName() + " created " + created
                    + " servlet session(s); the application must create none");
        }
    }
}
