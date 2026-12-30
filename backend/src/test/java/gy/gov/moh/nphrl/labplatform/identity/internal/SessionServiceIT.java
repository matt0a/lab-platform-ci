package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Activity;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.ActivityOutcome;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Admission;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmissionOutcome;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Reaped;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.StartedSession;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link SessionService} on PostgreSQL 17 (main-application plan M3.10, section 5a (c); Amendment 23's additions): a
 * fixed session clock, latches in the service's hooks, every lifetime's rows and audit rows read back with plain SQL.
 * No HTTP: the sign-in paths come in M3.11. Its own context (its test beans), so its database is its own; every test
 * starts with an empty session table and the clock at {@link #T0}. Synthetic role-style logins only.
 */
// The default (mock) web environment: with none, the security configuration's filter chains find no HttpSecurity.
@SpringBootTest(
        properties = {
            "labplatform.jobs.worker.enabled=false",
            "labplatform.jobs.purge-cron=-",
            "labplatform.events.recovery-cron=-"
        })
@Import({TestcontainersConfiguration.class, SessionServiceIT.SessionTestBeans.class})
class SessionServiceIT {

    static final Instant T0 = Instant.parse("2031-03-01T12:00:00Z");
    static final Duration IDLE = Duration.ofMinutes(15);
    static final Duration ABSOLUTE = Duration.ofHours(8);
    static final long WAIT_SECONDS = 30;

    private static final String HASH = new BCryptPasswordEncoder(4).encode("synthetic-test-only");

    @Autowired
    private SessionService sessions;

    @Autowired
    private SessionStartupReap startupReap;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private LatchHooks hooks;

    @Autowired
    private TestSessionClock clock;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private ExecutorService executor;

    @BeforeEach
    void startClean() {
        hooks.reset();
        clock.set(T0);
        jdbc.sql("DELETE FROM user_session").update();
        executor = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void stopThreads() {
        hooks.reset();
        executor.shutdownNow();
    }

    // ---- start ----

    @Test
    void startWritesOneRowAndOneSignedInWithTheTokenStoredOnlyAsItsHash() throws Exception {
        UUID user = user("session.start");

        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);

        List<SessionRow> rows = rowsOf(user);
        assertThat(rows).singleElement().satisfies(row -> {
            // Compared as booleans here and below: a failure prints no session id, token, hash or binding.
            assertThat(row.id().equals(started.sessionId()))
                    .as("the row's id is the session's")
                    .isTrue();
            assertThat(java.util.Arrays.equals(
                            row.tokenHash(), sha256(Base64.getUrlDecoder().decode(started.token()))))
                    .as("the row holds the token's SHA-256 hash")
                    .isTrue();
            assertThat(row.method()).isEqualTo("LOCAL");
            assertThat(row.binding().equals(started.binding()))
                    .as("the row holds the binding")
                    .isTrue();
            assertThat(row.createdAt()).isEqualTo(T0);
            assertThat(row.lastActivityAt()).isEqualTo(T0);
            assertThat(row.idleDeadline()).isEqualTo(T0.plus(IDLE));
            assertThat(row.absoluteDeadline()).isEqualTo(T0.plus(ABSOLUTE));
            assertThat(row.endedAt()).isNull();
            assertThat(row.endReason()).isNull();
        });
        assertThat(started.token().length()).as("the token's length").isEqualTo(43);
        assertThat(started.binding().length()).as("the binding's length").isEqualTo(43);
        assertThat(started.binding().equals(started.token()))
                .as("the binding is the token")
                .isFalse();
        String everyColumn = jdbc.sql("SELECT row_to_json(s)::text FROM user_session s WHERE id = :id")
                .param("id", started.sessionId())
                .query(String.class)
                .single();
        assertThat(everyColumn.contains(started.token()))
                .as("the token is in a column as text")
                .isFalse();
        assertThat(started.toString().contains(started.token()))
                .as("the token is in toString()")
                .isFalse();
        assertThat(started.toString().contains(started.binding()))
                .as("the binding is in toString()")
                .isFalse();

        assertThat(audits(started.sessionId()))
                .containsExactly(new AuditRow("SIGNED_IN", user, null, null, null, "LOCAL"));
    }

    /**
     * The session of the browser's old cookie is ended by the next sign-in: {@code REPLACED} while live; past a
     * deadline, by the deadlines' order (Errata G3): {@code IDLE} past its idle deadline, whenever it is found (also when
     * found after its absolute deadline); {@code EXPIRED} only when activity had brought the idle deadline to the
     * absolute one. All in the start's transaction: a start that fails after ending the old session (the hook throws
     * before the insert) leaves it live, with no end row.
     */
    @Test
    void startEndsTheOldCookiesSessionReplacedIdleOrExpiredInTheSameTransaction() {
        UUID user = user("session.replace");
        StartedSession first = sessions.start(user, SessionMethod.LOCAL, null, T0);

        StartedSession second = sessions.start(user, SessionMethod.LOCAL, first.token(), T0.plusSeconds(60));
        assertThat(row(first.sessionId()).endReason()).isEqualTo("REPLACED");
        assertThat(row(first.sessionId()).tokenHash()).isNull();

        Instant afterIdle = T0.plus(Duration.ofMinutes(17));
        StartedSession third = sessions.start(user, SessionMethod.LOCAL, second.token(), afterIdle);
        assertThat(row(second.sessionId()).endReason()).isEqualTo("IDLE");

        // Idle since afterIdle and found only at afterIdle + ABSOLUTE: still IDLE (G3; the 21 Dec draft said EXPIRED).
        Instant afterAbsolute = afterIdle.plus(ABSOLUTE);
        StartedSession fourth = sessions.start(user, SessionMethod.LOCAL, third.token(), afterAbsolute);
        assertThat(row(third.sessionId()).endReason()).isEqualTo("IDLE");

        // Activity every ten minutes keeps it live, and the last, ten minutes before the absolute deadline, brings the
        // idle deadline to it; found after it: EXPIRED.
        Instant fourthAbsolute = afterAbsolute.plus(ABSOLUTE);
        for (Instant at = afterAbsolute.plus(Duration.ofMinutes(10));
                !at.isAfter(fourthAbsolute.minus(Duration.ofMinutes(10)));
                at = at.plus(Duration.ofMinutes(10))) {
            assertThat(sessions.recordActivity(fourth.sessionId(), fourth.binding(), at)
                            .outcome())
                    .as("at %s", at)
                    .isEqualTo(ActivityOutcome.RENEWED);
        }
        assertThat(row(fourth.sessionId()).idleDeadline()).isEqualTo(fourthAbsolute);
        Instant afterFourth = fourthAbsolute.plusSeconds(1);
        StartedSession fifth = sessions.start(user, SessionMethod.LOCAL, fourth.token(), afterFourth);
        assertThat(row(fourth.sessionId()).endReason()).isEqualTo("EXPIRED");
        assertThat(row(fifth.sessionId()).endedAt()).isNull();

        hooks.beforeStartInserts.set(id -> {
            throw new IllegalStateException("injected failure (test only)");
        });
        assertThatThrownBy(() -> sessions.start(user, SessionMethod.LOCAL, fifth.token(), afterFourth.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        hooks.reset();

        assertThat(row(fifth.sessionId()).endedAt())
                .as("rolled back with the failed start")
                .isNull();
        assertThat(endReasons(fifth.sessionId())).isEmpty();
        assertThat(rowsOf(user)).hasSize(5);
    }

    @Test
    void startRefusesAnUnknownOrInactiveUserWithAnAuthenticationExceptionAndWritesNothing() {
        UUID inactive = user("session.inactive");
        jdbc.sql("UPDATE app_user SET enabled = false WHERE id = :id")
                .param("id", inactive)
                .update();

        for (UUID user : List.of(inactive, UUID.randomUUID())) {
            assertThatThrownBy(() -> sessions.start(user, SessionMethod.LOCAL, null, T0))
                    .isInstanceOf(SessionStartRefusedException.class)
                    .isInstanceOf(AuthenticationException.class)
                    .hasMessage(SessionStartRefusedException.MESSAGE);
            assertThat(rowsOf(user)).isEmpty();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'SIGNED_IN' AND actor_id = :id")
                        .param("id", inactive)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---- renewal ----

    /** Renewal against the reaper, first order: activity holds the row lock; the reaper skips it (SKIP LOCKED). */
    @Test
    void theReaperSkipsASessionWhoseActivityHoldsTheLockAndTheSessionLivesOn() throws Exception {
        UUID user = user("session.renew-first");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        hooks.afterActivityLocked.set(id -> {
            locked.countDown();
            await(release);
        });

        Future<Activity> activity = executor.submit(
                () -> sessions.recordActivity(started.sessionId(), started.binding(), T0.plus(Duration.ofMinutes(10))));
        assertThat(locked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        Reaped reaped = sessions.reap(T0.plus(Duration.ofMinutes(20)));
        release.countDown();

        assertThat(reaped.ended()).as("the locked row is skipped").isZero();
        Activity renewed = activity.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(renewed.outcome()).isEqualTo(ActivityOutcome.RENEWED);
        assertThat(renewed.idleDeadline()).isEqualTo(T0.plus(Duration.ofMinutes(25)));
        SessionRow row = row(started.sessionId());
        assertThat(row.endedAt()).isNull();
        assertThat(row.idleDeadline()).isEqualTo(T0.plus(Duration.ofMinutes(25)));
        assertThat(endReasons(started.sessionId())).isEmpty();
    }

    /** Renewal against the reaper, second order: the reaper holds the lock; activity waits, sees the end, revives nothing. */
    @Test
    void activityWaitingBehindTheReaperSeesTheEndAndDoesNotReviveTheSession() throws Exception {
        UUID user = user("session.reap-first");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        hooks.beforeReapEnds.set(id -> {
            locked.countDown();
            await(release);
        });

        Future<Reaped> reap = executor.submit(() -> sessions.reap(T0.plus(Duration.ofMinutes(20))));
        assertThat(locked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        Future<Activity> activity = executor.submit(
                () -> sessions.recordActivity(started.sessionId(), started.binding(), T0.plus(Duration.ofMinutes(10))));
        awaitActivityWaitingOnTheRowLock();
        release.countDown();

        assertThat(reap.get(WAIT_SECONDS, TimeUnit.SECONDS).ended()).isOne();
        assertThat(activity.get(WAIT_SECONDS, TimeUnit.SECONDS).outcome()).isEqualTo(ActivityOutcome.ENDED);
        SessionRow row = row(started.sessionId());
        assertThat(row.endReason()).isEqualTo("IDLE");
        assertThat(row.idleDeadline()).as("not moved").isEqualTo(T0.plus(IDLE));
        assertThat(audits(started.sessionId()))
                .filteredOn(audit -> audit.action().equals("SIGNED_OUT"))
                .containsExactly(new AuditRow("SIGNED_OUT", null, "IDLE", "session-reaper", null, null));
    }

    @Test
    void outOfOrderRenewalsKeepTheLaterActivity() {
        UUID user = user("session.out-of-order");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);

        Activity later =
                sessions.recordActivity(started.sessionId(), started.binding(), T0.plus(Duration.ofMinutes(10)));
        Activity earlier =
                sessions.recordActivity(started.sessionId(), started.binding(), T0.plus(Duration.ofMinutes(5)));

        assertThat(later.idleDeadline()).isEqualTo(T0.plus(Duration.ofMinutes(25)));
        assertThat(earlier.outcome()).isEqualTo(ActivityOutcome.RENEWED);
        assertThat(earlier.idleDeadline()).isEqualTo(T0.plus(Duration.ofMinutes(25)));
        assertThat(row(started.sessionId()).lastActivityAt()).isEqualTo(T0.plus(Duration.ofMinutes(10)));
    }

    /** Plan suggestion 15: nine hours of activity never move the idle deadline past the absolute one. */
    @Test
    void nineHoursOfActivityNeverPassTheAbsoluteDeadline() {
        UUID user = user("session.nine-hours");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        Instant absolute = T0.plus(ABSOLUTE);

        for (Instant at = T0.plus(Duration.ofMinutes(5));
                !at.isAfter(T0.plus(Duration.ofHours(9)));
                at = at.plus(Duration.ofMinutes(5))) {
            Activity activity = sessions.recordActivity(started.sessionId(), started.binding(), at);
            SessionRow row = row(started.sessionId());
            assertThat(row.idleDeadline()).as("at %s", at).isBeforeOrEqualTo(absolute);
            if (at.isBefore(absolute)) {
                assertThat(activity.outcome()).as("at %s", at).isEqualTo(ActivityOutcome.RENEWED);
            } else {
                assertThat(activity.outcome()).as("at %s", at).isEqualTo(ActivityOutcome.ENDED);
            }
        }
        assertThat(row(started.sessionId()).endReason()).isEqualTo("EXPIRED");
        assertThat(row(started.sessionId()).idleDeadline()).isEqualTo(absolute);
        assertThat(endReasons(started.sessionId())).containsExactly("EXPIRED");
    }

    @Test
    void aDifferentBindingChangesNothing() {
        UUID user = user("session.binding");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);

        for (String other : new String[] {SessionTokens.newValue(), null, ""}) {
            assertThat(sessions.recordActivity(started.sessionId(), other, T0.plus(Duration.ofMinutes(10)))
                            .outcome())
                    .isEqualTo(ActivityOutcome.CHANGED);
        }
        assertThat(row(started.sessionId()).lastActivityAt()).isEqualTo(T0);
        assertThat(sessions.recordActivity(UUID.randomUUID(), started.binding(), T0)
                        .outcome())
                .isEqualTo(ActivityOutcome.UNKNOWN);
    }

    // ---- end ----

    @Test
    void endTwiceWritesOneEnd() {
        UUID user = user("session.end-twice");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);

        assertThat(sessions.end(started.sessionId(), SessionEndReason.SIGNED_OUT, T0.plusSeconds(60)))
                .isTrue();
        assertThat(sessions.end(started.sessionId(), SessionEndReason.SIGNED_OUT, T0.plusSeconds(61)))
                .isFalse();

        SessionRow row = row(started.sessionId());
        assertThat(row.endReason()).isEqualTo("SIGNED_OUT");
        assertThat(row.endedAt()).isEqualTo(T0.plusSeconds(60));
        assertThat(row.tokenHash()).isNull();
        assertThat(audits(started.sessionId()))
                .filteredOn(audit -> audit.action().equals("SIGNED_OUT"))
                .containsExactly(new AuditRow("SIGNED_OUT", user, "SIGNED_OUT", null, null, null));
        assertThat(sessions.admit(started.token(), T0.plusSeconds(62)).outcome())
                .as("a replayed cookie finds nothing")
                .isEqualTo(AdmissionOutcome.UNKNOWN);
    }

    /** Amendment 23: the sixth reason. */
    @Test
    void aSignInThatFailedAfterItsSessionStartedEndsWithItsOwnReason() {
        UUID user = user("session.sign-in-failed");
        StartedSession started = sessions.start(user, SessionMethod.OIDC, null, T0);

        assertThat(sessions.end(started.sessionId(), SessionEndReason.SIGN_IN_FAILED, T0.plusSeconds(1)))
                .isTrue();

        assertThat(row(started.sessionId()).endReason()).isEqualTo("SIGN_IN_FAILED");
        assertThat(audits(started.sessionId()))
                .containsExactly(
                        new AuditRow("SIGNED_IN", user, null, null, null, "OIDC"),
                        new AuditRow("SIGNED_OUT", user, "SIGN_IN_FAILED", null, null, null));
    }

    // ---- admit ----

    /** Both requests find the session expired, wait for each other, then both end it: no deadlock, one end. */
    @Test
    void twoAdmissionsAtExpiryEndTheSessionOnceAndBothAnswerEnded() throws Exception {
        UUID user = user("session.two-admissions");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        CountDownLatch both = new CountDownLatch(2);
        hooks.afterAdmitFoundExpired.set(id -> {
            both.countDown();
            await(both);
        });
        Instant expired = T0.plus(Duration.ofMinutes(20));

        Future<Admission> first = executor.submit(() -> sessions.admit(started.token(), expired));
        Future<Admission> second = executor.submit(() -> sessions.admit(started.token(), expired));

        assertThat(first.get(WAIT_SECONDS, TimeUnit.SECONDS).outcome()).isEqualTo(AdmissionOutcome.ENDED);
        assertThat(second.get(WAIT_SECONDS, TimeUnit.SECONDS).outcome()).isEqualTo(AdmissionOutcome.ENDED);
        assertThat(endReasons(started.sessionId())).containsExactly("IDLE");
        assertThat(row(started.sessionId()).endReason()).isEqualTo("IDLE");
    }

    @Test
    void admitRefusesALiveSessionOfAnInactiveUserWithoutWritingAnything() {
        UUID user = user("session.admit-inactive");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        jdbc.sql("UPDATE app_user SET enabled = false WHERE id = :id")
                .param("id", user)
                .update();
        SessionRow before = row(started.sessionId());

        Admission refused = sessions.admit(started.token(), T0.plusSeconds(60));

        assertThat(refused.outcome()).isEqualTo(AdmissionOutcome.USER_NOT_ACTIVE);
        assertThat(refused.session()).isNull();
        assertThat(row(started.sessionId())).isEqualTo(before);
        assertThat(endReasons(started.sessionId())).isEmpty();

        // Also past a deadline: refused first, still without any write (section 5a (c): not ended by admit).
        Admission pastIdle = sessions.admit(started.token(), T0.plus(Duration.ofMinutes(20)));
        assertThat(pastIdle.outcome()).isEqualTo(AdmissionOutcome.USER_NOT_ACTIVE);
        assertThat(row(started.sessionId())).isEqualTo(before);
        assertThat(endReasons(started.sessionId())).isEmpty();

        // The positive control: the same session is admitted once the user is active again.
        jdbc.sql("UPDATE app_user SET enabled = true WHERE id = :id")
                .param("id", user)
                .update();
        Admission admitted = sessions.admit(started.token(), T0.plusSeconds(61));
        assertThat(admitted.outcome()).isEqualTo(AdmissionOutcome.ADMITTED);
        assertThat(admitted.session().sessionId().equals(started.sessionId()))
                .as("the admitted session is the started one")
                .isTrue();
        assertThat(admitted.session().userId()).isEqualTo(user);
        assertThat(admitted.session().binding().equals(started.binding()))
                .as("the admitted session holds the binding")
                .isTrue();
        assertThat(admitted.session().admittedAt()).isEqualTo(T0.plusSeconds(61));
        assertThat(admitted.session().toString().contains(started.binding()))
                .as("the binding is in toString()")
                .isFalse();
    }

    @Test
    void anythingThatIsNotAnIssuedTokenIsUnknown() {
        UUID user = user("session.malformed");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        String other = SessionTokens.newValue();

        for (String token : new String[] {null, "", "not-a-token", started.token() + "=", other, started.binding()}) {
            assertThat(sessions.admit(token, T0.plusSeconds(1)).outcome()).isEqualTo(AdmissionOutcome.UNKNOWN);
        }
        assertThat(sessions.admit(started.token(), T0.plusSeconds(1)).outcome()).isEqualTo(AdmissionOutcome.ADMITTED);
    }

    // ---- endAllFor ----

    @Test
    void endAllForEndsEveryLiveSessionOfTheUserInTheCallersTransactionAndNoneOnRollback() {
        UUID first = user("session.all-first");
        UUID other = user("session.all-other");
        StartedSession a = sessions.start(first, SessionMethod.LOCAL, null, T0);
        StartedSession b = sessions.start(first, SessionMethod.LOCAL, null, T0.plusSeconds(1));
        StartedSession c = sessions.start(other, SessionMethod.LOCAL, null, T0.plusSeconds(2));
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        Integer rolledBack = transaction.execute(status -> {
            int ended = sessions.endAllFor(first, SessionEndReason.DISABLED);
            status.setRollbackOnly();
            return ended;
        });
        assertThat(rolledBack).isEqualTo(2);
        assertThat(row(a.sessionId()).endedAt()).as("rolled back").isNull();
        assertThat(row(b.sessionId()).endedAt()).isNull();
        assertThat(endReasons(a.sessionId())).isEmpty();

        // Held in a variable first: inside assertThat the lambda's target type is ambiguous (compile pass 1, fix 2).
        Integer committed = transaction.execute(status -> sessions.endAllFor(first, SessionEndReason.DISABLED));
        assertThat(committed).isEqualTo(2);
        assertThat(row(a.sessionId()).endReason()).isEqualTo("DISABLED");
        assertThat(row(b.sessionId()).endReason()).isEqualTo("DISABLED");
        assertThat(row(c.sessionId()).endedAt()).as("another user's session").isNull();
        assertThat(endReasons(a.sessionId())).containsExactly("DISABLED");
        assertThat(endReasons(b.sessionId())).containsExactly("DISABLED");
        assertThat(endReasons(c.sessionId())).isEmpty();

        assertThatThrownBy(() -> sessions.endAllFor(other, SessionEndReason.DISABLED))
                .as("only inside a caller's transaction")
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(row(c.sessionId()).endedAt()).isNull();
    }

    // ---- the reaper at startup ----

    /** Sessions whose deadlines passed while no application ran are ended and audited at startup, one row each. */
    @Test
    void restartAfterDowntimeEndsAndAuditsEachExpiredSessionOnce() {
        List<StartedSession> started = new ArrayList<>();
        for (String login : List.of("session.down-one", "session.down-two", "session.down-three")) {
            started.add(sessions.start(user(login), SessionMethod.LOCAL, null, T0));
        }
        clock.set(T0.plus(Duration.ofHours(9)));

        // Run twice, as two starts would: the second finds nothing left to end.
        startupReap.afterSingletonsInstantiated();
        startupReap.afterSingletonsInstantiated();

        // Idle from T0 and found at T0 + 9 h: IDLE, by the deadlines' order (Errata G3; the 21 Dec draft said EXPIRED).
        // The audit row is dated when the platform ended the session, not when its deadline passed.
        for (StartedSession session : started) {
            assertThat(row(session.sessionId()).endReason()).isEqualTo("IDLE");
            assertThat(row(session.sessionId()).endedAt()).isEqualTo(T0.plus(Duration.ofHours(9)));
            assertThat(audits(session.sessionId()))
                    .filteredOn(audit -> audit.action().equals("SIGNED_OUT"))
                    .containsExactly(new AuditRow("SIGNED_OUT", null, "IDLE", "session-reaper", null, null));
        }

        // A session past its idle deadline only is ended IDLE.
        clock.set(T0.plus(Duration.ofHours(10)));
        StartedSession idle = sessions.start(user("session.down-idle-two"), SessionMethod.LOCAL, null, clock.now());
        clock.set(clock.now().plus(Duration.ofMinutes(16)));
        startupReap.afterSingletonsInstantiated();
        assertThat(endReasons(idle.sessionId())).containsExactly("IDLE");
    }

    @Test
    void theReaperDeletesEndedRowsPastTheirRetentionOnly() {
        UUID user = user("session.retention");
        StartedSession old = sessions.start(user, SessionMethod.LOCAL, null, T0);
        sessions.end(old.sessionId(), SessionEndReason.SIGNED_OUT, T0.plusSeconds(1));
        StartedSession recent = sessions.start(user, SessionMethod.LOCAL, null, T0.plus(Duration.ofDays(6)));
        sessions.end(
                recent.sessionId(),
                SessionEndReason.SIGNED_OUT,
                T0.plus(Duration.ofDays(6)).plusSeconds(1));

        Reaped reaped = sessions.reap(T0.plus(Duration.ofDays(7)).plusSeconds(2));

        assertThat(reaped.deleted()).isOne();
        assertThat(rowsOf(user).stream().map(SessionRow::id).toList().equals(List.of(recent.sessionId())))
                .as("only the recent session's row is left")
                .isTrue();
        assertThat(endReasons(old.sessionId()))
                .as("the audit row is the lasting record")
                .containsExactly("SIGNED_OUT");
    }

    // ---- repeated sign-ins ----

    /** Three sign-ins in one browser, each carrying the previous cookie: three lifetimes, three ends once the last ends. */
    @Test
    void repeatedSignInsInOneBrowserMakeThreeLifetimesAndThreeEnds() {
        UUID user = user("session.repeated");
        StartedSession one = sessions.start(user, SessionMethod.LOCAL, null, T0);
        StartedSession two = sessions.start(user, SessionMethod.LOCAL, one.token(), T0.plusSeconds(60));
        StartedSession three = sessions.start(user, SessionMethod.LOCAL, two.token(), T0.plusSeconds(120));
        sessions.end(three.sessionId(), SessionEndReason.SIGNED_OUT, T0.plusSeconds(180));

        assertThat(rowsOf(user))
                .hasSize(3)
                .allSatisfy(row -> assertThat(row.endedAt()).isNotNull());
        assertThat(jdbc.sql("""
                        SELECT diff ->> 'reason' FROM audit_event
                         WHERE action = 'SIGNED_OUT' AND entity_id IN (:ids) ORDER BY occurred_at
                        """)
                        .param("ids", List.of(one.sessionId(), two.sessionId(), three.sessionId()))
                        .query(String.class)
                        .list())
                .containsExactly("REPLACED", "REPLACED", "SIGNED_OUT");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'SIGNED_IN' AND actor_id = :user")
                        .param("user", user)
                        .query(Long.class)
                        .single())
                .isEqualTo(3);
    }

    // ---- review 1 of unit M3-U4: code findings 2 and 4 ----

    /**
     * Code finding 2: a time with nanoseconds (here 600 ns past a microsecond, which PgJDBC would round up) is taken at
     * the database's microsecond at every entry. The start's answer equals its row and the plan's deadlines exactly;
     * the admission's time is truncated; a reap at 400 ns before the idle deadline (600 ns past the microsecond before
     * it) neither ends the session nor throws, and the reap at the deadline ends it (the positive control).
     */
    @Test
    void aTimeWithNanosecondsIsTakenAtTheDatabasesMicrosecondEverywhere() {
        UUID user = user("session.nanos");
        Instant startedAt = T0.plusNanos(600);

        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, startedAt);

        SessionRow row = row(started.sessionId());
        assertThat(started.idleDeadline()).isEqualTo(T0.plus(IDLE)).isEqualTo(row.idleDeadline());
        assertThat(started.absoluteDeadline()).isEqualTo(T0.plus(ABSOLUTE)).isEqualTo(row.absoluteDeadline());
        assertThat(row.createdAt()).isEqualTo(T0);

        Admission admitted = sessions.admit(started.token(), T0.plusSeconds(1).plusNanos(600));
        assertThat(admitted.outcome()).isEqualTo(AdmissionOutcome.ADMITTED);
        assertThat(admitted.session().admittedAt()).isEqualTo(T0.plusSeconds(1));

        Instant idleDeadline = T0.plus(IDLE);
        Instant justBefore = idleDeadline.minusNanos(1_000).plusNanos(600);
        Reaped early = sessions.reap(justBefore);
        assertThat(early.ended())
                .as("a microsecond before its deadline the session lives")
                .isZero();
        assertThat(row(started.sessionId()).endedAt()).isNull();

        Reaped atDeadline = sessions.reap(idleDeadline);
        assertThat(atDeadline.ended())
                .as("positive control: at its deadline it ends")
                .isOne();
        assertThat(endReasons(started.sessionId())).containsExactly("IDLE");
    }

    /**
     * Code finding 4 (a): {@code admit} finds the session past its idle deadline, but before its own transaction locks
     * the row, another request renews it (the hook runs the renewal on the same thread, after the admission's read
     * closed). {@code expire} rechecks under the lock, finds it live, and the admission reads it again and admits it:
     * no end, no {@code SIGNED_OUT} row, the idle deadline moved by the renewal.
     */
    @Test
    void aSessionRenewedBetweenTheAdmissionsReadAndItsLockIsAdmitted() {
        UUID user = user("session.renewed-between");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        Instant renewedAt = T0.plus(IDLE).minusSeconds(1);
        java.util.concurrent.atomic.AtomicInteger renewals = new java.util.concurrent.atomic.AtomicInteger();
        hooks.afterAdmitFoundExpired.set(id -> {
            if (renewals.getAndIncrement() == 0) {
                assertThat(sessions.recordActivity(id, started.binding(), renewedAt)
                                .outcome())
                        .isEqualTo(ActivityOutcome.RENEWED);
            }
        });

        Admission admission = sessions.admit(started.token(), T0.plus(IDLE));

        assertThat(renewals.get()).as("the admission found it expired once").isOne();
        assertThat(admission.outcome()).isEqualTo(AdmissionOutcome.ADMITTED);
        assertThat(admission.session().idleDeadline()).isEqualTo(renewedAt.plus(IDLE));
        SessionRow row = row(started.sessionId());
        assertThat(row.endedAt()).isNull();
        assertThat(row.idleDeadline()).isEqualTo(T0.plus(Duration.ofMinutes(29)).plusSeconds(59));
        assertThat(endReasons(started.sessionId())).isEmpty();
    }

    /**
     * Code finding 4 (b): more expired sessions than one batch ({@link SessionService#REAP_BATCH}) are all ended by one
     * {@code reap}, each with exactly one {@code SIGNED_OUT} row of the reaper.
     */
    @Test
    void oneReapEndsMoreExpiredSessionsThanOneBatch() {
        assertThat(SessionService.REAP_BATCH).as("the case crosses one batch").isEqualTo(200);
        UUID user = user("session.many");
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < SessionService.REAP_BATCH + 1; i++) {
            ids.add(sessions.start(user, SessionMethod.LOCAL, null, T0).sessionId());
        }

        Reaped reaped = sessions.reap(T0.plus(Duration.ofMinutes(20)));

        assertThat(reaped.ended()).isEqualTo(201);
        assertThat(jdbc.sql("SELECT count(*) FROM user_session WHERE user_id = :user AND ended_at IS NULL")
                        .param("user", user)
                        .query(Long.class)
                        .single())
                .isZero();
        List<String> ends = jdbc.sql("""
                        SELECT entity_id::text || '|' || coalesce(actor_id::text, '-') || '|' || (diff ->> 'source')
                          FROM audit_event
                         WHERE action = 'SIGNED_OUT' AND entity_type = 'USER_SESSION' AND entity_id IN (:ids)
                        """).param("ids", ids).query(String.class).list();
        assertThat(ends)
                .hasSize(201)
                .doesNotHaveDuplicates()
                .allSatisfy(end -> assertThat(end).endsWith("|-|session-reaper"));
    }

    /**
     * Code finding 4 (c): the reaper holds the expired session's row (held at its hook, before it ends it) while a
     * request's admission finds the same session expired and waits for the lock in {@code expire}. The admission then
     * sees the reaper's end and answers {@code ENDED}; there is exactly one end, the reaper's (no actor, its source).
     */
    @Test
    void theReaperAndAnAdmissionOfTheSameExpiredSessionEndItOnceAsTheReaper() throws Exception {
        UUID user = user("session.reap-admit");
        StartedSession started = sessions.start(user, SessionMethod.LOCAL, null, T0);
        Instant expired = T0.plus(Duration.ofMinutes(20));
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        hooks.beforeReapEnds.set(id -> {
            locked.countDown();
            await(release);
        });

        Future<Reaped> reap = executor.submit(() -> sessions.reap(expired));
        assertThat(locked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        Future<Admission> admission = executor.submit(() -> sessions.admit(started.token(), expired));
        awaitActivityWaitingOnTheRowLock();
        release.countDown();

        assertThat(reap.get(WAIT_SECONDS, TimeUnit.SECONDS).ended()).isOne();
        assertThat(admission.get(WAIT_SECONDS, TimeUnit.SECONDS).outcome()).isEqualTo(AdmissionOutcome.ENDED);
        assertThat(row(started.sessionId()).endReason()).isEqualTo("IDLE");
        assertThat(audits(started.sessionId()))
                .filteredOn(audit -> audit.action().equals("SIGNED_OUT"))
                .containsExactly(new AuditRow("SIGNED_OUT", null, "IDLE", "session-reaper", null, null));
    }

    /**
     * Code finding 4 (d): the start-up reap runs when its context starts, with nobody calling it. A context of its own
     * (an {@link org.springframework.boot.test.context.runner.ApplicationContextRunner}) holding only
     * {@link SessionStartupReap}, this class's {@link SessionService} and a session clock nine hours on: when that
     * context has started, the sessions that expired "while no application ran" are already ended and audited by the
     * reaper. It runs as a {@code SmartInitializingSingleton}, inside the context's refresh, so in the application before
     * the web server starts (which happens at the end of the refresh); the positive control is that the sessions are live
     * before the context starts.
     */
    @Test
    void theStartUpReapRunsWhenItsContextStarts() {
        List<StartedSession> started = new ArrayList<>();
        for (String login : List.of("session.boot-one", "session.boot-two")) {
            started.add(sessions.start(user(login), SessionMethod.LOCAL, null, T0));
        }
        for (StartedSession session : started) {
            assertThat(row(session.sessionId()).endedAt())
                    .as("positive control: live before")
                    .isNull();
        }
        TestSessionClock later = new TestSessionClock();
        later.set(T0.plus(Duration.ofHours(9)));

        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withBean(SessionService.class, () -> sessions)
                .withBean(SessionClock.class, () -> later)
                .withBean(SessionStartupReap.class)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(SessionStartupReap.class);
                    for (StartedSession session : started) {
                        assertThat(row(session.sessionId()).endReason()).isEqualTo("IDLE");
                        assertThat(row(session.sessionId()).endedAt()).isEqualTo(T0.plus(Duration.ofHours(9)));
                        assertThat(audits(session.sessionId()))
                                .filteredOn(audit -> audit.action().equals("SIGNED_OUT"))
                                .containsExactly(
                                        new AuditRow("SIGNED_OUT", null, "IDLE", "session-reaper", null, null));
                    }
                });
    }

    // ---- helpers ----

    /**
     * A synthetic role-style login, enabled. The prefix's dashes become dots: {@code app_user}'s username CHECK allows
     * lowercase letters and digits in dot-separated parts only (V3), so {@code session.renew-first} is stored as
     * {@code session.renew.first.<suffix>} (found while writing ahead on 24 Dec: the 21 Dec draft's prefixes would have
     * broken the CHECK).
     */
    private UUID user(String prefix) {
        UUID id = UUID.randomUUID();
        String login = prefix.replace('-', '.') + "."
                + Long.toString(System.nanoTime(), 36).toLowerCase(Locale.ROOT);
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic session test login (test only)', true, now())
                        """)
                .param("id", id)
                .param("username", login)
                .param("hash", HASH)
                .update();
        return id;
    }

    record SessionRow(
            UUID id,
            byte[] tokenHash,
            String method,
            String binding,
            Instant createdAt,
            Instant lastActivityAt,
            Instant idleDeadline,
            Instant absoluteDeadline,
            Instant endedAt,
            String endReason) {

        @Override
        public boolean equals(Object other) {
            return other instanceof SessionRow row
                    && id.equals(row.id)
                    && java.util.Arrays.equals(tokenHash, row.tokenHash)
                    && Objects.equals(method, row.method)
                    && Objects.equals(binding, row.binding)
                    && Objects.equals(createdAt, row.createdAt)
                    && Objects.equals(lastActivityAt, row.lastActivityAt)
                    && Objects.equals(idleDeadline, row.idleDeadline)
                    && Objects.equals(absoluteDeadline, row.absoluteDeadline)
                    && Objects.equals(endedAt, row.endedAt)
                    && Objects.equals(endReason, row.endReason);
        }

        @Override
        public int hashCode() {
            return id.hashCode();
        }

        /** Times and the reason only: never the id, the hash or the binding. */
        @Override
        public String toString() {
            return "SessionRow[id=******, endedAt=" + endedAt + ", endReason=" + endReason + ", idleDeadline="
                    + idleDeadline + "]";
        }
    }

    private static final String ROW_COLUMNS = """
            SELECT id, token_hash, method, binding, created_at, last_activity_at, idle_deadline, absolute_deadline,
                   ended_at, end_reason
              FROM user_session
            """;

    private SessionRow row(UUID sessionId) {
        return jdbc.sql(ROW_COLUMNS + " WHERE id = :id")
                .param("id", sessionId)
                .query(SessionServiceIT::sessionRow)
                .single();
    }

    private List<SessionRow> rowsOf(UUID userId) {
        return jdbc.sql(ROW_COLUMNS + " WHERE user_id = :user ORDER BY id")
                .param("user", userId)
                .query(SessionServiceIT::sessionRow)
                .list();
    }

    private static SessionRow sessionRow(ResultSet rs, int n) throws SQLException {
        return new SessionRow(
                rs.getObject("id", UUID.class),
                rs.getBytes("token_hash"),
                rs.getString("method"),
                rs.getString("binding"),
                instant(rs, "created_at"),
                instant(rs, "last_activity_at"),
                instant(rs, "idle_deadline"),
                instant(rs, "absolute_deadline"),
                instant(rs, "ended_at"),
                rs.getString("end_reason"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** One audit row of a session, as the log page would see it plus the reason, source and method of its diff. */
    record AuditRow(String action, UUID actor, String reason, String source, UUID department, String method) {}

    private List<AuditRow> audits(UUID sessionId) {
        return jdbc.sql("""
                        SELECT action, actor_id, diff ->> 'reason' AS reason, diff ->> 'source' AS source,
                               department_id, diff ->> 'method' AS method
                          FROM audit_event
                         WHERE entity_type = 'USER_SESSION' AND entity_id = :id
                         ORDER BY occurred_at, action
                        """)
                .param("id", sessionId)
                .query((rs, n) -> new AuditRow(
                        rs.getString("action"),
                        rs.getObject("actor_id", UUID.class),
                        rs.getString("reason"),
                        rs.getString("source"),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("method")))
                .list();
    }

    /** The reasons of the session's {@code SIGNED_OUT} rows. */
    private List<String> endReasons(UUID sessionId) {
        return audits(sessionId).stream()
                .filter(audit -> audit.action().equals("SIGNED_OUT"))
                .map(AuditRow::reason)
                .toList();
    }

    /** Waits until a backend waits for a row lock on the session table (the activity's {@code FOR UPDATE}). */
    private void awaitActivityWaitingOnTheRowLock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            long waiting = jdbc.sql("""
                            SELECT count(*) FROM pg_stat_activity
                             WHERE wait_event_type = 'Lock'
                               AND query LIKE '%FROM user_session%FOR UPDATE%'
                               AND query NOT LIKE '%SKIP LOCKED%'
                            """).query(Long.class).single();
            if (waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("The activity never waited on the session's row lock.");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("A latch was not released in time.");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted at a latch.");
        }
    }

    private static byte[] sha256(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    // ---- test beans ----

    /** The session clock this class moves, and the hooks it arms. */
    @TestConfiguration(proxyBeanMethods = false)
    static class SessionTestBeans {

        @Bean
        @Primary
        TestSessionClock testSessionClock() {
            return new TestSessionClock();
        }

        @Bean
        @Primary
        LatchHooks latchHooks() {
            return new LatchHooks();
        }
    }

    /** A session clock fixed at a time the test sets. */
    static class TestSessionClock extends SessionClock {

        private final AtomicReference<Instant> now = new AtomicReference<>(T0);

        TestSessionClock() {
            super(Clock.systemUTC());
        }

        void set(Instant instant) {
            now.set(instant.atOffset(ZoneOffset.UTC).toInstant());
        }

        @Override
        public Instant now() {
            return now.get();
        }
    }

    /** Hooks that run what a test armed (on any thread), and nothing otherwise. */
    static class LatchHooks extends SessionHooks {

        final AtomicReference<Consumer<UUID>> afterAdmitFoundExpired = new AtomicReference<>();
        final AtomicReference<Consumer<UUID>> afterActivityLocked = new AtomicReference<>();
        final AtomicReference<Consumer<UUID>> beforeReapEnds = new AtomicReference<>();
        final AtomicReference<Consumer<UUID>> beforeStartInserts = new AtomicReference<>();

        void reset() {
            afterAdmitFoundExpired.set(null);
            afterActivityLocked.set(null);
            beforeReapEnds.set(null);
            beforeStartInserts.set(null);
        }

        @Override
        public void afterAdmitFoundExpired(UUID sessionId) {
            run(afterAdmitFoundExpired, sessionId);
        }

        @Override
        public void afterActivityLocked(UUID sessionId) {
            run(afterActivityLocked, sessionId);
        }

        @Override
        public void beforeReapEnds(UUID sessionId) {
            run(beforeReapEnds, sessionId);
        }

        @Override
        public void beforeStartInserts(UUID userId) {
            run(beforeStartInserts, userId);
        }

        private static void run(AtomicReference<Consumer<UUID>> armed, UUID id) {
            Consumer<UUID> action = armed.get();
            if (action != null) {
                action.accept(id);
            }
        }
    }
}
