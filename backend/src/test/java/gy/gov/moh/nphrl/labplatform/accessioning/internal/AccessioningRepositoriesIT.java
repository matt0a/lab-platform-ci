package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.WithSystemScope;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Repository slice tests for the accessioning module on PostgreSQL 17 (V5): save/reload of coded patients and
 * samples, and the constraints that keep patient codes free of look-alike characters and identifiers, regions and
 * age bands valid, and samples consistent. Each test rolls back. Synthetic codes only.
 */
@WithSystemScope
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class AccessioningRepositoriesIT {

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    private static final Instant RECEIVED = Instant.parse("2026-11-16T13:30:00Z");
    private static final Instant COLLECTED = Instant.parse("2026-11-16T11:05:00Z");
    private static final Instant NOW = Instant.parse("2026-11-16T13:31:00Z");

    @Autowired
    private PatientRepository patients;

    @Autowired
    private SampleRepository samples;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    // ---- save and reload ----

    @Test
    void patientIsSavedWithAUuidV7AndReloadedByCode() {
        Patient saved = patients.saveAndFlush(new Patient("P-7F3K9Q", Sex.F, AgeBand.AGE_65_PLUS, 4, NOW));
        entityManager.clear();

        Patient reloaded = patients.findByPatientCode("P-7F3K9Q").orElseThrow();
        assertThat(reloaded.getId()).isEqualTo(saved.getId());
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getSex()).isEqualTo(Sex.F);
        assertThat(reloaded.getAgeBand()).isEqualTo(AgeBand.AGE_65_PLUS);
        assertThat(reloaded.getRegion()).isEqualTo(4);
        assertThat(reloaded.isSynthetic()).isTrue();
        assertThat(reloaded.getCreatedAt()).isEqualTo(NOW);

        // The age band is stored as its code, not the enum name.
        String stored = jdbc.sql("SELECT age_band FROM patient WHERE id = :id")
                .param("id", saved.getId())
                .query(String.class)
                .single();
        assertThat(stored).isEqualTo("65+");
    }

    @Test
    void everyAgeBandRoundTrips() {
        int i = 0;
        java.util.Map<String, AgeBand> saved = new java.util.LinkedHashMap<>();
        for (AgeBand band : AgeBand.values()) {
            String code = "P-AGE2B" + "23456789".charAt(i++);
            patients.save(new Patient(code, Sex.U, band, 1, NOW));
            saved.put(code, band);
        }
        patients.flush();
        entityManager.clear();

        // PatientRepository deliberately has no findAll: reload each patient by its code.
        assertThat(saved.keySet().stream()
                        .map(code ->
                                patients.findByPatientCode(code).orElseThrow().getAgeBand()))
                .containsExactlyElementsOf(saved.values());
        assertThat(saved.values()).containsExactlyInAnyOrder(AgeBand.values());
    }

    @Test
    void sampleIsSavedAndReloadedAndFoundOnlyInItsOwnDepartment() {
        Patient patient = patients.saveAndFlush(new Patient("P-7F3K9Q", Sex.M, AgeBand.AGE_25_34, 6, NOW));
        Sample saved = samples.saveAndFlush(
                new Sample("NPHRL-261116-0042", patient.getId(), HAEM_CHEM, COLLECTED, RECEIVED, Priority.URGENT, NOW));
        entityManager.clear();

        Sample reloaded = samples.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getAccessionNo()).isEqualTo("NPHRL-261116-0042");
        assertThat(reloaded.getPatientId()).isEqualTo(patient.getId());
        assertThat(reloaded.getDepartmentId()).isEqualTo(HAEM_CHEM);
        assertThat(reloaded.getCollectedAt()).isEqualTo(COLLECTED);
        assertThat(reloaded.getReceivedAt()).isEqualTo(RECEIVED);
        assertThat(reloaded.getPriority()).isEqualTo(Priority.URGENT);
        assertThat(reloaded.isSynthetic()).isTrue();
        assertThat(reloaded.getVersion()).isZero();

        assertThat(samples.findByDepartmentIdAndAccessionNo(HAEM_CHEM, "NPHRL-261116-0042"))
                .isPresent();
        assertThat(samples.findByDepartmentIdAndAccessionNo(SEROLOGY, "NPHRL-261116-0042"))
                .isEmpty();
    }

    @Test
    void sampleWithoutCollectionTimeIsAllowed() {
        Patient patient = patients.saveAndFlush(new Patient("P-7F3K9Q", Sex.U, AgeBand.AGE_0_4, 10, NOW));
        Sample saved = samples.saveAndFlush(
                new Sample("NPHRL-261116-0001", patient.getId(), SEROLOGY, null, RECEIVED, Priority.ROUTINE, NOW));
        entityManager.clear();

        assertThat(samples.findById(saved.getId()).orElseThrow().getCollectedAt())
                .isNull();
    }

    @Test
    void sampleUpdateIncrementsItsOptimisticLockVersion() {
        Patient patient = patients.saveAndFlush(new Patient("P-7F3K9Q", Sex.F, AgeBand.AGE_35_44, 3, NOW));
        Sample sample = samples.saveAndFlush(new Sample(
                "NPHRL-261116-0002", patient.getId(), HAEM_CHEM, COLLECTED, RECEIVED, Priority.ROUTINE, NOW));

        sample.changePriority(Priority.URGENT);
        samples.saveAndFlush(sample);
        entityManager.clear();

        Sample reloaded = samples.findById(sample.getId()).orElseThrow();
        assertThat(reloaded.getPriority()).isEqualTo(Priority.URGENT);
        assertThat(reloaded.getVersion()).isEqualTo(1);
    }

    @Test
    void entityConstructorsRejectInvalidValuesWithoutEchoingIdentifiers() {
        assertThatThrownBy(() -> new Patient("P-7F3K9O", Sex.F, AgeBand.AGE_0_4, 4, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .message()
                .doesNotContain("P-7F3K9O");
        assertThatThrownBy(() -> new Patient("P-7F3K9Q", Sex.F, AgeBand.AGE_0_4, 11, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Sample(
                        "NPHRL-26111-0042", UUID.randomUUID(), HAEM_CHEM, null, RECEIVED, Priority.ROUTINE, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .message()
                .doesNotContain("NPHRL-26111-0042");
        assertThatThrownBy(() -> new Sample(
                        "NPHRL-261116-0042",
                        UUID.randomUUID(),
                        HAEM_CHEM,
                        RECEIVED.plusSeconds(1),
                        RECEIVED,
                        Priority.ROUTINE,
                        NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(AgeBand.fromCode("15-24")).isEqualTo(AgeBand.AGE_15_24);
    }

    // ---- patient constraints (direct SQL) ----

    @ParameterizedTest
    @ValueSource(
            strings = {
                "P-7F3K9O", // O looks like 0
                "P-7F3K9I", // I looks like 1
                "P-7F3K9L", // L looks like 1
                "P-7F3K90", // digit 0
                "P-7F3K91", // digit 1
                "p-7F3K9Q", // lower-case prefix
                "P-7f3k9q", // lower-case characters
                "P-7F3K9", // too short
                "P-7F3K9QX", // too long
                "7F3K9Q", // no prefix
                "P-7F3K9Q " // trailing space
            })
    void invalidPatientCodeIsRejected(String code) {
        assertViolates("patient_patient_code_format_check", () -> insertPatient(code, "F", "25-34", 4));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 11, -1})
    void regionOutsideOneToTenIsRejected(int region) {
        assertViolates("patient_region_check", () -> insertPatient("P-7F3K9Q", "F", "25-34", region));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10})
    void regionsOneAndTenAreAccepted(int region) {
        insertPatient("P-7F3K9Q", "M", "5-14", region);
        assertThat(patients.findByPatientCode("P-7F3K9Q")).isPresent();
    }

    @Test
    void unknownSexIsRejected() {
        assertViolates("patient_sex_check", () -> insertPatient("P-7F3K9Q", "X", "25-34", 4));
    }

    @ParameterizedTest
    @ValueSource(strings = {"18-24", "65-74", "adult", "AGE_0_4"})
    void unknownAgeBandIsRejected(String band) {
        assertViolates("patient_age_band_check", () -> insertPatient("P-7F3K9Q", "F", band, 4));
    }

    @Test
    void duplicatePatientCodeIsRejected() {
        insertPatient("P-7F3K9Q", "F", "25-34", 4);
        assertViolates("patient_patient_code_key", () -> insertPatient("P-7F3K9Q", "M", "35-44", 6));
    }

    // ---- sample constraints (direct SQL) ----

    @ParameterizedTest
    @ValueSource(strings = {"NPHRL-261116-42", "nphrl-261116-0042", "LAB-261116-0042", "NPHRL-26-11-16-0042"})
    void invalidAccessionNumberIsRejected(String accession) {
        UUID patient = insertPatient("P-7F3K9Q", "F", "25-34", 4);
        assertViolates(
                "sample_accession_no_format_check",
                () -> insertSample(accession, patient, HAEM_CHEM, null, RECEIVED, "ROUTINE"));
    }

    @Test
    void duplicateAccessionNumberIsRejectedEvenAcrossDepartments() {
        UUID patient = insertPatient("P-7F3K9Q", "F", "25-34", 4);
        insertSample("NPHRL-261116-0042", patient, HAEM_CHEM, null, RECEIVED, "ROUTINE");
        assertViolates(
                "sample_accession_no_key",
                () -> insertSample("NPHRL-261116-0042", patient, SEROLOGY, null, RECEIVED, "ROUTINE"));
    }

    @Test
    void sampleCollectedAfterReceiptIsRejected() {
        UUID patient = insertPatient("P-7F3K9Q", "F", "25-34", 4);
        assertViolates(
                "sample_collected_before_received_check",
                () -> insertSample(
                        "NPHRL-261116-0042", patient, HAEM_CHEM, RECEIVED.plusSeconds(60), RECEIVED, "ROUTINE"));
    }

    @Test
    void unknownPriorityIsRejected() {
        UUID patient = insertPatient("P-7F3K9Q", "F", "25-34", 4);
        assertViolates(
                "sample_priority_check",
                () -> insertSample("NPHRL-261116-0042", patient, HAEM_CHEM, null, RECEIVED, "STAT"));
    }

    @Test
    void sampleOfAnUnknownPatientIsRejected() {
        assertViolates(
                "sample_patient_fk",
                () -> insertSample("NPHRL-261116-0042", UUID.randomUUID(), HAEM_CHEM, null, RECEIVED, "ROUTINE"));
    }

    @Test
    void sampleOfAnUnknownDepartmentIsRejected() {
        UUID patient = insertPatient("P-7F3K9Q", "F", "25-34", 4);
        assertViolates(
                "sample_department_fk",
                () -> insertSample("NPHRL-261116-0042", patient, UUID.randomUUID(), null, RECEIVED, "ROUTINE"));
    }

    @Test
    void patientWithSamplesCannotBeDeleted() {
        UUID patient = insertPatient("P-7F3K9Q", "F", "25-34", 4);
        insertSample("NPHRL-261116-0042", patient, HAEM_CHEM, null, RECEIVED, "ROUTINE");

        assertViolates(
                "sample_patient_fk",
                () -> jdbc.sql("DELETE FROM patient WHERE id = :id")
                        .param("id", patient)
                        .update());
    }

    @Test
    void isSyntheticDefaultsToTrueForRowsWrittenWithoutIt() {
        UUID patient = insertPatient("P-7F3K9Q", "F", "25-34", 4);
        UUID sample = insertSample("NPHRL-261116-0042", patient, HAEM_CHEM, null, RECEIVED, "ROUTINE");

        assertThat(patients.findByPatientCode("P-7F3K9Q").orElseThrow().isSynthetic())
                .isTrue();
        assertThat(samples.findById(sample).orElseThrow().isSynthetic()).isTrue();
    }

    private UUID insertPatient(String code, String sex, String ageBand, int region) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, :sex, :ageBand, :region, now())
                        """)
                .param("id", id)
                .param("code", code)
                .param("sex", sex)
                .param("ageBand", ageBand)
                .param("region", region)
                .update();
        return id;
    }

    private UUID insertSample(
            String accession,
            UUID patientId,
            UUID departmentId,
            Instant collectedAt,
            Instant receivedAt,
            String priority) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, collected_at, received_at,
                                            priority, created_at)
                        VALUES (:id, :accession, :patient, :department, :collectedAt, :receivedAt, :priority, now())
                        """)
                .param("id", id)
                .param("accession", accession)
                .param("patient", patientId)
                .param("department", departmentId)
                .param("collectedAt", collectedAt == null ? null : utc(collectedAt))
                .param("receivedAt", utc(receivedAt))
                .param("priority", priority)
                .update();
        return id;
    }
}
