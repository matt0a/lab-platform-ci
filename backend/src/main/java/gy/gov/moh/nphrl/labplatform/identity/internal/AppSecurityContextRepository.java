package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Admission;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmissionOutcome;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.stereotype.Component;

/**
 * The only place a security context is loaded or saved (main-application plan M3.11, section 5a (c), Amendment 23 (s);
 * research record M3.3 item 15). Wired with {@code securityContext(s -> s.securityContextRepository(this))} on the API
 * chain, which stays {@code STATELESS}: no servlet session is read or created here.
 *
 * <p><b>Loading.</b> A request's context is loaded lazily, at most once: the first filter that asks for it (the
 * authorisation filter, the tab-binding filter of M3.12, {@link #containsContext}) triggers one
 * {@link SessionService#admit} of the session cookie's value, with three exceptions. <b>A cookie is first loaded only on
 * a REQUEST dispatch</b> (Codex's review of unit M3-U5c, round 2): the CSRF filter does not run on an ERROR or an ASYNC
 * dispatch, and a request that Spring's firewall rejects reaches its ERROR dispatch without having passed it, so a
 * forged form {@code POST} could otherwise have its victim's session looked at, and ended if it was past a deadline. An
 * admission already made for the request is kept on its later dispatches. A public request
 * ({@link SecurityConfiguration#isPublic}, by its path) is not admitted at all; nor is a request with both credentials
 * ({@link SecurityConfiguration#carriesBothCredentials}). An admitted session gives an
 * {@link AppSessionAuthentication}; anything else (no cookie, an unknown or ended token, a session past a deadline, a
 * user not active) gives an empty context, so the request is anonymous and a protected path answers 401, with one
 * exception: the ERROR dispatch of a request that its bearer token authenticated (compatibility C1) gets the context
 * Spring Security's bearer token filter saved for that request, as before M3.11, so a failing request answers its error
 * (500) and not 401 (the unit's full run, {@code ServletContainerLoggingIT} case 12). What was found
 * is kept as a request attribute: the admitted session (the binding filter compares its binding; M3.11a records it on
 * the thread) or the fact that a cookie was refused (the entry point then answers {@code /problems/session-ended}).
 *
 * <p><b>Saving</b> ((s), the rows built in M3.11; the OIDC rows come in M3.16):
 *
 * <table>
 *   <caption>What {@link #saveContext} does</caption>
 *   <tr><th>Authentication</th><th>Outcome</th></tr>
 *   <tr><td>{@link AppSessionAuthentication}</td><td>nothing written: the session row exists (the local sign-in
 *       started it, or the request was admitted)</td></tr>
 *   <tr><td>{@link AppRequestAuthentication}, a username-password token, any other type</td><td>nothing saved; one
 *       fixed WARN line</td></tr>
 *   <tr><td>none, or anonymous</td><td>nothing</td></tr>
 * </table>
 *
 * <p><b>Logging.</b> One fixed WARN line, with no cookie value, token, binding, user or class name.
 */
@Component
class AppSecurityContextRepository implements SecurityContextRepository {

    static final String UNSAVED_WARNING =
            "A security context of a type that is never stored was offered for saving; nothing was saved";

    private static final String LOADED = AppSecurityContextRepository.class.getName() + ".LOADED";

    private static final Logger log = LoggerFactory.getLogger(AppSecurityContextRepository.class);

    /** Where Spring Security's bearer token filter saves its context for the request's later dispatches. */
    private static final RequestAttributeSecurityContextRepository BEARER_CONTEXTS =
            new RequestAttributeSecurityContextRepository();

    private final SessionService sessions;
    private final SessionClock clock;
    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

    AppSecurityContextRepository(SessionService sessions, SessionClock clock) {
        this.sessions = sessions;
        this.clock = clock;
    }

    @Override
    public DeferredSecurityContext loadDeferredContext(HttpServletRequest request) {
        return new Deferred(() -> contextOf(request), contexts);
    }

    /** The pre-6 entry point; delegates to the same load. */
    @Override
    @Deprecated
    @SuppressWarnings("deprecation")
    public SecurityContext loadContext(HttpRequestResponseHolder requestResponseHolder) {
        return contextOf(requestResponseHolder.getRequest());
    }

    @Override
    public void saveContext(SecurityContext context, HttpServletRequest request, HttpServletResponse response) {
        Authentication authentication = (context != null) ? context.getAuthentication() : null;
        if (authentication == null
                || authentication instanceof AnonymousAuthenticationToken
                || authentication instanceof AppSessionAuthentication) {
            return;
        }
        log.warn(UNSAVED_WARNING);
    }

    /** True only for a request whose session cookie was admitted (Amendment 23 (s)). */
    @Override
    public boolean containsContext(HttpServletRequest request) {
        return loaded(request).admission() != null
                && loaded(request).admission().outcome() == AdmissionOutcome.ADMITTED;
    }

    /** The session admitted for this request, or null (none loaded yet, no cookie, or refused). Never loads. */
    static AdmittedSession admittedSession(HttpServletRequest request) {
        if (request.getAttribute(LOADED) instanceof Loaded loaded
                && loaded.admission() != null
                && loaded.admission().outcome() == AdmissionOutcome.ADMITTED) {
            return loaded.admission().session();
        }
        return null;
    }

    /** True when the request carried a session cookie and it was not admitted. Never loads. */
    static boolean sessionRefused(HttpServletRequest request) {
        return request.getAttribute(LOADED) instanceof Loaded loaded
                && loaded.admission() != null
                && loaded.admission().outcome() != AdmissionOutcome.ADMITTED;
    }

    /** Loads (once per request) and returns the admitted session, or null. */
    AdmittedSession admit(HttpServletRequest request) {
        Loaded loaded = loaded(request);
        return loaded.admission() != null && loaded.admission().outcome() == AdmissionOutcome.ADMITTED
                ? loaded.admission().session()
                : null;
    }

    private SecurityContext contextOf(HttpServletRequest request) {
        AdmittedSession admitted = admit(request);
        SecurityContext context = contexts.createEmptyContext();
        if (admitted != null) {
            context.setAuthentication(
                    new AppSessionAuthentication(new AppPrincipal(admitted.userId(), admitted.sessionId())));
            return context;
        }
        if (request.getDispatcherType() == DispatcherType.ERROR) {
            // The ERROR dispatch of a request authenticated by its bearer token (compatibility C1): Spring Security's
            // bearer token filter does not run again on it, and saves its context only in its own request attribute
            // (RequestAttributeSecurityContextRepository, its default). Before M3.11 the chain's repository was that
            // one, so the error dispatch kept the token's authentication and rendered the error (500, Spring Boot's
            // body); with this repository alone it was anonymous and answered 401 (full run of unit M3-U4a,
            // ServletContainerLoggingIT case 12). Only that dispatch, and only the token's own authentication: a
            // REQUEST dispatch never reads the attribute (the saved-context route of A27-U0 stays closed).
            SecurityContext saved = BEARER_CONTEXTS.loadDeferredContext(request).get();
            if (saved != null && saved.getAuthentication() instanceof JwtAuthenticationToken) {
                return saved;
            }
        }
        return context;
    }

    private Loaded loaded(HttpServletRequest request) {
        if (request.getAttribute(LOADED) instanceof Loaded loaded) {
            return loaded;
        }
        String token = SessionCookies.sessionToken(request);
        Loaded loaded;
        if (request.getDispatcherType() != DispatcherType.REQUEST) {
            // Nothing was loaded for this request before, so it may never have passed the CSRF filter. Not told by the
            // method: Tomcat makes every error dispatch a GET, whatever the request was.
            loaded = new Loaded(null);
        } else if (SecurityConfiguration.isPublic(request)) {
            // A public request (the sign-ins, the mode, the CSRF bootstrap) is not admitted on a cookie: it runs in no
            // user scope and no admitted request, so a sign-in's refusal row is never a guarded commit of the session
            // the browser still carries (code review of unit M3-U4a, round 1, finding 5; privacy review, finding 1).
            // The local sign-in reads that cookie itself (CurrentRequest.sessionToken) to end it as REPLACED.
            loaded = new Loaded(null);
        } else if (carriesBothCredentialsOrAnUnreadableHeader(request)) {
            // Never admitted either (the code and privacy reviews of unit M3-U5, round 1, point 1).
            loaded = new Loaded(null);
        } else if (token == null) {
            loaded = new Loaded(
                    SessionCookies.carriesSessionCookie(request) ? Admission.refused(AdmissionOutcome.UNKNOWN) : null);
        } else {
            loaded = new Loaded(sessions.admit(token, clock.now()));
        }
        request.setAttribute(LOADED, loaded);
        return loaded;
    }

    /**
     * Whether the request carries both credentials ({@link SecurityConfiguration#carriesBothCredentials}), or its
     * {@code Authorization} header cannot be read (Spring's firewall wrapper throws on a value it does not allow).
     * Either way no session is admitted. The bearer token resolver refuses such a request where it runs; this keeps the
     * session alone whatever asks for the context first. The exception is not logged: its message holds the header's
     * value.
     */
    private static boolean carriesBothCredentialsOrAnUnreadableHeader(HttpServletRequest request) {
        try {
            return SecurityConfiguration.carriesBothCredentials(request);
        } catch (RequestRejectedException unreadable) {
            return true;
        }
    }

    /**
     * What one request's load found.
     *
     * @param admission null when the request carried no session cookie, or is never admitted
     */
    private record Loaded(Admission admission) {}

    /** Loads on first use, once; an empty context when nothing was admitted. */
    private static final class Deferred implements DeferredSecurityContext {

        private final Supplier<SecurityContext> supplier;
        private final SecurityContextHolderStrategy strategy;
        private SecurityContext context;

        Deferred(Supplier<SecurityContext> supplier, SecurityContextHolderStrategy strategy) {
            this.supplier = supplier;
            this.strategy = strategy;
        }

        @Override
        public SecurityContext get() {
            if (context == null) {
                SecurityContext loaded = supplier.get();
                context = (loaded != null) ? loaded : strategy.createEmptyContext();
            }
            return context;
        }

        @Override
        public boolean isGenerated() {
            return get().getAuthentication() == null;
        }
    }
}
