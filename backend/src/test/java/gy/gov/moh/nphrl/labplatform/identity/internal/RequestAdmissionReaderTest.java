package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.RequestAdmission;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * The public read of a request's admission (main-application plan 5c, step S5.10p, Erratum 6's E177): the time since the
 * admission on the session's clock, never below zero; empty with no admitted session, and in a system scope opened while
 * one is recorded; the budget as bound. That the upload counts from it is {@code ImportAdmissionIT}'s. Synthetic ids and
 * test-only values.
 *
 * <p>Planted faults (E177): (2) {@code sinceAdmission()} answering zero turns
 * {@link #anAdmittedRequestAnswersTheTimeSinceItsAdmissionOnTheSessionsClock} red; (3) the user-scope check left out turns
 * {@link #aSystemScopeWhileASessionIsRecordedAnswersEmpty} red.
 */
class RequestAdmissionReaderTest {

    private static final Instant ADMITTED = Instant.parse("2026-12-25T12:00:00Z");
    private static final String BINDING = "binding-test-only-0000000000000000000000000";

    private final AdmittedSession admitted = new AdmittedSession(
            UUID.randomUUID(), UUID.randomUUID(), SessionMethod.LOCAL, BINDING, ADMITTED, ADMITTED, ADMITTED);

    @Test
    void anAdmittedRequestAnswersTheTimeSinceItsAdmissionOnTheSessionsClock() {
        try (AdmittedRequests.Open request = AdmittedRequests.open(admitted);
                AccessContextHolder.OpenScope scope = userScope()) {
            assertThat(readerAt(ADMITTED.plusSeconds(3)).sinceAdmission()).contains(Duration.ofSeconds(3));
        }
    }

    /** The session's clock is a wall clock: a step back since the admission is no time at all, never a negative one. */
    @Test
    void aClockBeforeTheAdmissionAnswersZero() {
        try (AdmittedRequests.Open request = AdmittedRequests.open(admitted);
                AccessContextHolder.OpenScope scope = userScope()) {
            assertThat(readerAt(ADMITTED.minusSeconds(3)).sinceAdmission()).contains(Duration.ZERO);
        }
    }

    /** A bearer token's request (compatibility C1) has a user scope and no admitted session; a bare thread has neither. */
    @Test
    void withNoAdmittedSessionTheAnswerIsEmpty() {
        RequestAdmission reader = readerAt(ADMITTED.plusSeconds(3));

        assertThat(reader.sinceAdmission()).as("no request").isEmpty();
        try (AccessContextHolder.OpenScope scope = userScope()) {
            assertThat(reader.sinceAdmission()).as("a user scope alone").isEmpty();
        }
    }

    /** The thread's admitted session stays recorded while a system scope is open on it; that work is not the request's. */
    @Test
    void aSystemScopeWhileASessionIsRecordedAnswersEmpty() {
        try (AdmittedRequests.Open request = AdmittedRequests.open(admitted);
                AccessContextHolder.OpenScope scope = AccessContextHolder.openSystemScope("admission-read-test")) {
            assertThat(readerAt(ADMITTED.plusSeconds(3)).sinceAdmission()).isEmpty();
        }
    }

    @Test
    void theRequestBudgetIsTheBoundSetting() {
        new ApplicationContextRunner()
                .withUserConfiguration(ReaderOnly.class)
                .withPropertyValues("labplatform.session.request-budget=PT75S")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(RequestAdmission.class).requestBudget())
                            .isEqualTo(Duration.ofSeconds(75));
                });
    }

    private static RequestAdmissionReader readerAt(Instant now) {
        return new RequestAdmissionReader(
                new SessionClock(Clock.fixed(now, ZoneOffset.UTC)),
                new RequestBudgetProperties(Duration.ofSeconds(60)));
    }

    private static AccessContextHolder.OpenScope userScope() {
        return AccessContextHolder.openUserScope(
                AccessContext.forUser(UUID.randomUUID(), List.of(), DepartmentCatalog.EMPTY));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RequestBudgetProperties.class)
    @Import(RequestAdmissionReader.class)
    static class ReaderOnly {

        @Bean
        SessionClock sessionClock() {
            return new SessionClock(Clock.systemUTC());
        }
    }
}
