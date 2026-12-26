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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 *
 * <p><b>{@code afterBegin} never throws</b> (main-application plan M3.11c, Errata E10). The manager calls it after the
 * transaction is begun and its resources are bound to the thread, with no try around the call and in one loop with the
 * other listeners (spring-tx 7.0.12 {@code AbstractPlatformTransactionManager} 520-528): an exception here would leave
 * the begun transaction open and skip the listeners after this one, the commit guard among them. So every
 * {@link RuntimeException} of the binding is caught: one fixed WARN line ({@link #BIND_FAILED}, no exception text) and
 * nothing bound further. The session is then fail-closed, read in Hibernate 7.4.18.Final, the version Spring Boot 4.1.4
 * manages: before any call the filter is the auto-enabled one; {@code Session.enableFilter} replaces it with a new filter
 * with no argument ({@code AbstractSharedSessionContract} 1778-1783, {@code LoadQueryInfluencers} 183-190), and
 * {@code FilterImpl.setParameterList} checks before it stores anything (134-156), so a failure there leaves that new
 * filter without an argument, which falls back to its definition's resolver ({@code FilterImpl.validate} 190-209),
 * {@code DepartmentFilter.FailClosed}, which throws when asked; a failed {@code disableFilter} removed nothing
 * ({@code LoadQueryInfluencers} 192-196). No half-bound state reads a department's rows.
 */
@Component
public class DepartmentFilterBinder implements TransactionExecutionListener {

    /** The fixed line written when the binding failed (no exception text, no department, no value). */
    static final String BIND_FAILED = "The department filter could not be bound when a transaction began; it stays"
            + " fail-closed for that transaction";

    private static final Logger log = LoggerFactory.getLogger(DepartmentFilterBinder.class);

    private final ObjectProvider<EntityManagerFactory> entityManagerFactories;

    public DepartmentFilterBinder(ObjectProvider<EntityManagerFactory> entityManagerFactories) {
        this.entityManagerFactories = entityManagerFactories;
    }

    @Override
    public void afterBegin(TransactionExecution transaction, @Nullable Throwable beginFailure) {
        if (beginFailure != null) {
            return;
        }
        try {
            Optional<AccessContext> access = AccessContextHolder.current();
            if (access.isEmpty()) {
                return; // fail closed: the resolver refuses any department-owned read in this transaction
            }
            EntityManagerFactory factory = entityManagerFactories.getIfUnique();
            if (factory == null
                    || !(TransactionSynchronizationManager.getResource(factory)
                            instanceof EntityManagerHolder holder)) {
                return; // not a JPA transaction: the filter is not involved
            }
            bind(holder.getEntityManager().unwrap(Session.class), access.get());
        } catch (RuntimeException failure) {
            log.warn(BIND_FAILED);
        }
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
