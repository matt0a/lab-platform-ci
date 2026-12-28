package gy.gov.moh.nphrl.labplatform.results;

import gy.gov.moh.nphrl.labplatform.audit.internal.AuditEvent;
import gy.gov.moh.nphrl.labplatform.audit.internal.AuditEventRepository;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.IdentifiedViewGate;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.UserLogins;
import gy.gov.moh.nphrl.labplatform.identity.UserPermissions;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.identity.internal.UserGrants;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultComponent;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultComponentRepository;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.StatelessSession;
import org.hibernate.query.MutationQuery;
import org.springframework.data.jpa.domain.DeleteSpecification;
import org.springframework.data.jpa.domain.UpdateSpecification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Test-only code shapes in a scoped module's package, used by {@code ScopingArchitectureTest} to prove its
 * rules fail on the wrong shapes and pass on the right one. Not Spring beans (no stereotype), never registered.
 */
public final class ArchitectureViolationFixtures {

    private ArchitectureViolationFixtures() {}

    /** Probe event. */
    public record ProbeEvent(java.util.UUID departmentId) {}

    /** Wrong: the module listener's transaction starts before the scope could be opened. */
    public static class ModuleListener {
        @ApplicationModuleListener
        void on(ProbeEvent event) {}
    }

    /** Wrong: a transactional listener method. */
    public static class TransactionalMethodListener {
        @Async
        @TransactionalEventListener
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        void on(ProbeEvent event) {}
    }

    /** Wrong: a listener in a transactional class. */
    @Transactional
    public static class TransactionalClassListener {
        @TransactionalEventListener
        void on(ProbeEvent event) {}
    }

    /** Right: async, after commit, no transaction; it would open the scope and call a REQUIRES_NEW handler. */
    public static class CorrectAsyncListener {
        @Async
        @TransactionalEventListener
        void on(ProbeEvent event) {}
    }

    /**
     * Wrong: a class that is not on the list builds a user's context through the one builder (the planted violation of
     * {@code ScopingArchitectureTest}'s rule on building user contexts; plan Amendment 27, K2).
     */
    public static class RogueUserContext {
        Object build(AccessContextBuilder builder, UUID userId) {
            return builder.forUser(userId);
        }
    }

    /** Wrong: the same through a method reference, which a rule on calls alone does not see (code review, finding 2). */
    public static class RogueUserContextByReference {
        Object build(AccessContextBuilder builder, UUID userId) {
            return Optional.of(userId).flatMap(builder::forUser);
        }
    }

    /** Wrong: a class other than the request filter opens a user scope (code review of A27-U0, round 3, finding 3). */
    public static class RogueUserScope {
        Object open(AccessContext context) {
            return AccessContextHolder.openUserScope(context);
        }
    }

    /** Wrong: the same through a method reference. */
    public static class RogueUserScopeByReference {
        Object open(AccessContext context) {
            return Optional.of(context).map(AccessContextHolder::openUserScope);
        }
    }

    /** A stand-in for a builder that can be extended (the real one is final; code review of A27-U0, round 2). */
    public static class ContextMaker {
        public Object make(UUID userId) {
            return userId;
        }
    }

    /** Its subclass, which inherits {@code make}. */
    public static class ContextMakerSubclass extends ContextMaker {}

    /** Wrong: calls the inherited method through the subclass, by a call and by a method reference. */
    public static class RogueInheritedCall {
        Object build(ContextMakerSubclass maker, UUID userId) {
            return maker.make(userId);
        }

        Object buildByReference(ContextMakerSubclass maker, UUID userId) {
            return Optional.of(userId).map(maker::make);
        }
    }

    /** Wrong: a user's context made from grants around the one builder (code review of A27-U0, finding 2). */
    public static class RogueContextFromGrants {
        Object build(UUID userId) {
            return AccessContext.forUser(userId, List.of(), DepartmentCatalog.EMPTY);
        }
    }

    /** Wrong: a user's grants turned into a context by a class other than the builder (the same finding). */
    public static class RogueGrantsToContext {
        Object build(UserGrants grants) {
            return grants.toAccessContext(DepartmentCatalog.EMPTY);
        }
    }

    /** Wrong: a class not on the caller list asks about another user's permissions (finding 3; privacy note 1). */
    public static class RogueUserPermissionsCaller {
        boolean ask(UserPermissions permissions, UUID userId, UUID departmentId) {
            return permissions.holds(userId, Permission.RESULT_READ, departmentId);
        }
    }

    /** Wrong: a class that is not on the allow-list opens a system scope. */
    public static class RogueSystemScope {
        void run() {
            AccessContextHolder.runInSystemScope("rogue-task", () -> {});
        }
    }

    /** Wrong: raw scope handles instead of the try/finally wrappers. */
    public static class RawScopeHandles {
        void run(UUID departmentId) {
            AccessContextHolder.openDepartmentTaskScope(departmentId, "rogue-task", Permission.DEPARTMENT_LEVEL)
                    .close();
            AccessContextHolder.openSystemScope("rogue-task").close();
        }
    }

    /** Wrong: switches the department filter itself. */
    public static class FilterToggler {
        void run(EntityManager entityManager) {
            Session session = entityManager.unwrap(Session.class);
            session.disableFilter(DepartmentFilter.NAME);
            session.enableFilter(DepartmentFilter.NAME);
        }
    }

    /** Wrong: plain JDBC outside the allow-list (no automatic department filter). */
    public static class JdbcUser {
        Object run(JdbcClient jdbc) {
            return jdbc.sql("SELECT 1").query().singleValue();
        }
    }

    /** Wrong: a native JPA query outside the allow-list. */
    public static class NativeQueryUser {
        Object run(EntityManager entityManager) {
            return entityManager.createNativeQuery("SELECT 1").getSingleResult();
        }
    }

    /** Wrong: native repository queries (a plain interface: not a Spring Data repository, never registered). */
    public interface NativeQueryDeclarations {
        @Query(value = "SELECT 1", nativeQuery = true)
        Object nativeQuery();

        @NativeQuery("SELECT 1")
        Object nativeQueryAnnotation();

        /** Right: JPQL is filtered. */
        @Query("select count(r) from Result r")
        long jpqlQuery();
    }

    /** Wrong: HQL bulk DML through Spring Data on a department-owned entity. */
    public static class BulkDml {
        void run(ResultComponentRepository components) {
            components.deleteAllInBatch();
        }
    }

    /** Wrong: a {@code @Modifying} query declaration. */
    public interface ModifyingDeclarations {
        @Modifying
        @Query("delete from ResultComponent c")
        int deleteEverything();
    }

    /**
     * Specification-based bulk delete/update (a plain interface: it does not extend Spring Data's
     * {@code Repository}, so it is never registered as a repository).
     */
    public interface ComponentSpecifications extends JpaSpecificationExecutor<ResultComponent> {

        /** The ordinary entity delete a real repository also has (CrudRepository#delete(T)). */
        void delete(ResultComponent component);
    }

    /** Wrong: bulk DML through {@code JpaSpecificationExecutor}. */
    public static class SpecificationBulkDml {
        void run(ComponentSpecifications components) {
            components.delete((DeleteSpecification<ResultComponent>) null);
            components.update((UpdateSpecification<ResultComponent>) null);
        }
    }

    /** Right: an ordinary entity delete through a repository that also has specifications. */
    public static class EntityDeleteWithSpecificationRepository {
        void run(ComponentSpecifications components, ResultComponent component) {
            components.delete(component);
        }
    }

    /** Wrong: executing a Hibernate mutation query. */
    public static class MutationQueryUser {
        int run(MutationQuery query) {
            return query.executeUpdate();
        }
    }

    /** Wrong: a named mutation query. */
    public static class NamedMutationUser {
        Object run(Session session) {
            return session.createNamedMutationQuery("anything");
        }
    }

    /** Wrong: a stateless session (no persistence-context events, so no write guard). */
    public static class StatelessSessionOpener {
        Object run(SessionFactory sessionFactory) {
            return sessionFactory.openStatelessSession();
        }
    }

    /** Wrong: depends on {@code StatelessSession}. */
    public static class StatelessSessionHolder {
        StatelessSession session;
    }

    /** Wrong: a department task opened by a class that is not on the allow-list. */
    public static class RogueDepartmentTask {
        void run(UUID departmentId) {
            AccessContextHolder.runInDepartmentTask(
                    departmentId, "rogue-task", Set.of(Permission.RESULT_READ), () -> {});
        }
    }

    /** Wrong: reads the audit log outside the (allow-listed) audit read service. */
    public static class AuditReader {
        Object run(AuditEventRepository auditEvents, UUID id) {
            auditEvents.count();
            return auditEvents.findById(id);
        }
    }

    /** Right: writing the audit log (the audit listener's job) is not a read. */
    public static class AuditWriter {
        Object run(AuditEventRepository auditEvents, AuditEvent event) {
            return auditEvents.save(event);
        }
    }

    /** Wrong: user logins are for the audit log page only (S3.5 privacy review); nobody else may look them up. */
    public static class LoginReader {
        Object run(UserLogins logins, UUID userId) {
            return logins.loginsOf(Set.of(userId));
        }
    }

    /** Wrong: asks the identified view gate (main-application plan M3.8) without being on its allow-list. */
    public static class IdentifiedViewReader {
        void run(UUID departmentId) {
            IdentifiedViewGate.require(departmentId);
        }
    }

    /** Wrong too: asks the access context directly, around the gate. */
    public static class IdentifiedViewChecker {
        boolean run(UUID departmentId) {
            return AccessContextHolder.require().canSeeIdentified(departmentId);
        }
    }

    /**
     * Wrong (unit M3-U3, review 1, finding 3): reads the constant around the gate, as
     * {@code hasPermission(dept, IDENTIFIED_VIEW)} would.
     */
    public static class IdentifiedViewPermissionReader {
        boolean run(UUID departmentId) {
            return AccessContextHolder.require().hasPermission(departmentId, Permission.IDENTIFIED_VIEW);
        }
    }

    /** Wrong too: a user-wide authority check that names the identified view. */
    public static class IdentifiedViewAuthorityCheck {
        @org.springframework.security.access.prepost.PreAuthorize("hasAuthority('IDENTIFIED_VIEW')")
        void run() {}
    }

    /** Wrong too (code confirm round 2, suggestion 4): the same user-wide check through {@code @Secured}. */
    public static class IdentifiedViewSecuredCheck {
        @org.springframework.security.access.annotation.Secured("IDENTIFIED_VIEW")
        void run() {}
    }

    /** Wrong too: the same user-wide check through {@code @RolesAllowed}. */
    public static class IdentifiedViewRolesAllowedCheck {
        @jakarta.annotation.security.RolesAllowed("IDENTIFIED_VIEW")
        void run() {}
    }

    /** Wrong too: names a permission by text, which reaches the identified view without reading the field. */
    public static class PermissionByName {
        Permission run(String name) {
            return Permission.valueOf(name);
        }
    }

    /** Wrong too: the same by a method reference. */
    public static class PermissionByNameReference {
        java.util.function.Function<String, Permission> run() {
            return Permission::valueOf;
        }
    }

    /** Wrong: names the session table (main-application plan M3.10); only the session service may. */
    public static class SessionTableReader {
        static final String SQL = "SELECT id FROM user_session WHERE ended_at IS NULL";

        String sql() {
            return SQL;
        }
    }

    /** Wrong too: merely holding the lookup (a field or constructor parameter) is a dependency. */
    public static class LoginHolder {
        private final UserLogins logins;

        LoginHolder(UserLogins logins) {
            this.logins = logins;
        }

        @Override
        public String toString() {
            return String.valueOf(logins);
        }
    }

    /** Wrong (plan 5c (l), K5): a class outside the imports module that names a load's table in SQL. Never called. */
    public static class ImportBatchReader {
        Object run(JdbcClient jdbc) {
            return jdbc.sql("SELECT count(*) FROM import_batch")
                    .query(Long.class)
                    .single();
        }
    }

    /** Wrong too: naming the staged rows' table. Never called. */
    public static class ImportRowReader {
        Object run(JdbcClient jdbc) {
            return jdbc.sql("SELECT row_no FROM import_row")
                    .query(Integer.class)
                    .list();
        }
    }

    /** Right for the table-access rule: {@code import_row_archive} is another table, not {@code import_row}. */
    public static class ImportRowArchiveReader {
        Object run(JdbcClient jdbc) {
            return jdbc.sql("SELECT row_no FROM import_row_archive")
                    .query(Integer.class)
                    .list();
        }
    }
}
