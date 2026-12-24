package gy.gov.moh.nphrl.labplatform.privacyplantedround2.attack;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * The builder's own attack on the answer rules (code review round 2 of unit M4-C2): a Problem Details answer carrying a
 * raw count set at run time; and the control, one with only a title and detail. Never called.
 */
public final class PlantedProblem {

    private PlantedProblem() {}

    /** Sets a raw count as a property. */
    public static final class SetsAProperty {

        private SetsAProperty() {}

        static ProblemDetail problem() {
            ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
            problem.setProperty("total", 3L);
            return problem;
        }
    }

    /** The control. */
    public static final class TitleOnly {

        private TitleOnly() {}

        static ProblemDetail problem() {
            ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
            problem.setTitle("Not ready");
            return problem;
        }
    }
}
