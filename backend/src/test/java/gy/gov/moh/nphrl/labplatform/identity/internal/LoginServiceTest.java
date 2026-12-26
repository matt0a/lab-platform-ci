package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.ErrorResponseException;

/**
 * Overload must not use up a user's sign-in budget (S1.5 review round 2): when the password cannot be checked
 * (the global check gate answers 503, or the database fails) the attempt's reservation is given back, while real
 * failures keep counting. Real limiter, real gate (one permit, short wait), BCrypt cost 4, mocked repository.
 */
class LoginServiceTest {

    private static final String PASSWORD = "synthetic-test-only-password";
    private static final String JWT_SECRET = "fake-test-only-login-service-test-secret-000000000000";

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(new AtomicLong(1)::get);
    private final PasswordCheckGate gate = new PasswordCheckGate(1, Duration.ofMillis(50));
    private final ExecutorService occupier = Executors.newSingleThreadExecutor();
    private final CountDownLatch occupied = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    private LoginService service;
    private Future<Boolean> occupation;

    @BeforeEach
    void setUp() {
        JwtProperties properties = new JwtProperties(JWT_SECRET, Duration.ofHours(8));
        AccessTokenIssuer issuer =
                new AccessTokenIssuer(new TokenConfiguration().accessTokenEncoder(properties), properties);
        service = new LoginService(users, encoder, limiter, gate, issuer);

        AppUser user = new AppUser("haemchem.entry", encoder.encode(PASSWORD), "Haem/Chem data entry", Instant.now());
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        when(users.findByUsername("haemchem.entry")).thenReturn(Optional.of(user));
        when(users.findByUsername("nobody.here")).thenReturn(Optional.empty());
    }

    @AfterEach
    void tearDown() throws Exception {
        release.countDown();
        if (occupation != null) {
            occupation.get(5, TimeUnit.SECONDS);
        }
        occupier.close();
    }

    @Test
    void busyAnswersDoNotUseUpTheBudget() throws Exception {
        occupyTheGate();

        for (int i = 0; i < 10; i++) {
            assertThat(status(() -> service.login("haemchem.entry", PASSWORD)))
                    .as("attempt %d during overload", i + 1)
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }

        freeTheGate();
        assertThat(service.login("haemchem.entry", PASSWORD).username()).isEqualTo("haemchem.entry");
    }

    @Test
    void afterRecoveryWrongPasswordsCountNormally() throws Exception {
        occupyTheGate();
        for (int i = 0; i < 7; i++) {
            status(() -> service.login("haemchem.entry", "wrong-during-overload"));
        }
        freeTheGate();

        for (int i = 1; i <= 5; i++) {
            int attempt = i;
            assertThat(status(() -> service.login("haemchem.entry", "wrong-" + attempt)))
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        assertThat(status(() -> service.login("haemchem.entry", PASSWORD))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void busyAnswersDoNotEraseRealFailures() throws Exception {
        for (int i = 1; i <= 3; i++) {
            int attempt = i;
            assertThat(status(() -> service.login("nobody.here", "wrong-" + attempt)))
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        occupyTheGate();
        for (int i = 0; i < 5; i++) {
            assertThat(status(() -> service.login("nobody.here", "x"))).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }
        freeTheGate();

        assertThat(status(() -> service.login("nobody.here", "wrong-4"))).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(status(() -> service.login("nobody.here", "wrong-5"))).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(status(() -> service.login("nobody.here", "wrong-6"))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void databaseFailureDoesNotUseUpTheBudget() {
        when(users.findByUsername("serology.entry")).thenThrow(new DataAccessResourceFailureException("db down"));

        for (int i = 0; i < 10; i++) {
            catchThrowableOfType(
                    DataAccessResourceFailureException.class, () -> service.login("serology.entry", PASSWORD));
        }

        assertThat(limiter.tryReserve("serology.entry").granted()).isTrue();
    }

    private void occupyTheGate() throws InterruptedException {
        occupation = occupier.submit(() -> gate.check(() -> {
            occupied.countDown();
            try {
                return release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }));
        assertThat(occupied.await(5, TimeUnit.SECONDS)).isTrue();
    }

    private void freeTheGate() throws Exception {
        release.countDown();
        assertThat(occupation.get(5, TimeUnit.SECONDS)).isTrue();
        occupation = null;
    }

    private static HttpStatusCode status(Runnable login) {
        ErrorResponseException failure = catchThrowableOfType(ErrorResponseException.class, login::run);
        assertThat(failure).as("login should fail").isNotNull();
        return failure.getStatusCode();
    }
}
