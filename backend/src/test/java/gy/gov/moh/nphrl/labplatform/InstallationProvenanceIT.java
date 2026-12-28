package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * Records typed into an installation that says it is real are flagged real (main-application plan, section 5d, step
 * M4.32; register item 185). A context and a database of its own: the {@code test} profile alone, not the {@code ci} of
 * the class it extends (which makes an installation synthetic, whatever it states), with the setting {@code real}, the
 * opposite of the columns' default. The rows themselves are synthetic, as in every test: {@code real} is what this
 * installation states, not what it holds. No role login is seeded in this profile, so the case makes its own.
 */
@ActiveProfiles(profiles = "test", inheritProfiles = false)
@TestPropertySource(properties = "labplatform.data.installation=real")
class InstallationProvenanceIT extends SamplesAndResultsApiSupport {

    @Autowired
    private ListableBeanFactory beans;

    @Test
    void aRegisteredSampleIsReal() throws Exception {
        Map<String, InstallationData> statements = beans.getBeansOfType(InstallationData.class);
        assertThat(statements).as("the context's one statement").hasSize(1);
        assertThat(statements.values().iterator().next().provenance()).isSameAs(Provenances.REAL);
        String entry = testUser("provenance.entry.", Map.of(HAEM_CHEM, List.of("DATA_ENTRY")));

        UUID sample = UUID.fromString(
                registerSample(entry, sampleBody("haem-chem")).get("id").asString());

        assertThat(jdbc.sql("SELECT is_synthetic FROM sample WHERE id = :id")
                        .param("id", sample)
                        .query(Boolean.class)
                        .single())
                .isFalse();
    }
}
