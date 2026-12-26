package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.time.LocalDate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * {@link EarlyCaseSeedIT} for an early case whose anchor is a Sunday, the quietest seeded day: seeded on Monday
 * 2026-11-16 at 07:00 Guyana time, on a database of its own. On weekends seeded samples are received only between 08:00
 * and 12:00, so this anchor cannot show samples received after 11:30 ({@link EarlyCaseSeedWednesdayIT} does).
 */
@TestPropertySource(properties = "labplatform.seed.anchor=" + EarlyCaseSeedSundayIT.ANCHOR)
@DirtiesContext
class EarlyCaseSeedSundayIT extends EarlyCaseSeedIT {

    static final String ANCHOR = "2026-11-15";

    EarlyCaseSeedSundayIT() {
        super(LocalDate.parse(ANCHOR));
    }
}
