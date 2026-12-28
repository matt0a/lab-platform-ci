package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import java.lang.reflect.Field;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.AbstractPreDatabaseOperationEvent;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PreDeleteEvent;
import org.hibernate.event.spi.PreDeleteEventListener;
import org.hibernate.event.spi.PreInsertEvent;
import org.hibernate.event.spi.PreInsertEventListener;
import org.hibernate.event.spi.PreUpdateEvent;
import org.hibernate.event.spi.PreUpdateEventListener;
import org.hibernate.event.spi.PreUpsertEvent;
import org.hibernate.event.spi.PreUpsertEventListener;
import org.hibernate.integrator.spi.Integrator;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.ReflectionUtils;

/**
 * Fail-closed writes (defence in depth behind the service checks, plan §2.6): before Hibernate inserts, updates,
 * upserts or deletes a row of a department-owned entity (one carrying the department filter), the current access
 * scope must be able to see the row's department.
 *
 * <ul>
 *   <li>no scope: {@link IllegalStateException} (fail closed);
 *   <li>a department the scope cannot see: {@link AccessDeniedException}.
 * </ul>
 *
 * <p>It checks visibility, not permissions: permissions are the service's job ({@code requireDepartment}). It sees
 * only entity writes; HQL bulk DML has no entity events, so it is forbidden in production code by
 * {@code DataAccessArchitectureTest} (Hibernate does apply the department filter to it, see
 * {@code DepartmentWriteGuardIT}). Registered with every Hibernate session factory through
 * {@code META-INF/services/org.hibernate.integrator.spi.Integrator}, so it also guards test slices.
 */
public final class DepartmentWriteGuard
        implements Integrator,
                PreInsertEventListener,
                PreUpdateEventListener,
                PreUpsertEventListener,
                PreDeleteEventListener {

    private static final String DEPARTMENT_FIELD = "departmentId";

    /** The department field of department-owned entity classes; empty for every other class. */
    private static final ClassValue<Optional<Field>> DEPARTMENT_FIELDS = new ClassValue<>() {
        @Override
        protected Optional<Field> computeValue(Class<?> type) {
            if (!hasDepartmentFilter(type)) {
                return Optional.empty();
            }
            Field field = ReflectionUtils.findField(type, DEPARTMENT_FIELD, UUID.class);
            if (field == null) {
                throw new IllegalStateException(
                        "Department-owned entity without a UUID departmentId field: " + type.getName());
            }
            ReflectionUtils.makeAccessible(field);
            return Optional.of(field);
        }
    };

    @Override
    public void integrate(Metadata metadata, BootstrapContext bootstrapContext, SessionFactoryImplementor factory) {
        EventListenerRegistry registry = factory.getServiceRegistry().getService(EventListenerRegistry.class);
        registry.appendListeners(EventType.PRE_INSERT, this);
        registry.appendListeners(EventType.PRE_UPDATE, this);
        registry.appendListeners(EventType.PRE_UPSERT, this);
        registry.appendListeners(EventType.PRE_DELETE, this);
    }

    @Override
    public boolean onPreInsert(PreInsertEvent event) {
        check(event);
        return false; // never veto silently: refusals throw
    }

    @Override
    public boolean onPreUpdate(PreUpdateEvent event) {
        check(event);
        return false;
    }

    @Override
    public boolean onPreUpsert(PreUpsertEvent event) {
        check(event);
        return false;
    }

    @Override
    public boolean onPreDelete(PreDeleteEvent event) {
        check(event);
        return false;
    }

    private static void check(AbstractPreDatabaseOperationEvent event) {
        Optional<Field> field = DEPARTMENT_FIELDS.get(event.getPersister().getMappedClass());
        if (field.isEmpty()) {
            return;
        }
        AccessContext access = AccessContextHolder.require();
        UUID departmentId = (UUID) ReflectionUtils.getField(field.get(), event.getEntity());
        if (departmentId == null || !access.canSeeDepartment(departmentId)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
    }

    private static boolean hasDepartmentFilter(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Filter filter : current.getAnnotationsByType(Filter.class)) {
                if (DepartmentFilter.NAME.equals(filter.name())) {
                    return true;
                }
            }
        }
        return false;
    }
}
