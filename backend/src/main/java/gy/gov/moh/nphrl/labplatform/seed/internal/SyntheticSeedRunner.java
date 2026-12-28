package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.SeedReport;
import gy.gov.moh.nphrl.labplatform.shared.SyntheticProfiles;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Starts the seed once the application is ready (after the config loader and the dev user seeder, which creates the
 * logins the seeded rows are entered by). Only exists with {@code labplatform.seed.enabled=true}.
 *
 * <p>The profile checks run when the bean is created, so a refused seed fails startup before the server serves:
 *
 * <ul>
 *   <li>seeding needs the {@code dev}, {@code demo} or {@code ci} profile, and never {@code prod}
 *       ({@link SyntheticProfiles}, the rule the config loader's made-up facilities share);
 *   <li>{@code reset} (delete and re-create the synthetic rows) only in {@code dev} and {@code ci}, whose databases
 *       are throwaway; never in {@code demo};
 *   <li>{@code labplatform.seed.anchor}, if set, must be an ISO date ({@code YYYY-MM-DD}); the refusal does not repeat
 *       the value, for a clearer message (the anchor is not sensitive; Spring's own placeholder errors may still
 *       show it);
 *   <li>in {@code demo} the anchor is required. A demo database is never reset and a second run writes nothing, so
 *       data anchored on "today" would end on the day it was first loaded and the recent time ranges would look thin
 *       or empty on the demo day;
 *   <li>an anchor after today in Guyana (from the {@link Clock}) is refused in every profile (plan S2.14): a seed runs
 *       on or after its anchor day, and writes no patient, sample or result later than the time it runs (the
 *       seeder's cutoff). QC rows are not cut: on the anchor day, seed at or after 11:30 Guyana time to avoid QC runs
 *       later than the seed ({@link SeedContext}).
 * </ul>
 *
 * <p>The anchor (last day of data) is {@code labplatform.seed.anchor} if set, else (dev and ci only) today in
 * America/Guyana from the {@link Clock} (a {@code Clock} bean if there is one, else the system clock). Tests and CI
 * pass it explicitly.
 *
 * <p>Command (CLAUDE.md §4): {@code cd backend && ./mvnw spring-boot:run
 * -Dspring-boot.run.arguments=--labplatform.seed.enabled=true}; add {@code --labplatform.seed.reset=true} to
 * delete and re-create the synthetic rows, {@code --labplatform.seed.anchor=YYYY-MM-DD} to end on another day.
 *
 * <p><b>Never postponed</b> (plan Amendment 21, step M2.8b). With {@code spring.main.lazy-initialization=true}
 * no bean needs this one, and its {@code @EventListener} does not create it early: Spring creates it only when
 * {@code ApplicationReadyEvent} arrives, after the web server has started. Two independent means keep the checks at
 * bean creation, before the web server starts: {@code @Lazy(false)} (Spring Boot's lazy initialisation leaves a
 * definition whose laziness is set alone), and {@link SmartInitializingSingleton} (Spring Boot always keeps beans of
 * that type eager; its callback runs the checks again at the end of singleton pre-instantiation, before the web
 * server starts). Both apply only when the bean
 * exists at all: without {@code labplatform.seed.enabled=true} ({@link SeedEnabled}) it is never registered.
 */
@Component
@SeedEnabled
@Lazy(false)
@EnableConfigurationProperties(SyntheticSeedProperties.class)
class SyntheticSeedRunner implements SmartInitializingSingleton {

    /**
     * Where a reset is allowed: narrower than where the seed may run ({@link SyntheticProfiles}), so it stays here
     * (plan Amendment 27, Errata 1, E6).
     */
    static final String RESET_PROFILES = "(dev | ci) & !demo & !prod";

    static final String DEMO_PROFILE = "demo";

    static final String WRONG_PROFILE = "The synthetic seed runs only in the dev, demo or ci profile.";
    static final String RESET_REFUSED =
            "Resetting the synthetic seed is allowed only in the dev and ci profiles, never in demo.";
    static final String INVALID_ANCHOR = "labplatform.seed.anchor is not a date in the form YYYY-MM-DD.";
    static final String DEMO_ANCHOR_REQUIRED = "The demo profile needs a fixed demo date. Set"
            + " labplatform.seed.anchor=YYYY-MM-DD (the demo day) before loading demo data.";
    static final String FUTURE_ANCHOR = "labplatform.seed.anchor is after today in Guyana. The synthetic seed runs on"
            + " or after its anchor day, so its samples and results are never later than the time it runs.";

    private final SyntheticSeeder seeder;
    private final SyntheticSeedProperties properties;
    private final Environment environment;
    private final Clock clock;
    /** The configured anchor; null means today in Guyana (never in demo). */
    private final LocalDate configuredAnchor;

    @Autowired
    SyntheticSeedRunner(
            SyntheticSeeder seeder,
            SyntheticSeedProperties properties,
            Environment environment,
            ObjectProvider<Clock> clock) {
        this(seeder, properties, environment, clock.getIfAvailable(() -> Clock.system(SeedContext.ZONE)));
    }

    /**
     * @throws SeedRefusedException in a profile where the requested seed (or reset) is not allowed, if the anchor is
     *     not an ISO date, or in the demo profile without an anchor
     */
    SyntheticSeedRunner(
            SyntheticSeeder seeder, SyntheticSeedProperties properties, Environment environment, Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.environment = environment;
        this.configuredAnchor = checked(properties, environment);
        this.seeder = seeder;
        this.properties = properties;
    }

    /**
     * The same checks at the end of singleton pre-instantiation, before the web server starts: what keeps this bean
     * eager by its type (see the class comment).
     */
    @Override
    public void afterSingletonsInstantiated() {
        checked(properties, environment);
    }

    /**
     * The profile, reset and anchor checks, in this order.
     *
     * @return the configured anchor, or null for today in Guyana
     * @throws SeedRefusedException as the constructor documents
     */
    private LocalDate checked(SyntheticSeedProperties properties, Environment environment) {
        if (!SyntheticProfiles.allow(environment)) {
            throw new SeedRefusedException(WRONG_PROFILE);
        }
        if (properties.reset() && !environment.acceptsProfiles(Profiles.of(RESET_PROFILES))) {
            throw new SeedRefusedException(RESET_REFUSED);
        }
        LocalDate anchor = parseAnchor(properties.anchor());
        if (anchor == null && environment.acceptsProfiles(Profiles.of(DEMO_PROFILE))) {
            throw new SeedRefusedException(DEMO_ANCHOR_REQUIRED);
        }
        if (anchor != null && anchor.isAfter(today())) {
            throw new SeedRefusedException(FUTURE_ANCHOR);
        }
        return anchor;
    }

    @EventListener(ApplicationReadyEvent.class)
    void onApplicationReady() {
        run();
    }

    SeedReport run() {
        return seeder.run(anchor(), properties.reset());
    }

    /** The configured anchor, or today in America/Guyana (dev and ci only; demo refuses at construction). */
    LocalDate anchor() {
        return configuredAnchor != null ? configuredAnchor : today();
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(SeedContext.ZONE));
    }

    /** Null for unset or blank; the parse error (which contains the text) is dropped on purpose. */
    private static LocalDate parseAnchor(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.strip());
        } catch (DateTimeParseException invalid) {
            throw new SeedRefusedException(INVALID_ANCHOR);
        }
    }
}
