package gy.gov.moh.nphrl.labplatform.seed.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the synthetic seed (prefix shared with the identity module's {@code labplatform.seed.user-password},
 * which this record ignores).
 *
 * @param enabled run the seed at startup ({@code --labplatform.seed.enabled=true}); off by default
 * @param anchor the last day of seeded data (America/Guyana calendar date, ISO {@code yyyy-MM-dd}); null or blank
 *     means today in Guyana (synthetic-data skill), except in the {@code demo} profile, which requires it. Tests and
 *     CI set it, so their data is reproducible. Bound as text and parsed by {@link SyntheticSeedRunner}, so an
 *     invalid value fails startup with a fixed message that does not repeat the value (the binder's date conversion
 *     error would)
 * @param reset delete the seed's synthetic rows first, then seed again (only with {@code enabled}, only in the dev
 *     and ci profiles)
 */
@ConfigurationProperties("labplatform.seed")
record SyntheticSeedProperties(
        @DefaultValue("false") boolean enabled,
        String anchor,
        @DefaultValue("false") boolean reset) {}
