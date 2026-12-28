package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A throwable proxy with the original's class name, stack frames, common-frame count and cyclic flag, and a fixed text
 * in place of its message (plan M2.6a, Amendment 13, measure 1).
 *
 * <p>{@link #getMessage()} is {@value #MESSAGE_WITHHELD}, or {@code [message withheld; SQLSTATE <state>]} when the
 * original is logback's {@link ThrowableProxy} over a {@link SQLException} whose SQLSTATE is exactly five characters
 * of {@code 0-9A-Z}. {@link #getOverridingMessage()} is always null, so logback writes the class name and the fixed
 * text and never the throwable's own {@code toString()}. The cause and the suppressed throwables are wrapped the same
 * way, within two bounds.
 *
 * <p><b>Bounds (correction 2).</b> The copy of one event's chain is at most {@value #MAX_LEVELS} levels deep and holds
 * at most {@value #MAX_PROXIES} proxies, so it can neither exhaust the stack (it runs deeper in the stack than
 * logback's own construction of the chain did) nor grow without end over a proxy graph that shares nodes. The top
 * proxy is level 1; a cause and each suppressed throwable are one level below the proxy that holds them. Every proxy of
 * the copy is counted, the top one and the bounded ones included: before a proxy's children are copied, a place is
 * reserved for each of them, so every child that is reserved is copied, at least as a bounded proxy. A proxy that has
 * a cause or a suppressed throwable becomes a bounded proxy when it stands at level {@value #MAX_LEVELS} or when its
 * children would take the count over {@value #MAX_PROXIES}: it keeps its class name, frames, common-frame count and
 * cyclic flag (they describe its own throwable, whose frames are kept), its text is {@value #BEYOND_BOUND}, and it has
 * no cause and no suppressed throwable. A proxy without children is never bounded. No message is exposed on either
 * side of a bound. Causes are copied before suppressed throwables, so the cause chain gets the places first.
 *
 * <p>Built eagerly: every value is read from the original when the copy is made, so a proxy that fails to give one
 * fails inside {@link RedactingAppender#doAppend}, which then hands on its fallback event. The copy holds no reference
 * to the original proxy, its throwable, or any other proxy of the original chain; it shares only the original's
 * stack-frame objects ({@link StackTraceElementProxy}, which hold a stack-trace element and packaging data), in an
 * array of its own. A custom proxy graph that leads back to a proxy already on the current chain ends there: that
 * proxy is copied once more, flagged cyclic, without cause or suppressed throwables (logback's own proxies already end
 * a cyclic chain so).
 */
public final class RedactedThrowableProxy implements IThrowableProxy {

    /** The text in place of every throwable's message. */
    public static final String MESSAGE_WITHHELD = "[message withheld]";

    /** The text of a proxy at a bound, whose cause and suppressed throwables were not copied. */
    public static final String BEYOND_BOUND = "[message withheld; causes beyond this point not copied]";

    /** Levels of the copied chain; the top proxy is level 1. */
    public static final int MAX_LEVELS = 64;

    /** Proxies in the copy of one event's chain, the top one included. */
    public static final int MAX_PROXIES = 512;

    private static final Pattern SQL_STATE = Pattern.compile("[0-9A-Z]{5}");
    private static final StackTraceElementProxy[] NO_FRAMES = new StackTraceElementProxy[0];
    private static final IThrowableProxy[] NONE = new IThrowableProxy[0];

    private final String className;
    private final String message;
    private final StackTraceElementProxy[] frames;
    private final int commonFrames;
    private final boolean cyclic;
    private final IThrowableProxy cause;
    private final IThrowableProxy[] suppressed;

    private RedactedThrowableProxy(
            String className,
            String message,
            StackTraceElementProxy[] frames,
            int commonFrames,
            boolean cyclic,
            IThrowableProxy cause,
            IThrowableProxy[] suppressed) {
        this.className = className;
        this.message = message;
        this.frames = frames;
        this.commonFrames = commonFrames;
        this.cyclic = cyclic;
        this.cause = cause;
        this.suppressed = suppressed;
    }

    /** The redacted copy of {@code original}, or null for null. May throw if the original does; the appender catches. */
    public static IThrowableProxy of(IThrowableProxy original) {
        if (original == null) {
            return null;
        }
        return new Copier().copy(original, 1);
    }

    /** One event's copy: the proxies on the current chain, and the places reserved so far (the top one included). */
    private static final class Copier {

        private final Set<IThrowableProxy> chain = Collections.newSetFromMap(new IdentityHashMap<>());
        private int reserved = 1;

        RedactedThrowableProxy copy(IThrowableProxy original, int level) {
            String className = original.getClassName();
            StackTraceElementProxy[] originalFrames = original.getStackTraceElementProxyArray();
            StackTraceElementProxy[] frames = originalFrames == null ? NO_FRAMES : originalFrames.clone();
            int commonFrames = original.getCommonFrames();
            boolean cyclic = original.isCyclic();
            if (!chain.add(original)) {
                return new RedactedThrowableProxy(
                        className, messageOf(original), frames, commonFrames, true, null, NONE);
            }
            try {
                IThrowableProxy originalCause = original.getCause();
                IThrowableProxy[] originalSuppressed = original.getSuppressed();
                int children = (originalCause == null ? 0 : 1) + countOf(originalSuppressed);
                if (children == 0) {
                    return new RedactedThrowableProxy(
                            className, messageOf(original), frames, commonFrames, cyclic, null, NONE);
                }
                if (level >= MAX_LEVELS || reserved + children > MAX_PROXIES) {
                    return new RedactedThrowableProxy(
                            className, BEYOND_BOUND, frames, commonFrames, cyclic, null, NONE);
                }
                reserved += children;
                IThrowableProxy cause = originalCause == null ? null : copy(originalCause, level + 1);
                IThrowableProxy[] suppressed = NONE;
                if (originalSuppressed != null && originalSuppressed.length > 0) {
                    suppressed = new IThrowableProxy[originalSuppressed.length];
                    for (int i = 0; i < originalSuppressed.length; i++) {
                        suppressed[i] = originalSuppressed[i] == null ? null : copy(originalSuppressed[i], level + 1);
                    }
                }
                return new RedactedThrowableProxy(
                        className, messageOf(original), frames, commonFrames, cyclic, cause, suppressed);
            } finally {
                chain.remove(original);
            }
        }

        private static int countOf(IThrowableProxy[] proxies) {
            int count = 0;
            if (proxies != null) {
                for (IThrowableProxy proxy : proxies) {
                    if (proxy != null) {
                        count++;
                    }
                }
            }
            return count;
        }
    }

    private static String messageOf(IThrowableProxy original) {
        if (original instanceof ThrowableProxy proxy && proxy.getThrowable() instanceof SQLException sql) {
            String state;
            try {
                state = sql.getSQLState();
            } catch (RuntimeException failure) {
                state = null;
            }
            if (state != null && SQL_STATE.matcher(state).matches()) {
                return "[message withheld; SQLSTATE " + state + "]";
            }
        }
        return MESSAGE_WITHHELD;
    }

    /** The fixed text, never the throwable's message. */
    @Override
    public String getMessage() {
        return message;
    }

    /** Always null: logback then writes the class name and {@link #getMessage()}, never the throwable's toString(). */
    @Override
    public String getOverridingMessage() {
        return null;
    }

    @Override
    public String getClassName() {
        return className;
    }

    @Override
    public StackTraceElementProxy[] getStackTraceElementProxyArray() {
        return frames;
    }

    @Override
    public int getCommonFrames() {
        return commonFrames;
    }

    @Override
    public IThrowableProxy getCause() {
        return cause;
    }

    @Override
    public IThrowableProxy[] getSuppressed() {
        return suppressed;
    }

    @Override
    public boolean isCyclic() {
        return cyclic;
    }

    @Override
    public String toString() {
        return className + ": " + message;
    }
}
