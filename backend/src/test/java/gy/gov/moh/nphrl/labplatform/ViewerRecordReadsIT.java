package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Privacy review of unit M3-U2, P1: a department a caller can merely see is not a department whose records it may read.
 * The Viewer (main-application plan M3.4) holds only {@code DASHBOARD_READ}, so a department of a Viewer grant is
 * visible but its records are not readable. Before the fix the five by-id reads (a sample by accession number and by
 * id, a result, a QC run, a corrective action, a Levey-Jennings lot) answered 403 for such a record and 404 for an
 * unknown one, which told whether the record exists; accession numbers run in sequence per day, so the lookup could map
 * another department's numbers. Now each answers exactly the unknown record's 404: same status, same content type, the
 * same body byte for byte.
 *
 * <p>The login holds Viewer in Haem/Chem and Data entry in Serology, so its union holds {@code RESULT_READ} and
 * {@code QC_READ} and passes every endpoint's coarse {@code @PreAuthorize} gate; only the service's own check can refuse
 * it. Controls: the same login reads its Serology records, and Haem/Chem Data entry reads the Haem/Chem ones. A QC read
 * that passes the access checks may answer the 503 "QC results are being prepared" (the fixture's readings are inserted
 * unevaluated), which comes only after them. Synthetic only: role logins, generated codes.
 */
class ViewerRecordReadsIT extends DepartmentIsolationIT {

    /** Viewer in Haem/Chem (dashboards only) and Data entry in Serology. */
    private static final String VIEWER_AND_ENTRY = "probe.viewer.haem.entry.sero";

    @Autowired
    private PasswordEncoder passwordEncoder;

    private DepartmentRows haem;
    private DepartmentRows serology;
    private UUID haemAction;
    private UUID serologyAction;

    @BeforeEach
    void rowsAndLogin() {
        user(VIEWER_AND_ENTRY);
        identityLookup.evictAll();
        haem = departmentRows(HAEM_CHEM);
        serology = departmentRows(SEROLOGY);
        haemAction = correctiveAction(haem);
        serologyAction = correctiveAction(serology);
    }

    @Test
    void aViewerLookingUpAnotherDepartmentsAccessionNumberGetsTheUnknownNumbersAnswer() throws Exception {
        MvcResult unknown = lookup(VIEWER_AND_ENTRY, "NPHRL-991231-9999");
        assertThat(unknown.getResponse().getStatus()).as("an unknown number").isEqualTo(404);

        MvcResult haemNumber = lookup(VIEWER_AND_ENTRY, accessionOf(haem));
        assertSameAnswer(haemNumber, unknown, "a Haem/Chem number to its Viewer");

        assertThat(lookup(VIEWER_AND_ENTRY, accessionOf(serology)).getResponse().getStatus())
                .as("control: the same login reads its Serology sample")
                .isEqualTo(200);
        assertThat(lookup(HAEM_CHEM_ENTRY, accessionOf(haem)).getResponse().getStatus())
                .as("control: the number is real, and Haem/Chem Data entry reads it")
                .isEqualTo(200);
    }

    @Test
    void aViewerReadingAnotherDepartmentsRecordsByIdGetsTheUnknownRecordsAnswer() throws Exception {
        Map<String, String> paths = new LinkedHashMap<>();
        paths.put("sample", "/api/v1/samples/%s");
        paths.put("result", "/api/v1/results/%s");
        paths.put("QC run", "/api/v1/qc/runs/%s");
        paths.put("corrective action", "/api/v1/qc/corrective-actions/%s");
        paths.put("Levey-Jennings lot", "/api/v1/qc/levey-jennings?lot=%s");
        for (Map.Entry<String, String> entry : paths.entrySet()) {
            String kind = entry.getKey();
            String pattern = entry.getValue();
            MvcResult unknown = getAs(VIEWER_AND_ENTRY, pattern.formatted(UUID.randomUUID()));
            assertThat(unknown.getResponse().getStatus())
                    .as("%s: an unknown id", kind)
                    .isEqualTo(404);

            MvcResult viewer = getAs(VIEWER_AND_ENTRY, pattern.formatted(idOf(kind, haem, haemAction)));
            assertSameAnswer(viewer, unknown, "a Haem/Chem " + kind + " to its Viewer");

            assertPassesTheAccessChecks(
                    getAs(VIEWER_AND_ENTRY, pattern.formatted(idOf(kind, serology, serologyAction))),
                    "control: the same login reads its Serology " + kind);
            assertPassesTheAccessChecks(
                    getAs(HAEM_CHEM_ENTRY, pattern.formatted(idOf(kind, haem, haemAction))),
                    "control: Haem/Chem Data entry reads the Haem/Chem " + kind);
        }
    }

    // ---- helpers ----

    private static void assertSameAnswer(MvcResult actual, MvcResult unknown, String what) throws Exception {
        assertThat(actual.getResponse().getStatus()).as("%s: status", what).isEqualTo(404);
        assertThat(actual.getResponse().getContentType())
                .as("%s: content type", what)
                .isEqualTo(unknown.getResponse().getContentType());
        assertThat(actual.getResponse().getContentAsString())
                .as("%s: body", what)
                .isEqualTo(unknown.getResponse().getContentAsString());
    }

    /** 200, or for a QC read the 503 "being prepared", which is answered only after the access checks. */
    private void assertPassesTheAccessChecks(MvcResult result, String what) throws Exception {
        int status = result.getResponse().getStatus();
        if (status == 503) {
            assertThat(json(result).get("title").asString()).as(what).isEqualTo(QcPreparingException.TITLE);
            return;
        }
        assertThat(status)
                .as("%s: %s", what, result.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    private static UUID idOf(String kind, DepartmentRows rows, UUID action) {
        return switch (kind) {
            case "sample" -> rows.sampleId();
            case "result" -> rows.resultId();
            case "QC run" -> rows.qcRunId();
            case "corrective action" -> action;
            case "Levey-Jennings lot" -> rows.qcLotId();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    private MvcResult lookup(String username, String accessionNo) throws Exception {
        return mockMvc.perform(post("/api/v1/samples/lookup")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(username))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("accessionNo", accessionNo))))
                .andReturn();
    }

    private String accessionOf(DepartmentRows rows) {
        return jdbc.sql("SELECT accession_no FROM sample WHERE id = :id")
                .param("id", rows.sampleId())
                .query(String.class)
                .single();
    }

    /** A corrective action on the set's QC run, inserted with plain SQL. */
    private UUID correctiveAction(DepartmentRows rows) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_corrective_action (id, department_id, test_definition_id, qc_run_id, action,
                                                          recorded_by, recorded_at)
                        VALUES (:id, :department, :test, :run, 'Synthetic corrective action (test only).', :by, :at)
                        """)
                .param("id", id)
                .param("department", rows.departmentId())
                .param("test", rows.testDefinitionId())
                .param("run", rows.qcRunId())
                .param("by", userId(ADMIN))
                .param("at", java.sql.Timestamp.from(Instant.parse("2026-11-17T12:00:00Z")))
                .update();
        return id;
    }

    /** The login, created once per database: Viewer in Haem/Chem, Data entry in Serology, the seed password. */
    private void user(String username) {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", username)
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
        grant(id, "VIEWER", HAEM_CHEM);
        grant(id, "DATA_ENTRY", SEROLOGY);
    }

    private void grant(UUID user, String role, UUID department) {
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", department)
                .param("role", role)
                .update();
    }
}
