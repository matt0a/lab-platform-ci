package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.WithSystemScope;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A JPA slice stamps with its own installation's flag (main-application plan, section 5d, step M4.32). It states
 * {@code real}, the opposite of the other slices and of the columns' default, so a slice that did not stamp, or stamped
 * a fixed value, is seen. Synthetic codes only, as everywhere: {@code real} is what this test says, not what it holds.
 */
@WithSystemScope
@DataJpaTest(properties = "labplatform.test.installation=real")
@Import(TestcontainersConfiguration.class)
class InstallationStampSliceIT {

    private static final Instant RECEIVED = Instant.parse("2026-11-16T13:30:00Z");
    private static final Instant NOW = Instant.parse("2026-11-16T13:31:00Z");

    @Autowired
    private PatientRepository patients;

    @Autowired
    private SampleRepository samples;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ListableBeanFactory beans;

    @Test
    void aSampleSavedInARealSliceIsReal() {
        assertThat(beans.getBeansOfType(InstallationData.class))
                .as("the slice's one statement")
                .hasSize(1);
        Patient patient = patients.saveAndFlush(new Patient("P-7F3K9Q", Sex.F, AgeBand.AGE_25_34, 4, NOW));

        Sample saved = samples.saveAndFlush(new Sample(
                "NPHRL-261116-0042",
                patient.getId(),
                SeededDepartments.HAEM_CHEM_ID,
                null,
                RECEIVED,
                Priority.ROUTINE,
                NOW));
        entityManager.clear();

        Sample reloaded = samples.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.isSynthetic()).isFalse();
        assertThat(reloaded.provenance()).isSameAs(Provenances.REAL);
        assertThat(jdbc.sql("SELECT is_synthetic FROM sample WHERE id = :id")
                        .param("id", saved.getId())
                        .query(Boolean.class)
                        .single())
                .as("the column")
                .isFalse();
    }

    /** The application registers a patient by native SQL, never so; the entity is held all the same (step M4.32b). */
    @Test
    void aPatientSavedInARealSliceIsReal() {
        Patient saved = patients.saveAndFlush(new Patient("P-8G4KAR", Sex.F, AgeBand.AGE_25_34, 4, NOW));
        entityManager.clear();

        Patient reloaded = entityManager.find(Patient.class, saved.getId());
        assertThat(reloaded.provenance()).isSameAs(Provenances.REAL);
        assertThat(jdbc.sql("SELECT is_synthetic FROM patient WHERE id = :id")
                        .param("id", saved.getId())
                        .query(Boolean.class)
                        .single())
                .as("the column")
                .isFalse();
    }
}
