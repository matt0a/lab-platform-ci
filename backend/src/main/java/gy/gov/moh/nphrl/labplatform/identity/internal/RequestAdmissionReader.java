package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.RequestAdmission;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link RequestAdmission} from the admitted session of this thread's request ({@link AdmittedRequests}; main-application
 * plan 5c, step S5.10p, Erratum 6's E177). Reads two thread-locals, the session's clock and one setting; it reads no
 * database and logs nothing.
 *
 * <p><b>The same requests as the commit guard covers.</b> An admitted session answers only while a user scope is open, by
 * {@link AdmittedRequestCommitGuard}'s own check: the thread's admitted session stays set when a task or a system scope is
 * opened on the request thread, and that work is not the request's. The check is written again here and not shared,
 * because {@code CommitGuardConstructionTest} pins every call the guard's own decision makes.
 *
 * <p>{@code CurrentRequest.admittedSession()} is not used: it reads the request attribute that the session repository
 * sets before {@link AccessContextFilter} has accepted the session.
 */
@Component
final class RequestAdmissionReader implements RequestAdmission {

    private final SessionClock clock;
    private final Duration budget;

    RequestAdmissionReader(SessionClock clock, RequestBudgetProperties properties) {
        this.clock = clock;
        this.budget = properties.requestBudget();
    }

    @Override
    public Optional<Duration> sinceAdmission() {
        AdmittedSession admitted = AdmittedRequests.current();
        if (admitted == null || !inUserScope()) {
            return Optional.empty();
        }
        Duration since = Duration.between(admitted.admittedAt(), clock.now());
        // The session's clock is a wall clock: a step back since the admission would give a negative time.
        return Optional.of(since.isNegative() ? Duration.ZERO : since);
    }

    @Override
    public Duration requestBudget() {
        return budget;
    }

    private static boolean inUserScope() {
        return AccessContextHolder.current()
                .map(context -> context.scope() instanceof ExecutionScope.UserScope)
                .orElse(false);
    }
}
