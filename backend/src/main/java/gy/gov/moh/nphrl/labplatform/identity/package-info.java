/**
 * Identity module public API: who the caller is and what they may see and do (plan §2.2, §2.6).
 *
 * <p>The Hibernate department filter is defined here, once for all modules. Every department-owned entity
 * declares {@code @Filter(name = DepartmentFilter.NAME)}; the filter is
 *
 * <ul>
 *   <li><b>auto-enabled</b> in every Hibernate session, so it cannot be forgotten;
 *   <li><b>applied to load-by-id</b> ({@code applyToLoadByKey}), so {@code findById} of another department's row
 *       returns nothing;
 *   <li><b>fail closed</b>: its parameter is bound by {@code DepartmentFilterBinder} when a transaction begins
 *       under an access scope. Without a scope at that moment the parameter falls back to
 *       {@link gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter.FailClosed}, which throws
 *       {@link java.lang.IllegalStateException} as soon as a query touches a department-owned table.
 * </ul>
 */
@FilterDef(
        name = DepartmentFilter.NAME,
        defaultCondition = DepartmentFilter.CONDITION,
        parameters =
                @ParamDef(
                        name = DepartmentFilter.PARAMETER,
                        type = UUID.class,
                        resolver = DepartmentFilter.FailClosed.class),
        autoEnabled = true,
        applyToLoadByKey = true)
package gy.gov.moh.nphrl.labplatform.identity;

import java.util.UUID;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;
