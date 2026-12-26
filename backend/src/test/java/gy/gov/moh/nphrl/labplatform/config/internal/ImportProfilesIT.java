package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Availability;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The import profiles as the running application holds them (main-application plan 5c (a), (c), S5.4), in the shared
 * isolation context: loaded and resolved at start, so every shipped profile carries the database ids of its department
 * and test, and a lookup needs no scope and no transaction (it is answered from memory).
 */
class ImportProfilesIT extends DepartmentIsolationIT {

    @Autowired
    private ImportProfiles profiles;

    @Autowired
    private ResultForms resultForms;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /**
     * {@code ResultForms.importProjection} reads the form version the caller holds (by its stored schema) and gives the
     * same projection as the profiles' check at start: every shipped profile's columns, between {@code accession_no}
     * and {@code released_at}, are its current form's projection as the running application computes it.
     */
    @Test
    void theResultFormsProjectionOfEachCurrentFormMatchesItsProfile() {
        for (ImportProfile profile : profiles.all()) {
            String head = profile.departmentCode().equals("haem-chem") ? HAEM_CHEM_HEAD : SEROLOGY_HEAD;
            ImportProjection projection;
            try (AccessContextHolder.OpenScope user = AccessContextHolder.openUserScope(accessContextOf(head))) {
                projection = new TransactionTemplate(transactionManager).execute(status -> {
                    ResultForms.ResultForm form = resultForms
                            .currentForm(profile.departmentId(), profile.testCode())
                            .orElseThrow();
                    return resultForms.importProjection(form);
                });
            }
            assertThat(projection.importable()).as(profile.testCode()).isTrue();
            List<String> columns = profile
                    .columns()
                    .subList(1, profile.columns().size() - 1)
                    .stream()
                    .map(column -> column.field() + ":" + column.type())
                    .toList();
            assertThat(projection.fields().stream()
                            .map(field -> field.name() + ":" + field.kind())
                            .toList())
                    .as(profile.testCode())
                    .isEqualTo(columns);
        }
    }

    @Test
    void everyShippedProfileIsResolvedToTheDatabaseIdsOfItsDepartmentAndTest() {
        assertThat(profiles.all()).hasSize(8);
        for (ImportProfile profile : profiles.all()) {
            UUID test = jdbc.sql("""
                            SELECT t.id FROM test_definition t JOIN department d ON d.id = t.department_id
                             WHERE d.code = :department AND t.code = :test
                            """)
                    .param("department", profile.departmentCode())
                    .param("test", profile.testCode())
                    .query(UUID.class)
                    .single();
            UUID department = jdbc.sql("SELECT id FROM department WHERE code = :code")
                    .param("code", profile.departmentCode())
                    .query(UUID.class)
                    .single();
            assertThat(profile.testDefinitionId()).as(profile.testCode()).isEqualTo(test);
            assertThat(profile.departmentId()).as(profile.testCode()).isEqualTo(department);
        }
    }

    @Test
    void aLookupNeedsNoScopeAndNoTransaction() {
        ImportProfiles.Lookup glucose = profiles.find("haem-chem", "glucose");

        assertThat(glucose.availability()).isEqualTo(Availability.OFFERED);
        assertThat(glucose.profile().orElseThrow().departmentId()).isEqualTo(SeededDepartments.HAEM_CHEM_ID);
        assertThat(profiles.find("serology", "dengue_ns1").availability()).isEqualTo(Availability.TEST_RETIRED);
        assertThat(profiles.find("micro", "culture").availability()).isEqualTo(Availability.NOT_OFFERED);
    }
}
