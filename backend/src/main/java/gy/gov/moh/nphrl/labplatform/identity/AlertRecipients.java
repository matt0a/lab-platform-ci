package gy.gov.moh.nphrl.labplatform.identity;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Who receives a department's alerts, QC (plan S3.3, D52) and CRE (S3b.11): every <b>enabled</b> lab head account of
 * the department and every <b>enabled</b> Director account. Recipients are defined by role here, deliberately: the decision names the
 * people who must act (the department's head) and the Director, not everyone who happens to hold {@code ALERT_READ}
 * (Admin holds it but is not notified). Disabled accounts are never recipients; lab heads of other departments never are.
 * For a restricted department (S3b.1) a Director account is a recipient only if its role holds
 * {@link Permission#RESTRICTED_DEPARTMENT_ACCESS}, the rule of the effective permissions. For a sealed department
 * (main-application plan M3.7), or one the department catalog does not know (counted as sealed), no Director account
 * is a recipient: only its own enabled lab heads are.
 *
 * <p>Only the alerts listener's department task calls it: the current scope must be a
 * {@link ExecutionScope.DepartmentTaskScope} of that department holding {@link Permission#ALERT_READ}, otherwise it
 * refuses (fail closed). It returns user ids and role codes only, never login names.
 */
public interface AlertRecipients {

    /** Role code of a lab head recipient. */
    String LAB_HEAD = "LAB_HEAD";

    /** Role code of a Director recipient. */
    String DIRECTOR = "DIRECTOR";

    /**
     * The recipients of any alert of {@code departmentId} (QC rules, S3.3, and {@code CRE}, S3b.11; the name is kept
     * from S3.3), ordered by user id, each user once (a user who is both a lab head and a Director is listed as
     * Director).
     *
     * @throws IllegalStateException without a scope or outside a transaction
     * @throws org.springframework.security.access.AccessDeniedException in any scope other than a department task of
     *     {@code departmentId} with {@code ALERT_READ}
     */
    List<Recipient> qcAlertRecipients(UUID departmentId);

    /**
     * One recipient.
     *
     * @param userId {@code app_user.id}
     * @param roleCode {@link #LAB_HEAD} or {@link #DIRECTOR}
     */
    record Recipient(UUID userId, String roleCode) {

        public Recipient {
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(roleCode, "roleCode");
        }
    }
}
