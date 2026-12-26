package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The sealed tier's fixture department ({@code sealedtest}, main-application plan M3.6; first made by
 * {@code SealedDepartmentIT}): a synthetic department, sealed and therefore restricted, written by plain SQL into a
 * test context's own database (never the shared one), with no department file.
 *
 * <p><b>In the import catalog</b> ({@link InTheImportCatalog}). The upload resolves a department code through
 * {@link ImportProfiles#departmentIdOf}, which the config module fills from the department files at start (Erratum 4
 * to section 5c, E93 New (1), point 1): every configured department has an id there, a sealed one included, and only
 * then does the caller's context decide ({@code knowsDepartment}). A department inserted after the start has no file,
 * so the real catalog has no id for it, and the upload would answer its code as unknown for everyone, its own staff
 * included, before the access check is ever asked: a test of the sealed department's 404 would pass for the wrong
 * reason. The configuration below therefore puts, in front of the real catalog, one that answers the fixture's id for
 * its code, exactly as the catalog would for a sealed department that had its file, and passes every other question
 * to the real catalog unchanged (no profile names the fixture, so its tests are not offered). Unit S5-U4a, after the
 * sealed tier (register item 137).
 */
public final class SealedFixtureDepartment {

    public static final UUID ID = UUID.fromString("01900000-0000-7000-8000-0000000001f5");

    public static final String CODE = "sealedtest";

    private SealedFixtureDepartment() {}

    /** Inserts the fixture department (sealed, restricted, identified view off) if it is not there yet. */
    public static void insert(JdbcClient jdbc) {
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Sealed fixture (test only)', 'SENSITIVE', true, true, false)
                        ON CONFLICT (id) DO NOTHING
                        """).param("id", ID).param("code", CODE).update();
    }

    /** The real catalog, with the fixture's id for its code; see the class description. */
    static final class WithTheFixture implements ImportProfiles {

        private final ImportProfiles real;

        WithTheFixture(ImportProfiles real) {
            this.real = Objects.requireNonNull(real, "real");
        }

        @Override
        public Lookup find(String departmentCode, String testCode) {
            return real.find(departmentCode, testCode);
        }

        @Override
        public List<ImportProfile> all() {
            return real.all();
        }

        @Override
        public Optional<UUID> departmentIdOf(String departmentCode) {
            return CODE.equals(departmentCode) ? Optional.of(ID) : real.departmentIdOf(departmentCode);
        }
    }

    /** Imported by a test context that puts the fixture department into the import catalog. */
    @TestConfiguration(proxyBeanMethods = false)
    public static class InTheImportCatalog {

        @Bean
        @Primary
        ImportProfiles importProfilesWithTheSealedFixture(@Qualifier("importProfilesCatalog") ImportProfiles real) {
            return new WithTheFixture(real);
        }
    }
}
