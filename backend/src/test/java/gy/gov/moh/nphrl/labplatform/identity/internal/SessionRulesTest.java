package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionEnded;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.SessionReaped;
import gy.gov.moh.nphrl.labplatform.identity.SessionStarted;
import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The session store's pure rules (main-application plan M3.10), without a database: the end reason by the deadlines'
 * order (Errata G3), the derived audit event ids, the token format, and the actor rule of the three events (Amendment
 * 27 (h), {@link AuditedEvent}). {@code SessionServiceIT} proves the same through the database; this class pins the rules
 * where a failure names the rule.
 */
class SessionRulesTest {

    private static final Instant T0 = Instant.parse("2031-03-01T12:00:00Z");
    private static final Instant IDLE = T0.plus(Duration.ofMinutes(15));
    private static final Instant ABSOLUTE = T0.plus(Duration.ofHours(8));

    // ---- the end reason (Errata G3) ----

    @Test
    void beforeBothDeadlinesThereIsNoReason() {
        assertThat(SessionService.expiredReason(IDLE, ABSOLUTE, T0)).isEmpty();
        assertThat(SessionService.expiredReason(IDLE, ABSOLUTE, IDLE.minusNanos(1000)))
                .isEmpty();
    }

    /** A deadline is reached at its instant: the session must have both deadlines in the future to be alive. */
    @Test
    void theIdleDeadlineItselfEndsTheSession() {
        assertThat(SessionService.expiredReason(IDLE, ABSOLUTE, IDLE)).contains(SessionEndReason.IDLE);
    }

    /** G3: idle first is IDLE however late it is found, the absolute deadline passed included. */
    @Test
    void anIdleSessionIsIdleWheneverItIsFound() {
        assertThat(SessionService.expiredReason(IDLE, ABSOLUTE, ABSOLUTE)).contains(SessionEndReason.IDLE);
        assertThat(SessionService.expiredReason(IDLE, ABSOLUTE, T0.plus(Duration.ofHours(9))))
                .contains(SessionEndReason.IDLE);
    }

    /** G3: equal deadlines (activity brought the idle deadline to the cap) are EXPIRED, at and after them. */
    @Test
    void equalDeadlinesAreExpired() {
        assertThat(SessionService.expiredReason(ABSOLUTE, ABSOLUTE, ABSOLUTE.minusNanos(1000)))
                .isEmpty();
        assertThat(SessionService.expiredReason(ABSOLUTE, ABSOLUTE, ABSOLUTE)).contains(SessionEndReason.EXPIRED);
        assertThat(SessionService.expiredReason(ABSOLUTE, ABSOLUTE, ABSOLUTE.plusSeconds(3600)))
                .contains(SessionEndReason.EXPIRED);
    }

    /**
     * Unit M3-U4, review 1, code finding 2: a time is taken at the database's microsecond by truncation, never rounded
     * (600 ns past a microsecond, which PgJDBC would round up, stays in its microsecond), so a time 400 ns before a
     * deadline is still before it in the check, as in the SQL.
     */
    @Test
    void aTimeIsTruncatedToTheMicrosecondNeverRounded() {
        Instant withNanos = IDLE.minusNanos(1_000).plusNanos(600);

        assertThat(SessionService.atDatabasePrecision(withNanos)).isEqualTo(IDLE.minusNanos(1_000));
        assertThat(SessionService.atDatabasePrecision(IDLE)).isEqualTo(IDLE);
        assertThat(SessionService.expiredReason(IDLE, ABSOLUTE, SessionService.atDatabasePrecision(withNanos)))
                .isEmpty();
    }

    // ---- ids and tokens ----

    @Test
    void theEventIdsAreDerivedFromTheSessionAndDifferByKind() {
        UUID session = UUID.fromString("0190a1b2-0000-7000-8000-000000000001");

        assertThat(SessionService.eventId("start", session)).isEqualTo(SessionService.eventId("start", session));
        assertThat(SessionService.eventId("end", session)).isEqualTo(SessionService.eventId("end", session));
        assertThat(SessionService.eventId("start", session)).isNotEqualTo(SessionService.eventId("end", session));
        assertThat(SessionService.eventId("end", session))
                .isNotEqualTo(SessionService.eventId("end", UUID.fromString("0190a1b2-0000-7000-8000-000000000002")));
    }

    @Test
    void aTokenIs32RandomBytesInBase64UrlAndOnlyATokenIsHashed() {
        String token = SessionTokens.newValue();

        assertThat(token.matches("[A-Za-z0-9_-]{43}"))
                .as("43 characters of base64url")
                .isTrue();
        assertThat(SessionTokens.newValue().equals(token))
                .as("a second token equals the first")
                .isFalse();
        Optional<byte[]> hash = SessionTokens.hash(token);
        assertThat(hash).isPresent();
        assertThat(hash.get()).hasSize(32);
        assertThat(SessionTokens.hash(token).get()).isEqualTo(hash.get());
        for (String notAToken : Arrays.asList(null, "", "short", token + "=", token.substring(1) + "!")) {
            assertThat(SessionTokens.hash(notAToken))
                    .as(String.valueOf(notAToken))
                    .isEmpty();
        }
    }

    // ---- the actor rule of the three events (Amendment 27 (h)) ----

    @Test
    void aSignInAlwaysNamesItsUserAndIsNeverASystemEvent() {
        UUID user = UUID.randomUUID();
        SessionStarted started =
                new SessionStarted(UUID.randomUUID(), UUID.randomUUID(), user, SessionMethod.LOCAL, T0);

        assertThat(started).isInstanceOf(AuditedEvent.class);
        assertThat(started.actorId()).isEqualTo(user);
        assertThat(started.systemAllowed()).isFalse();
        assertThat(started.source()).isNull();
    }

    /**
     * An end names its user and is a person's event; the reaper's end is the other type, a system event with the fixed
     * source and no actor (the actor rule takes "may have no actor" per type, so the two cases are two types).
     */
    @Test
    void anEndNamesItsUserExceptTheReapersWhichHasTheFixedSource() {
        UUID user = UUID.randomUUID();
        SessionEnded byRequest =
                new SessionEnded(UUID.randomUUID(), UUID.randomUUID(), user, SessionEndReason.IDLE, T0);
        SessionReaped byReaper =
                new SessionReaped(UUID.randomUUID(), UUID.randomUUID(), user, SessionEndReason.IDLE, T0);

        assertThat(byRequest.actorId()).isEqualTo(user);
        assertThat(byRequest.source()).isNull();
        assertThat(byRequest.systemAllowed()).isFalse();
        assertThat(byReaper.actorId()).isNull();
        assertThat(byReaper.userId()).as("kept on the event, not as its actor").isEqualTo(user);
        assertThat(byReaper.source()).isEqualTo("session-reaper");
        assertThat(byReaper.systemAllowed()).isTrue();
    }

    /** The reaper ends a session only past a deadline: IDLE or EXPIRED, never another reason. */
    @Test
    void theReapersEndCarriesOnlyADeadlineReason() {
        for (SessionEndReason reason : SessionEndReason.values()) {
            boolean deadline = reason == SessionEndReason.IDLE || reason == SessionEndReason.EXPIRED;
            Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                    () -> new SessionReaped(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), reason, T0));
            if (deadline) {
                assertThat(thrown).as(reason.name()).isNull();
            } else {
                assertThat(thrown).as(reason.name()).isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    /** {@code AuditedEvent}'s rule for records: no component named {@code systemAllowed} or {@code source}. */
    @Test
    void neitherEventHasAComponentNamedLikeTheInterfacesMethods() {
        for (Class<?> event : new Class<?>[] {SessionStarted.class, SessionEnded.class, SessionReaped.class}) {
            assertThat(Arrays.stream(event.getRecordComponents()).map(RecordComponent::getName))
                    .as(event.getSimpleName())
                    .doesNotContain("systemAllowed", "source");
        }
    }
}
