package gy.gov.moh.nphrl.labplatform.qc.internal;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * A QC write met a stale {@code @Version} inside its caller's transaction (plan S2.3a): 409 "QC data changed" for a
 * caller that does not retry. That transaction is lost, so a caller that owns it (S2.6a's QC entry, S2.6b's corrective
 * action) catches this type, lets its transaction roll back and runs the whole transaction once more. Fixed texts only.
 */
final class QcStaleVersionException extends ErrorResponseException {

    QcStaleVersionException() {
        super(HttpStatus.CONFLICT, problem(), null);
    }

    private static ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, QcEvaluationService.STALE_DETAIL);
        problem.setTitle(QcEvaluationService.STALE_TITLE);
        return problem;
    }
}
