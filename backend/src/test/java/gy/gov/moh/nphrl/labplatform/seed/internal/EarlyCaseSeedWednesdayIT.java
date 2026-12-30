package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * {@link EarlyCaseSeedIT} for an early case whose anchor is a Wednesday: seeded on Thursday 2026-11-19 at 07:00 Guyana
 * time, on a database of its own. A weekday anchor also shows what the early case keeps and a normal-case seed at 11:30
 * would not: samples received after 11:30 on the anchor day.
 */
@TestPropertySource(properties = "labplatform.seed.anchor=" + EarlyCaseSeedWednesdayIT.ANCHOR)
@DirtiesContext
class EarlyCaseSeedWednesdayIT extends EarlyCaseSeedIT {

    static final String ANCHOR = "2026-11-18";

    EarlyCaseSeedWednesdayIT() {
        super(LocalDate.parse(ANCHOR));
    }

    @Test
    @Order(3)
    void samplesReceivedAfterHalfPastElevenOnTheAnchorDayAreKept() {
        Instant halfPastEleven = anchor.atTime(11, 30).atZone(SeedContext.ZONE).toInstant();
        assertThat(jdbc.sql("SELECT count(*) FROM sample WHERE received_at > :from AND received_at < :to")
                        .param("from", halfPastEleven.atOffset(ZoneOffset.UTC))
                        .param("to", anchorDayEnd.atOffset(ZoneOffset.UTC))
                        .query(Long.class)
                        .single())
                .as("seeded samples received after 11:30 on the anchor day %s", anchor)
                .isPositive();
    }
}
