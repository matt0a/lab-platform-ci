package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;

/**
 * Infrastructure for access scopes (plan §2.2, §2.6, step S1.6):
 *
 * <ul>
 *   <li>Method security: {@code @PreAuthorize("hasAuthority('RESULT_READ')")} on controllers and services, with
 *       the permission authorities set by {@link AccessContextFilter}.
 *   <li>{@code @Async}: async event listeners follow the scope-opening pattern (async dispatch, department task
 *       scope, {@code REQUIRES_NEW} handler); see {@link gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder}.
 * </ul>
 *
 * The department filter binding is {@link DepartmentFilterBinder}.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@EnableAsync
class AccessScopeConfiguration {}
