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
}
