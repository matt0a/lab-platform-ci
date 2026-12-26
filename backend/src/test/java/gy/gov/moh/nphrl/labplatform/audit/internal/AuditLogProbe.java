package gy.gov.moh.nphrl.labplatform.audit.internal;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * A way into {@link AuditLog} for {@code AuditActorRuleTest} (main-application plan M4.5), which must live in the root
 * package beside {@code PublishedEventsArchitectureTest}: a public class in the test sources, in the audit module's
 * package so it can reach the package-private listener class and its {@link AuditLog#insertAudited} (as
 * {@code seed.internal.ClassBResetCall} does for the seed). It builds an {@link AuditLog} on the {@link JdbcClient} it is
 * given, never a Spring bean.
 */
public final class AuditLogProbe {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AuditLogProbe() {}

    /** The event types {@link AuditLog} listens to with an {@code @EventListener} method of one parameter. */
    public static List<Class<?>> listenedTypes() {
        return listeners().stream().map(method -> method.getParameterTypes()[0]).toList();
    }

    /**
     * Calls {@link AuditLog}'s listener method for exactly the event's class, as Spring would, on a new {@link AuditLog}
     * over {@code jdbc}; a refusal is thrown as it is.
     *
     * @throws AssertionError if no listener method takes that class
     */
    public static void deliver(JdbcClient jdbc, Object event) {
        Method listener = listeners().stream()
                .filter(method -> method.getParameterTypes()[0] == event.getClass())
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "AuditLog has no listener for " + event.getClass().getName()));
        invoke(listener, new AuditLog(jdbc, JSON), event);
    }

    /**
     * Writes {@code event} through the actor rule's one shared place, {@link AuditLog#insertAudited}, with a fixed
     * action, entity type and an empty {@code diff}: how an event type that has no listener of its own (a test-only one)
     * reaches the rule.
     */
    public static void record(JdbcClient jdbc, AuditedEvent event) {
        new AuditLog(jdbc, JSON)
                .insertAudited(
                        event,
                        UUID.randomUUID(),
                        Instant.EPOCH,
                        AuditAction.EXPORT_CREATED,
                        "PLANTED",
                        null,
                        null,
                        JSON.createObjectNode());
    }

    private static List<Method> listeners() {
        return Arrays.stream(AuditLog.class.getDeclaredMethods())
                .filter(method -> AnnotatedElementUtils.hasAnnotation(method, EventListener.class))
                .filter(method -> method.getParameterCount() == 1)
                .toList();
    }

    private static void invoke(Method listener, AuditLog log, Object event) {
        try {
            listener.invoke(log, event);
        } catch (InvocationTargetException thrown) {
            if (thrown.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (thrown.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(thrown.getCause());
        } catch (IllegalAccessException unusable) {
            throw new AssertionError("AuditLog's listener " + listener.getName(), unusable);
        }
    }
}
