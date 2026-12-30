package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.AuthorizationServiceException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.filter.DelegatingFilterProxy;

/**
 * Deliberately wrong test-only classes for {@code ScopingArchitectureTest}'s rules on reaching the request filter
 * without naming it, on making up the authentication it reads (code review of A27-U0, round 4), and on using Spring
 * Security at all outside the reviewed classes (round 5). Never instantiated;
 * never Spring beans; synthetic values only. In {@code identity.internal} because the converter is package-private.
 */
public final class SecurityChainViolationFixtures {

    private SecurityChainViolationFixtures() {}

    /**
     * Wrong (Codex's route, round 4): takes the real filters from the injected chain and runs the request filter as a
     * plain {@code Filter}, never naming its type.
     */
    public static class RogueChainWalker {
        void run(SecurityFilterChain chain, ServletRequest request, ServletResponse response, FilterChain next)
                throws IOException, ServletException {
            for (Filter filter : chain.getFilters()) {
                if (filter.getClass().getSimpleName().equals("AccessContextFilter")) {
                    filter.doFilter(request, response, next);
                }
            }
        }
    }

    /** Wrong: the same discovery through a method reference. */
    public static class RogueChainWalkerByReference {
        Supplier<List<Filter>> filters(SecurityFilterChain chain) {
            return chain::getFilters;
        }
    }

    /** Wrong: walks the whole proxy's chains. */
    public static class RogueProxyWalker {
        int count(FilterChainProxy proxy) {
            return proxy.getFilterChains().size();
        }
    }

    /** Wrong: reaches a servlet filter through its registration. */
    public static class RogueRegistrationUser {
        Filter filter(FilterRegistrationBean<?> registration) {
            return registration.getFilter();
        }
    }

    /** Wrong: puts a made-up authentication into the security context. */
    public static class RogueSecurityContext {
        void pretend(Jwt madeUp) {
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(madeUp));
        }
    }

    /** Wrong: the same through the holder's strategy and a context it built, never naming the holder. */
    public static class RogueStrategyUser {
        void pretend(SecurityContextHolderStrategy strategy, SecurityContext context) {
            strategy.setContext(context);
        }
    }

    /** Wrong: makes an authentication. */
    public static class RogueAuthentication {
        Object make(Jwt madeUp) {
            return new JwtAuthenticationToken(madeUp);
        }
    }

    /** Wrong: the same through a constructor reference. */
    public static class RogueAuthenticationByReference {
        Function<Jwt, JwtAuthenticationToken> maker() {
            return JwtAuthenticationToken::new;
        }
    }

    /**
     * Wrong (Codex's round 5 route): saves a made-up authentication on the request through Spring's own servlet
     * wrapper, then runs the whole security chain as a plain {@code Filter}; until main-application plan M3.11 the chain
     * loaded the saved context before the request filter (since M3.11 its only repository is the session repository,
     * which does not: {@code AccessContextFilterIT}). None of the four narrower rules sees it; the deny-by-default rule
     * does. Lives in
     * {@code identity.internal} on purpose: a reviewed entry given as a package would excuse it.
     */
    public static class RogueSavedContextLogin {
        /** Public so that {@code AccessContextFilterIT} can run the sequence for real (test code, not production). */
        public void run(
                Filter securityChain,
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain next,
                Jwt madeUp)
                throws IOException, ServletException {
            JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
            SecurityContextHolderAwareRequestFilter wrapper = new SecurityContextHolderAwareRequestFilter();
            wrapper.setSecurityContextRepository(new RequestAttributeSecurityContextRepository());
            wrapper.setAuthenticationManager(authentication -> converter.convert(madeUp));
            wrapper.afterPropertiesSet();
            wrapper.doFilter(request, response, (wrapped, unused) -> {
                ((HttpServletRequest) wrapped).login("synthetic", "synthetic");
                securityChain.doFilter(wrapped, response, next);
            });
        }
    }

    /**
     * Wrong: an authentication manager of its own, which could be handed to such a wrapper. Its ties to Spring Security
     * are inheritance and its method's signature; it calls nothing, so it pins that the deny-by-default rule reads every
     * dependency, not calls alone.
     */
    public static class RogueAuthenticationManager implements AuthenticationManager {
        @Override
        public Authentication authenticate(Authentication authentication) {
            return authentication;
        }
    }

    /** Wrong: a type of the {@code access} package that the harmless list does not name; the list is exact. */
    public static class RogueUnlistedAccessType {
        AuthorizationServiceException held;
    }

    /** Wrong: a concrete chain's {@code getFilters} (round 5, suggestion 3: the subtype branch on its own). */
    public static class RogueConcreteChainWalker {
        List<Filter> filters(DefaultSecurityFilterChain chain) {
            return chain.getFilters();
        }
    }

    /** Wrong: the proxy's {@code getFilters(String)} (the proxy's lookup branch on its own). */
    public static class RogueProxyFilterLookup {
        List<Filter> filters(FilterChainProxy proxy) {
            return proxy.getFilters("/api/v1/me");
        }
    }

    /** Wrong: holds a {@code DelegatingFilterProxy}, and nothing else of the chain (that branch on its own). */
    public static class RogueDelegatingProxyHolder {
        DelegatingFilterProxy proxy;
    }

    /** Wrong: a permission check whose expression reaches into the security context through SpEL. */
    public static class RogueExpression {
        @PreAuthorize("T(org.springframework.security.core.context.SecurityContextHolder).getContext() != null")
        void act() {}
    }

    /** Wrong: has the converter make one, never naming a constructor of an authentication. */
    public static class RogueConverterUser {
        Object make(Jwt madeUp) {
            return new GrantsJwtAuthenticationConverter().convert(madeUp);
        }
    }

    /**
     * Wrong (main-application plan M3.9, Errata G9): a second, unlisted declaration of a password encoder, of the kind
     * {@code LocalSignInConfiguration} is reviewed for; outside the {@code local} mode's condition it would put a
     * password check into an {@code oidc} start.
     */
    public static class RoguePasswordEncoderDeclaration {
        PasswordEncoder passwordEncoder() {
            return new BCryptPasswordEncoder();
        }
    }

    /**
     * Wrong (main-application plan M3.10, Errata G9): a second, unlisted {@code AuthenticationException}, of the kind
     * {@code SessionStartRefusedException} is reviewed for; a refusal type outside the list could carry a principal or a
     * value into the failure handler unreviewed.
     */
    public static class RogueSessionRefusal extends AuthenticationException {
        RogueSessionRefusal() {
            super("synthetic");
        }
    }

    /**
     * Wrong (main-application plan M3.11, Errata G9): a second, unlisted {@code SecurityContextRepository}, of the kind
     * {@code AppSecurityContextRepository} is reviewed for; wired into a chain it could load a context from anything.
     */
    public static class RogueContextRepository implements SecurityContextRepository {
        @Override
        public SecurityContext loadContext(
                org.springframework.security.web.context.HttpRequestResponseHolder requestResponseHolder) {
            return null;
        }

        @Override
        public void saveContext(SecurityContext context, HttpServletRequest request, HttpServletResponse response) {}

        @Override
        public boolean containsContext(HttpServletRequest request) {
            return false;
        }
    }

    /**
     * Wrong (main-application plan M3.11, Errata G9): a second, unlisted token type, of the kind
     * {@code AppSessionAuthentication} and {@code AppRequestAuthentication} are reviewed for.
     */
    public static class RogueAuthenticationToken extends AbstractAuthenticationToken {
        RogueAuthenticationToken() {
            super(List.of());
        }

        @Override
        public Object getCredentials() {
            return null;
        }

        @Override
        public Object getPrincipal() {
            return "synthetic";
        }
    }

    /**
     * Wrong (main-application plan M3.12j, Errata G9): a second, unlisted {@code CsrfTokenRepository}, of the kind
     * {@code AppCsrfTokenRepository} is reviewed for; wired into a chain it could accept any token.
     */
    public static class RogueCsrfTokenRepository implements CsrfTokenRepository {
        @Override
        public CsrfToken generateToken(HttpServletRequest request) {
            return null;
        }

        @Override
        public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {}

        @Override
        public CsrfToken loadToken(HttpServletRequest request) {
            return null;
        }
    }

    /**
     * Wrong (main-application plan M3.12j, Errata G9): a second, unlisted {@code CsrfTokenRequestHandler}, of the kind
     * {@code AppCsrfTokenRequestHandler} is reviewed for; it answers the expected token whatever the request sent.
     */
    public static class RogueCsrfTokenRequestHandler implements CsrfTokenRequestHandler {
        @Override
        public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> token) {}

        @Override
        public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
            return token.getToken();
        }
    }

    /** Wrong (M3-U5c, review round 3): a second, unlisted firewall; as the one bean it could let any request through. */
    public static class RogueFirewall extends StrictHttpFirewall {
        public RogueFirewall() {
            setAllowedHeaderValues(value -> true);
        }
    }

    /**
     * Wrong (privacy confirm of unit M3-U5): it never calls the session service, and hands out its {@code end} as a method
     * reference, for whoever holds it to end any session at any time.
     */
    public static final class RogueSessionServiceReference {

        /** The shape of {@code SessionService.end}. */
        public interface End {
            void end(UUID sessionId, SessionEndReason reason, Instant now);
        }

        private final SessionService sessions;

        RogueSessionServiceReference(SessionService sessions) {
            this.sessions = sessions;
        }

        End handsOutTheEnd() {
            return sessions::end;
        }
    }

    /**
     * Wrong (main-application plan M3.12, Errata G9): a second, unlisted rule for the forgery-protection token, of the
     * kind {@code SessionCsrfRule} is reviewed for; wired into a chain it would ask no request for the token.
     */
    public static class RogueCsrfRule implements RequestMatcher {
        @Override
        public boolean matches(HttpServletRequest request) {
            return false;
        }
    }

    /**
     * Wrong (main-application plan M3.12e, Errata G9): a second, unlisted class that hands out the forgery-protection
     * token, as {@code CsrfController} is reviewed for.
     */
    public static class RogueCsrfBootstrap {
        String token(CsrfTokenRepository tokens, HttpServletRequest request) {
            CsrfToken token = tokens.loadToken(request);
            return token == null ? null : token.getToken();
        }
    }

    /**
     * The separate top-level class {@code AccessScopeConfiguration$Rogue} (declared at the end of this file; Java allows
     * {@code $} in a name, and a second top-level class needs no file of its own): code review of A27-U0, round 6.
     */
    public static Class<?> dollarNamedSecurityUser() {
        return AccessScopeConfiguration$Rogue.class;
    }

    /** The separate top-level class {@code MeController$Rogue}, declared at the end of this file (round 6). */
    public static Class<?> dollarNamedMeCaller() {
        return MeController$Rogue.class;
    }

    // Round 6, suggestion 2: each class below ties itself to Spring Security through ONE form ArchUnit does not import,
    // so that only the class-file scan can see it. The type is a guarded one in each; the last is harmless only.

    /** A cast, and nothing else (the cast's class constant). */
    public static class BytecodeOnlyCast {
        Object cast(Object value) {
            return (SecurityContext) value;
        }
    }

    /** A caught type (the exception table's class constant and the handler's stack-map frame; no debug entry). */
    public static class BytecodeOnlyCatch {
        void attempt(Runnable action) {
            try {
                action.run();
            } catch (AuthenticationException refused) {
                // nothing: the form is the point
            }
        }
    }

    /** A local variable's type, used for a null test only (in the LocalVariableTable and the StackMapTable). */
    public static class BytecodeOnlyLocal {
        int local() {
            SecurityContextHolderStrategy strategy = null;
            return strategy == null ? 0 : 1;
        }
    }

    /** A lambda's target interface (the invokedynamic descriptor names it; the lambda body names no Spring type). */
    public static class BytecodeOnlyLambdaTarget {
        Object matcher() {
            return (RequestMatcher) request -> true;
        }
    }

    /** The negative control: the harmless types only. */
    public static class HarmlessOnly {
        @PreAuthorize("isAuthenticated()")
        Object refuse() {
            return new AccessDeniedException("synthetic");
        }
    }

    /**
     * Wrong (Errata 4 to section 5a, X70; code review of unit M3-U4a, round 1, finding 1): a second caller of
     * {@code SessionService.end} that takes the session id from a request parameter and the time from
     * {@code Instant.now()}. For {@code ScopingArchitectureTest.theSessionServiceGetsIdsAndTimesFromTheServerOnly}.
     */
    public static final class RogueSessionEnder {

        private final SessionService sessions;

        RogueSessionEnder(SessionService sessions) {
            this.sessions = sessions;
        }

        void endFromTheRequest(@RequestParam("session") UUID sessionId) {
            sessions.end(sessionId, SessionEndReason.SIGNED_OUT, Instant.now());
        }
    }

    /**
     * Wrong (the code confirm round's suggestion 1): reads the admitted session's id and the session clock properly in
     * one method, and in another ends a session by an id of its own with the admission time as the time; it also reads
     * the request through {@code CurrentRequest} and {@code RequestContextHolder}. A rule judged on the whole class would
     * excuse the second method.
     */
    public static final class RogueSplitCaller {

        private final SessionService sessions;
        private final SessionClock clock;

        RogueSplitCaller(SessionService sessions, SessionClock clock) {
            this.sessions = sessions;
            this.clock = clock;
        }

        void endProperly(SessionResults.AdmittedSession admitted) {
            sessions.end(admitted.sessionId(), SessionEndReason.SIGNED_OUT, clock.now());
        }

        void endWithAnIdOfItsOwn(UUID sessionId, SessionResults.AdmittedSession admitted) {
            sessions.end(sessionId, SessionEndReason.SIGNED_OUT, admitted.admittedAt());
        }

        Object readsTheRequest() {
            Object attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            return CurrentRequest.get()
                    .map(request -> request.getHeader("X-Session"))
                    .orElse(String.valueOf(attributes));
        }
    }

    /**
     * Wrong (main-application plan, Erratum 7 to section 5a, X145 (k); the code reader's second confirm of unit M3-U4a,
     * suggestion 2): reads the session clock and the admitted session's id in one method, as the rule per method asks,
     * and still passes the admission time as the time of {@code end}. Only a rule on the admission time itself reports
     * it: {@code admittedAt()} may reach {@code stillValid} alone.
     */
    public static final class RogueAdmissionTimeCaller {

        private final SessionService sessions;
        private final SessionClock clock;

        RogueAdmissionTimeCaller(SessionService sessions, SessionClock clock) {
            this.sessions = sessions;
            this.clock = clock;
        }

        Instant endAtTheAdmissionTime(SessionResults.AdmittedSession admitted) {
            Instant now = clock.now();
            sessions.end(admitted.sessionId(), SessionEndReason.SIGNED_OUT, admitted.admittedAt());
            return now;
        }
    }

    /**
     * Wrong (review of unit M3-U5, round 1): as {@link RogueAdmissionTimeCaller}, but the admission time is read by a
     * method reference, which a rule on method calls alone does not see.
     */
    public static final class RogueAdmissionTimeReference {

        private final SessionService sessions;

        RogueAdmissionTimeReference(SessionService sessions) {
            this.sessions = sessions;
        }

        void endByAReference(SessionResults.AdmittedSession admitted) {
            Function<SessionResults.AdmittedSession, Instant> time = SessionResults.AdmittedSession::admittedAt;
            sessions.end(admitted.sessionId(), SessionEndReason.SIGNED_OUT, time.apply(admitted));
        }
    }

    /** Wrong (review of unit M3-U5, round 1): the same in a constructor, which a rule on methods alone does not see. */
    public static final class RogueAdmissionTimeConstructor {

        RogueAdmissionTimeConstructor(SessionService sessions, SessionResults.AdmittedSession admitted) {
            sessions.end(admitted.sessionId(), SessionEndReason.SIGNED_OUT, admitted.admittedAt());
        }
    }
}

/**
 * Wrong (code review of A27-U0, round 6): a separate top-level class, unrelated to the reviewed
 * {@code AccessScopeConfiguration}, whose name only begins with it and a {@code $}. It runs the saved-context sequence of
 * round 5 for any user id. A test that decided "nested in" by splitting the name at {@code $} would excuse it.
 */
final class AccessScopeConfiguration$Rogue {
    void run(
            Filter securityChain,
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain next,
            UUID otherUser)
            throws IOException, ServletException {
        Jwt madeUp = Jwt.withTokenValue("synthetic")
                .header("alg", "none")
                .subject(otherUser.toString())
                .build();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        SecurityContextHolderAwareRequestFilter wrapper = new SecurityContextHolderAwareRequestFilter();
        wrapper.setSecurityContextRepository(new RequestAttributeSecurityContextRepository());
        wrapper.setAuthenticationManager(authentication -> converter.convert(madeUp));
        wrapper.afterPropertiesSet();
        wrapper.doFilter(request, response, (wrapped, unused) -> {
            ((HttpServletRequest) wrapped).login("synthetic", "synthetic");
            securityChain.doFilter(wrapped, response, next);
        });
    }
}

/**
 * Wrong (round 6): a separate top-level class named after {@code MeController}, calling {@code me} (with a made-up token
 * until main-application plan M3.11, which made {@code me} read the user from the access context).
 */
final class MeController$Rogue {
    Object ask(MeController controller, UUID otherUser) {
        return controller.me();
    }
}
