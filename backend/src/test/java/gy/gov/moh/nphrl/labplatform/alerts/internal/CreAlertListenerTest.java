package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * The CRE alert listener without Spring (plan S3b.11, acceptance row 8; the pattern of {@code QcAlertListenerTest}):
 * async after commit without a transaction, a {@code REQUIRES_NEW} handler; the scope's exact contents
 * ({@code ALERT_READ} and {@code RESULT_READ} in the event's department only); the scope cleared after a handler
 * exception; an event without CRE returns before any scope. From plan M2.10 nothing is sent here or in the handler: the
 * handler only enqueues one job per email ({@code AlertEmailEnqueueIT}).
 */
class CreAlertListenerTest {

    private static final UUID MICRO = UUID.fromString("01900000-0000-7000-8000-000000000103");
    private static final UUID OTHER = UUID.fromString("01900000-0000-7000-8000-000000000101");

    @AfterEach
    void noScopeLeft() {
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void theListenerIsAsyncAfterCommitWithoutATransactionAndTheHandlerRequiresANewOne() throws Exception {
        Method on = CreAlertListener.class.getMethod("on", ResistancePhenotypesRecorded.class);
        assertThat(on.isAnnotationPresent(Async.class)).isTrue();
        assertThat(on.isAnnotationPresent(TransactionalEventListener.class)).isTrue();
        assertThat(on.isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(CreAlertListener.class.isAnnotationPresent(Transactional.class))
                .isFalse();

        Method raise = CreAlertHandler.class.getMethod("raise", ResistancePhenotypesRecorded.class);
        assertThat(raise.getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    void theHandlerRunsInTheEventDepartmentsTaskScopeWithAlertAndResultReadOnly() {
        List<AccessContext> seen = new ArrayList<>();
        CreAlertListener listener = new CreAlertListener(handler(event -> {
            seen.add(AccessContextHolder.require());
            return List.of();
        }));

        listener.on(event("CRE"));

        assertThat(seen).singleElement().satisfies(access -> {
            assertThat(access.scope())
                    .isEqualTo(new ExecutionScope.DepartmentTaskScope(MICRO, CreAlertListener.SCOPE_REASON));
            assertThat(access.permissionsIn(MICRO))
                    .containsExactlyInAnyOrderElementsOf(EnumSet.of(Permission.ALERT_READ, Permission.RESULT_READ));
            assertThat(access.canSeeDepartment(OTHER)).isFalse();
            assertThat(access.allDepartments()).isFalse();
            assertThat(access.userId()).isEmpty();
        });
    }

    @Test
    void theScopeIsClearedAfterAHandlerException() {
        CreAlertListener listener = new CreAlertListener(handler(event -> {
            throw new IllegalStateException("handler failure (test only)");
        }));

        assertThatThrownBy(() -> listener.on(event("CRE")))
                .as("the exception reaches the registry, so the publication stays incomplete")
                .isInstanceOf(IllegalStateException.class);
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void anEventWithoutCreReturnsBeforeAnyScope() {
        List<ResistancePhenotypesRecorded> handled = new ArrayList<>();
        CreAlertListener listener = new CreAlertListener(handler(event -> {
            handled.add(event);
            return List.of();
        }));

        for (List<String> phenotypes : List.of(
                List.of("ESBL"), List.of("MRSA"), List.of("MBL"), List.of("VRE", "ICR"), List.of("ESBL", "MBL"))) {
            listener.on(event(phenotypes.toArray(String[]::new)));
            assertThat(AccessContextHolder.current()).isEmpty();
        }

        assertThat(handled).isEmpty();
    }

    @Test
    void creWithOtherPhenotypesReachesTheHandlerOnce() {
        List<ResistancePhenotypesRecorded> handled = new ArrayList<>();
        CreAlertListener listener = new CreAlertListener(handler(event -> {
            handled.add(event);
            return List.of();
        }));

        listener.on(event("ESBL", "CRE"));

        assertThat(handled)
                .singleElement()
                .satisfies(event -> assertThat(event.phenotypes()).containsExactly("CRE", "ESBL"));
    }

    /**
     * Replaces {@code emailsAreSentAfterTheHandlerReturnedOutsideTheScopeAndAFailureDoesNotStopTheOthers} (plan M2.10),
     * as in {@code QcAlertListenerTest}: neither the listener nor the handler can reach the email port, the handler
     * holds the job queue, and the listener returns normally without handing the handler's emails on. One failing send
     * not stopping the others is shown in {@code AlertEmailEnqueueIT}.
     */
    @Test
    void nothingIsSentByTheListenerOrInTheHandlersScopeTheHandlerOnlyEnqueues() {
        for (Class<?> type : List.of(CreAlertListener.class, CreAlertHandler.class)) {
            assertThat(fieldTypes(type)).as("%s fields", type.getSimpleName()).doesNotContain(EmailSender.class);
            assertThat(constructorParameterTypes(type))
                    .as("%s constructor parameters", type.getSimpleName())
                    .doesNotContain(EmailSender.class);
        }
        assertThat(fieldTypes(CreAlertHandler.class)).as("the handler enqueues").contains(JobQueue.class);

        List<Boolean> scopeWhileRaising = new ArrayList<>();
        CreAlertListener listener = new CreAlertListener(handler(event -> {
            scopeWhileRaising.add(AccessContextHolder.current().isPresent());
            return List.of(email(), email());
        }));

        listener.on(event("CRE"));

        assertThat(scopeWhileRaising).containsExactly(true);
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    // ---- helpers ----

    private static ResistancePhenotypesRecorded event(String... phenotypes) {
        return new ResistancePhenotypesRecorded(
                UUID.randomUUID(),
                UUID.randomUUID(),
                MICRO,
                UUID.randomUUID(),
                List.of(phenotypes),
                Instant.parse("2026-11-22T14:15:00Z"));
    }

    private static AlertEmail email() {
        return new AlertEmail(
                UUID.randomUUID(), "Lab head", AlertMessages.creEmailSubject("Microbiology"), "body (test only)");
    }

    private static CreAlertHandler handler(Function<ResistancePhenotypesRecorded, List<AlertEmail>> body) {
        return new CreAlertHandler(null, null, null, null, null) {
            @Override
            public List<AlertEmail> raise(ResistancePhenotypesRecorded event) {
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
