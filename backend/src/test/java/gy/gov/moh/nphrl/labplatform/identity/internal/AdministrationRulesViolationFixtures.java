package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.net.URI;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.ErrorResponseException;

/**
 * Planted test-only classes for {@code AdministrationRulesArchitectureTest}: each refuses an administration change the
 * way the rule forbids (around the one decision), so the rule is shown to fail on them while the production classes
 * pass. Never Spring beans, never called.
 */
final class AdministrationRulesViolationFixtures {

    private AdministrationRulesViolationFixtures() {}

    /** A would-be service that answers the last Admin itself instead of through {@code AdministrationRules}. */
    static final class AnswersTheLastAdminItself {

        ErrorResponseException refuse() {
            return Problems.lastAdmin();
        }
    }

    /** One that takes the protected account's answer by a method reference. */
    static final class ReferencesTheProtectedAccountAnswer {

        Supplier<ErrorResponseException> refusal() {
            return Problems::adminAccountProtected;
        }
    }

    /** One that judges which roles may be given around the decision. */
    static final class JudgesGivableRolesItself {

        boolean mayGive() {
            return GivableRoles.mayGive(Set.of("QUALITY_ASSURANCE"), true, new GivableRoles.Role("LAB_HEAD", false));
        }
    }

    /** One that builds the role's refusal from its type string (code review of unit M3-U3a, round 1, finding 1). */
    static final class BuildsTheRoleRefusalFromItsType {

        ErrorResponseException refuse() {
            ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.CONFLICT);
            problem.setType(URI.create("/problems/role-not-givable"));
            return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }
    }

    /** A would-be decision that reads the database (round 1, finding 2): it keeps a JDBC client. */
    static final class ImpureDecision {

        private final JdbcClient jdbc;

        ImpureDecision(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        JdbcClient jdbc() {
            return jdbc;
        }
    }

    /**
     * A would-be decision that takes a {@code Supplier}, through which the service could read the database inside its
     * lambda (confirm round, finding 3): JDK-only, yet not pure.
     */
    static final class DecisionWithASupplier {

        static boolean decide(Supplier<Boolean> lookUp) {
            return lookUp.get();
        }
    }

    /** One that builds the role's refusal in a method of the decision's name, but in another class. */
    static final class ProblemForElsewhere {

        static ErrorResponseException problemFor() {
            return Problems.roleNotGivable();
        }
    }
}
