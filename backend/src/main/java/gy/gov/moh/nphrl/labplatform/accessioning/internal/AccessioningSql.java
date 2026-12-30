package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup.SampleRef;
import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The native statements of the accessioning module (allow-listed in {@code DataAccessArchitectureTest}): the bulk
 * sample lookup of a file's rows ({@link #samplesInDepartment}, main-application plan S5.7, which returns department
 * data and so writes both department predicates out), and the statements of sample registration below. Each of
 * those runs in the registering transaction, after the service has checked {@code SAMPLE_REGISTER} in the
 * department, and none returns department data:
 *
 * <ul>
 *   <li>{@link #insertPatientIfAbsent}: {@code patient} is shared and not department-owned. {@code ON CONFLICT DO
 *       NOTHING} makes a concurrent first registration of the same code wait for the other transaction instead of
 *       failing, so the caller then simply reads the committed patient. The row's {@code is_synthetic} is what the
 *       installation states ({@link InstallationData}; step M4.32b), never the column's default; a patient whose code
 *       exists keeps its row and its flag.
 *   <li>{@link #nextSequence}: the lab-wide per-day counter ({@code accession_counter}, no department data).
 *   <li>{@link #accessionNumberTaken}: lab-wide uniqueness of accession numbers. Deliberately not scoped by
 *       department (a number is unique across departments), it answers only yes or no and is used to skip taken
 *       numbers and to refuse a duplicate with the same answer whichever department holds it.
 * </ul>
 */
@Component
class AccessioningSql {

    private final JdbcClient jdbc;
    private final InstallationData installation;

    AccessioningSql(JdbcClient jdbc, InstallationData installation) {
        this.jdbc = jdbc;
        this.installation = installation;
    }

    /** Inserts the coded patient unless the code exists; true if this call inserted it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean insertPatientIfAbsent(String patientCode, Sex sex, AgeBand ageBand, int region, Instant createdAt) {
        JdbcClient.StatementSpec insert = jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at, is_synthetic)
                        VALUES (:id, :code, :sex, :ageBand, :region, :createdAt, :provenance)
                        ON CONFLICT (patient_code) DO NOTHING
                        """)
                .param("id", UuidV7.next())
                .param("code", patientCode)
                .param("sex", sex.name())
                .param("ageBand", ageBand.code())
                .param("region", (short) region)
                .param("createdAt", createdAt.atOffset(ZoneOffset.UTC));
        return installation.provenance().bindTo(insert).update() == 1;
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

    /**
     * The samples of {@code department} among {@code numbers}, each with its patient's sex, in <b>one</b> statement
     * (main-application plan S5.7: the bulk lookup of a file's samples for {@code SampleLookup.findAllInDepartment}).
     * Native SQL bypasses the Hibernate department filter, so both department predicates are written out: the
     * department asked for, and the caller's allowed departments. A number of another department, or of a department
     * outside {@code allowed}, finds nothing. Joins the caller's transaction (read-only work).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<SampleRef> samplesInDepartment(UUID department, UUID[] allowed, String[] numbers) {
        return jdbc.sql("""
                        SELECT s.id, s.department_id, s.accession_no, s.received_at, p.sex
                          FROM sample s
                          JOIN patient p ON p.id = s.patient_id
                         WHERE s.accession_no = ANY(CAST(:numbers AS text[]))
                           AND s.department_id = :department
                           AND s.department_id = ANY(:allowed)
                        """)
                .param("numbers", numbers)
                .param("department", department)
                .param("allowed", allowed)
                .query((rs, rowNum) -> new SampleRef(
                        rs.getObject("id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("accession_no"),
                        rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                        rs.getString("sex")))
                .list();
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
