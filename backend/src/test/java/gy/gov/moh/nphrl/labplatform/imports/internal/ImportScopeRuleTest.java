package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import gy.gov.moh.nphrl.labplatform.ImportScopeRuleFixtures;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Every statement of {@link ImportBatchJdbc} and {@link ImportRowJdbc} goes through {@link ImportScope} (main-
 * application plan 5c (d) as changed by Erratum 2's E63; built in S5.10g, Erratum 4, E102 New (14)): every method of
 * the two classes that runs a statement ({@code JdbcClient.sql}) also calls {@code ImportScope.requireDepartment},
 * unless it is a door method named in {@link #DOORS} with its reason. The sweep's and staging retention's doors (S5.15)
 * are added there by the step that builds them, with their own scope checks and cases (E63, E73).
 *
 * <p>Read from the class files (a call in the method's own code, or in a lambda it holds: ArchUnit gives a lambda's
 * calls to the method that holds the lambda): it sees a statement method that checks nothing; it does not see a check
 * made in another class the method calls, or a statement run through a helper of the same class (each such helper would
 * itself be a statement method and so be held to the rule).
 */
class ImportScopeRuleTest {

    private static final String JDBC_CLIENT = "org.springframework.jdbc.core.simple.JdbcClient";

    private static final String SCOPE = ImportScope.class.getName();

    /** Door methods (owner#name) that make their own scope check instead, each with its reason. None until S5.15. */
    static final Map<String, String> DOORS = Map.of();

    @Test
    void everyStatementMethodOfTheTwoClassesChecksTheScope() {
        JavaClasses classes = new ClassFileImporter().importClasses(ImportBatchJdbc.class, ImportRowJdbc.class);

        assertThat(findings(classes)).isEmpty();
    }

    /** The control: the rule really sees today's statement methods, so a rule that matched nothing fails. */
    @Test
    void theRuleSeesTodaysStatementMethods() {
        JavaClasses classes = new ClassFileImporter().importClasses(ImportBatchJdbc.class, ImportRowJdbc.class);

        assertThat(statementMethods(classes))
                .contains(
                        ImportBatchJdbc.class.getName() + "#insert",
                        ImportBatchJdbc.class.getName() + "#find",
                        ImportBatchJdbc.class.getName() + "#move",
                        ImportBatchJdbc.class.getName() + "#nextBatchNo",
                        // S5.10a: the SAME_FILE read.
                        ImportBatchJdbc.class.getName() + "#earlierLoadOfTheSameFile",
                        // S5.10d: the list of loads.
                        ImportBatchJdbc.class.getName() + "#list",
                        ImportRowJdbc.class.getName() + "#insert",
                        ImportRowJdbc.class.getName() + "#rows");
    }

    @Test
    void aStatementMethodThatChecksNothingIsReported() {
        JavaClasses planted = new ClassFileImporter().importClasses(ImportScopeRuleFixtures.UncheckedStatement.class);

        assertThat(findings(planted))
                .containsExactly(ImportScopeRuleFixtures.UncheckedStatement.class.getName() + "#readsWithoutTheScope");
    }

    @Test
    void everyDoorHasItsReason() {
        assertThat(DOORS.values()).allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    /** {@code owner#method} of every statement method that neither checks the scope nor is a door. */
    static List<String> findings(JavaClasses classes) {
        TreeSet<String> found = new TreeSet<>();
        for (JavaClass owner : classes) {
            for (JavaMethod method : owner.getMethods()) {
                String name = owner.getName() + "#" + method.getName();
                if (runsAStatement(method) && !checksTheScope(method) && !DOORS.containsKey(name)) {
                    found.add(name);
                }
            }
        }
        return List.copyOf(found);
    }

    private static List<String> statementMethods(JavaClasses classes) {
        TreeSet<String> found = new TreeSet<>();
        for (JavaClass owner : classes) {
            for (JavaMethod method : owner.getMethods()) {
                if (runsAStatement(method)) {
                    found.add(owner.getName() + "#" + method.getName());
                }
            }
        }
        return List.copyOf(found);
    }

    private static boolean runsAStatement(JavaMethod method) {
        for (JavaMethodCall call : method.getMethodCallsFromSelf()) {
            if (call.getTargetOwner().isAssignableTo(JDBC_CLIENT)
                    && call.getName().equals("sql")) {
                return true;
            }
        }
        return false;
    }

    private static boolean checksTheScope(JavaMethod method) {
        for (JavaMethodCall call : method.getMethodCallsFromSelf()) {
            if (call.getTargetOwner().getName().equals(SCOPE) && call.getName().equals("requireDepartment")) {
                return true;
            }
        }
        return false;
    }
}
