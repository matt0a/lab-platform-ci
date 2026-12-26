package gy.gov.moh.nphrl.labplatform;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultIsolate;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultIsolateRepository;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultIsolateSusceptibility;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultIsolateSusceptibilityRepository;
import gy.gov.moh.nphrl.labplatform.testsupport.LetterRows;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Migration B (V33, plan S3b.13 U1d, acceptance row 2; tests first): the susceptibility results of culture isolates,
 * checked by direct SQL (a bad letter, an unknown antibiotic, another department's isolate and a duplicate are refused;
 * {@code result_isolate_id_department_key} exists; an isolate with results cannot be deleted), and the entity's
 * department filter and write guard (another department never loads or writes a Microbiology result, not even with the
 * filter disabled; the department's own staff and the Director do). All data is synthetic.
 */
class ResultIsolateSusceptibilityIT extends SamplesAndResultsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    @Autowired
    private ResultIsolateSusceptibilityRepository susceptibilities;

    @Autowired
    private ResultIsolateRepository isolates;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactions;

    // ---- direct SQL ----

    @Test
    void theCompositeKeyOfTheIsolatesExists() {
        List<String> constraints = jdbc.sql("""
                        SELECT conname || ' ' || contype::text || ' ' || pg_get_constraintdef(oid)
                          FROM pg_constraint
                         WHERE conrelid = 'result_isolate'::regclass AND conname = 'result_isolate_id_department_key'
                        """).query(String.class).list();

        assertThat(constraints).containsExactly("result_isolate_id_department_key u UNIQUE (id, department_id)");
    }

    @Test
    void aLetterIsSIOrROnly() {
        DepartmentRows micro = departmentRows(MICRO);

        for (String letter : List.of("X", "s", "SDD", "", "NS")) {
            assertViolates(
                    "result_isolate_susceptibility_interpretation_check",
                    () -> insert(micro.resultIsolateId(), MICRO, "CIP", letter));
        }
        for (String letter : List.of("S", "I", "R")) {
            insert(
                    micro.resultIsolateId(),
                    MICRO,
                    switch (letter) {
                        case "S" -> "CIP";
                        case "I" -> "GEN";
                        default -> "IPM";
                    },
                    letter);
        }
        assertThat(letters(micro.resultIsolateId())).containsExactly("CIP|S", "GEN|I", "IPM|R");
    }

    @Test
    void anUnknownAntibioticIsRefused() {
        DepartmentRows micro = departmentRows(MICRO);

        for (String code : List.of("XYZ", "cip", "CIPRO")) {
            assertViolates(
                    "result_isolate_susceptibility_antibiotic_fk",
                    () -> insert(micro.resultIsolateId(), MICRO, code, "S"));
        }
    }

    @Test
    void aResultCannotPointAtAnotherDepartmentsIsolate() {
        DepartmentRows micro = departmentRows(MICRO);
        DepartmentRows serology = departmentRows(SEROLOGY);

        assertViolates(
                "result_isolate_susceptibility_isolate_fk",
                () -> insert(micro.resultIsolateId(), SEROLOGY, "CIP", "S"));
        assertViolates(
                "result_isolate_susceptibility_isolate_fk",
                () -> insert(serology.resultIsolateId(), MICRO, "CIP", "S"));
        assertViolates("result_isolate_susceptibility_isolate_fk", () -> insert(UUID.randomUUID(), MICRO, "CIP", "S"));
    }

    @Test
    void oneResultPerAntibioticPerIsolate() {
        DepartmentRows micro = departmentRows(MICRO);
        insert(micro.resultIsolateId(), MICRO, "CIP", "S");

        assertViolates(
                "result_isolate_susceptibility_isolate_antibiotic_key",
                () -> insert(micro.resultIsolateId(), MICRO, "CIP", "R"));
        insert(micro.resultIsolateId(), MICRO, "IPM", "R");
        assertThat(letters(micro.resultIsolateId())).containsExactly("CIP|S", "IPM|R");
    }

    @Test
    void anIsolateWithResultsAndAnAntibioticInUseCannotBeDeleted() {
        DepartmentRows micro = departmentRows(MICRO);
        insert(micro.resultIsolateId(), MICRO, "CIP", "S");

        assertViolates(
                "result_isolate_susceptibility_isolate_fk",
                () -> jdbc.sql("DELETE FROM result_isolate WHERE id = :id")
                        .param("id", micro.resultIsolateId())
                        .update());
        assertViolates(
                "result_isolate_susceptibility_antibiotic_fk",
                () -> jdbc.sql("DELETE FROM antibiotic WHERE code = 'CIP'").update());
    }

    @Test
    void aNewResultIsSyntheticByDefault() {
        DepartmentRows micro = departmentRows(MICRO);
        // The old table's default is what this case checks, so the row is written without is_synthetic; stage 7, M7.3:
        // its copy in the new tables follows (LetterRows.copyToNew), so both tables stay alike.
        jdbc.sql("""
                        INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code,
                                                                   interpretation)
                        VALUES (:id, :isolate, :department, 'CIP', 'S')
                        """)
                .param("id", UUID.randomUUID())
                .param("isolate", micro.resultIsolateId())
                .param("department", MICRO)
                .update();
        assertThat(LetterRows.copyToNew(jdbc, micro.resultIsolateId())).isEqualTo(1);

        assertThat(jdbc.sql("SELECT is_synthetic FROM result_isolate_susceptibility WHERE isolate_id = :id")
                        .param("id", micro.resultIsolateId())
                        .query(Boolean.class)
                        .single())
                .isTrue();
    }

    // ---- the department filter and the write guard ----

    @Test
    void aForeignResultIsNotLoadedAndCannotBeWrittenEvenWithTheFilterDisabled() {
        DepartmentRows micro = departmentRows(MICRO);
        DepartmentRows serology = departmentRows(SEROLOGY);
        UUID microLetter = insert(micro.resultIsolateId(), MICRO, "CIP", "S");
        UUID serologyLetter = insert(serology.resultIsolateId(), SEROLOGY, "CIP", "S");

        for (String user : List.of(SEROLOGY_ENTRY, ADMIN)) {
            Boolean loaded = asUser(
                    user,
                    () -> transactions.execute(
                            status -> susceptibilities.findById(microLetter).isPresent()));
            assertThat(loaded).as("%s loads a Microbiology result by id", user).isFalse();
            assertThatThrownBy(() -> asUser(
                            user,
                            () -> transactions.execute(status -> {
                                disableFilter();
                                susceptibilities.delete(
                                        susceptibilities.findById(microLetter).orElseThrow());
                                susceptibilities.flush();
                                return null;
                            })))
                    .as("%s deletes a Microbiology result", user)
                    .satisfies(ResultIsolateSusceptibilityIT::refusedForTheDepartment);
            assertThatThrownBy(() -> asUser(
                            user,
                            () -> transactions.execute(status -> {
                                disableFilter();
                                ResultIsolate foreign = isolates.findById(micro.resultIsolateId())
                                        .orElseThrow();
                                return susceptibilities.saveAndFlush(
                                        new ResultIsolateSusceptibility(foreign, "IPM", "R"));
                            })))
                    .as("%s adds a result to a Microbiology isolate", user)
                    .satisfies(ResultIsolateSusceptibilityIT::refusedForTheDepartment);
        }
        assertThat(letters(micro.resultIsolateId())).containsExactly("CIP|S");
        Boolean foreignLoaded = asUser(
                MICRO_ENTRY_USER,
                () -> transactions.execute(
                        status -> susceptibilities.findById(serologyLetter).isPresent()));
        assertThat(foreignLoaded)
                .as("Microbiology does not load another department's result either")
                .isFalse();

        asUser(
                MICRO_ENTRY_USER,
                () -> transactions.execute(status -> susceptibilities.saveAndFlush(new ResultIsolateSusceptibility(
                        isolates.findById(micro.resultIsolateId()).orElseThrow(), "IPM", "R"))));
        // Stage 7, M7.3: the entity save wrote the old table only; its copy in the new tables follows.
        assertThat(LetterRows.copyToNew(jdbc, micro.resultIsolateId())).isEqualTo(1);
        assertThat(letters(micro.resultIsolateId()))
                .as("the department's own staff may write it")
                .containsExactly("CIP|S", "IPM|R");
        List<ResultIsolateSusceptibility> seenByTheDirector = asUser(
                DIRECTOR,
                () -> transactions.execute(
                        status -> susceptibilities.findByIsolateIdInOrderByIsolateIdAscAntibioticCodeAsc(
                                List.of(micro.resultIsolateId()))));
        assertThat(seenByTheDirector)
                .extracting(ResultIsolateSusceptibility::getAntibioticCode)
                .containsExactly("CIP", "IPM");
    }

    @Test
    void theEntityRefusesALetterOtherThanSIOrRAndAMalformedCode() {
        DepartmentRows micro = departmentRows(MICRO);
        ResultIsolate isolate = asUser(
                MICRO_ENTRY_USER,
                () -> transactions.execute(
                        status -> isolates.findById(micro.resultIsolateId()).orElseThrow()));

        assertThatThrownBy(() -> new ResultIsolateSusceptibility(isolate, "CIP", "SDD"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultIsolateSusceptibility(isolate, "cip", "S"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultIsolateSusceptibility(isolate, null, "S"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ResultIsolateSusceptibility(isolate, "CIP", "S").getDepartmentId())
                .isEqualTo(MICRO);
    }

    // ---- helpers ----

    private static final String MICRO_ENTRY_USER = "micro.entry";

    /**
     * Inserts one result by plain SQL (bypassing every scope); returns its id. Stage 7, M7.3: in both letters tables,
     * with the same id, in one statement ({@link LetterRows}); a write the old table refuses is refused at the old
     * table's constraint, and nothing of it is kept.
     */
    private UUID insert(UUID isolateId, UUID departmentId, String code, String letter) {
        return LetterRows.insert(jdbc, isolateId, departmentId, code, letter, true);
    }

    /** {@code code|letter} of an isolate's results, by code. */
    private List<String> letters(UUID isolateId) {
        return jdbc.sql("""
                        SELECT antibiotic_code || '|' || interpretation FROM result_isolate_susceptibility
                         WHERE isolate_id = :id ORDER BY antibiotic_code
                        """).param("id", isolateId).query(String.class).list();
    }

    private void disableFilter() {
        entityManager.unwrap(Session.class).disableFilter(DepartmentFilter.NAME);
    }

    private <T> T asUser(String username, Supplier<T> work) {
        AccessContext context = accessContextOf(username);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            return work.get();
        }
    }

    private static void refusedForTheDepartment(Throwable thrown) {
        assertThat(NestedExceptionUtils.getMostSpecificCause(thrown)).isInstanceOf(AccessDeniedException.class);
    }
}
