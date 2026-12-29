package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The thread-bound current {@link AccessContext} (plan §2.2 "Execution scopes"). Not inherited by other threads
 * (a plain {@link ThreadLocal}), so async tasks, pooled and virtual threads start without a scope.
 *
 * <p><b>Fail closed:</b> with no scope, {@link #require()} and the {@code require*} checks throw
 * {@link IllegalStateException}, and department-owned entities cannot be read (see {@link DepartmentFilter}). A
 * missing HTTP context never means "all departments".
 *
 * <p><b>Opening scopes</b> (always closed in {@code finally}; the callback methods do that for you):
 *
 * <ul>
 *   <li>{@link #openUserScope(AccessContext)}: only by the access context filter (enforced by an architecture
 *       test), for an HTTP request.
 *   <li>{@link #runInDepartmentTask}/{@link #callInDepartmentTask}: async event processing for the event's
 *       department. Every caller names the permissions its task needs (department-level only, never audit, hub or
 *       AI), and only allow-listed listeners may call them (architecture test). Pattern: an {@code @Async @TransactionalEventListener} <em>without</em> a transaction opens the
 *       scope and calls a separate {@code @Transactional(propagation = REQUIRES_NEW)} handler, so the order is
 *       async dispatch, scope, transaction, filter, handler. The allow-list today: the rollup update listener
 *       ({@code RESULT_READ}) and the QC alert listener ({@code ALERT_READ}, {@code QC_READ}). In the alert task,
 *       {@code ALERT_READ} also authorises inserting alerts and notifications; their writers accept it only inside a
 *       {@code DepartmentTaskScope} of the row's department, so the permission never lets a user write them.
 *   <li>{@link #runInSystemScope}/{@link #callInSystemScope}: named infrastructure entry points only (an
 *       allow-list in an architecture test); the reason is logged.
 * </ul>
 *
 * <p>Production code never uses the raw {@code open*Scope} handles except {@code openUserScope} in the access
 * context filter; everything else goes through the run/call wrappers, which close the scope in {@code finally}.
 *
 * <p>Rules enforced when a scope is opened: scopes do not nest, and a scope cannot be opened while a transaction is
 * active on the thread (the department filter is bound when a transaction begins, so a scope opened later would
 * not apply to it). Reasons are short kebab-case codes ({@code config-load}), so they cannot carry identifiers.
 */
public final class AccessContextHolder {

    private static final Logger log = LoggerFactory.getLogger(AccessContextHolder.class);

    private static final Pattern REASON = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");
    private static final int MAX_REASON_LENGTH = 64;

    private static final ThreadLocal<AccessContext> CURRENT = new ThreadLocal<>();

    private AccessContextHolder() {}

    /** The current context, or empty when no scope is open on this thread. */
    public static Optional<AccessContext> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /**
     * @throws IllegalStateException when no scope is open (fail closed)
     */
    public static AccessContext require() {
        AccessContext context = CURRENT.get();
        if (context == null) {
            throw new IllegalStateException(
                    "No access scope is active on this thread (fail closed): open a user, department task or "
                            + "system scope first.");
        }
        return context;
    }

    /** {@link AccessContext#requireDepartment} on the current context; fails closed without a scope. */
    public static void requireDepartment(UUID departmentId, Permission permission) {
        require().requireDepartment(departmentId, permission);
    }

    /** {@link AccessContext#requirePermission} on the current context; fails closed without a scope. */
    public static void requirePermission(Permission permission) {
        require().requirePermission(permission);
    }

    /**
     * Opens the {@link ExecutionScope.UserScope} of an HTTP request. Reserved for the access context filter; close
     * the returned handle in {@code finally} (try-with-resources).
     */
    public static OpenScope openUserScope(AccessContext context) {
        Objects.requireNonNull(context, "context");
        if (!(context.scope() instanceof ExecutionScope.UserScope)) {
            throw new IllegalArgumentException("openUserScope needs a user access context");
        }
        return open(context);
    }

    /**
     * Opens a {@link ExecutionScope.DepartmentTaskScope} holding exactly {@code permissions} in the department.
     * Raw handle: production code uses {@link #runInDepartmentTask}/{@link #callInDepartmentTask} instead
     * (architecture test); tests may hold the handle across callbacks and must close it in {@code finally}.
     *
     * @throws IllegalArgumentException if a permission is not department-level (audit, hub, AI)
     */
    public static OpenScope openDepartmentTaskScope(UUID departmentId, String reason, Set<Permission> permissions) {
        Objects.requireNonNull(departmentId, "departmentId");
        OpenScope scope = open(AccessContext.forDepartmentTask(departmentId, checkedReason(reason), permissions));
        log.debug("Department task scope opened: {}", reason);
        return scope;
    }

    /**
     * Opens a {@link ExecutionScope.SystemScope} (all departments) and logs the reason. Raw handle: production
     * code uses {@link #runInSystemScope}/{@link #callInSystemScope}, and only from allow-listed entry points
     * (architecture test).
     */
    public static OpenScope openSystemScope(String reason) {
        OpenScope scope = open(AccessContext.forSystem(checkedReason(reason)));
        log.info("System scope opened: {}", reason);
        return scope;
    }

    /**
     * Runs {@code work} in a department task scope holding exactly {@code permissions}; the scope is cleared
     * afterwards, also on exceptions. Prefer the narrowest set the task needs.
     */
    public static void runInDepartmentTask(
            UUID departmentId, String reason, Set<Permission> permissions, Runnable work) {
        try (OpenScope scope = openDepartmentTaskScope(departmentId, reason, permissions)) {
            work.run();
        }
    }

    /**
     * Calls {@code work} in a department task scope holding exactly {@code permissions}; the scope is cleared
     * afterwards, also on exceptions.
     */
    public static <T> T callInDepartmentTask(
            UUID departmentId, String reason, Set<Permission> permissions, Supplier<T> work) {
        try (OpenScope scope = openDepartmentTaskScope(departmentId, reason, permissions)) {
            return work.get();
        }
    }

    /** Runs {@code work} in a system scope; the scope is cleared afterwards, also on exceptions. */
    public static void runInSystemScope(String reason, Runnable work) {
        try (OpenScope scope = openSystemScope(reason)) {
            work.run();
        }
    }

    /** Calls {@code work} in a system scope; the scope is cleared afterwards, also on exceptions. */
    public static <T> T callInSystemScope(String reason, Supplier<T> work) {
        try (OpenScope scope = openSystemScope(reason)) {
            return work.get();
        }
    }

    private static OpenScope open(AccessContext context) {
        if (CURRENT.get() != null) {
            throw new IllegalStateException("An access scope is already active on this thread; scopes do not nest.");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Open the access scope before the transaction starts (async dispatch, "
                    + "scope, transaction, filter, handler); a transaction is already active on this thread.");
        }
        CURRENT.set(context);
        return new OpenScope(context, Thread.currentThread());
    }

    private static String checkedReason(String reason) {
        if (reason == null
                || reason.length() > MAX_REASON_LENGTH
                || !REASON.matcher(reason).matches()) {
            // The value itself is not repeated: it might contain an identifier.
            throw new IllegalArgumentException(
                    "Scope reason must be a short kebab-case code (lowercase letters, digits, hyphens).");
        }
        return reason;
    }

    /** An open scope; {@link #close()} clears the holder. Closing twice is harmless. */
    public static final class OpenScope implements AutoCloseable {

        private final AccessContext context;
        private final Thread owner;
        private boolean closed;

        private OpenScope(AccessContext context, Thread owner) {
            this.context = context;
            this.owner = owner;
        }

        /** The context this scope installed. */
        public AccessContext context() {
            return context;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException("An access scope must be closed on the thread that opened it.");
            }
            closed = true;
            CURRENT.remove();
        }
    }
}
