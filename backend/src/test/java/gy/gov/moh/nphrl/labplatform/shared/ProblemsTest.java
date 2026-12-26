package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** {@link Problems#auditUnavailable()} (main-application plan, section 5d, part (c); step M4.5). */
class ProblemsTest {

    @Test
    void auditUnavailableIsA503WithItsOwnTypeAndFixedTextsAndNoCause() {
        ErrorResponseException unavailable = Problems.auditUnavailable();

        assertThat(unavailable.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(unavailable.getCause()).isNull();
        ProblemDetail problem = unavailable.getBody();
        assertThat(problem.getType()).isEqualTo(URI.create("/problems/audit-unavailable"));
        assertThat(problem.getStatus()).isEqualTo(503);
        assertThat(problem.getTitle()).isEqualTo(Problems.AUDIT_UNAVAILABLE_TITLE);
        assertThat(problem.getDetail()).isEqualTo(Problems.AUDIT_UNAVAILABLE_DETAIL);
        assertThat(problem.getProperties()).isNullOrEmpty();
    }

    @Test
    void auditUnavailableIsANewExceptionEachTime() {
        ErrorResponseException first = Problems.auditUnavailable();
        ErrorResponseException second = Problems.auditUnavailable();

        assertThat(second).isNotSameAs(first);
        assertThat(second.getBody()).isNotSameAs(first.getBody());
    }

    /** Step M3.4d (D331): a role the caller may not give; the texts written out from the plan (Errata 4, X43). */
    @Test
    void roleNotGivableIsA409WithItsOwnTypeAndFixedTextsAndNothingElse() {
        assertFixedConflict(
                Problems.roleNotGivable(),
                "/problems/role-not-givable",
                "Role not available",
                "Only an account with the Admin role can give this role.");
    }

    /** Step M3.4d (D331): one Admin always remains. */
    @Test
    void lastAdminIsA409WithItsOwnTypeAndFixedTextsAndNothingElse() {
        assertFixedConflict(
                Problems.lastAdmin(),
                "/problems/last-admin",
                "The last Admin must remain",
                "This change would leave no active account with the Admin role. At least one must remain.");
    }

    /** Step M3.4d (D345): an account holding an all-departments role is changed only by an Admin. */
    @Test
    void adminAccountProtectedIsA409WithItsOwnTypeAndFixedTextsAndNothingElse() {
        assertFixedConflict(
                Problems.adminAccountProtected(),
                "/problems/admin-account-protected",
                "Account not available",
                "Only an account with the Admin role can turn off this account, cancel its invitation or change its"
                        + " roles.");
    }

    @Test
    void theAdministrationRefusalsAreNewExceptionsEachTime() {
        assertThat(Problems.roleNotGivable()).isNotSameAs(Problems.roleNotGivable());
        assertThat(Problems.lastAdmin().getBody())
                .isNotSameAs(Problems.lastAdmin().getBody());
        assertThat(Problems.adminAccountProtected()).isNotSameAs(Problems.adminAccountProtected());
    }

    private static void assertFixedConflict(ErrorResponseException refusal, String type, String title, String detail) {
        assertThat(refusal.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(refusal.getCause()).isNull();
        ProblemDetail problem = refusal.getBody();
        assertThat(problem.getType()).isEqualTo(URI.create(type));
        assertThat(problem.getStatus()).isEqualTo(409);
        assertThat(problem.getTitle()).isEqualTo(title);
        assertThat(problem.getDetail()).isEqualTo(detail);
        assertThat(problem.getInstance()).isNull();
        assertThat(problem.getProperties()).as("no other property").isNullOrEmpty();
    }
}
