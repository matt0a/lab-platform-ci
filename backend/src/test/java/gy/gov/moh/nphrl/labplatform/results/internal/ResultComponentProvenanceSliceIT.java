package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.WithSystemScope;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * A result's component carries its installation's flag (main-application plan, section 5d, step M4.33b). No write path of
 * today creates one, typed or loaded, so only its repository can show it; the slice states {@code real}, the opposite of
 * the column's default. Synthetic codes only, as everywhere: {@code real} is what this test says, not what it holds.
 */
@WithSystemScope
@DataJpaTest(properties = "labplatform.data.installation=real")
@Import(TestcontainersConfiguration.class)
class ResultComponentProvenanceSliceIT {

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    private static final Instant RECEIVED = Instant.parse("2026-11-16T13:30:00Z");

    @Autowired
    private ResultRepository results;

    @Autowired
    private ResultComponentRepository components;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aComponentSavedInARealSliceIsReal() {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID test = fixtures.numericTest(HAEM_CHEM, "glucose", "mmol/L");
        UUID form = fixtures.formSchema(HAEM_CHEM, test, 1);
        UUID sample = fixtures.sample(HAEM_CHEM, fixtures.patient("P-7F3K9Q"), "NPHRL-261116-0001", RECEIVED);
        ResultValue value = ResultValue.numeric(new BigDecimal("5.4"), Set.of());
        Result result = results.saveAndFlush(new Result(
                sample,
                HAEM_CHEM,
                RECEIVED,
                test,
                form,
                value,
                JsonMapper.shared().createObjectNode(),
                fixtures.user("haemchem.entry"),
                RECEIVED.plusSeconds(3600)));

        ResultComponent saved =
                components.saveAndFlush(new ResultComponent(result, "fasting_glucose", 1, value, "mmol/L"));
        entityManager.clear();

        assertThat(entityManager.find(ResultComponent.class, saved.getId()).provenance())
                .isSameAs(Provenances.REAL);
        assertThat(jdbc.sql("SELECT is_synthetic FROM result_component WHERE id = :id")
                        .param("id", saved.getId())
                        .query(Boolean.class)
                        .single())
                .as("the column")
                .isFalse();
    }
}
