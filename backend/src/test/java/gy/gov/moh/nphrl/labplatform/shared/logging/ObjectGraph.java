package gy.gov.moh.nphrl.labplatform.shared.logging;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Every object reachable from a root, by identity, to any depth (plan M2.6a, correction 2): the test that a handed-on
 * copy reaches nothing of the original event. Its rules are part of that test, and it FAILS rather than skip:
 *
 * <ul>
 *   <li>an object whose class is not the JDK's (ours, logback's, SLF4J's, a test's): every instance field, inherited
 *       ones included, made accessible by reflection (the class path allows it); a field that cannot be read fails the
 *       walk;
 *   <li>an array: its elements (an array of a primitive type holds no reference);
 *   <li>a JDK object, only through a stated adapter: a {@code Collection} by its iterator, a {@code Map} by its entries
 *       (key and value), an {@code Optional} and an {@code AtomicReference} by their value;
 *   <li>a JDK object of a stated leaf kind: {@code String}, the boxed primitives, enums, {@code Class}, {@code Thread},
 *       {@code StackTraceElement}, {@code java.time} values, {@code UUID};
 *   <li>a JDK object of any other class fails the walk ({@link UnknownJdkObject}).
 * </ul>
 */
final class ObjectGraph {

    /** A JDK object that is neither a stated leaf nor has a stated adapter. */
    static final class UnknownJdkObject extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UnknownJdkObject(String message) {
            super(message);
        }
    }

    private static final Set<Class<?>> LEAVES = Set.of(
            String.class,
            Boolean.class,
            Character.class,
            Byte.class,
            Short.class,
            Integer.class,
            Long.class,
            Float.class,
            Double.class,
            StackTraceElement.class,
            UUID.class);

    private ObjectGraph() {}

    static Set<Object> reachableFrom(Object root) {
        return reachableFrom(root, Set.of());
    }

    /**
     * As {@link #reachableFrom(Object)}, but an object in {@code stopAt} (compared by identity) is recorded as reached
     * and not walked further, so a test that forbids it fails on reaching it, not on what lies behind it.
     */
    static Set<Object> reachableFrom(Object root, Set<Object> stopAt) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> todo = new ArrayDeque<>();
        push(todo, root);
        while (!todo.isEmpty()) {
            Object object = todo.pop();
            if (!seen.add(object) || stopAt.contains(object)) {
                continue;
            }
            Class<?> type = object.getClass();
            if (type.isArray()) {
                if (!type.getComponentType().isPrimitive()) {
                    for (Object element : (Object[]) object) {
                        push(todo, element);
                    }
                }
            } else if (!isJdk(type)) {
                fields(object, todo);
            } else if (isLeaf(object)) {
                // a stated leaf: holds nothing of ours
            } else if (object instanceof Collection<?> collection) {
                for (Object element : collection) {
                    push(todo, element);
                }
            } else if (object instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    push(todo, entry.getKey());
                    push(todo, entry.getValue());
                }
            } else if (object instanceof Optional<?> optional) {
                optional.ifPresent(value -> push(todo, value));
            } else if (object instanceof AtomicReference<?> reference) {
                push(todo, reference.get());
            } else {
                throw new UnknownJdkObject(
                        "The walk met a JDK object that is neither a stated leaf nor has an adapter: "
                                + type.getName());
            }
        }
        return seen;
    }

    private static void fields(Object object, Deque<Object> todo) {
        for (Class<?> declaring = object.getClass(); declaring != null; declaring = declaring.getSuperclass()) {
            for (Field field : declaring.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    push(todo, field.get(object));
                } catch (RuntimeException | IllegalAccessException closed) {
                    throw new IllegalStateException(
                            "The walk cannot read " + declaring.getName() + "." + field.getName(), closed);
                }
            }
        }
    }

    private static boolean isLeaf(Object object) {
        Class<?> type = object.getClass();
        return LEAVES.contains(type)
                || object instanceof Enum<?>
                || object instanceof Class<?>
                || object instanceof Thread
                || type.getPackageName().equals("java.time");
    }

    private static void push(Deque<Object> todo, Object value) {
        if (value != null) {
            todo.push(value);
        }
    }

    private static boolean isJdk(Class<?> type) {
        Module module = type.getModule();
        return module.isNamed()
                && (module.getName().startsWith("java.") || module.getName().startsWith("jdk."));
    }
}
