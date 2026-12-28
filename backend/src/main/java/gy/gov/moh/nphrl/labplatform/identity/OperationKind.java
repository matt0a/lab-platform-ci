package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Optional;

/**
 * What an operation key may create (plan step S1.13b), and the permission it needs in the operation's department:
 * to be issued, to be used by a create, and for every operations endpoint (get, list, abandon, acknowledge).
 */
public enum OperationKind {
    /** {@code POST /api/v1/samples}. */
    SAMPLE("sample", Permission.SAMPLE_REGISTER, Permission.RESULT_READ, "/api/v1/samples/"),
    /** {@code POST /api/v1/results}. */
    RESULT("result", Permission.RESULT_ENTER, Permission.RESULT_READ, "/api/v1/results/"),
    /**
     * {@code POST /api/v1/qc/runs} (a run with its control readings) or {@code POST /api/v1/qc/runs/{id}/readings} (a
     * missing level of a run), plan step S2.6a. The created record is the QC run in both cases.
     */
    QC_RUN("qc_run", Permission.QC_ENTER, Permission.QC_READ, "/api/v1/qc/runs/"),
    /**
     * {@code POST /api/v1/qc/runs/{id}/corrective-actions} (a corrective action that closes a rejected run's open
     * review), plan step S2.6b. Needs QC_CORRECTIVE_ACTION (lab heads), not QC_ENTER. The created record is the
     * corrective action.
     */
    QC_CORRECTIVE_ACTION(
            "qc_corrective_action",
            Permission.QC_CORRECTIVE_ACTION,
            Permission.QC_READ,
            "/api/v1/qc/corrective-actions/");

    private final String code;
    private final Permission permission;
    private final Permission readPermission;
    private final String resourcePath;

    OperationKind(String code, Permission permission, Permission readPermission, String resourcePath) {
        this.code = code;
        this.permission = permission;
        this.readPermission = readPermission;
        this.resourcePath = resourcePath;
    }

    /** The API code: {@code sample}, {@code result}, {@code qc_run} or {@code qc_corrective_action}. */
    public String code() {
        return code;
    }

    /** The create permission needed in the operation's department. */
    public Permission permission() {
        return permission;
    }

    /**
     * The permission needed in the operation's department to open the created record ({@code GET /samples/{id}} and
     * {@code GET /results/{id}}: RESULT_READ; {@code GET /qc/runs/{id}}: QC_READ), so a completed operation links
     * the record exactly when the caller may open it (Codex review of S2.6a).
     */
    public Permission readPermission() {
        return readPermission;
    }

    /** The path of the created record by its internal id, e.g. {@code /api/v1/samples/<id>}. */
    public String resourcePath(java.util.UUID id) {
        return resourcePath + id;
    }

    /** The kind with this API code; empty for anything else. */
    public static Optional<OperationKind> fromCode(String code) {
        for (OperationKind kind : values()) {
            if (kind.code.equals(code)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
