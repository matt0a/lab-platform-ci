package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@code GET /api/v1/me} (any authenticated user): who is signed in, what they may do and in which departments.
 * Built from {@link IdentityLookup} (never from token claims) plus department names.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "identity", description = "Sign-in and the signed-in user")
class MeController {

    /**
     * Role shown when a user has several grants: the broadest first (Senior scientist between Lab head and Data entry,
     * Viewer last; main-application plan M3.4; Quality assurance after the Director, M3.4b). MVP users have exactly
     * one. An unknown role code comes after these. Display only: a Lab head who also held Quality assurance would be
     * shown as Quality assurance (and lose the alert link while still receiving alerts), a grant set which M3.32 will
     * refuse (D36; M3.32 is not built yet) and which only a grant written in the database by hand can reach (plan
     * M3.4b).
     */
    private static final List<String> ROLE_PRECEDENCE =
            List.of("ADMIN", "DIRECTOR", "QUALITY_ASSURANCE", "LAB_HEAD", "SENIOR_SCIENTIST", "DATA_ENTRY", "VIEWER");

    private final AccessContextBuilder accessContexts;
    private final DepartmentDirectory departmentDirectory;

    MeController(AccessContextBuilder accessContexts, DepartmentDirectory departmentDirectory) {
        this.accessContexts = accessContexts;
        this.departmentDirectory = departmentDirectory;
    }

    @GetMapping("/me")
    @Operation(
            operationId = "getMe",
            summary = "Current user",
            description = "The signed-in user, their role, permissions and departments. Taken from the database"
                    + " (never from the token) and cached for at most 60 seconds per user. The top-level permissions"
                    + " are those held in at least one department; each department lists the permissions held"
                    + " there, which is what decides what the user may do in it.")
    @ApiResponse(responseCode = "200", description = "The signed-in user")
    MeResponse me() {
        // Main-application plan M3.11: the user id comes from the access context the request filter opened (for a
        // token and for a session alike), never from the credential. No parameter: WebArchitectureTest allows only
        // its listed forms, and the JWT principal form is withdrawn with this change.
        UUID userId = AccessContextHolder.require().userId().orElseThrow(MeController::notSignedIn);
        // Already checked by the access context filter; re-checked in case the user was disabled since.
        AccessContextBuilder.UserAccess user = accessContexts.forUser(userId).orElseThrow(MeController::notSignedIn);
        // Exactly what authorisation uses, from the same builder as the request filter (S3b.1): effective permissions
        // per department; unknown permission codes grant nothing and are not shown; a restricted department the
        // user's grants do not cover is not listed.
        UserGrants grants = user.grants();
        AccessContext access = user.access();

        // Display only: every unsealed department of the catalog is covered (the Director; the Admin while none is
        // restricted). Scoping itself follows access.allDepartments(), which no user has (M3.6). A sealed department
        // is listed only for a department grant in it.
        boolean allDepartments = access.coversEveryKnownDepartment();
        List<MeResponse.Department> departments = departmentDirectory.findAll().stream()
                .filter(department -> access.canSeeDepartment(department.id()))
                .map(department -> new MeResponse.Department(
                        department.code(),
                        department.name(),
                        access.permissionsIn(department.id()).stream()
                                .map(Permission::name)
                                .sorted()
                                .toList()))
                .toList();

        return new MeResponse(
                grants.username(),
                grants.displayName(),
                primaryRole(grants.roleCodes()),
                access.permissions().stream().map(Permission::name).sorted().toList(),
                allDepartments,
                departments);
    }

    /**
     * Today's refusal for a token, and the session-ended refusal for a session (both 401). Which credential the request
     * came with is read from the request attribute the session repository keeps (through Spring's request context,
     * which Boot binds before the security filter), not from the security context: only the request filter touches
     * that ({@code ScopingArchitectureTest.CHANGES_THE_SECURITY_CONTEXT}, unit A27-U0).
     */
    private static RuntimeException notSignedIn() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && AppSecurityContextRepository.admittedSession(attributes.getRequest()) != null) {
            return new SessionEndedException();
        }
        return new InvalidBearerTokenException("The access token is not valid.");
    }

    private static String primaryRole(Set<String> roleCodes) {
        return roleCodes.stream()
                .min(Comparator.comparingInt((String code) -> {
                            int rank = ROLE_PRECEDENCE.indexOf(code);
                            return rank < 0 ? Integer.MAX_VALUE : rank;
                        })
                        .thenComparing(Comparator.naturalOrder()))
                .orElse(null);
    }

    /**
     * The signed-in user.
     *
     * @param username login name
     * @param displayName role description shown in the UI
     * @param role role code, e.g. {@code LAB_HEAD} (null if the user has no grant)
     * @param permissions permission names held in at least one department, sorted
     * @param allDepartments true when the user's all-departments grants cover every unsealed department that exists,
     *     restricted ones included (the Director; the Admin only while no department is restricted). Display only:
     *     database scoping follows {@code AccessContext.allDepartments()}, which no user has (main-application plan
     *     M3.6)
     * @param departments the departments in which the user holds any effective permission (all of them when
     *     {@code allDepartments}), by code, each with the permissions held there
     */
    @Schema(
            name = "MeResponse",
            description = "The signed-in user",
            requiredProperties = {"username", "displayName", "role", "permissions", "allDepartments", "departments"})
    record MeResponse(
            String username,
            String displayName,

            @Schema(
                    types = {"string", "null"},
                    description = "Role code, e.g. LAB_HEAD; null if the user has no grant")
            String role,

            List<String> permissions,
            boolean allDepartments,
            List<Department> departments) {

        /**
         * @param permissions effective permission names in this department (the grants that cover it), sorted
         */
        @Schema(
                name = "DepartmentSummary",
                description = "A department, by code, with the signed-in user's permissions in it",
                requiredProperties = {"code", "name", "permissions"})
        record Department(
                String code,
                String name,

                @Schema(description = "Permission names held in this department, sorted")
                List<String> permissions) {}

        /** Masks the username: Spring MVC logs the returned value at DEBUG. */
        @Override
        public String toString() {
            return "MeResponse[username=******, displayName=" + displayName + ", role=" + role + ", permissions="
                    + permissions + ", allDepartments=" + allDepartments + ", departments=" + departments + "]";
        }
    }
}
