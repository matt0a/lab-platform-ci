package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Role grants, for the user seeder (S1.5) and admin-side code. Request-time authorisation reads grants only
 * through {@code IdentityLookup} (S1.6, plan §2.2).
 */
public interface UserDepartmentRoleRepository extends JpaRepository<UserDepartmentRole, UUID> {

    List<UserDepartmentRole> findByUserId(UUID userId);
}
