package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the eight demo role logins at startup if they are missing (plan steps S1.5 and S3b.2) and keeps their
 * password in line with {@code SEED_USER_PASSWORD} (step S1.5b, D28): {@code admin}, {@code director},
 * {@code haemchem.head}, {@code haemchem.entry}, {@code serology.head}, {@code serology.entry}, and for
 * Microbiology (S3b.2) {@code micro.head} and {@code micro.entry}. Display names are role descriptions,
 * never personal names. All share the local-only password {@code SEED_USER_PASSWORD} (BCrypt-hashed); grants
 * follow plan §2.4 (Admin and Director on all departments, Lab head and Data entry on their own department).
 *
 * <p>Active only in the {@code dev}, {@code demo} and {@code ci} profiles, and never together with
 * {@code test} or {@code prod} (a start with {@code prod,dev} must not create the role logins in a production
 * database; privacy review of A27-U0, note 3), and only in the {@code local} identity mode (main-application plan
 * M3.9: in {@code oidc} mode no password exists, and {@code SEED_USER_PASSWORD} is refused). On every start, in one
 * transaction:
 *
 * <ul>
 *   <li>missing seed users are created with their grants;
 *   <li>existing seed users whose stored hash does not match the configured password get a new BCrypt hash
 *       through the entity (so {@code @Version} increments); grants, display name and enabled flag are never
 *       changed. Only these eight usernames are ever read or written;
 *   <li>after a successful commit the updated users are evicted from {@link IdentityLookup}. Tokens already
 *       issued stay valid until they expire (D13).
 * </ul>
 *
 * The password is needed only when there is something to create or check: if it is unset and every seed user
 * exists, nothing changes and a fixed-text warning is logged. If a user must be created and the password is
 * unset, or a supplied password is unusable, startup fails with {@link InvalidSeedPasswordException} (fixed
 * message, never the value) before anything is written. Only counts are logged: never usernames, hashes or the
 * password.
 */
@Component
@Profile(DevUserSeeder.PROFILES)
@ConditionalOnLocalIdentityMode
class DevUserSeeder implements ApplicationRunner {

    static final String PROFILES = "(dev | demo | ci) & !test & !prod";

    static final List<SeedUser> USERS = List.of(
            new SeedUser("admin", "Administrator", SeededRoles.ADMIN_ID, null),
            new SeedUser("director", "Director", SeededRoles.DIRECTOR_ID, null),
            new SeedUser("haemchem.head", "Haem/Chem lab head", SeededRoles.LAB_HEAD_ID, "haem-chem"),
            new SeedUser("haemchem.entry", "Haem/Chem data entry", SeededRoles.DATA_ENTRY_ID, "haem-chem"),
            new SeedUser("serology.head", "Serology lab head", SeededRoles.LAB_HEAD_ID, "serology"),
            new SeedUser("serology.entry", "Serology data entry", SeededRoles.DATA_ENTRY_ID, "serology"),
            new SeedUser("micro.head", "Microbiology lab head", SeededRoles.LAB_HEAD_ID, "micro"),
            new SeedUser("micro.entry", "Microbiology data entry", SeededRoles.DATA_ENTRY_ID, "micro"));

    static final String SCOPE_REASON = "dev-user-seed";

    /** Fixed text: no value, no username. */
    static final String PASSWORD_NOT_SET_WARNING = "SEED_USER_PASSWORD is not set: the existing seed users'"
            + " passwords were not checked or changed. Set it in .env to keep them in line.";

    private static final Logger log = LoggerFactory.getLogger(DevUserSeeder.class);

    private final AppUserRepository users;
    private final RoleRepository roles;
    private final UserDepartmentRoleRepository grants;
    private final DepartmentDirectory departments;
    private final PasswordEncoder passwordEncoder;
    private final SeedProperties seedProperties;
    private final TransactionTemplate transaction;
    private final IdentityLookup identityLookup;

    DevUserSeeder(
            AppUserRepository users,
            RoleRepository roles,
            UserDepartmentRoleRepository grants,
            DepartmentDirectory departments,
            PasswordEncoder passwordEncoder,
            SeedProperties seedProperties,
            PlatformTransactionManager transactionManager,
            IdentityLookup identityLookup) {
        this.users = users;
        this.roles = roles;
        this.grants = grants;
        this.departments = departments;
        this.passwordEncoder = passwordEncoder;
        this.seedProperties = seedProperties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.identityLookup = identityLookup;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedUsers();
    }

    /**
     * Runs in a {@code SystemScope("dev-user-seed")} (plan §2.2: named infrastructure entry point), opened before
     * its transaction.
     *
     * @return how many seed users were created, got a new password hash, or were left unchanged
     */
    Outcome seedUsers() {
        Outcome outcome = AccessContextHolder.callInSystemScope(SCOPE_REASON, this::seedInTransaction);
        log.info(
                "Seed users: {} created, {} password updated, {} unchanged",
                outcome.created(),
                outcome.passwordUpdated(),
                outcome.unchanged());
        return outcome;
    }

    private Outcome seedInTransaction() {
        Outcome outcome = transaction.execute(status -> {
            List<AppUser> existing = new ArrayList<>();
            List<SeedUser> missing = new ArrayList<>();
            for (SeedUser seed : USERS) {
                users.findByUsername(seed.username()).ifPresentOrElse(existing::add, () -> missing.add(seed));
            }
            if (missing.isEmpty() && !seedProperties.isPasswordSet()) {
                log.warn(PASSWORD_NOT_SET_WARNING);
                return new Outcome(0, 0, existing.size());
            }
            // Throws (fixed message) before anything is written if it is unset while users are missing, or unusable.
            String password = seedProperties.requireUsablePassword();

            List<UUID> updated = new ArrayList<>();
            for (AppUser user : existing) {
                if (!passwordEncoder.matches(password, user.getPasswordHash())) {
                    user.changePasswordHash(passwordEncoder.encode(password));
                    updated.add(user.getId());
                }
            }
            create(missing, password);
            evictAfterCommit(updated);
            return new Outcome(missing.size(), updated.size(), existing.size() - updated.size());
        });
        if (outcome == null) {
            throw new IllegalStateException("The user seeder transaction returned no outcome");
        }
        return outcome;
    }

    private void create(List<SeedUser> missing, String password) {
        if (missing.isEmpty()) {
            return;
        }
        Map<String, UUID> departmentIds = departments.findAll().stream()
                .collect(Collectors.toMap(DepartmentDirectory.Department::code, DepartmentDirectory.Department::id));
        Map<UUID, Role> rolesById =
                roles.findAll().stream().collect(Collectors.toMap(Role::getId, Function.identity()));
        Instant now = Instant.now();
        for (SeedUser seed : missing) {
            AppUser user =
                    users.save(new AppUser(seed.username(), passwordEncoder.encode(password), seed.displayName(), now));
            Role role = require(rolesById.get(seed.roleId()), "seeded role");
            grants.save(
                    seed.departmentCode() == null
                            ? UserDepartmentRole.allDepartments(user, role)
                            : UserDepartmentRole.inDepartment(
                                    user, role, require(departmentIds.get(seed.departmentCode()), "department")));
        }
    }

    /** Cached grants are dropped only once the new hashes are committed; a failed commit evicts nothing. */
    private void evictAfterCommit(List<UUID> userIds) {
        if (userIds.isEmpty()) {
            return;
        }
        List<UUID> ids = List.copyOf(userIds);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                ids.forEach(identityLookup::evict);
            }
        });
    }

    private static <T> T require(T value, String what) {
        if (value == null) {
            throw new IllegalStateException("Reference data missing for the user seeder: " + what);
        }
        return value;
    }

    /**
     * @param departmentCode null for all-departments roles
     */
    record SeedUser(String username, String displayName, UUID roleId, String departmentCode) {}

    /** Counts only (what the log shows). */
    record Outcome(int created, int passwordUpdated, int unchanged) {}
}
