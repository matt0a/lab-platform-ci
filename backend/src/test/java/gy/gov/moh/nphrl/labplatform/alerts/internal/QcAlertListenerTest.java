package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * The QC alert listener without Spring (plan S3.3, §2.2): the order async dispatch, department task scope, handler; the
 * scope's exact contents; the scope cleared after a handler exception; BACKFILL ignored. From plan M2.10 nothing is
 * sent here or in the handler: the handler only enqueues one job per email (shown with the queue in
 * {@code AlertEmailEnqueueIT}, which also shows that one failing send does not stop the others).
 */
class QcAlertListenerTest {

    private static final UUID DEPARTMENT = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final UUID OTHER = UUID.fromString("01900000-0000-7000-8000-000000000102");

    @AfterEach
    void noScopeLeft() {
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void theListenerIsAsyncAfterCommitWithoutATransactionAndTheHandlerRequiresANewOne() throws Exception {
        Method on = QcAlertListener.class.getMethod("on", QcRunRejectRulesAdded.class);
        assertThat(on.isAnnotationPresent(Async.class)).isTrue();
        assertThat(on.isAnnotationPresent(TransactionalEventListener.class)).isTrue();
        assertThat(on.isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(QcAlertListener.class.isAnnotationPresent(Transactional.class))
                .isFalse();

        Method raise = QcAlertHandler.class.getMethod("raise", QcRunRejectRulesAdded.class);
        assertThat(raise.getAnnotation(Transactional.class).propagation())
                .isEqualTo(org.springframework.transaction.annotation.Propagation.REQUIRES_NEW);
    }

    @Test
    void theHandlerRunsInTheEventDepartmentsTaskScopeWithAlertAndQcReadOnly() {
        List<AccessContext> seen = new ArrayList<>();
        QcAlertListener listener = new QcAlertListener(handler(event -> {
            seen.add(AccessContextHolder.require());
            return List.of();
        }));

        listener.on(event(QcEventOrigin.ENTRY));

        assertThat(seen).singleElement().satisfies(access -> {
            assertThat(access.scope())
                    .isEqualTo(new ExecutionScope.DepartmentTaskScope(DEPARTMENT, QcAlertListener.SCOPE_REASON));
            assertThat(access.permissionsIn(DEPARTMENT))
                    .containsExactlyInAnyOrderElementsOf(EnumSet.of(Permission.ALERT_READ, Permission.QC_READ));
            assertThat(access.canSeeDepartment(OTHER)).isFalse();
            assertThat(access.allDepartments()).isFalse();
            assertThat(access.userId()).isEmpty();
        });
    }

    @Test
    void theScopeIsClearedAfterAHandlerException() {
        QcAlertListener listener = new QcAlertListener(handler(event -> {
            throw new IllegalStateException("handler failure (test only)");
        }));

        assertThatThrownBy(() -> listener.on(event(QcEventOrigin.ENTRY)))
                .as("the exception reaches the registry, so the publication stays incomplete")
                .isInstanceOf(IllegalStateException.class);
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void backfillFindingsNeverReachTheHandler() {
        List<QcRunRejectRulesAdded> handled = new ArrayList<>();
        QcAlertListener listener = new QcAlertListener(handler(event -> {
            handled.add(event);
            return List.of();
        }));

        listener.on(event(QcEventOrigin.BACKFILL));

        assertThat(handled).isEmpty();
    }

    /**
     * Replaces {@code emailsAreSentAfterTheHandlerReturnedOutsideTheScopeAndAFailureDoesNotStopTheOthers} (plan M2.10).
     * Nothing is sent inside the handler's scope, or anywhere in the listener: neither class can reach the email port
     * (no field and no constructor parameter of that type), the handler holds the job queue instead, and the listener
     * returns normally with the handler's emails without handing any of them on. That one failing send does not stop
     * the others is shown where the sends now happen, in {@code AlertEmailEnqueueIT} (each email is its own job).
     */
    @Test
    void nothingIsSentByTheListenerOrInTheHandlersScopeTheHandlerOnlyEnqueues() {
        for (Class<?> type : List.of(QcAlertListener.class, QcAlertHandler.class)) {
            assertThat(fieldTypes(type)).as("%s fields", type.getSimpleName()).doesNotContain(EmailSender.class);
            assertThat(constructorParameterTypes(type))
                    .as("%s constructor parameters", type.getSimpleName())
                    .doesNotContain(EmailSender.class);
        }
        assertThat(fieldTypes(QcAlertHandler.class)).as("the handler enqueues").contains(JobQueue.class);

        List<Boolean> scopeWhileRaising = new ArrayList<>();
        QcAlertListener listener = new QcAlertListener(handler(event -> {
            scopeWhileRaising.add(AccessContextHolder.current().isPresent());
            return List.of(email(), email());
        }));

        listener.on(event(QcEventOrigin.ENTRY));

        assertThat(scopeWhileRaising).containsExactly(true);
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    // ---- helpers ----

    private static QcRunRejectRulesAdded event(QcEventOrigin origin) {
        return new QcRunRejectRulesAdded(UUID.randomUUID(), DEPARTMENT, UUID.randomUUID(), List.of("1-3s"), origin);
    }

    private static AlertEmail email() {
        return new AlertEmail(UUID.randomUUID(), "Lab head", "QC run rejected: Glucose (1-3s)", "body");
    }

    private static QcAlertHandler handler(Function<QcRunRejectRulesAdded, List<AlertEmail>> body) {
        return new QcAlertHandler(null, null, null, null, null, null) {
            @Override
            public List<AlertEmail> raise(QcRunRejectRulesAdded event) {
                return body.apply(event);
            }
        };
    }

    private static List<Class<?>> fieldTypes(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields())
                .<Class<?>>map(Field::getType)
                .toList();
    }

    private static List<Class<?>> constructorParameterTypes(Class<?> type) {
        return Arrays.stream(type.getDeclaredConstructors())
                .map(Constructor::getParameterTypes)
                .flatMap(Arrays::stream)
                .toList();
    }
}
