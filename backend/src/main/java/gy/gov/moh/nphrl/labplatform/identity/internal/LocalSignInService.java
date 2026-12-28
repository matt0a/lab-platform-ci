package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefusalReason;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.StartedSession;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * The local session sign-in (main-application plan M3.11, section 5a (c) and (g)): the password is checked as the
 * legacy login checks it ({@link LoginService#verify}: the limiter, the gate, the dummy hash, the same 401 for every
 * refusal), a refused known account is recorded through {@link SignInAudit} ({@code WRONG_PASSWORD},
 * {@code DISABLED}), and then {@link SessionService#start} begins the lifetime, ending the session of the cookie the
 * browser still carries. If {@code start} refuses (the account was disabled in between), that is a {@code DISABLED}
 * refusal too, recorded the same way, and the answer is the same 401.
 *
 * <p>No transaction is held here: the password check holds none, {@code start} runs its own, and each refusal row is
 * committed in its own before the refusal is thrown. Nothing is logged.
 */
@Service
@ConditionalOnLocalIdentityMode
class LocalSignInService {

    private final LoginService logins;
    private final SignInAudit signInAudit;
    private final SessionService sessions;
    private final SessionClock clock;
    private final SessionHooks hooks;

    LocalSignInService(
            LoginService logins,
            SignInAudit signInAudit,
            SessionService sessions,
            SessionClock clock,
            SessionHooks hooks) {
        this.logins = logins;
        this.signInAudit = signInAudit;
        this.sessions = sessions;
        this.clock = clock;
        this.hooks = hooks;
    }

    /**
     * @param replacedToken the session cookie the browser sent with the sign-in, or null
     * @throws org.springframework.web.ErrorResponseException 401, 429 or 503, as the legacy login
     */
    SignedIn signIn(String username, String password, String replacedToken) {
        AppUser user = logins.verify(username, password, signInAudit::refused);
        hooks.afterSignInVerified(user.getId());
        StartedSession started;
        try {
            started = sessions.start(user.getId(), SessionMethod.LOCAL, replacedToken, clock.now());
        } catch (SessionStartRefusedException refused) {
            signInAudit.refused(user.getId(), SignInRefusalReason.DISABLED);
            throw LoginProblems.failed();
        }
        return new SignedIn(started, user.getUsername(), user.getDisplayName());
    }

    /**
     * A session just started for a user. {@link #toString()} masks the session's token and binding (through
     * {@link StartedSession}) and the username.
     */
    record SignedIn(StartedSession session, String username, String displayName) {

        SignedIn {
            Objects.requireNonNull(session, "session");
        }

        @Override
        public String toString() {
            return "SignedIn[session=" + session + ", username=******, displayName=" + displayName + "]";
        }
    }
}
