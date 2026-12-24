package gy.gov.moh.nphrl.labplatform.privacyplantedround5.problems;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s rule B9 (code review round 4 of unit M4-C2, suggestions 4 and 6): a
 * second overload that sets a property beside a reviewed one of the same name, and an exception that overrides the
 * detail's message arguments, which Spring's handler feeds into the detail. Never instantiated or called.
 */
public final class PlantedOverloads {

    private PlantedOverloads() {}

    /** Two overloads of one name: only the first is reviewed in the test. */
    public static final class Problems {

        private Problems() {}

        static ProblemDetail invalid(List<String> errors) {
            ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
            problem.setProperty("errors", List.copyOf(errors));
            return problem;
        }

        static ProblemDetail invalid(String field, long open) {
            ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
            problem.setProperty("open", open);
            return problem;
        }
    }

    /** Feeds a raw count into the detail through its message arguments. */
    public static final class ArgumentsException extends ErrorResponseException {

        private ArgumentsException() {
            super(HttpStatus.CONFLICT);
        }

        @Override
        public Object[] getDetailMessageArguments() {
            return new Object[] {3L};
        }
    }
}
