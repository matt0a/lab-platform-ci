package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.ScopingTestConfiguration.CheckedRead;
import gy.gov.moh.nphrl.labplatform.ScopingTestConfiguration.ScopedProbeService;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.SeparationOfDutiesTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Effective permissions and a restricted department end to end (plan §2.6 item 0, step S3b.1; tests first): the
 * access contexts the request filter builds for every role and the mixed grant, the department filter and the service
 * checks with the filter deliberately disabled, projection-status reads, {@code /me} and {@code /departments}, 404 for
 * the restricted department's records and 403 for its department endpoints (for the Admin, whose all-departments
 * grant does not cover it), and the Admin's unchanged access to Haem/Chem and Serology. The restricted department
 * stands in for Microbiology (S3b.2).
 */
class RestrictedDepartmentAccessIT extends RestrictedDepartmentSupport {

    @Autowired
    private ScopedProbeService probe;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private DepartmentRows haem;
    private DepartmentRows serology;
    private DepartmentRows restricted;

    @BeforeEach
    void rowsInThreeDepartments() {
        haem = departmentRows(HAEM_CHEM);
        serology = departmentRows(SEROLOGY);
        restricted = departmentRows(RESTRICTED);
    }

    // ---- the access contexts (as AccessContextFilter and /me build them) ----

    @Test
    void theAdminCoversOnlyTheUnrestrictedDepartments() {
        AccessContext admin = accessContextOf(ADMIN);

        assertThat(admin.allDepartments()).isFalse();
        assertThat(admin.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
        assertThat(admin.permissionsIn(HAEM_CHEM)).isEqualTo(ADMIN_IN_DEPARTMENT);
        assertThat(admin.permissionsIn(SEROLOGY)).isEqualTo(ADMIN_IN_DEPARTMENT);
        assertThat(admin.permissionsIn(RESTRICTED)).isEmpty();
        for (Permission permission : Permission.values()) {
            assertThat(admin.hasPermission(RESTRICTED, permission))
                    .as("%s", permission)
                    .isFalse();
        }
        assertThat(admin.isWithheldByRestriction(RESTRICTED)).isTrue();
        assertThat(admin.permissions()).isEqualTo(ADMIN_PERMISSIONS);
        assertThat(admin.hasGlobalPermission(Permission.AUDIT_READ))
                .as("D55: the audit log is department-independent")
                .isTrue();
    }

    @Test
    void theDirectorCoversEveryDepartment() {
        AccessContext director = accessContextOf(DIRECTOR);

        // Main-application plan M3.6: through the explicit list of every unsealed department, never a bypass.
        assertThat(director.allDepartments()).isFalse();
        assertThat(director.departmentIds()).isEqualTo(unsealedDepartments());
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
            assertThat(director.permissionsIn(department)).isEqualTo(DIRECTOR_IN_DEPARTMENT);
        }
    }

    /**
     * Main-application plan M3.5 (D36): the mixed Admin is a separation-of-duties conflict, so both sides are stripped
     * and the reads kept. Before M3.5 this case pinned Data entry's full permissions in the restricted department; that
     * point moved to {@link #theMixedReaderHasExactlyDataEntrysPermissionsInTheRestrictedDepartment}.
     */
    @Test
    void theMixedAdminKeepsOnlyDataEntrysReadsInTheRestrictedDepartment() {
        AccessContext mixed = accessContextOf(MIXED_ADMIN);

        assertThat(mixed.permissionsIn(RESTRICTED)).isEqualTo(DATA_ENTRY_READS);
        assertThat(mixed.hasGlobalPermission(Permission.USER_ADMIN)).isFalse();
        assertThat(mixed.permissions()).doesNotContainAnyElementsOf(SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES);
        assertThat(mixed.permissionsIn(HAEM_CHEM)).isEqualTo(ADMIN_IN_DEPARTMENT);
        assertThat(mixed.allDepartments()).isFalse();
        assertThat(mixed.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
        assertThat(mixed.hasGlobalPermission(Permission.AUDIT_READ))
                .as("D55: the audit log stays department-independent")
                .isTrue();
    }

    /** The S3b.1 mixed grant without a separation conflict (moved here from the mixed Admin in M3.5). */
    @Test
    void theMixedReaderHasExactlyDataEntrysPermissionsInTheRestrictedDepartment() {
        AccessContext mixed = accessContextOf(MIXED_READER);

        assertThat(mixed.permissionsIn(RESTRICTED)).isEqualTo(DATA_ENTRY_PERMISSIONS);
        assertThat(mixed.permissionsIn(HAEM_CHEM)).isEqualTo(ADMIN_IN_DEPARTMENT);
        assertThat(mixed.allDepartments()).isFalse();
        assertThat(mixed.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
        assertThat(mixed.hasPermission(RESTRICTED, Permission.EXPORT))
                .as("the Admin grant's export does not reach the restricted department")
                .isFalse();
        assertThat(mixed.hasGlobalPermission(Permission.AUDIT_READ))
                .as("D55: the audit log stays department-independent")
                .isTrue();
    }

    @Test
    void restrictedDepartmentStaffSeeOnlyTheirDepartment() {
        AccessContext entry = accessContextOf(RESTRICTED_ENTRY);
        AccessContext serologyEntry = accessContextOf(SEROLOGY_ENTRY);

        assertThat(entry.departmentIds()).containsExactly(RESTRICTED);
        assertThat(entry.permissionsIn(RESTRICTED)).isEqualTo(DATA_ENTRY_PERMISSIONS);
        assertThat(serologyEntry.departmentIds()).containsExactly(SEROLOGY);
        assertThat(serologyEntry.knowsDepartment(RESTRICTED)).isFalse();
    }

    // ---- the department filter and the service checks ----

    @Test
    void theAdminListsHaemChemAndSerologyRowsButNoRestrictedRows() {
        Map<String, Map<UUID, UUID>> admin = as(ADMIN, probe::listAll);

        assertContainsRows(admin, haem);
        assertContainsRows(admin, serology);
        assertLacksRows(admin, restricted);
        admin.forEach((entity, rows) ->
                assertThat(Set.copyOf(rows.values())).as(entity).doesNotContain(RESTRICTED));
    }

    @Test
    void theDirectorAndTheRestrictedDepartmentsStaffListItsRows() {
        Map<String, Map<UUID, UUID>> director = as(DIRECTOR, probe::listAll);
        Map<String, Map<UUID, UUID>> mixed = as(MIXED_ADMIN, probe::listAll);
        Map<String, Map<UUID, UUID>> entry = as(RESTRICTED_ENTRY, probe::listAll);

        assertContainsRows(director, haem);
        assertContainsRows(director, restricted);
        assertContainsRows(mixed, haem);
        assertContainsRows(mixed, restricted);
        assertContainsRows(entry, restricted);
        assertLacksRows(entry, haem);
        assertLacksRows(entry, serology);
    }

    @Test
    void theFilterIsBoundToTheExplicitListForTheAdminAndTheDirector() {
        assertThat(as(ADMIN, probe::boundDepartmentIds)).contains(Set.of(HAEM_CHEM, SEROLOGY));
        assertThat(as(MIXED_ADMIN, probe::boundDepartmentIds)).contains(Set.of(HAEM_CHEM, SEROLOGY, RESTRICTED));
        // Main-application plan M3.6: the Director too is bound to the explicit list (every unsealed department).
        assertThat(as(DIRECTOR, probe::boundDepartmentIds)).contains(unsealedDepartments());
        assertThat(as(RESTRICTED_HEAD, probe::boundDepartmentIds)).contains(Set.of(RESTRICTED));
    }

    /** Every unsealed department in this context's table (the seeded three and the restricted fixture). */
    private Set<UUID> unsealedDepartments() {
        return Set.copyOf(jdbc.sql("SELECT id FROM department WHERE NOT sealed")
                .query(UUID.class)
                .list());
    }

    @Test
    void loadByIdOfARestrictedRowIsEmptyForTheAdmin() {
        assertThat(as(ADMIN, () -> probe.findEachById(restricted.departmentOwnedIds())))
                .hasSize(9) // every department-owned entity, the culture isolate (S3b.4) included
                .allSatisfy((entity, found) -> assertThat(found).as(entity).isFalse());
        assertThat(as(ADMIN, () -> probe.existsEachById(restricted.departmentOwnedIds())))
                .allSatisfy((entity, exists) -> assertThat(exists).as(entity).isFalse());
        assertThat(as(DIRECTOR, () -> probe.findEachById(restricted.departmentOwnedIds())))
                .allSatisfy((entity, found) -> assertThat(found).as(entity).isTrue());
        assertThat(as(ADMIN, () -> probe.findEachById(haem.departmentOwnedIds())))
                .as("unchanged elsewhere")
                .allSatisfy((entity, found) -> assertThat(found).as(entity).isTrue());
    }

    @Test
    void withTheFilterDisabledTheServiceCheckStillRefusesTheAdmin() {
        CheckedRead unfiltered = as(ADMIN, () -> probe.readResultChecked(restricted.resultId(), true));
        assertThat(unfiltered.loaded())
                .as("the row is loaded without the filter")
                .isTrue();
        assertThat(unfiltered.returned())
                .as("but the permission check refuses it")
                .isEmpty();

        assertThat(as(MIXED_ADMIN, () -> probe.readResultChecked(restricted.resultId(), true))
                        .returned())
                .as("the mixed Admin reads it through the Data entry grant")
                .isPresent();
        assertThat(as(ADMIN, () -> probe.readResultChecked(haem.resultId(), true))
                        .returned())
                .isPresent();
    }

    // ---- projection-status reads ----

    @Test
    void theProjectionStatusOfARestrictedSaveIs404ForTheAdmin() throws Exception {
        UUID eventId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO projection_ack (event_id, department_id, completed_at)
                        VALUES (:event, :department, now())
                        """).param("event", eventId).param("department", RESTRICTED).update();
        String path = "/api/v1/projections/" + eventId;

        assertThat(status(ADMIN, path)).isEqualTo(404);
        assertThat(status(SEROLOGY_ENTRY, path)).isEqualTo(404);
        assertThat(json(getAs(DIRECTOR, path)).get("status").asString()).isEqualTo("DONE");
        assertThat(status(RESTRICTED_ENTRY, path)).isEqualTo(200);
        assertThat(status(MIXED_ADMIN, path)).isEqualTo(200);
    }

    // ---- /me and /departments ----

    @Test
    void meLeavesTheRestrictedDepartmentOutForTheAdmin() throws Exception {
        JsonNode me = json(getAs(ADMIN, "/api/v1/me"));

        assertThat(me.get("allDepartments").asBoolean()).isFalse();
        assertThat(codes(me.get("departments"))).containsExactly("haem-chem", "serology");
        me.get("departments")
                .forEach(department -> assertThat(strings(department.get("permissions")))
                        .containsExactlyElementsOf(sorted(ADMIN_IN_DEPARTMENT)));
        assertThat(strings(me.get("permissions"))).containsExactlyElementsOf(sorted(ADMIN_PERMISSIONS));
    }

    @Test
    void meShowsTheDirectorEveryDepartment() throws Exception {
        JsonNode me = json(getAs(DIRECTOR, "/api/v1/me"));

        assertThat(me.get("allDepartments").asBoolean()).isTrue();
        // Microbiology (S3b.2) is a real restricted department next to the fixture.
        assertThat(codes(me.get("departments"))).containsExactly("haem-chem", "micro", RESTRICTED_CODE, "serology");
        me.get("departments")
                .forEach(department -> assertThat(strings(department.get("permissions")))
                        .containsExactlyElementsOf(sorted(DIRECTOR_IN_DEPARTMENT)));
        assertThat(strings(me.get("permissions")))
                .as("the global permissions stay at the top level")
                .containsExactlyElementsOf(sorted(DIRECTOR_PERMISSIONS));
    }

    /**
     * Main-application plan M3.5: {@code /me} shows the mixed Admin's conflict as stripped (Data entry's reads in the
     * restricted department, no USER_ADMIN, no write). Before M3.5 it showed Data entry's full permissions there; that
     * point moved to {@link #meShowsTheMixedReaderDataEntrysPermissionsInTheRestrictedDepartment}.
     */
    @Test
    void meShowsTheMixedAdminOnlyDataEntrysReadsInTheRestrictedDepartment() throws Exception {
        JsonNode me = json(getAs(MIXED_ADMIN, "/api/v1/me"));

        assertThat(me.get("allDepartments").asBoolean()).isFalse();
        assertThat(codes(me.get("departments"))).containsExactly("haem-chem", RESTRICTED_CODE, "serology");
        assertThat(strings(me.get("departments").get(1).get("permissions")))
                .containsExactlyElementsOf(sorted(DATA_ENTRY_READS));
        assertThat(strings(me.get("departments").get(0).get("permissions")))
                .containsExactlyElementsOf(sorted(ADMIN_IN_DEPARTMENT));
        assertThat(strings(me.get("permissions"))).doesNotContain("USER_ADMIN");
        assertThat(me.get("role").asString()).isEqualTo("ADMIN");
    }

    @Test
    void meShowsTheMixedReaderDataEntrysPermissionsInTheRestrictedDepartment() throws Exception {
        JsonNode me = json(getAs(MIXED_READER, "/api/v1/me"));

        assertThat(me.get("allDepartments").asBoolean()).isFalse();
        assertThat(codes(me.get("departments"))).containsExactly("haem-chem", RESTRICTED_CODE, "serology");
        assertThat(strings(me.get("departments").get(1).get("permissions")))
                .containsExactlyElementsOf(sorted(DATA_ENTRY_PERMISSIONS));
        assertThat(strings(me.get("departments").get(0).get("permissions")))
                .containsExactlyElementsOf(sorted(ADMIN_IN_DEPARTMENT));
    }

    @Test
    void departmentsListsTheRestrictedDepartmentOnlyToThoseItCovers() throws Exception {
        assertThat(codes(json(getAs(ADMIN, "/api/v1/departments")))).containsExactly("haem-chem", "serology");
        assertThat(codes(json(getAs(DIRECTOR, "/api/v1/departments"))))
                .containsExactly("haem-chem", "micro", RESTRICTED_CODE, "serology");
        assertThat(codes(json(getAs(MIXED_ADMIN, "/api/v1/departments"))))
                .containsExactly("haem-chem", RESTRICTED_CODE, "serology");
        assertThat(codes(json(getAs(RESTRICTED_ENTRY, "/api/v1/departments")))).containsExactly(RESTRICTED_CODE);
        assertThat(codes(json(getAs(SEROLOGY_ENTRY, "/api/v1/departments")))).containsExactly("serology");
    }

    /** S3.6a: the fixture department has no configuration file, so it is listed without QC configured. */
    @Test
    void aDepartmentWithoutAConfigFileIsListedWithoutQcConfigured() throws Exception {
        for (String user : List.of(RESTRICTED_ENTRY, DIRECTOR)) {
            JsonNode fixture = null;
            for (JsonNode department : json(getAs(user, "/api/v1/departments"))) {
                if (department.get("code").asString().equals(RESTRICTED_CODE)) {
                    fixture = department;
                }
            }
            assertThat(fixture).as("%s lists %s", user, RESTRICTED_CODE).isNotNull();
            assertThat(fixture.get("qcConfigured").isBoolean()).as(user).isTrue();
            assertThat(fixture.get("qcConfigured").booleanValue()).as(user).isFalse();
        }
    }

    // ---- records 404, department endpoints 403 ----

    @Test
    void theAdminGets404ForRestrictedRecords() throws Exception {
        List<String> records = List.of(
                "/api/v1/results/" + restricted.resultId(),
                "/api/v1/samples/" + restricted.sampleId(),
                "/api/v1/qc/runs/" + restricted.qcRunId(),
                "/api/v1/qc/levey-jennings?lot=" + restricted.qcLotId());
        for (String path : records) {
            MvcResult result = getAs(ADMIN, path);
            assertThat(result.getResponse().getStatus()).as(path).isEqualTo(404);
            assertThat(result.getResponse().getContentAsString())
                    .doesNotContain(RESTRICTED_CODE)
                    .doesNotContain(RESTRICTED.toString());
        }
        assertThat(status(DIRECTOR, "/api/v1/results/" + restricted.resultId())).isEqualTo(200);
        assertThat(status(RESTRICTED_ENTRY, "/api/v1/results/" + restricted.resultId()))
                .isEqualTo(200);
        assertThat(status(MIXED_ADMIN, "/api/v1/results/" + restricted.resultId()))
                .isEqualTo(200);
        assertThat(status(ADMIN, "/api/v1/results/" + haem.resultId()))
                .as("unchanged elsewhere")
                .isEqualTo(200);
    }

    @Test
    void theAdminGets403ForTheRestrictedDepartmentsEndpointsAndOthersStill404() throws Exception {
        List<String> endpoints = departmentEndpoints(RESTRICTED_CODE);
        for (String path : endpoints) {
            MvcResult result = getAs(ADMIN, path);
            assertThat(result.getResponse().getStatus()).as("Admin %s", path).isEqualTo(403);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(result.getResponse().getContentAsString()).doesNotContain(RESTRICTED.toString());
        }
        for (String path : endpoints) {
            assertThat(status(SEROLOGY_ENTRY, path))
                    .as("a department user without an all-departments grant: unknown department, %s", path)
                    .isEqualTo(404);
        }
        for (String path : departmentEndpoints("no-such-department")) {
            assertThat(status(ADMIN, path))
                    .as("Admin, unknown department %s", path)
                    .isEqualTo(404);
        }
        for (String path : endpoints) {
            assertAllowed(DIRECTOR, path);
            assertAllowed(RESTRICTED_HEAD, path);
        }
    }

    @Test
    void theAdminKeepsUnchangedAccessToHaemChemAndSerology() throws Exception {
        for (String department : List.of("haem-chem", "serology")) {
            for (String path : departmentEndpoints(department)) {
                assertAllowed(ADMIN, path);
            }
        }
    }

    // ---- a department the catalog does not know yet (Codex S3b.1 round 1, finding 1) ----

    /**
     * The catalog was read while no department was restricted (60 s cache), then a restricted department appeared.
     * The Admin's context, built from that catalog, must still read through its explicit list: no ORM row, no count and
     * no native allowed id of the new department. Since main-application plan M3.6 the same holds for the Director: a
     * department missing from the catalog counts as sealed, so no user context reads it.
     * Everything runs in one transaction that is rolled back, so the new department never reaches other tests.
     */
    @Test
    void aRestrictedDepartmentMissingFromAWarmUnrestrictedCatalogIsNeverReadByTheAdminOrTheDirector() {
        DepartmentCatalog warmUnrestricted = DepartmentCatalog.unrestricted(List.of(HAEM_CHEM, SEROLOGY));
        AccessContext staleAdmin =
                identityLookup.loadGrants(userId(ADMIN)).orElseThrow().toAccessContext(warmUnrestricted);
        AccessContext staleDirector =
                identityLookup.loadGrants(userId(DIRECTOR)).orElseThrow().toAccessContext(warmUnrestricted);
        assertThat(staleAdmin.allDepartments())
                .as("never a bypass for the Admin")
                .isFalse();
        assertThat(staleAdmin.coversEveryKnownDepartment()).isTrue();

        withLateRestrictedDepartment(staleAdmin, late -> {
            Map<String, Map<UUID, UUID>> listed = probe.listAll();
            assertLacksRows(listed, late);
            assertContainsRows(listed, haem);
            assertContainsRows(listed, serology);
            assertThat(probe.boundDepartmentIds()).contains(Set.of(HAEM_CHEM, SEROLOGY));
            assertThat(probe.findEachById(late.departmentOwnedIds()))
                    .allSatisfy((entity, found) -> assertThat(found).as(entity).isFalse());
            long visible = jdbc.sql("SELECT count(*) FROM result WHERE department_id IN (:haem, :serology)")
                    .param("haem", HAEM_CHEM)
                    .param("serology", SEROLOGY)
                    .query(Long.class)
                    .single();
            assertThat(probe.countResults()).isEqualTo(visible);
            assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, staleAdmin)))
                    .containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
        });
        assertThat(staleDirector.allDepartments())
                .as("no user context bypasses scoping (M3.6)")
                .isFalse();
        withLateRestrictedDepartment(staleDirector, late -> {
            Map<String, Map<UUID, UUID>> listed = probe.listAll();
            assertLacksRows(listed, late);
            assertContainsRows(listed, haem);
            assertThat(probe.boundDepartmentIds()).contains(Set.of(HAEM_CHEM, SEROLOGY));
            assertThat(probe.findEachById(late.departmentOwnedIds()))
                    .allSatisfy((entity, found) -> assertThat(found).as(entity).isFalse());
            assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, staleDirector)))
                    .containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
        });
    }

    /** Opens {@code context}, then a transaction (rolled back) holding a new restricted department and its rows. */
    private void withLateRestrictedDepartment(AccessContext context, Consumer<DepartmentRows> work) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            transaction.executeWithoutResult(status -> {
                status.setRollbackOnly();
                UUID late = UUID.randomUUID();
                jdbc.sql("""
                                INSERT INTO department
                                       (id, code, name, sensitivity, restricted, sealed, identified_view)
                                VALUES (:id, :code, 'Late restricted fixture (test only)', 'SENSITIVE',
                                        true, false, false)
                                """)
                        .param("id", late)
                        .param("code", "late-" + Long.toHexString(late.getMostSignificantBits() & Long.MAX_VALUE))
                        .update();
                work.accept(departmentRows(late));
            });
        }
    }

    // ---- more restricted-department endpoints (privacy review S3b.1, findings 3 and 4) ----

    @Test
    void theAdminGets404LookingUpARestrictedSampleAnd403ForItsOperations() throws Exception {
        String accession = accessionOf(restricted.sampleId());
        Map<String, String> lookup = Map.of("accessionNo", accession);

        MvcResult admin = postWithKey(ADMIN, SAMPLES + "/lookup", lookup, null);
        assertThat(admin.getResponse().getStatus()).isEqualTo(404);
        assertThat(admin.getResponse().getContentAsString()).doesNotContain(accession);
        assertThat(postWithKey(DIRECTOR, SAMPLES + "/lookup", lookup, null)
                        .getResponse()
                        .getStatus())
                .as("the number is real")
                .isEqualTo(200);
        assertThat(postWithKey(SEROLOGY_ENTRY, SAMPLES + "/lookup", lookup, null)
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);

        assertThat(status(ADMIN, "/api/v1/operations?department=" + RESTRICTED_CODE))
                .isEqualTo(403);
        assertThat(status(RESTRICTED_ENTRY, "/api/v1/operations?department=" + RESTRICTED_CODE))
                .isEqualTo(200);
        // Main-application plan M3.5: the mixed Admin's Data entry writes are withheld (D36), so the save-key gate,
        // which needs a create permission, refuses it; the S3b.1 point (through the Data entry grant) is kept by the
        // mixed reader.
        assertThat(status(MIXED_ADMIN, "/api/v1/operations?department=" + RESTRICTED_CODE))
                .as("a separation conflict: no create permission")
                .isEqualTo(403);
        assertThat(status(MIXED_READER, "/api/v1/operations?department=" + RESTRICTED_CODE))
                .as("through the Data entry grant")
                .isEqualTo(200);
    }

    /** The mixed Admin's Data entry grant is in the restricted department only: no writes in Haem/Chem. */
    @Test
    void theMixedAdminCannotWriteAResultOrAQcRunInHaemChem() throws Exception {
        long results = count("result");
        long readings = count("qc_measurement");
        long runs = count("qc_run");
        String haemAccession = accessionOf(haem.sampleId());

        MvcResult result = postAs(
                MIXED_ADMIN, RESULTS, resultBody("haem-chem", haemAccession, "glucose", 1, Map.of("value", 5.2)));
        MvcResult run = postWithKey(
                MIXED_ADMIN,
                "/api/v1/qc/runs",
                Map.of(
                        "department", "haem-chem",
                        "testCode", "glucose",
                        "runAt", "2026-10-01T12:00:00Z",
                        "readings", List.of(Map.of("lotId", haem.qcLotId().toString(), "value", 5.1))),
                UUID.randomUUID().toString());
        MvcResult reading = postWithKey(
                MIXED_ADMIN,
                "/api/v1/qc/runs/" + haem.qcRunId() + "/readings",
                Map.of("lotId", haem.qcLotId().toString(), "value", 5.1),
                UUID.randomUUID().toString());

        for (MvcResult refused : List.of(result, run, reading)) {
            assertThat(refused.getResponse().getStatus())
                    .as(refused.getResponse().getContentAsString())
                    .isIn(403, 404);
        }
        assertThat(count("result")).isEqualTo(results);
        assertThat(count("qc_measurement")).isEqualTo(readings);
        assertThat(count("qc_run")).isEqualTo(runs);
    }

    // ---- exports of the restricted department (privacy review S3b.1, finding 5; S3.1) ----

    /**
     * The Admin's all-departments grant does not cover the restricted department, so its export is refused (403) and
     * nothing is audited; the Director and the restricted lab head export it (200), each audited once. The mixed
     * Admin's Data entry grant holds no EXPORT there.
     *
     * <p>The period is fixed to the fixtures' days ({@link #FIXTURE_PERIOD}: they are received between 16 Nov 09:30 and
     * 17 Nov 09:30 Guyana time), not a preset relative to today, and every successful export is checked to contain the
     * fixture's test before identifiers are checked absent, so the test keeps covering rows (S3b.1 Codex round 3).
     */
    @Test
    void onlyThoseTheRestrictedDepartmentIsCoveredForExportIt() throws Exception {
        String path = "/api/v1/exports/csv?department=" + RESTRICTED_CODE + "&" + FIXTURE_PERIOD;
        long audits = exportAudits();

        for (String refused : List.of(ADMIN, MIXED_ADMIN)) {
            MvcResult result = getAs(refused, path);
            assertThat(result.getResponse().getStatus())
                    .as("%s: %s", refused, result.getResponse().getContentAsString())
                    .isEqualTo(403);
            assertThat(result.getResponse().getContentAsString())
                    .doesNotContain(RESTRICTED.toString())
                    .doesNotContain(accessionOf(restricted.sampleId()));
        }
        assertThat(exportAudits()).as("a refused export is not audited").isEqualTo(audits);

        for (String allowed : List.of(DIRECTOR, RESTRICTED_HEAD)) {
            MvcResult result = getAs(allowed, path);
            assertThat(result.getResponse().getStatus())
                    .as("%s: %s", allowed, result.getResponse().getContentAsString())
                    .isEqualTo(200);
            assertThat(result.getResponse().getContentAsString())
                    .as("%s: the export holds the fixture's row", allowed)
                    .contains(testCodeOf(restricted));
            assertThat(result.getResponse().getContentAsString())
                    .as("de-identified")
                    .doesNotContain(accessionOf(restricted.sampleId()));
        }
        assertThat(exportAudits()).isEqualTo(audits + 2);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'EXPORT_CREATED' AND department_id = :department
                           AND actor_id IN (:director, :head)
                        """)
                        .param("department", RESTRICTED)
                        .param("director", userId(DIRECTOR))
                        .param("head", userId(RESTRICTED_HEAD))
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
        MvcResult haemExport = getAs(ADMIN, "/api/v1/exports/csv?department=haem-chem&" + FIXTURE_PERIOD);
        assertThat(haemExport.getResponse().getStatus())
                .as("the Admin still exports Haem/Chem")
                .isEqualTo(200);
        assertThat(haemExport.getResponse().getContentAsString())
                .as("the export holds the Haem/Chem fixture's row")
                .contains(testCodeOf(haem));
        assertThat(haemExport.getResponse().getContentAsString())
                .as("de-identified")
                .doesNotContain(accessionOf(haem.sampleId()));
    }

    /** The Guyana days of the {@code departmentRows} fixtures (received 16 Nov 13:30 UTC plus up to one day). */
    private static final String FIXTURE_PERIOD = "from=2026-11-16&to=2026-11-17";

    private String testCodeOf(DepartmentRows rows) {
        return jdbc.sql("SELECT code FROM test_definition WHERE id = :id")
                .param("id", rows.testDefinitionId())
                .query(String.class)
                .single();
    }

    private long exportAudits() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                .query(Long.class)
                .single();
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    // ---- the audit log permission (D55) ----

    @Test
    void theAdminAndTheDirectorHoldAuditReadGloballyWhateverIsRestricted() throws Exception {
        for (String username : List.of(ADMIN, DIRECTOR, MIXED_ADMIN)) {
            assertThat(accessContextOf(username).hasGlobalPermission(Permission.AUDIT_READ))
                    .as(username)
                    .isTrue();
            assertThat(status(username, "/api/v1/test-only/scoping/audit-probe"))
                    .as(username)
                    .isEqualTo(200);
        }
        for (String username : List.of(RESTRICTED_HEAD, RESTRICTED_ENTRY, SEROLOGY_HEAD)) {
            assertThat(accessContextOf(username).hasGlobalPermission(Permission.AUDIT_READ))
                    .as(username)
                    .isFalse();
            assertThat(status(username, "/api/v1/test-only/scoping/audit-probe"))
                    .as(username)
                    .isEqualTo(403);
        }
    }

    /** A department-scoped grant never gives AUDIT_READ, even when its role holds it (D55). */
    @Test
    void aDepartmentGrantWhoseRoleHoldsAuditReadDoesNotGiveIt() throws Exception {
        String role = testRole("TEST_DEPARTMENT_AUDITOR", "AUDIT_READ", "RESULT_READ");
        user("probe.department.auditor", List.of(new Grant(role, SEROLOGY)));
        identityLookup.evictAll();

        AccessContext auditor = accessContextOf("probe.department.auditor");
        assertThat(auditor.hasGlobalPermission(Permission.AUDIT_READ)).isFalse();
        assertThat(auditor.permissions()).containsExactly(Permission.RESULT_READ);
        JsonNode me = json(getAs("probe.department.auditor", "/api/v1/me"));
        assertThat(strings(me.get("permissions"))).containsExactly("RESULT_READ");
        assertThat(status("probe.department.auditor", "/api/v1/test-only/scoping/audit-probe"))
                .isEqualTo(403);
    }

    // ---- helpers ----

    /** Read endpoints that name a department (the form schema needs a configured test, so it is left out). */
    private static List<String> departmentEndpoints(String code) {
        return List.of(
                "/api/v1/departments/" + code + "/tests",
                "/api/v1/results?department=" + code,
                "/api/v1/qc/runs?department=" + code,
                "/api/v1/qc/lots?department=" + code,
                "/api/v1/metrics/results.volume?department=" + code + "&range=7d",
                "/api/v1/departments/" + code + "/dashboard?range=7d");
    }

    /**
     * The request passes the access checks: 200, or for the QC run list the 503 "QC results are being prepared" that
     * is answered only after them (the fixture's QC readings are inserted unevaluated, as in {@code DepartmentIsolationIT}).
     */
    private void assertAllowed(String username, String path) throws Exception {
        MvcResult result = getAs(username, path);
        int status = result.getResponse().getStatus();
        if (path.startsWith("/api/v1/qc/runs?") && status == 503) {
            assertThat(json(result).get("status").asInt())
                    .as("%s %s", username, path)
                    .isEqualTo(503);
            return;
        }
        assertThat(status)
                .as("%s %s: %s", username, path, result.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    private int status(String username, String path) throws Exception {
        return getAs(username, path).getResponse().getStatus();
    }

    private static List<String> codes(JsonNode departments) {
        List<String> codes = new ArrayList<>();
        departments.forEach(department -> codes.add(department.get("code").asString()));
        return codes;
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    private static List<String> sorted(Set<Permission> permissions) {
        return permissions.stream().map(Permission::name).sorted().toList();
    }

    private static void assertContainsRows(Map<String, Map<UUID, UUID>> listed, DepartmentRows rows) {
        rows.departmentOwnedIds()
                .forEach((entity, id) ->
                        assertThat(listed.get(entity)).as("%s rows", entity).containsEntry(id, rows.departmentId()));
    }

    private static void assertLacksRows(Map<String, Map<UUID, UUID>> listed, DepartmentRows rows) {
        rows.departmentOwnedIds()
                .forEach((entity, id) ->
                        assertThat(listed.get(entity)).as("%s rows", entity).doesNotContainKey(id));
    }
}
