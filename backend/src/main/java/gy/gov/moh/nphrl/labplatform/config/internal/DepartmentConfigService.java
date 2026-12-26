package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.internal.ConfigCatalog.DepartmentView;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigCatalog.TestView;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Departments, their configured tests and current result forms, for the signed-in caller (plan §2.4, §2.6).
 *
 * <ul>
 *   <li>A department the caller cannot see answers exactly like a department that does not exist (404, same
 *       fixed body), so a response never confirms that it exists. The exception is a restricted department withheld
 *       from the caller's all-departments grant (the Admin in Microbiology, S3b.1): its existence is no secret to
 *       them, so it is 403 like a visible department without the permission.
 *   <li>A visible department then needs {@code RESULT_READ} there ({@code requireDepartment}, 403 otherwise).
 *   <li>A test that is not configured in the department (unknown, or another department's) is 404.
 * </ul>
 */
@Service
class DepartmentConfigService {

    static final String DEPARTMENT_NOT_FOUND = "Department not found.";
    static final String TEST_NOT_FOUND = "Test not found in this department.";
    static final String TEST_MISSING = "Choose a test.";

    /** Longer codes are not looked up (column and CHECK limits). */
    private static final int MAX_CODE_LENGTH = 64;

    private final DepartmentRepository departments;
    private final ConfigCatalog catalog;

    DepartmentConfigService(DepartmentRepository departments, ConfigCatalog catalog) {
        this.departments = departments;
        this.catalog = catalog;
    }

    /** The departments the caller can see, ordered by code (all of them for Admin and Director). */
    @Transactional(readOnly = true)
    public List<Department> visibleDepartments() {
        AccessContext access = AccessContextHolder.require();
        return departments.findAll(Sort.by("code")).stream()
                .filter(department -> access.canSeeDepartment(department.getId()))
                .toList();
    }

    /** A visible department's configuration; needs {@code RESULT_READ} there. */
    @Transactional(readOnly = true)
    public DepartmentView department(String code) {
        return catalog.department(readableDepartment(code));
    }

    /**
     * One configured test of a visible department, with its current form schema; needs {@code RESULT_READ}.
     *
     * @param testCode required; blank is a 400 field error (checked after the department)
     */
    @Transactional(readOnly = true)
    public TestView test(String code, String testCode) {
        DepartmentView department = catalog.department(readableDepartment(code));
        if (testCode == null || testCode.isBlank()) {
            throw testMissing();
        }
        if (testCode.length() > MAX_CODE_LENGTH) {
            throw notFound(TEST_NOT_FOUND);
        }
        return department.test(testCode).orElseThrow(() -> notFound(TEST_NOT_FOUND));
    }

    private Department readableDepartment(String code) {
        AccessContext access = AccessContextHolder.require();
        Department department = code == null || code.length() > MAX_CODE_LENGTH
                ? null
                : departments.findByCode(code).orElse(null);
        if (department == null || !access.knowsDepartment(department.getId())) {
            throw notFound(DEPARTMENT_NOT_FOUND);
        }
        access.requireDepartment(department.getId(), Permission.RESULT_READ);
        return department;
    }

    private static ErrorResponseException notFound(String detail) {
        return new ErrorResponseException(
                HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, detail), null);
    }

    private static ErrorResponseException testMissing() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request is incomplete.");
        problem.setProperty("errors", List.of(Map.of("field", "test", "message", TEST_MISSING)));
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
    }
}
