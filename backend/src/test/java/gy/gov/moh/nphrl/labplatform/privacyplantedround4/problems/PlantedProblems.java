package gy.gov.moh.nphrl.labplatform.privacyplantedround4.problems;

import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponse;
import org.springframework.web.ErrorResponseException;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s rule B9 (code review round 3 of unit M4-C2, finding 1): the
 * careless ways a raw count reaches a Problem Details body past a rule that matched only the exact owner
 * {@code ProblemDetail} and the names {@code setProperty}/{@code setProperties}; and the control, a problem that only
 * sets its title. Never instantiated or called.
 */
public final class PlantedProblems {

    private PlantedProblems() {}

    /** (a) Writes into the live map {@code getProperties()} returns, through an exception's body. */
    public static final class ReadsTheLiveMap {

        private ReadsTheLiveMap() {}

        static void open(ErrorResponseException problem, long raw) {
            problem.getBody().getProperties().put("open", raw);
        }
    }

    /** (b) A subclass calling {@code setProperty} unqualified: the call's owner is the subclass, not ProblemDetail. */
    public static final class PropertySubclass extends ProblemDetail {

        PropertySubclass(long open) {
            super(409);
            setProperty("open", open);
        }
    }

    /** (c) A subclass with a public getter and no call at all: Jackson writes the getter. */
    public static final class GetterSubclass extends ProblemDetail {

        private final long open;

        GetterSubclass(long open) {
            super(409);
            this.open = open;
        }

        public long getOpen() {
            return open;
        }
    }

    /** Answers a body of its own through an override of {@code ErrorResponse.getBody()}. */
    public static final class OwnBody implements ErrorResponse {

        private OwnBody() {}

        @Override
        public HttpStatusCode getStatusCode() {
            return HttpStatus.CONFLICT;
        }

        @Override
        public ProblemDetail getBody() {
            return ProblemDetail.forStatus(HttpStatus.CONFLICT);
        }
    }

    /** Answers another body through an override of {@code updateAndGetBody}, which Spring's handler calls. */
    public static final class UpdatedBody extends ErrorResponseException {

        private UpdatedBody() {
            super(HttpStatus.CONFLICT);
        }

        @Override
        public ProblemDetail updateAndGetBody(MessageSource messageSource, Locale locale) {
            return ProblemDetail.forStatus(HttpStatus.CONFLICT);
        }
    }

    /** Sets a property through the error response builder. */
    public static final class BuilderProperty {

        private BuilderProperty() {}

        static ErrorResponse response(Throwable cause) {
            return ErrorResponse.builder(cause, HttpStatus.CONFLICT, "Not ready.")
                    .property("open", 3L)
                    .build();
        }
    }

    /** The control: a problem from a status and a fixed text that only sets its title. */
    public static final class TitleOnly {

        private TitleOnly() {}

        static ProblemDetail problem() {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Not ready.");
            problem.setTitle("Not ready");
            return problem;
        }
    }
}
