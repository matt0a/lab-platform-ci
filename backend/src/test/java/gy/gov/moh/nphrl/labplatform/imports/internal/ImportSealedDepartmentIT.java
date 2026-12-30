package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.SealedFixtureDepartment;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The upload against a sealed department (main-application plan 5c, Erratum 4's E93 New (1) with its closing paragraph
 * and E110; register item 137, owed by S5.10g until the sealed tier, unit M3-U3, merged). The sealed tier's own fixture
 * department ({@link SealedFixtureDepartment}, sealed and restricted), in this class's own context and database (the
 * marker property), never the shared one; put into the import catalog as its department file would put it, so that the
 * caller's context, not the catalog, decides.
 *
 * <ul>
 *   <li>E93's sealed caller (Data entry in Haematology/Chemistry together with the Director's all-departments grant)
 *       uploading to the sealed department: the unknown department's 404, its body equal to a code's that names no
 *       department, before the body is read (a body over the limit), nothing written.
 *   <li>The contrast: the same caller uploading to the restricted but unsealed Microbiology is told it exists (403),
 *       before the body is read, nothing written; and the sealed department's own Data entry login reaches the test's
 *       lookup there (no profile: {@code import-not-offered}), so the code is really resolved.
 *   <li>A sealed department's sample named in another department's file is the unknown sample's
 *       {@code SAMPLE_NOT_FOUND}, its stored row identical to that of a number no sample has.
 *   <li>An {@code IMPORT_BATCH_STAGED} audit row of a sealed department's load is neither listed nor counted by the
 *       audit page for its readers (the Director and the Admin); one of Haematology/Chemistry is, and its actor, a
 *       user granted only in the sealed department, is shown as withheld.
 * </ul>
 *
 * The gate's place after the department checks for a sealed department is {@code ImportGateNoSyntheticProfileIT}'s
 * (the gate is open here, in {@code ci}). Synthetic only: role-style logins, made-up accession numbers.
 */
@TestPropertySource(properties = "labplatform.test.fixture=sealed-imports")
@Import(SealedFixtureDepartment.InTheImportCatalog.class)
class ImportSealedDepartmentIT extends DepartmentIsolationIT {

    static final UUID SEALED = SealedFixtureDepartment.ID;
    static final String SEALED_CODE = SealedFixtureDepartment.CODE;

    /** E93's sealed caller: Data entry in Haematology/Chemistry and the Director's all-departments grant. */
    static final String OUTSIDER = "imports.outsider.entry";

    /** Data entry in the sealed department only. */
    static final String SEALED_ENTRY = "imports.sealed.entry";

    /** A made-up sample of the sealed department, and a made-up number no sample has. */
    static final String SEALED_SAMPLE = "NPHRL-261196-0996";

    static final String NO_SAMPLE = "NPHRL-261195-0995";

    static final String UPLOAD = "/api/v1/imports";

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ImportBatchJdbc batches;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /** The catalog the upload is given: the one in front ({@code @Primary}). */
    @Autowired
    private gy.gov.moh.nphrl.labplatform.config.ImportProfiles profiles;

    /** The config module's own catalog, by its bean name. */
    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("importProfilesCatalog")
    private gy.gov.moh.nphrl.labplatform.config.ImportProfiles realProfiles;

    /** The uploads counted per person (S5.10t): forgotten before each case, never the slots' holds or permits. */
    @Autowired
    private UploadCounts uploadCounts;

    @BeforeEach
    void sealedFixture() {
        SealedFixtureDepartment.insert(jdbc);
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
        uploadCounts.forgetAll();
        UploadFixtures.registerCorpusSamples(jdbc);
        fixtureLogin(OUTSIDER, Map.of(HAEM_CHEM, "DATA_ENTRY"), true);
        fixtureLogin(SEALED_ENTRY, Map.of(SEALED, "DATA_ENTRY"), false);
        sealedSample();
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    @AfterEach
    void removeLoads() {
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
    }

    // ==== the catalog in front ====

    /**
     * {@link SealedFixtureDepartment.InTheImportCatalog}: the catalog the upload is given answers the fixture's id for
     * its code, which the real catalog does not know (it has no department file), and answers every other question
     * exactly as the real catalog does: each configured department's id, a code no department has, every profile's
     * lookup, a retired test, a test not offered, and the list of all profiles.
     */
    @Test
    void theCatalogInFrontAnswersTheFixtureAndPassesEveryOtherQuestionThrough() {
        assertThat(profiles).as("the upload is given the catalog in front").isNotSameAs(realProfiles);
        assertThat(realProfiles.departmentIdOf(SEALED_CODE))
                .as("no file, so no id")
                .isEmpty();
        assertThat(profiles.departmentIdOf(SEALED_CODE)).contains(SEALED);
        for (String code : List.of("haem-chem", "serology", "micro", "no-such-department")) {
            assertThat(profiles.departmentIdOf(code)).as(code).isEqualTo(realProfiles.departmentIdOf(code));
        }
        assertThat(profiles.departmentIdOf("micro"))
                .as("a configured department has its id")
                .isPresent();
        assertThat(profiles.all()).isEqualTo(realProfiles.all()).isNotEmpty();
        for (gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile profile : realProfiles.all()) {
            assertThat(profiles.find(profile.departmentCode(), profile.testCode()))
                    .isEqualTo(realProfiles.find(profile.departmentCode(), profile.testCode()));
        }
        for (String[] question : List.of(
                new String[] {"serology", SyntheticFiles.RETIRED},
                new String[] {"haem-chem", "no_such_test"},
                new String[] {SEALED_CODE, "glucose"})) {
            assertThat(profiles.find(question[0], question[1]))
                    .as(String.join("/", question))
                    .isEqualTo(realProfiles.find(question[0], question[1]));
        }
    }

    // ==== the department checks ====

    /** E93 New (1), closing paragraph; E110: the sealed caller gets the unknown department's answer, nothing read. */
    @Test
    void anOutsiderUploadingToASealedDepartmentGetsTheUnknownDepartmentsAnswerBeforeAnythingIsRead() throws Exception {
        AccessContext outsider = accessContextOf(OUTSIDER);
        // The Director's grant covers every unsealed department, the restricted Microbiology included; with a sealed
        // department present, allDepartments() is false for everyone (the sealed tier, SealedDepartmentIT).
        assertThat(outsider.departmentIds())
                .as("the Director's grant")
                .contains(SEROLOGY, gy.gov.moh.nphrl.labplatform.config.SeededDepartments.MICRO_ID)
                .doesNotContain(SEALED);
        assertThat(outsider.knowsDepartment(SEALED))
                .as("sealed: unknown to every outsider")
                .isFalse();
        long loads = loads();
        long audits = stagedAuditRows();
        byte[] overTheLimit = UploadFixtures.file("size/body-5mib-plus-one.csv").bytes();

        MvcResult sealed = upload(OUTSIDER, SEALED_CODE, "glucose", overTheLimit);
        MvcResult unknown = upload(OUTSIDER, "no-such-department", "glucose", overTheLimit);

        assertThat(sealed.getResponse().getStatus())
                .as("404, not the 413 of a body that was read, nor a 403")
                .isEqualTo(404);
        assertThat(withoutInstance(sealed)).isEqualTo(withoutInstance(unknown));
        assertThat(sealed.getResponse().getContentType())
                .isEqualTo(unknown.getResponse().getContentType());
        assertThat(sealed.getResponse().getContentAsString()).doesNotContain(SEALED_CODE);
        assertThat(loads()).as("nothing written").isEqualTo(loads);
        assertThat(stagedAuditRows()).as("no audit row").isEqualTo(audits);
    }

    /**
     * The contrast (E93, closing paragraph): a restricted but unsealed department is named to the same caller (403),
     * before the body is read; and the sealed department's own staff reach its test lookup (the code is resolved: the
     * catalog has its id).
     */
    @Test
    void aRestrictedButUnsealedDepartmentIs403AndTheSealedDepartmentsOwnStaffReachItsTests() throws Exception {
        long loads = loads();
        byte[] overTheLimit = UploadFixtures.file("size/body-5mib-plus-one.csv").bytes();
        MvcResult unknown = upload(OUTSIDER, "no-such-department", "culture", overTheLimit);

        MvcResult micro = upload(OUTSIDER, "micro", "culture", overTheLimit);
        MvcResult own = upload(SEALED_ENTRY, SEALED_CODE, "glucose", overTheLimit);

        assertThat(micro.getResponse().getStatus())
                .as("Microbiology is named to a caller with the Director's grant")
                .isEqualTo(403);
        assertThat(withoutInstance(micro)).isNotEqualTo(withoutInstance(unknown));
        assertThat(own.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(own).get("type").asString())
                .as("its own staff pass the department checks and the gate: no profile names the department")
                .isEqualTo("/problems/import-not-offered");
        assertThat(loads()).isEqualTo(loads);
    }

    /**
     * S5.10d (E99, E138): the list of the sealed department's loads, asked by the sealed caller, is answered as a code
     * that names no department. <b>The contrast:</b> the same caller for the restricted but unsealed Microbiology is told
     * it exists (403). <b>The control:</b> the sealed department's own Data entry login gets its list, so the code is
     * really resolved.
     */
    @Test
    void anOutsiderListingASealedDepartmentsLoadsGetsTheUnknownDepartmentsAnswer() throws Exception {
        MvcResult sealed = getAs(OUTSIDER, UPLOAD + "?department=" + SEALED_CODE);
        MvcResult unknown = getAs(OUTSIDER, UPLOAD + "?department=no-such-department");
        MvcResult micro = getAs(OUTSIDER, UPLOAD + "?department=micro");
        MvcResult own = getAs(SEALED_ENTRY, UPLOAD + "?department=" + SEALED_CODE);

        assertThat(sealed.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(sealed)).isEqualTo(withoutInstance(unknown));
        assertThat(sealed.getResponse().getContentType())
                .isEqualTo(unknown.getResponse().getContentType());
        assertThat(sealed.getResponse().getContentAsString()).doesNotContain(SEALED_CODE);
        assertThat(micro.getResponse().getStatus())
                .as("Microbiology is known to the sealed caller through the Director's grant")
                .isEqualTo(403);
        assertThat(own.getResponse().getStatus())
                .as("control: its own staff get the list")
                .isEqualTo(200);
    }

    /**
     * S5.10l (E110, E93 (iv)): a load of the sealed department, asked by its id by the sealed caller, is the unknown id's
     * 404, body for body; never {@code ImportScope}'s 403. The load is written by SQL in the stored form (E138: no
     * profile names the sealed department, so no upload can stage one there). <b>The control:</b> the sealed department's
     * own Data entry login reads it.
     */
    @Test
    void anOutsiderAskingForASealedDepartmentsLoadGetsTheUnknownLoadsAnswer() throws Exception {
        UUID load = UploadFixtures.load(jdbc, SEALED, userId(SEALED_ENTRY), "STAGED", Instant.now());

        MvcResult sealed = getAs(OUTSIDER, UPLOAD + "/" + load);
        MvcResult unknown = getAs(OUTSIDER, UPLOAD + "/" + UUID.randomUUID());
        MvcResult own = getAs(SEALED_ENTRY, UPLOAD + "/" + load);

        assertThat(sealed.getResponse().getStatus()).isEqualTo(404);
        assertThat(sealed.getResponse().getContentAsString())
                .isEqualTo(unknown.getResponse().getContentAsString());
        assertThat(sealed.getResponse().getContentType())
                .isEqualTo(unknown.getResponse().getContentType());
        assertThat(own.getResponse().getStatus())
                .as("control: the load is there, for its own staff")
                .isEqualTo(200);
        assertThat(json(own).get("department").asString()).isEqualTo(SEALED_CODE);
    }

    // ==== the second safeguard: the import SQL's scope ====

    /**
     * Register item 173 (b) (Erratum 5, E145 (b)): behind the department checks, the imports module's own SQL refuses a
     * sealed department to E93's sealed caller ({@code ImportScope.requireDepartment}): {@link ImportBatchJdbc#find}
     * and {@link ImportBatchJdbc#insert} for the sealed department throw {@link AccessDeniedException} before any
     * statement, so nothing is written there. <b>The positive control:</b> the same calls in the caller's own department
     * (Haematology/Chemistry) pass, and the load inserted there is found.
     */
    @Test
    void theImportScopeRefusesTheSealedDepartmentToTheSealedCallerAndAdmitsItsOwnDepartment() {
        AccessContext outsider = accessContextOf(OUTSIDER);
        assertThat(outsider.knowsDepartment(SEALED))
                .as("sealed: unknown to the outsider")
                .isFalse();
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        UUID caller = userId(OUTSIDER);

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(outsider)) {
            assertThatThrownBy(() -> transaction.execute(status -> batches.find(SEALED, UuidV7.next())))
                    .as("find in the sealed department")
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ImportScope.NOT_PERMITTED);
            assertThatThrownBy(() -> transaction.execute(status -> {
                        batches.insert(aLoad(SEALED, 1, caller));
                        return null;
                    }))
                    .as("insert in the sealed department")
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ImportScope.NOT_PERMITTED);

            ImportBatchJdbc.NewBatch own = transaction.execute(status -> {
                ImportBatchJdbc.NewBatch load = aLoad(HAEM_CHEM, batches.nextBatchNo(HAEM_CHEM), caller);
                batches.insert(load);
                return load;
            });
            java.util.Optional<ImportBatchJdbc.BatchRow> found =
                    transaction.execute(status -> batches.find(HAEM_CHEM, own.id()));
            assertThat(found)
                    .as("the control: the caller's own department passes the same scope check")
                    .isPresent();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM import_batch WHERE department_id = :d")
                        .param("d", SEALED)
                        .query(Long.class)
                        .single())
                .as("nothing written in the sealed department")
                .isZero();
    }

    /** A synthetic {@code STAGED} load with made-up counts and a made-up fingerprint. */
    private static ImportBatchJdbc.NewBatch aLoad(UUID department, int batchNo, UUID createdBy) {
        return new ImportBatchJdbc.NewBatch(
                UuidV7.next(),
                department,
                batchNo,
                "glucose",
                1,
                BatchStatus.STAGED,
                null,
                "cd".repeat(32),
                100,
                1,
                0,
                0,
                0,
                LocalDate.parse("2026-11-23"),
                LocalDate.parse("2026-11-23"),
                createdBy,
                Instant.now(),
                Provenances.SYNTHETIC);
    }

    // ==== the stored rows ====

    /**
     * E65 New (2) for a sealed department: a Haematology/Chemistry file naming the sealed department's sample stores it
     * as the unknown sample's row, identical to that of a number no sample has, and nothing of its number.
     */
    @Test
    void aSealedDepartmentsSampleNamedInAnotherDepartmentsFileIsTheUnknownSample() throws Exception {
        String csv = String.join(",", SyntheticFiles.header("glucose")) + "\r\n"
                + SEALED_SAMPLE + ",5.4,2026-11-23 11:30\r\n"
                + NO_SAMPLE + ",5.4,2026-11-23 11:30\r\n";

        MvcResult result = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", csv.getBytes(StandardCharsets.US_ASCII));

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode load = json(result);
        UUID batch = UUID.fromString(load.get("id").asString());
        List<Map<String, Object>> rows =
                jdbc.sql("""
                        SELECT row_no, sample_id, accession_no, class, CAST("values" AS text) AS values_json,
                               CAST(problems AS text) AS problems_json, CAST(different_fields AS text) AS different,
                               matched_result_id, matched_result_version
                          FROM import_row WHERE batch_id = :batch ORDER BY row_no
                        """).param("batch", batch).query().listOfRows();
        assertThat(rows).hasSize(2);
        Map<String, Object> sealed = new java.util.HashMap<>(rows.get(0));
        Map<String, Object> unknown = new java.util.HashMap<>(rows.get(1));
        assertThat(sealed.get("class")).isEqualTo("INVALID");
        assertThat(sealed.get("sample_id")).isNull();
        assertThat(sealed.get("accession_no")).isNull();
        assertThat(jsonMapper.readTree((String) sealed.get("problems_json")).toString())
                .isEqualTo("[{\"code\":\"SAMPLE_NOT_FOUND\",\"field\":\"accession_no\"}]");
        sealed.remove("row_no");
        unknown.remove("row_no");
        assertThat(sealed).as("the two rows cannot be told apart").isEqualTo(unknown);
        assertThat(load.get("periodFrom").isNull()).isTrue();
        assertThat(rowsHolding(batch, SEALED_SAMPLE))
                .as("nothing of the sealed department's number")
                .isZero();

        // The positive control: the sealed department's own sample is found by its own staff's lookup scope, so the
        // fixture sample exists; and the scan finds a number that is stored.
        assertThat(jdbc.sql("SELECT count(*) FROM sample WHERE accession_no = :n AND department_id = :d")
                        .param("n", SEALED_SAMPLE)
                        .param("d", SEALED)
                        .query(Long.class)
                        .single())
                .isOne();
        JsonNode own = json(upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "glucose",
                SyntheticFiles.template("glucose").bytes()));
        assertThat(rowsHolding(
                        UUID.fromString(own.get("id").asString()),
                        CorpusSamples.HAEM_CHEM.getFirst().accessionNo()))
                .isOne();
    }

    // ==== the audit page ====

    /**
     * Plan 5c (j) with M3.7 (erratum F2): the audit page lists and counts only rows of departments its reader's catalog
     * knows and that are not sealed. A sealed department's {@code IMPORT_BATCH_STAGED} row (written here as the audit
     * listener writes one; no upload can stage a load there today, since no profile names a sealed department) is
     * neither listed nor counted for the Director or the Admin. The control: the same row in Haematology/Chemistry is
     * listed and counted, and its actor, granted only in the sealed department, is shown as withheld (M3.7a).
     */
    @Test
    void aSealedDepartmentsUploadAuditRowIsNeitherListedNorCountedForTheAuditReaders() throws Exception {
        Map<String, Long> before = new java.util.HashMap<>();
        Map<String, Long> beforeAll = new java.util.HashMap<>();
        for (String reader : List.of(DIRECTOR, ADMIN)) {
            before.put(reader, totalStaged(reader));
            beforeAll.put(reader, totalAll(reader));
        }

        stagedAuditRow(SEALED, userId(SEALED_ENTRY));

        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE department_id = :d")
                        .param("d", SEALED)
                        .query(Long.class)
                        .single())
                .as("the sealed department's row is in the table")
                .isPositive();
        for (String reader : List.of(DIRECTOR, ADMIN)) {
            JsonNode page = stagedPage(reader);
            assertThat(page.get("totalItems").asLong())
                    .as("%s: the sealed department's row is not counted", reader)
                    .isEqualTo(before.get(reader));
            assertThat(page.toString()).as(reader).doesNotContain(SEALED_CODE);
            assertThat(totalAll(reader))
                    .as("%s: nor counted without the action filter", reader)
                    .isEqualTo(beforeAll.get(reader));
        }

        stagedAuditRow(HAEM_CHEM, userId(SEALED_ENTRY));

        for (String reader : List.of(DIRECTOR, ADMIN)) {
            JsonNode page = stagedPage(reader);
            assertThat(page.get("totalItems").asLong())
                    .as("%s: the control row of Haematology/Chemistry is counted", reader)
                    .isEqualTo(before.get(reader) + 1);
            JsonNode newest = page.get("items").get(0);
            assertThat(newest.get("department").get("code").asString()).isEqualTo("haem-chem");
            assertThat(newest.get("actorKind").asString())
                    .as("%s: an actor granted only in the sealed department is withheld", reader)
                    .isEqualTo("WITHHELD");
            assertThat(newest.get("actor").isNull()).isTrue();
        }
    }

    // ==== helpers ====

    MvcResult upload(String user, String department, String test, byte[] body) throws Exception {
        return mockMvc.perform(post(UPLOAD)
                        .param("department", department)
                        .param("test", test)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user))
                        .contentType("text/csv")
                        .content(body))
                .andReturn();
    }

    JsonNode withoutInstance(MvcResult result) throws Exception {
        ObjectNode body = (ObjectNode) jsonMapper.readTree(result.getResponse().getContentAsString());
        body.remove("instance");
        return body;
    }

    long loads() {
        return jdbc.sql("SELECT count(*) FROM import_batch").query(Long.class).single();
    }

    long stagedAuditRows() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED'")
                .query(Long.class)
                .single();
    }

    long rowsHolding(UUID batchId, String text) {
        return jdbc.sql("""
                        SELECT count(*) FROM import_row
                         WHERE batch_id = :batch AND CAST(to_jsonb(import_row) AS text) LIKE :text
                        """)
                .param("batch", batchId)
                .param("text", "%" + text + "%")
                .query(Long.class)
                .single();
    }

    JsonNode stagedPage(String reader) throws Exception {
        MvcResult page = getAs(reader, "/api/v1/audit-events?action=IMPORT_BATCH_STAGED");
        assertThat(page.getResponse().getStatus()).as(reader).isEqualTo(200);
        return json(page);
    }

    long totalStaged(String reader) throws Exception {
        return stagedPage(reader).get("totalItems").asLong();
    }

    long totalAll(String reader) throws Exception {
        MvcResult page = getAs(reader, "/api/v1/audit-events");
        assertThat(page.getResponse().getStatus()).as(reader).isEqualTo(200);
        return json(page).get("totalItems").asLong();
    }

    /** One {@code IMPORT_BATCH_STAGED} row as the audit listener writes it (entity {@code LOAD}), by plain SQL. */
    void stagedAuditRow(UUID department, UUID actor) {
        jdbc.sql("""
                        INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, entity_id,
                                                 department_id, diff)
                        VALUES (:id, :eventId, :at, :actor, 'IMPORT_BATCH_STAGED', 'LOAD', :entityId, :department,
                                CAST(:diff AS jsonb))
                        """)
                .param("id", UUID.randomUUID())
                .param("eventId", UUID.randomUUID())
                .param("at", Instant.now().atOffset(ZoneOffset.UTC))
                .param("actor", actor)
                .param("entityId", UUID.randomUUID())
                .param("department", department)
                .param(
                        "diff",
                        "{\"testCode\": \"glucose\", \"outcome\": \"STAGED\", \"refusalCode\": null, \"newRows\": 1,"
                                + " \"sameRows\": 0, \"differentRows\": 0, \"invalidRows\": 0}")
                .update();
    }

    /** A role-style login with a fake password, its department grants, and the Director's grant if asked. */
    void fixtureLogin(String username, Map<UUID, String> departmentRoles, boolean director) {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :u")
                        .param("u", username)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                .update();
        List<Map.Entry<UUID, String>> grants = new ArrayList<>(departmentRoles.entrySet());
        for (Map.Entry<UUID, String> grant : grants) {
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                            """)
                    .param("id", UUID.randomUUID())
                    .param("user", id)
                    .param("department", grant.getKey())
                    .param("role", grant.getValue())
                    .update();
        }
        if (director) {
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, NULL, r.id, r.all_departments FROM role r WHERE r.code = 'DIRECTOR'
                            """).param("id", UUID.randomUUID()).param("user", id).update();
        }
    }

    /** The sealed department's made-up sample (patient and sample by plain SQL), once per database. */
    void sealedSample() {
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, 'P-S3A7D2', 'F', '25-34', 4, now())
                        ON CONFLICT (patient_code) DO NOTHING
                        """).param("id", UUID.randomUUID()).update();
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            created_at)
                        SELECT :id, :accession, p.id, :department, :receivedAt, 'ROUTINE', now()
                          FROM patient p WHERE p.patient_code = 'P-S3A7D2'
                        ON CONFLICT (accession_no) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("accession", SEALED_SAMPLE)
                .param("department", SEALED)
                .param("receivedAt", Instant.parse("2026-11-23T14:00:00Z").atOffset(ZoneOffset.UTC))
                .update();
    }
}
