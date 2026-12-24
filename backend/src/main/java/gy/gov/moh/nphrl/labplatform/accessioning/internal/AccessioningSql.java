package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The three native statements of sample registration (allow-listed in {@code DataAccessArchitectureTest}). Each runs
 * in the registering transaction, after the service has checked {@code SAMPLE_REGISTER} in the department. None
 * returns department data:
 *
 * <ul>
 *   <li>{@link #insertPatientIfAbsent}: {@code patient} is shared and not department-owned. {@code ON CONFLICT DO
 *       NOTHING} makes a concurrent first registration of the same code wait for the other transaction instead of
 *       failing, so the caller then simply reads the committed patient.
 *   <li>{@link #nextSequence}: the lab-wide per-day counter ({@code accession_counter}, no department data).
 *   <li>{@link #accessionNumberTaken}: lab-wide uniqueness of accession numbers. Deliberately not scoped by
 *       department (a number is unique across departments), it answers only yes or no and is used to skip taken
 *       numbers and to refuse a duplicate with the same answer whichever department holds it.
 * </ul>
 */
@Component
class AccessioningSql {

    private final JdbcClient jdbc;

    AccessioningSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts the coded patient unless the code exists; true if this call inserted it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean insertPatientIfAbsent(String patientCode, Sex sex, AgeBand ageBand, int region, Instant createdAt) {
        return jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, :sex, :ageBand, :region, :createdAt)
                        ON CONFLICT (patient_code) DO NOTHING
                        """)
                        .param("id", UuidV7.next())
                        .param("code", patientCode)
                        .param("sex", sex.name())
                        .param("ageBand", ageBand.code())
                        .param("region", (short) region)
                        .param("createdAt", createdAt.atOffset(ZoneOffset.UTC))
                        .update()
                == 1;
    }

    /** The next sequence number of {@code day} (1 for the first call of a day); may exceed 9999. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int nextSequence(LocalDate day) {
        return jdbc.sql("""
                        INSERT INTO accession_counter (day, last_number) VALUES (:day, 1)
                        ON CONFLICT (day) DO UPDATE SET last_number = accession_counter.last_number + 1
                        RETURNING last_number
                        """).param("day", day).query(Integer.class).single();
    }

    /**
     * Locks the day's counter row for the rest of the transaction before a supplied number of that day is checked
     * and inserted, <b>without changing the counter</b> (a missing row is created with 0, "none generated yet"; an
     * existing row keeps its value). A supplied number therefore never uses up the day's generated numbers;
     * generation skips it if it reaches it. A concurrent registration for the same day, supplied or generated, waits
     * until this transaction ends, so its {@link #accessionNumberTaken} check sees this one's sample.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockDay(LocalDate day) {
        jdbc.sql("""
                        INSERT INTO accession_counter (day, last_number) VALUES (:day, 0)
                        ON CONFLICT (day) DO UPDATE SET last_number = accession_counter.last_number
                        RETURNING last_number
                        """).param("day", day).query(Integer.class).single();
    }

    /** True if any department has a sample with this accession number (committed, or written by this transaction). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean accessionNumberTaken(String accessionNo) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM sample WHERE accession_no = :accessionNo)")
                .param("accessionNo", accessionNo)
                .query(Boolean.class)
                .single();
    }
}
