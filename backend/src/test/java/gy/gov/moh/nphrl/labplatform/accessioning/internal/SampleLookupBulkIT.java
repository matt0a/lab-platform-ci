package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.FailingDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource.Seam;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup.SampleRef;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext.Grant;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The bulk sample lookup of a file's rows (main-application plan S5.7, {@link SampleLookup#findAllInDepartment}),
 * against PostgreSQL 17: the same samples and sexes as {@link SampleLookup#findInDepartment} one by one; nothing of
 * another department, even for a caller who may see both; nothing of a department outside the caller's allowed set;
 * and <b>exactly one statement</b> for a file of 10,000 numbers, counted below HikariCP by the test data source
 * ({@link FailingDataSource}, its {@link Seam#STATEMENT_EXECUTE} count on this thread). Every test writes its samples
 * in one transaction that is rolled back, so nothing remains.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, FailingDataSource.Wiring.class})
@DirtiesContext
class SampleLookupBulkIT {

    /** A day no other test uses for accession numbers (synthetic: 17 and 18 July 2031). */
    static final String DAY = "310717";

    static final String NEXT_DAY = "310718";

    static final Instant RECEIVED = Instant.parse("2031-07-17T12:00:00.123456Z");

    @Autowired
    private SampleLookup lookup;

    @Autowired
    private AccessioningSql sql;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private FailingDataSource.Control control;

    private UUID haemChem;
    private UUID serology;
    private UUID micro;

    @BeforeEach
    void departments() {
        haemChem = department("haem-chem");
        serology = department("serology");
        micro = department("micro");
        control.release();
    }

    @AfterEach
    void releaseTheCount() {
        control.release();
    }

    @Test
    void theBulkLookupGivesTheSameSamplesAndSexesAsTheLookupOneByOne() {
        inRolledBackTransaction(userOf(haemChem, serology), () -> {
            Map<String, String> sexes = new LinkedHashMap<>();
            String[] sex = {"F", "M", "U"};
            for (int i = 1; i <= 9; i++) {
                String number = number(DAY, i);
                insertSample(number, haemChem, sex[i % 3], i);
                sexes.put(number, sex[i % 3]);
            }
            insertSample(number(DAY, 50), serology, "F", 50);
            List<String> asked = new ArrayList<>(sexes.keySet());
            asked.add(number(DAY, 50));
            asked.add(number(DAY, 99)); // no such sample
            asked.add("NPHRL-3107-0001"); // malformed

            Map<String, SampleRef> bulk = lookup.findAllInDepartment(haemChem, asked);

            assertThat(bulk.keySet()).containsExactlyInAnyOrderElementsOf(sexes.keySet());
            for (String number : sexes.keySet()) {
                SampleRef single = lookup.findInDepartment(haemChem, number).orElseThrow();
                assertThat(bulk.get(number)).isEqualTo(single);
                assertThat(bulk.get(number).patientSex()).isEqualTo(sexes.get(number));
                assertThat(bulk.get(number).departmentId()).isEqualTo(haemChem);
                assertThat(bulk.get(number).accessionNo()).isEqualTo(number);
            }
            assertThat(lookup.findInDepartment(haemChem, number(DAY, 50))).isEmpty();
            return null;
        });
    }

    @Test
    void anotherDepartmentsSampleIsNotFoundEvenByACallerWhoMaySeeBoth() {
        inRolledBackTransaction(userOf(haemChem, serology), () -> {
            insertSample(number(DAY, 1), haemChem, "F", 1);
            insertSample(number(DAY, 2), serology, "M", 2);

            assertThat(lookup.findAllInDepartment(haemChem, List.of(number(DAY, 1), number(DAY, 2))))
                    .containsOnlyKeys(number(DAY, 1));
            assertThat(lookup.findAllInDepartment(serology, List.of(number(DAY, 1), number(DAY, 2))))
                    .containsOnlyKeys(number(DAY, 2));
            return null;
        });
    }

    @Test
    void aDepartmentOutsideTheCallersAllowedSetFindsNothing() {
        inRolledBackTransaction(userOf(haemChem), () -> {
            insertSample(number(DAY, 3), serology, "F", 3);

            assertThat(lookup.findAllInDepartment(serology, List.of(number(DAY, 3))))
                    .isEmpty();
            // The statement itself: the department asked for is outside the allowed set written into it.
            assertThat(sql.samplesInDepartment(serology, new UUID[] {haemChem}, new String[] {number(DAY, 3)}))
                    .isEmpty();
            assertThat(sql.samplesInDepartment(serology, new UUID[] {serology}, new String[] {number(DAY, 3)}))
                    .hasSize(1);
            return null;
        });
    }

    @Test
    void aDepartmentTaskScopeOfAnotherDepartmentFindsNothing() {
        inRolledBackTransaction(
                () -> AccessContextHolder.openDepartmentTaskScope(micro, "s5-7-test", Set.of(Permission.RESULT_READ)),
                () -> {
                    insertSample(number(DAY, 4), haemChem, "M", 4);

                    assertThat(lookup.findAllInDepartment(haemChem, List.of(number(DAY, 4))))
                            .isEmpty();
                    return null;
                });
    }

    @Test
    void anAllDepartmentsCallerFindsTheDepartmentsSamplesOnly() {
        // The Director's kind of grant: every catalog department listed in its allowed set.
        AccessContext everyDepartment = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(Grant.allDepartments(EnumSet.of(Permission.RESULT_READ))),
                DepartmentCatalog.unrestricted(List.of(haemChem, serology, micro)));
        // The Director's own grant, with restricted-department access: since the sealed tier (main-application plan
        // M3.6) no user context bypasses database scoping, so it too reads through its explicit allowed list.
        AccessContext withRestrictedAccess = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(Grant.allDepartments(
                        EnumSet.of(Permission.RESULT_READ, Permission.RESTRICTED_DEPARTMENT_ACCESS))),
                DepartmentCatalog.unrestricted(List.of(haemChem, serology, micro)));
        assertThat(everyDepartment.allDepartments()).isFalse();
        assertThat(withRestrictedAccess.allDepartments()).isFalse();
        List<Supplier<AccessContextHolder.OpenScope>> callers = List.of(
                () -> AccessContextHolder.openUserScope(everyDepartment),
                () -> AccessContextHolder.openUserScope(withRestrictedAccess),
                // The only scope that bypasses database scoping (AccessContext.allDepartments()): the allowed set
                // written into the statement is then the department asked for.
                () -> AccessContextHolder.openSystemScope("s5-7-test"));
        for (Supplier<AccessContextHolder.OpenScope> caller : callers) {
            inRolledBackTransaction(caller, () -> {
                assertThat(AccessContextHolder.require().allDepartments())
                        .isEqualTo(AccessContextHolder.require().scope() instanceof ExecutionScope.SystemScope);
                insertSample(number(DAY, 5), haemChem, "F", 5);
                insertSample(number(DAY, 6), serology, "F", 6);

                assertThat(lookup.findAllInDepartment(haemChem, List.of(number(DAY, 5), number(DAY, 6))))
                        .containsOnlyKeys(number(DAY, 5));
                assertThat(lookup.findAllInDepartment(serology, List.of(number(DAY, 5), number(DAY, 6))))
                        .containsOnlyKeys(number(DAY, 6));
                return null;
            });
        }
    }

    /**
     * The sealed tier (main-application plan M3.6) reaches the bulk lookup through {@code canSeeDepartment}: in a
     * catalog where Serology is sealed, the Director's kinds of grant find nothing of it, while the same callers still
     * find Haem/Chem's sample and a Serology department grant finds Serology's (added at the merge of unit S5-U3 into
     * unit M3-U3).
     */
    @Test
    void aSealedDepartmentsSamplesAreFoundOnlyThroughItsOwnGrants() {
        DepartmentCatalog serologySealed =
                new DepartmentCatalog(Set.of(haemChem, serology, micro), Set.of(serology, micro), Set.of(serology));
        List<AccessContext> directorKinds = List.of(
                AccessContext.forUser(
                        UUID.randomUUID(),
                        List.of(Grant.allDepartments(EnumSet.of(Permission.RESULT_READ))),
                        serologySealed),
                AccessContext.forUser(
                        UUID.randomUUID(),
                        List.of(Grant.allDepartments(
                                EnumSet.of(Permission.RESULT_READ, Permission.RESTRICTED_DEPARTMENT_ACCESS))),
                        serologySealed));
        for (AccessContext outsider : directorKinds) {
            inRolledBackTransaction(() -> AccessContextHolder.openUserScope(outsider), () -> {
                insertSample(number(DAY, 7), serology, "F", 7);
                insertSample(number(DAY, 8), haemChem, "M", 8);

                assertThat(lookup.findAllInDepartment(serology, List.of(number(DAY, 7))))
                        .as("a sealed department, to an outsider")
                        .isEmpty();
                assertThat(lookup.findAllInDepartment(haemChem, List.of(number(DAY, 8))))
                        .as("positive control: the same caller in an unsealed department")
                        .containsOnlyKeys(number(DAY, 8));
                return null;
            });
        }
        AccessContext insider = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(Grant.inDepartment(serology, EnumSet.of(Permission.RESULT_READ))),
                serologySealed);
        inRolledBackTransaction(() -> AccessContextHolder.openUserScope(insider), () -> {
            insertSample(number(DAY, 7), serology, "F", 7);

            assertThat(lookup.findAllInDepartment(serology, List.of(number(DAY, 7))))
                    .as("positive control: the sealed department's own grant")
                    .containsOnlyKeys(number(DAY, 7));
            return null;
        });
    }

    @Test
    void aFileOfTenThousandNumbersIsLookedUpInExactlyOneStatement() {
        inRolledBackTransaction(userOf(haemChem), () -> {
            List<String> numbers = new ArrayList<>();
            for (int i = 1; i <= 9_999; i++) {
                numbers.add(number(DAY, i));
            }
            numbers.add(number(NEXT_DAY, 1));
            for (int i = 1; i <= 20; i++) {
                insertSample(number(DAY, i * 400), haemChem, "F", i);
            }

            control.reset();
            Map<String, SampleRef> found = lookup.findAllInDepartment(haemChem, numbers);
            int statements = control.calls(Seam.STATEMENT_EXECUTE);
            control.release();

            assertThat(numbers).hasSize(10_000);
            assertThat(statements).as("statements run by the lookup").isEqualTo(1);
            assertThat(found).hasSize(20);
            return null;
        });
    }

    @Test
    void moreNumbersThanAFileMayHoldAreRefusedBeforeAnyStatement() {
        inRolledBackTransaction(userOf(haemChem), () -> {
            List<String> numbers = new ArrayList<>();
            for (int i = 0; i <= SampleLookup.MAX_BULK_NUMBERS; i++) {
                numbers.add(number(DAY, 1));
            }
            control.reset();
            assertThatThrownBy(() -> lookup.findAllInDepartment(haemChem, numbers))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(control.calls(Seam.STATEMENT_EXECUTE)).isZero();
            control.release();
            return null;
        });
    }

    @Test
    void theStatementNeedsTheCallersTransaction() {
        assertThatThrownBy(
                        () -> sql.samplesInDepartment(haemChem, new UUID[] {haemChem}, new String[] {number(DAY, 1)}))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    // ==== helpers ====

    private Supplier<AccessContextHolder.OpenScope> userOf(UUID... departments) {
        List<Grant> grants = new ArrayList<>();
        for (UUID department : departments) {
            grants.add(Grant.inDepartment(department, EnumSet.of(Permission.RESULT_READ)));
        }
        AccessContext context = AccessContext.forUser(
                UUID.randomUUID(), grants, DepartmentCatalog.unrestricted(List.of(haemChem, serology, micro)));
        return () -> AccessContextHolder.openUserScope(context);
    }

    private void inRolledBackTransaction(Supplier<AccessContextHolder.OpenScope> scope, Supplier<Void> work) {
        try (AccessContextHolder.OpenScope open = scope.get()) {
            new TransactionTemplate(transactions).execute(status -> {
                status.setRollbackOnly();
                return work.get();
            });
        }
    }

    private UUID department(String code) {
        return jdbc.sql("SELECT id FROM department WHERE code = :code")
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    private static String number(String day, int sequence) {
        return "NPHRL-" + day + "-" + String.format("%04d", sequence);
    }

    /** A sample with a new coded patient of {@code sex}; synthetic codes, one per sequence number. */
    private void insertSample(String number, UUID department, String sex, int sequence) {
        UUID patient = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, :sex, '25-34', 4, now())
                        """)
                .param("id", patient)
                .param("code", patientCode(sequence))
                .param("sex", sex)
                .update();
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority, created_at)
                        VALUES (:id, :number, :patient, :department, :receivedAt, 'ROUTINE', now())
                        """)
                .param("id", UUID.randomUUID())
                .param("number", number)
                .param("patient", patient)
                .param("department", department)
                .param("receivedAt", RECEIVED.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC))
                .update();
    }

    /** {@code P-Z} and five letters from the code alphabet, distinct for each sequence number below 32,768. */
    private static String patientCode(int sequence) {
        String alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
        StringBuilder code = new StringBuilder("P-Z");
        int rest = sequence;
        for (int i = 0; i < 5; i++) {
            code.append(alphabet.charAt(rest % alphabet.length()));
            rest /= alphabet.length();
        }
        return code.toString();
    }
}
