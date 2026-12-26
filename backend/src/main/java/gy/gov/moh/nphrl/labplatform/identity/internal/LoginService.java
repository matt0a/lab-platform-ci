package gy.gov.moh.nphrl.labplatform.identity.internal;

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
            throw LoginProblems.failed(); // the reservation stays: it was a failed attempt
        }

        limiter.succeeded(key);
        AppUser accepted = user.get();
        return new LoginResult(tokenIssuer.issue(accepted.getId()), accepted.getUsername(), accepted.getDisplayName());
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
