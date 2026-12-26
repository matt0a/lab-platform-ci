package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.SignInRefusalReason;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessTokenIssuer.IssuedToken;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Username/password login for the MVP's local users (plan §2.5).
 *
 * <ul>
 *   <li>An attempt is first reserved in {@link LoginAttemptLimiter} (normalised username); a full window gets
 *       429 before any database read or password check. The reservation counts as a failure unless the
 *       sign-in succeeds; it is given back if the password could not be checked at all (503 from the gate,
 *       database error), so overload never uses up a user's budget.
 *   <li>Unknown usernames are checked against a dummy BCrypt hash of the same cost, so they take as long as a
 *       wrong password; a disabled user's password is checked too before refusing. All three fail with the
 *       same 401 Problem Details ({@link LoginProblems#failed()}).
 *   <li>Password checks pass through {@link PasswordCheckGate} (global concurrency cap).
 *   <li>No transaction is held while BCrypt runs: the user is read by the repository's own read-only
 *       transaction and the rest touches no database.
 *   <li>Nothing about the attempt is logged except that a username was blocked (without the username).
 * </ul>
 */
@Service
@ConditionalOnLocalIdentityMode
class LoginService {

    private static final Logger log = LoggerFactory.getLogger(LoginService.class);

    private final AppUserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final LoginAttemptLimiter limiter;
    private final PasswordCheckGate passwordCheckGate;
    private final AccessTokenIssuer tokenIssuer;
    private final String dummyHash;

    LoginService(
            AppUserRepository users,
            PasswordEncoder passwordEncoder,
            LoginAttemptLimiter limiter,
            PasswordCheckGate passwordCheckGate,
            AccessTokenIssuer tokenIssuer) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.limiter = limiter;
        this.passwordCheckGate = passwordCheckGate;
        this.tokenIssuer = tokenIssuer;
        // A hash of a random value nobody knows, with the same cost as real hashes.
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * @throws org.springframework.web.ErrorResponseException 401 (credentials not accepted), 429 (too many
     *     attempts for this username) or 503 (too many password checks running)
     */
    LoginResult login(String username, String password) {
        AppUser accepted = verify(username, password, RefusalRecorder.NONE);
        return new LoginResult(tokenIssuer.issue(accepted.getId()), accepted.getUsername(), accepted.getDisplayName());
    }

    /**
     * The credential check both sign-ins share (main-application plan M3.11): the legacy token login (compatibility C1,
     * which records nothing) and the local session sign-in (which records refusals through {@link SignInAudit}). Same
     * limiter, gate, dummy hash and answers as {@link #login}. A refusal of a known account is handed to
     * {@code refusals} ({@code WRONG_PASSWORD} when the password did not match, {@code DISABLED} when it matched and the
     * account is not active) before the 401 is thrown; an unknown username is handed nowhere.
     *
     * @return the accepted, enabled user
     * @throws org.springframework.web.ErrorResponseException 401, 429 or 503, as {@link #login}
     */
    AppUser verify(String username, String password, RefusalRecorder refusals) {
        String key = normalise(username);
        LoginAttemptLimiter.Reservation reservation = limiter.tryReserve(key);
        if (!reservation.granted()) {
            log.warn("Sign-in attempts temporarily blocked for one username after repeated failures");
            throw LoginProblems.tooManyAttempts(reservation.retryAfter());
        }

        Optional<AppUser> user;
        boolean passwordMatches;
        try {
            user = users.findByUsername(key);
            String hash = user.map(AppUser::getPasswordHash).orElse(dummyHash);
            passwordMatches = passwordCheckGate.check(() -> passwordEncoder.matches(password, hash));
        } catch (RuntimeException couldNotVerify) {
            // 503 from the gate, or a database error: no credentials were checked, so this attempt must not
            // count against the username. Only this reservation is given back.
            limiter.cancel(reservation);
            throw couldNotVerify;
        }
        if (user.isEmpty() || !passwordMatches || !user.get().isEnabled()) {
            if (user.isPresent()) {
                refusals.refused(
                        user.get().getId(),
                        passwordMatches ? SignInRefusalReason.DISABLED : SignInRefusalReason.WRONG_PASSWORD);
            }
            throw LoginProblems.failed(); // the reservation stays: it was a failed attempt
        }

        limiter.succeeded(key);
        return user.get();
    }

    /** Where {@link #verify} hands a refusal of a known account (main-application plan M3.11). */
    @FunctionalInterface
    interface RefusalRecorder {

        /** Records nothing (the legacy token login, compatibility C1). */
        RefusalRecorder NONE = (userId, reason) -> {};

        void refused(UUID userId, SignInRefusalReason reason);
    }

    /** Usernames are stored in lower case (V3 CHECK); case and surrounding spaces don't make a new username. */
    static String normalise(String username) {
        return username.strip().toLowerCase(Locale.ROOT);
    }

    /** {@link #toString()} masks the username (the token masks itself). */
    record LoginResult(IssuedToken token, String username, String displayName) {

        @Override
        public String toString() {
            return "LoginResult[token=" + token + ", username=******, displayName=" + displayName + "]";
        }
    }
}
