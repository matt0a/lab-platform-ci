package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.EntityManagerFactory;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Binds the department filter at the start of every transaction from the access scope current at that moment
 * (plan §2.6 layer 2). Registered with the JPA transaction manager by Spring Boot (every
 * {@link TransactionExecutionListener} bean is added to it).
 *
 * <ul>
 *   <li>Every user scope (the Director and the Admin included since main-application plan M3.6) and every
 *       department task: the filter is bound to the explicit allowed list {@link AccessContext#departmentIds()}
 *       ({@link DepartmentFilter#NO_DEPARTMENT} when there are none, so nothing matches). A department the catalog
 *       does not know yet, and a sealed department outside the user's department grants, are therefore never read.
 *   <li>A system scope ({@link AccessContext#allDepartments()}, which covers every department): the filter is
 *       <em>disabled</em> for the transaction rather than given a list of every department, so departments added
 *       later are included and queries stay simple. Tested in {@code AccessScopingIT},
 *       {@code RestrictedDepartmentAccessIT} and {@code SealedDepartmentIT}.
 *   <li>No scope: nothing is bound. The filter stays auto-enabled with its fail-closed resolver, so the first
 *       query on a department-owned table throws {@link IllegalStateException}; reference and identity tables
 *       (login, {@code IdentityLookup}) keep working.
 * </ul>
 *
 * <p>Because binding happens only at transaction start, opening a scope inside a running transaction would not
 * help; {@link AccessContextHolder} refuses that outright.
 */
@Component
public class DepartmentFilterBinder implements TransactionExecutionListener {

    private final ObjectProvider<EntityManagerFactory> entityManagerFactories;

    public DepartmentFilterBinder(ObjectProvider<EntityManagerFactory> entityManagerFactories) {
        this.entityManagerFactories = entityManagerFactories;
    }

    @Override
    public void afterBegin(TransactionExecution transaction, @Nullable Throwable beginFailure) {
        if (beginFailure != null) {
            return;
        }
        Optional<AccessContext> access = AccessContextHolder.current();
        if (access.isEmpty()) {
            return; // fail closed: the resolver refuses any department-owned read in this transaction
        }
        EntityManagerFactory factory = entityManagerFactories.getIfUnique();
        if (factory == null
                || !(TransactionSynchronizationManager.getResource(factory) instanceof EntityManagerHolder holder)) {
            return; // not a JPA transaction: the filter is not involved
        }
        bind(holder.getEntityManager().unwrap(Session.class), access.get());
    }

    /** Binds or disables the filter on {@code session} for {@code access}. */
    static void bind(Session session, AccessContext access) {
        if (access.allDepartments()) {
            session.disableFilter(DepartmentFilter.NAME);
            return;
        }
        Collection<UUID> departments =
                access.departmentIds().isEmpty() ? List.of(DepartmentFilter.NO_DEPARTMENT) : access.departmentIds();
        session.enableFilter(DepartmentFilter.NAME).setParameterList(DepartmentFilter.PARAMETER, departments);
    }
}
