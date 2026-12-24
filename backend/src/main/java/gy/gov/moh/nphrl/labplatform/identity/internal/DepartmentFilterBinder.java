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
 *   <li>Scope with specific departments (Lab head, Data entry, department task, and an all-departments grant
 *       without {@code RESTRICTED_DEPARTMENT_ACCESS}, i.e. the Admin, S3b.1): the filter is bound to the explicit
 *       allowed list {@link AccessContext#departmentIds()} ({@link DepartmentFilter#NO_DEPARTMENT} when there are
 *       none, so nothing matches). A department the catalog does not know yet is therefore never read.
 *   <li>Scope with all departments ({@link AccessContext#allDepartments()}: the Director and a system scope, which
 *       cover restricted and unknown departments too): the filter is <em>disabled</em> for the transaction rather
 *       than given a list of every department, so departments added later are included and queries stay simple.
 *       Tested in {@code AccessScopingIT} and {@code RestrictedDepartmentAccessIT}.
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
