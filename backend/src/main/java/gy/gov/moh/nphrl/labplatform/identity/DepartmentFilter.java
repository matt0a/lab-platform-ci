package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Collection;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Names of the Hibernate department filter defined in this package's {@code package-info} (plan §2.6 layer 2).
 *
 * <p>Every department-owned entity is annotated {@code @Filter(name = DepartmentFilter.NAME)} and maps its
 * {@code department_id} column. The filter only covers JPA/HQL reads; native SQL and {@code JdbcClient} queries
 * must add {@code department_id = ANY(:allowed)} themselves.
 */
public final class DepartmentFilter {

    /** Filter name used in {@code @Filter} on department-owned entities. */
    public static final String NAME = "departmentFilter";

    /** The list parameter: the departments the current scope may see. */
    public static final String PARAMETER = "departmentIds";

    /** SQL condition applied to every department-owned table. */
    public static final String CONDITION = "department_id in (:" + PARAMETER + ")";

    /**
     * Bound when a scope may see no department at all (a user without grants): the nil UUID, which no department
     * has (department ids are UUIDv7), so the condition matches nothing and {@code in ()} is never generated.
     */
    public static final UUID NO_DEPARTMENT = new UUID(0L, 0L);

    private DepartmentFilter() {}

    /**
     * Parameter resolver of last resort: Hibernate calls it only when the filter's parameter was never bound, i.e.
     * the transaction (or session) began without an access scope. It refuses, so department-owned rows are never
     * read unscoped.
     */
    public static final class FailClosed implements Supplier<Collection<UUID>> {

        @Override
        public Collection<UUID> get() {
            throw new IllegalStateException("Department-owned data read in a transaction that began without an "
                    + "access scope (fail closed). Open a user, department task or system scope before the "
                    + "transaction starts.");
        }
    }
}
