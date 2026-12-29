package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.internal.DepartmentFilterBinder;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;

/**
 * Runs every test method of a persistence test in a {@code SystemScope} (all departments), opened before the
 * test-managed transaction starts and closed after it ends, and imports the {@link DepartmentFilterBinder} that
 * a {@code @DataJpaTest} slice does not scan.
 *
 * <p>For tests of mappings and constraints, not of scoping: department-owned entities fail closed without a scope
 * (plan §2.2), so these tests declare the all-departments scope explicitly. Scoping itself is tested by
 * {@code AccessScopingIT} and {@code DepartmentTaskScopeIT}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@Import(DepartmentFilterBinder.class)
@TestExecutionListeners(
        listeners = WithSystemScope.Listener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
public @interface WithSystemScope {

    /**
     * On a test method of a {@code @WithSystemScope} class: run that method in a <em>user</em> scope with one
     * department grant instead of the system scope (also opened before the test transaction), to prove a
     * persistence test's queries under a single-department user.
     */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @Documented
    @interface AsDepartmentUser {

        /** The department id (a UUID string, e.g. a {@code SeededDepartments} id). */
        String department();

        /** The grant's permissions. */
        Permission[] permissions() default {Permission.RESULT_READ};
    }

    /** Opens the scope before {@link TransactionalTestExecutionListener} (order 4000) begins the transaction. */
    class Listener extends AbstractTestExecutionListener {

        private static final String SCOPE = Listener.class.getName() + ".scope";

        @Override
        public int getOrder() {
            return 3_900;
        }

        @Override
        public void beforeTestMethod(TestContext testContext) {
            if (!AnnotatedElementUtils.hasAnnotation(testContext.getTestClass(), WithSystemScope.class)) {
                return;
            }
            AsDepartmentUser user = testContext.getTestMethod().getAnnotation(AsDepartmentUser.class);
            if (user == null) {
                testContext.setAttribute(SCOPE, AccessContextHolder.openSystemScope("integration-test"));
                return;
            }
            AccessContext context = AccessContext.forUser(
                    UUID.randomUUID(),
                    List.of(AccessContext.Grant.inDepartment(
                            UUID.fromString(user.department()), Set.of(user.permissions()))),
                    DepartmentCatalog.EMPTY);
            testContext.setAttribute(SCOPE, AccessContextHolder.openUserScope(context));
        }

        @Override
        public void afterTestMethod(TestContext testContext) {
            if (testContext.removeAttribute(SCOPE) instanceof AccessContextHolder.OpenScope scope) {
                scope.close();
            }
        }
    }
}
