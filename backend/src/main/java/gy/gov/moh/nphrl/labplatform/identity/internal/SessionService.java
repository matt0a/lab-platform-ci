package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionEnded;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.SessionReaped;
import gy.gov.moh.nphrl.labplatform.identity.SessionStarted;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Activity;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.ActivityOutcome;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Admission;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmissionOutcome;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Reaped;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.StartedSession;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The one service that decides everything about a session lifetime (main-application plan M3.10, section 5a (c)): every
 * read that decides "is this session alive", every renewal, every end. Nothing else reads or writes
 * {@code user_session} (an architecture rule in {@code ScopingArchitectureTest}); the one read it does not run on the
 * main pool, {@link #stillValid}'s (M3.10a), it hands to {@link SessionCheckConnections}, which only this class may use
 * (also {@code ScopingArchitectureTest}). Native SQL through {@link JdbcClient}
 * (on {@code DataAccessArchitectureTest}'s native-SQL allow-list): the table is not department-owned and holds no lab
 * data. No HTTP in M3.10; the sign-in paths, the filter and the reaper's schedule come in M3.11 to M3.13.
 *
 * <p><b>Locks.</b> Only renewal and ending take row locks, {@code FOR UPDATE} with a reload; no method takes a shared
 * lock on a session row, so no session lock is ever upgraded. {@link #start} takes the user's row {@code FOR SHARE} and
 * then the old session's row, never writing the user row (the stage's lock order: users, then sessions, ascending id).
 * {@link #admit} takes no lock. The reaper takes its rows {@code FOR UPDATE SKIP LOCKED}, so it never waits for a
 * session another call is renewing or ending.
 *
 * <p><b>Transactions.</b> {@link #start}: one transaction (the caller's, or its own). {@link #admit}: a plain read; a
 * session it finds past a deadline is ended by {@link #expire} in a <em>new</em> transaction that locks, reloads and
 * rechecks, so two requests that both find it expired never deadlock and write one end between them. {@link #end} and
 * {@link #recordActivity}: each its own new transaction. {@link #endAllFor}: the caller's transaction only (a disable's).
 * {@link #reap}: new transactions of at most {@value #REAP_BATCH} rows, then one for the retention delete.
 * {@link #stillValid}: no transaction of the main pool at all, one auto-commit read on the check pool.
 *
 * <p><b>Audit.</b> Every start publishes {@link SessionStarted} and every end {@link SessionEnded} (the reaper's
 * {@link SessionReaped}), inside the transaction that writes the row, so the audit rows {@code SIGNED_IN} and
 * {@code SIGNED_OUT} commit with it. Their event ids are derived from the session id, so even a retried transaction
 * writes one audit row of each.
 *
 * <p>Nothing here logs. The cookie token is never stored (only its SHA-256) and never put in an exception, an event or
 * an answer's {@code toString()}; the binding likewise.
 */
@Component
class SessionService {

    /** Rows the reaper ends in one transaction. */
    static final int REAP_BATCH = 200;

    private static final String USER_FOR_SHARE = "SELECT enabled FROM app_user WHERE id = :user FOR SHARE";

    private static final String INSERT = """
            INSERT INTO user_session (id, token_hash, user_id, method, binding, created_at, last_activity_at,
                                      idle_deadline, absolute_deadline)
            VALUES (:id, :tokenHash, :user, :method, :binding, :now, :now, :idle, :absolute)
            """;

    private static final String LIVE_BY_TOKEN_FOR_UPDATE = """
            SELECT id, user_id, idle_deadline, absolute_deadline
              FROM user_session
             WHERE token_hash = :tokenHash AND ended_at IS NULL
             FOR UPDATE
            """;

    private static final String ADMISSION_READ = """
            SELECT s.id, s.user_id, s.method, s.binding, s.idle_deadline, s.absolute_deadline, s.ended_at, u.enabled
              FROM user_session s
              JOIN app_user u ON u.id = s.user_id
             WHERE s.token_hash = :tokenHash
            """;

    private static final String ROW_FOR_UPDATE = """
            SELECT id, user_id, binding, last_activity_at, idle_deadline, absolute_deadline, ended_at
              FROM user_session
             WHERE id = :id
             FOR UPDATE
            """;

    private static final String RENEW = """
            UPDATE user_session
               SET last_activity_at = greatest(last_activity_at, :now),
                   idle_deadline = least(absolute_deadline,
                                         greatest(last_activity_at, :now) + make_interval(secs => :idleSeconds))
             WHERE id = :id AND ended_at IS NULL
            RETURNING idle_deadline, absolute_deadline
            """;

    private static final String END = """
            UPDATE user_session
               SET ended_at = :now, end_reason = :reason, token_hash = NULL
             WHERE id = :id AND ended_at IS NULL
            """;

    private static final String LIVE_OF_USER_FOR_UPDATE = """
            SELECT id FROM user_session
             WHERE user_id = :user AND ended_at IS NULL
             ORDER BY id
             FOR UPDATE
            """;

    private static final String EXPIRED_FOR_UPDATE_SKIP_LOCKED = """
            SELECT id, user_id, idle_deadline, absolute_deadline
              FROM user_session
             WHERE ended_at IS NULL AND (idle_deadline <= :now OR absolute_deadline <= :now)
             ORDER BY id
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """;

    private static final String DELETE_ENDED = """
            DELETE FROM user_session WHERE ended_at IS NOT NULL AND ended_at < :cutoff
            """;

    /** M3.10a: the check's read, run by {@link SessionCheckConnections} on its own pool (no lock, auto-commit). */
    private static final String STILL_VALID_READ = """
            SELECT s.binding, s.idle_deadline, s.absolute_deadline, s.ended_at, u.enabled AS user_active
              FROM user_session s
              JOIN app_user u ON u.id = s.user_id
             WHERE s.id = :id
            """;

    /** What {@link #stillValid} answers (main-application plan M3.10a). */
    enum Validity {
        /** Live, the same binding, both deadlines after the time read once the row was, the user active. */
        VALID,
        /** Ended, past a deadline, unknown, or its user not active. */
        ENDED,
        /** Live, but the binding differs (another lifetime's tab; M3.11a answers it as an ended session, G4). */
        CHANGED,
        /** No connection or no answer within the check pool's limits: never valid (fail closed). */
        UNAVAILABLE
    }

    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final SessionProperties properties;
    private final SessionHooks hooks;
    private final SessionClock clock;
    private final SessionCheckConnections checkConnections;
    private final TransactionTemplate required;
    private final TransactionTemplate requiresNew;
    private final TransactionTemplate mandatory;
    private final TransactionTemplate readOnly;

    SessionService(
            JdbcClient jdbc,
            ApplicationEventPublisher events,
            SessionProperties properties,
            SessionHooks hooks,
            SessionClock clock,
            SessionCheckConnections checkConnections,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.events = events;
        this.properties = properties;
        this.hooks = hooks;
        this.clock = clock;
        this.checkConnections = checkConnections;
        this.required = new TransactionTemplate(transactionManager);
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.mandatory = new TransactionTemplate(transactionManager);
        this.mandatory.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
    }

    /**
     * Starts a lifetime for an active user, in one transaction: the user's row read {@code FOR SHARE} and required
     * active; the session of the cookie the browser still carries, if any, ended ({@code REPLACED} if live, {@code IDLE}
     * or {@code EXPIRED} if past a deadline and not yet ended); the new row inserted; {@code SIGNED_IN} recorded.
     *
     * @param replacedToken the session cookie the browser sent with the sign-in, or null
     * @throws SessionStartRefusedException if the user is unknown or not active; nothing is written
     */
    StartedSession start(UUID userId, SessionMethod method, String replacedToken, Instant at) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(method, "method");
        Instant now = atDatabasePrecision(Objects.requireNonNull(at, "now"));
        return own(required, status -> {
            Boolean enabled = jdbc.sql(USER_FOR_SHARE)
                    .param("user", userId)
                    .query(Boolean.class)
                    .optional()
                    .orElse(null);
            if (!Boolean.TRUE.equals(enabled)) {
                throw new SessionStartRefusedException();
            }
            Optional<byte[]> replaced = SessionTokens.hash(replacedToken);
            if (replaced.isPresent()) {
                for (LiveRow old : jdbc.sql(LIVE_BY_TOKEN_FOR_UPDATE)
                        .param("tokenHash", replaced.get())
                        .query(SessionService::liveRow)
                        .list()) {
                    endLocked(
                            old.id(),
                            old.userId(),
                            expiredReason(old, now).orElse(SessionEndReason.REPLACED),
                            false,
                            now);
                }
            }
            hooks.beforeStartInserts(userId);
            UUID id = UuidV7.next();
            String token = SessionTokens.newValue();
            String binding = SessionTokens.newValue();
            Instant absolute = now.plus(properties.absoluteLifetime());
            Instant idle = earlier(now.plus(properties.idleTimeout()), absolute);
            jdbc.sql(INSERT)
                    .param("id", id)
                    .param("tokenHash", SessionTokens.hash(token).orElseThrow())
                    .param("user", userId)
                    .param("method", method.name())
                    .param("binding", binding)
                    .param("now", utc(now))
                    .param("idle", utc(idle))
                    .param("absolute", utc(absolute))
                    .update();
            events.publishEvent(new SessionStarted(eventId("start", id), id, userId, method, now));
            return new StartedSession(id, token, binding, idle, absolute);
        });
    }

    /**
     * Whether the session of {@code token} may be used now: a plain read, no lock, of the session joined to its user.
     * Admitted only if the session is live, the user is active and both deadlines are after {@code now}. A session whose
     * user is not active is refused first, without any write (even if it is also past a deadline); a session past a
     * deadline is ended in a new transaction ({@link #expire}) and answered {@code ENDED}.
     *
     * <p>It judges the instant the request arrived: {@code at} is taken before this read, so a request that arrived before
     * a deadline is admitted, and a wait for a connection of the main pool is not counted. That is meant, and not the
     * fault {@link #stillValid} avoids: every write is checked again at its commit, by the time read then. An unaudited
     * read is not checked again: it may answer after the deadline, for that one request; an end or a disabling during the
     * wait is seen, since the row is read after it.
     */
    Admission admit(String token, Instant at) {
        Instant now = atDatabasePrecision(Objects.requireNonNull(at, "now"));
        Optional<byte[]> hash = SessionTokens.hash(token);
        if (hash.isEmpty()) {
            return Admission.refused(AdmissionOutcome.UNKNOWN);
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            Optional<AdmissionRow> found = readOnly.execute(status -> jdbc.sql(ADMISSION_READ)
                    .param("tokenHash", hash.get())
                    .query(SessionService::admissionRow)
                    .optional());
            if (found == null || found.isEmpty() || found.get().endedAt() != null) {
                return Admission.refused(AdmissionOutcome.UNKNOWN);
            }
            AdmissionRow row = found.get();
            // First, and with no write: section 5a (c), "a session whose user is not ACTIVE is refused (401) without
            // being ended by admit" (the disable has already ended it; a row that escaped is left to the reaper).
            if (!row.userActive()) {
                return Admission.refused(AdmissionOutcome.USER_NOT_ACTIVE);
            }
            if (expiredReason(row.idleDeadline(), row.absoluteDeadline(), now).isPresent()) {
                hooks.afterAdmitFoundExpired(row.id());
                if (expire(row.id(), now)) {
                    return Admission.refused(AdmissionOutcome.ENDED);
                }
                continue; // renewed between the read and the lock: read it again, once
            }
            return new Admission(
                    AdmissionOutcome.ADMITTED,
                    new AdmittedSession(
                            row.id(),
                            row.userId(),
                            row.method(),
                            row.binding(),
                            now,
                            row.idleDeadline(),
                            row.absoluteDeadline()));
        }
        return Admission.refused(AdmissionOutcome.ENDED);
    }

    /**
     * Records use of the session: locks and reloads the row; ends it if it is past a deadline; refuses a different
     * binding without writing; otherwise moves {@code last_activity_at} forward only and sets the idle deadline to the
     * new activity plus the idle limit, never past the absolute deadline. Its own transaction, committed before the
     * answer.
     *
     * <p>A wrong binding is refused before the deadlines are looked at, so a caller with the wrong binding causes no
     * write, not even the end of an expired row (left to the next admission or the reaper; for the next erratum to
     * section 5a, whose text reloads, ends, then compares).
     *
     * @param now the session clock's time ({@link SessionClock#now()}) taken at this call, never the request's admission
     *     time or any earlier reading: a stale time could renew a session whose idle deadline has already passed in
     *     real time (unit M3-U4, review 1, code finding 5; the parameter stays, as the plan's contract has it)
     */
    Activity recordActivity(UUID sessionId, String binding, Instant now) {
        Objects.requireNonNull(sessionId, "sessionId");
        return recordActivityAt(sessionId, binding, atDatabasePrecision(Objects.requireNonNull(now, "now")));
    }

    private Activity recordActivityAt(UUID sessionId, String binding, Instant now) {
        return own(requiresNew, status -> {
            Optional<LockedRow> found = jdbc.sql(ROW_FOR_UPDATE)
                    .param("id", sessionId)
                    .query(SessionService::lockedRow)
                    .optional();
            hooks.afterActivityLocked(sessionId);
            if (found.isEmpty()) {
                return Activity.of(ActivityOutcome.UNKNOWN);
            }
            LockedRow row = found.get();
            if (row.endedAt() != null) {
                return Activity.of(ActivityOutcome.ENDED);
            }
            if (!sameBinding(row.binding(), binding)) {
                return Activity.of(ActivityOutcome.CHANGED);
            }
            Optional<SessionEndReason> expired = expiredReason(row.idleDeadline(), row.absoluteDeadline(), now);
            if (expired.isPresent()) {
                endLocked(row.id(), row.userId(), expired.get(), false, now);
                return Activity.of(ActivityOutcome.ENDED);
            }
            return jdbc.sql(RENEW)
                    .param("now", utc(now))
                    .param("idleSeconds", (double) properties.idleTimeout().toSeconds())
                    .param("id", sessionId)
                    .query((rs, n) -> new Activity(
                            ActivityOutcome.RENEWED, instant(rs, "idle_deadline"), instant(rs, "absolute_deadline")))
                    .single();
        });
    }

    /**
     * Ends the session for {@code reason}, in its own transaction, under the row lock: if it is already ended,
     * nothing; else {@code ended_at}, the reason, the token hash cleared and the {@code SIGNED_OUT} row, together.
     *
     * @return true if this call ended it
     */
    boolean end(UUID sessionId, SessionEndReason reason, Instant at) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(reason, "reason");
        Instant now = atDatabasePrecision(Objects.requireNonNull(at, "now"));
        return Boolean.TRUE.equals(own(requiresNew, status -> {
            Optional<LockedRow> found = jdbc.sql(ROW_FOR_UPDATE)
                    .param("id", sessionId)
                    .query(SessionService::lockedRow)
                    .optional();
            if (found.isEmpty() || found.get().endedAt() != null) {
                return false;
            }
            endLocked(sessionId, found.get().userId(), reason, false, now);
            return true;
        }));
    }

    /**
     * Ends every live session of {@code userId} for {@code reason} inside the caller's transaction (a disable's, section
     * 5a (i)): the rows locked {@code FOR UPDATE} in ascending id order, each ended with its {@code SIGNED_OUT} row. If
     * the caller rolls back, none is ended.
     *
     * @return how many sessions were ended
     * @throws org.springframework.transaction.IllegalTransactionStateException outside a transaction
     */
    int endAllFor(UUID userId, SessionEndReason reason) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(reason, "reason");
        Integer ended = mandatory.execute(status -> {
            Instant now = atDatabasePrecision(clock.now());
            List<UUID> live = jdbc.sql(LIVE_OF_USER_FOR_UPDATE)
                    .param("user", userId)
                    .query(UUID.class)
                    .list();
            for (UUID id : live) {
                endLocked(id, userId, reason, false, now);
            }
            return live.size();
        });
        return ended == null ? 0 : ended;
    }

    /**
     * Ends every live session past a deadline at {@code now} (the reason by the deadlines' order:
     * {@link #expiredReason}), as system events, taking rows {@code FOR UPDATE SKIP LOCKED} in ascending id order, in transactions
     * of at most {@value #REAP_BATCH}; then deletes the ended rows older than the retention. A row another call holds is
     * skipped and left to that call or to the next pass.
     */
    Reaped reap(Instant at) {
        Instant now = atDatabasePrecision(Objects.requireNonNull(at, "now"));
        int ended = 0;
        while (true) {
            int[] batch = own(requiresNew, status -> {
                List<LiveRow> rows = jdbc.sql(EXPIRED_FOR_UPDATE_SKIP_LOCKED)
                        .param("now", utc(now))
                        .param("limit", REAP_BATCH)
                        .query(SessionService::liveRow)
                        .list();
                int endedHere = 0;
                for (LiveRow row : rows) {
                    // The SQL and this check compare the same microsecond instant, so they agree; a row the check does
                    // not find expired is skipped (left to the next pass), never thrown on, so that the start-up run
                    // cannot stop the application over it (unit M3-U4, review 1, code finding 2).
                    Optional<SessionEndReason> reason = expiredReason(row, now);
                    if (reason.isEmpty()) {
                        continue;
                    }
                    hooks.beforeReapEnds(row.id());
                    if (endLocked(row.id(), row.userId(), reason.get(), true, now)) {
                        endedHere++;
                    }
                }
                return new int[] {rows.size(), endedHere};
            });
            int read = batch == null ? 0 : batch[0];
            int endedHere = batch == null ? 0 : batch[1];
            ended += endedHere;
            // A short batch is the last; a full one that ended nothing would only read the same rows again.
            if (read < REAP_BATCH || endedHere == 0) {
                break;
            }
        }
        Integer deleted = own(
                requiresNew,
                status -> jdbc.sql(DELETE_ENDED)
                        .param("cutoff", utc(now.minus(properties.endedRetention())))
                        .update());
        return new Reaped(ended, deleted == null ? 0 : deleted);
    }

    /**
     * Whether an admitted session may still commit a write (main-application plan M3.10a; M3.11a's commit guard calls
     * it before every commit of a request's write): one plain read, no lock, on the session-check connections' own pool
     * ({@code READ COMMITTED}, auto-commit, read-only), never on the business transaction's connection, so it sees every
     * sign-out, end and deactivation committed up to that moment, whatever that transaction's snapshot. Writes nothing:
     * a session past a deadline is answered {@code ENDED} here and ended by the next admission or the reaper.
     *
     * <p><b>The time is read here, after the row</b> (Codex's re-check of unit M3-U4, 28 Dec 2026): the read may wait for
     * a check connection and for the database, and a deadline may pass meanwhile. A time taken before that wait, by this
     * method or by its caller, would answer {@code VALID} for a session that is past its deadline when the answer is
     * given, so no caller passes one.
     *
     * @param admittedAt the request's admission time; the commit guard measures the request budget from it itself (not
     *     used here)
     */
    Validity stillValid(UUID sessionId, String binding, Instant admittedAt) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(admittedAt, "admittedAt");
        return switch (checkConnections.read(STILL_VALID_READ, sessionId)) {
            case SessionCheckConnections.Unavailable unavailable -> Validity.UNAVAILABLE;
            case SessionCheckConnections.Missing missing -> Validity.ENDED;
            case SessionCheckConnections.Found found -> {
                SessionCheckRow row = found.row();
                Instant now = atDatabasePrecision(clock.now());
                if (row.endedAt() != null
                        || !row.userActive()
                        || expiredReason(row.idleDeadline(), row.absoluteDeadline(), now)
                                .isPresent()) {
                    yield Validity.ENDED;
                }
                yield sameBinding(row.binding(), binding) ? Validity.VALID : Validity.CHANGED;
            }
        };
    }

    /**
     * One of the service's own transactions, marked so the commit guard of M3.11a does not check it (section 5a (c),
     * "Exempt (the recursion rule)"): every transaction this service begins, except {@code admit}'s read-only one, which
     * no guard checks, and {@code endAllFor}'s, which joins its caller's and begins none.
     */
    private static <T> T own(TransactionTemplate template, TransactionCallback<T> work) {
        return SessionTransactionMarker.exempt(() -> template.execute(work));
    }

    // ---- inside a transaction ----

    /**
     * Ends a session found past a deadline by {@link #admit}, in a new transaction: locks and reloads the row and
     * rechecks it.
     *
     * @return true if the row is ended now (by this call or another); false if it was renewed meanwhile
     */
    private boolean expire(UUID sessionId, Instant now) {
        return Boolean.TRUE.equals(own(requiresNew, status -> {
            Optional<LockedRow> found = jdbc.sql(ROW_FOR_UPDATE)
                    .param("id", sessionId)
                    .query(SessionService::lockedRow)
                    .optional();
            if (found.isEmpty() || found.get().endedAt() != null) {
                return true;
            }
            LockedRow row = found.get();
            Optional<SessionEndReason> expired = expiredReason(row.idleDeadline(), row.absoluteDeadline(), now);
            if (expired.isEmpty()) {
                return false;
            }
            endLocked(row.id(), row.userId(), expired.get(), false, now);
            return true;
        }));
    }

    /**
     * Ends a row the current transaction has locked, and publishes its end once. {@code byReaper} marks the reaper's
     * ends, published as {@link SessionReaped}, a system event with no actor (Amendment 27 (h)); every other end is a
     * {@link SessionEnded} naming the session's user. Both carry the same derived event id, so at most one audit row
     * is written per lifetime whichever is published.
     */
    private boolean endLocked(UUID sessionId, UUID userId, SessionEndReason reason, boolean byReaper, Instant now) {
        int updated = jdbc.sql(END)
                .param("now", utc(now))
                .param("reason", reason.name())
                .param("id", sessionId)
                .update();
        if (updated != 1) {
            return false;
        }
        if (byReaper) {
            events.publishEvent(new SessionReaped(eventId("end", sessionId), sessionId, userId, reason, now));
        } else {
            events.publishEvent(new SessionEnded(eventId("end", sessionId), sessionId, userId, reason, now));
        }
        return true;
    }

    // ---- rules ----

    private static Optional<SessionEndReason> expiredReason(LiveRow row, Instant now) {
        return expiredReason(row.idleDeadline(), row.absoluteDeadline(), now);
    }

    /**
     * None while both deadlines are after {@code now}. Otherwise the reason is decided by the deadlines' order, not by
     * when the end is found (Errata G3, "decided here" for M3.10): {@code IDLE} when the idle deadline came before the
     * absolute one ({@code idle_deadline < absolute_deadline}), {@code EXPIRED} when they are equal (activity had
     * brought the idle deadline to the cap). So a session that went idle and is found only after its absolute deadline
     * (the reaper down, or the start-up run after downtime) is still recorded {@code IDLE}.
     */
    static Optional<SessionEndReason> expiredReason(Instant idleDeadline, Instant absoluteDeadline, Instant now) {
        if (now.isBefore(idleDeadline) && now.isBefore(absoluteDeadline)) {
            return Optional.empty();
        }
        return Optional.of(idleDeadline.isBefore(absoluteDeadline) ? SessionEndReason.IDLE : SessionEndReason.EXPIRED);
    }

    /** Compared in constant time; a missing binding never matches. */
    private static boolean sameBinding(String stored, String given) {
        if (given == null) {
            return false;
        }
        return MessageDigest.isEqual(
                stored.getBytes(StandardCharsets.US_ASCII), given.getBytes(StandardCharsets.US_ASCII));
    }

    /** A name-based id for the audit event of a session's start or end: the same for every attempt. */
    static UUID eventId(String kind, UUID sessionId) {
        return UUID.nameUUIDFromBytes(("user-session:" + kind + ":" + sessionId).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * {@code now} truncated to the microsecond, the precision of {@code timestamptz}, at every entry that takes a time
     * (unit M3-U4, review 1, code finding 2). PgJDBC rounds a time with 500 nanoseconds or more past a microsecond up to
     * the next one, so without this the SQL ({@code deadline <= :now}, rounded) and the Java check
     * ({@code now.isBefore(deadline)}, exact) could disagree by a microsecond, and an answer's deadlines could differ
     * from the row's. Truncated, every comparison and every stored time uses the same instant.
     */
    static Instant atDatabasePrecision(Instant now) {
        return now.truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant earlier(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    // ---- rows ----

    private record LiveRow(UUID id, UUID userId, Instant idleDeadline, Instant absoluteDeadline) {}

    /** A row read under its lock. Its {@code toString()} masks the binding (a value never logged, section 5a (c)). */
    private record LockedRow(
            UUID id,
            UUID userId,
            String binding,
            Instant lastActivityAt,
            Instant idleDeadline,
            Instant absoluteDeadline,
            Instant endedAt) {

        @Override
        public String toString() {
            return "LockedRow[id=" + id + ", userId=" + userId + ", binding=******, idleDeadline=" + idleDeadline
                    + ", absoluteDeadline=" + absoluteDeadline + ", endedAt=" + endedAt + "]";
        }
    }

    /** The admission's read. Its {@code toString()} masks the binding, as {@link LockedRow}'s does. */
    private record AdmissionRow(
            UUID id,
            UUID userId,
            SessionMethod method,
            String binding,
            Instant idleDeadline,
            Instant absoluteDeadline,
            Instant endedAt,
            boolean userActive) {

        @Override
        public String toString() {
            return "AdmissionRow[id=" + id + ", userId=" + userId + ", method=" + method + ", binding=******, endedAt="
                    + endedAt + ", userActive=" + userActive + "]";
        }
    }

    private static LiveRow liveRow(ResultSet rs, int row) throws SQLException {
        return new LiveRow(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                instant(rs, "idle_deadline"),
                instant(rs, "absolute_deadline"));
    }

    private static LockedRow lockedRow(ResultSet rs, int row) throws SQLException {
        return new LockedRow(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("binding"),
                instant(rs, "last_activity_at"),
                instant(rs, "idle_deadline"),
                instant(rs, "absolute_deadline"),
                instant(rs, "ended_at"));
    }

    private static AdmissionRow admissionRow(ResultSet rs, int row) throws SQLException {
        return new AdmissionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                SessionMethod.valueOf(rs.getString("method")),
                rs.getString("binding"),
                instant(rs, "idle_deadline"),
                instant(rs, "absolute_deadline"),
                instant(rs, "ended_at"),
                rs.getBoolean("enabled"));
    }
}
